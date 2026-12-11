#!/usr/bin/env python3
"""Distills the fine-tuned SmolLM2 (lm-2) into a small model (student.py) for the keyboard.

Usage:
    python3 tools/lm/distill_lm.py DATA_DIR OUT_DIR --teacher CHECKPOINT [--dim 256 --layers 12
        --heads 4 --kv-heads 2 --ffn 768 --rank 128] [--tokens 1e9] [--lr 2e-3]

The teacher runs in the same loop: every position of every batch, the student learns the
teacher's whole next-token distribution (cross-entropy against it, which is the KL divergence
plus the teacher's entropy), mixed with a little of the plain next-token loss (--alpha is the
teacher's weight). Same tokenizer, same data and format as train_lm.py (BOS + one text + EOS).

Several students can train at once (--student NAME:dim=384,layers=16,... repeated, each in
OUT_DIR/NAME): they see the same batches and share the teacher's forward pass, which is most of
the work for students this small.

To pause (to free the GPU), create OUT_DIR/pause or send SIGTERM: the run finishes its step,
saves OUT_DIR/ckpt.pt and exits with status 3. Run it again with the same arguments to go on.

Evaluates like train_lm.py (top-1/top-3 next word among one-token dictionary words, BST and SODA)
every --eval-every steps; keeps the best by the mean BST top-3 in best.pt and the last in last.pt
(weights, config, train info), which build_lm.py packages. Resumes from OUT_DIR/ckpt.pt.
"""
import argparse
import json
import math
import os
import random
import signal
import sys
import time

import numpy as np
import torch
import torch.nn.functional as F
from transformers import AutoModelForCausalLM, AutoTokenizer

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)
from student import Config, Student  # noqa: E402
from train_lm import Data, Eval, collate, score  # noqa: E402


def _rows(s, tl, t, alpha):
    """Per position: logsumexps, and the summed losses. s, tl: student and teacher logits."""
    sf, tf = s.float(), tl.float()
    lse_s = torch.logsumexp(sf, -1)
    lse_t = torch.logsumexp(tf, -1)
    tp = torch.exp(tf - lse_t[:, None])
    soft = lse_s - (tp * sf).sum(-1)  # cross-entropy against the teacher
    ent = lse_t - (tp * tf).sum(-1)
    hard = lse_s - sf.gather(1, t.clamp(min=0)[:, None])[:, 0]
    keep = (t != -100).float()
    loss = ((alpha * soft + (1 - alpha) * hard) * keep).sum()
    return loss, ((soft - ent) * keep).sum(), (hard * keep).sum(), lse_s, lse_t


def _grad(s, tl, t, lse_s, lse_t, alpha, g):
    """d loss / d student logits: softmax(s) - (alpha * teacher + (1 - alpha) * one-hot)."""
    sf, tf = s.float(), tl.float()
    keep = (t != -100).float()[:, None]
    oh = torch.zeros_like(sf).scatter_(1, t.clamp(min=0)[:, None], 1.0)
    grad = torch.exp(sf - lse_s[:, None]) - alpha * torch.exp(tf - lse_t[:, None]) - (1 - alpha) * oh
    return (grad * keep * g).to(s.dtype)


# Fused by the compiler: in plain PyTorch the passes over (positions x 49152) floats took 9x longer.
_rows_c = torch.compile(_rows, dynamic=False)
_grad_c = torch.compile(_grad, dynamic=False)


class KD(torch.autograd.Function):
    """The output layer and the loss of a chunk of positions, with the gradient written out so
    nothing of size (positions x vocabulary) is kept but the two sets of logits."""

    @staticmethod
    def forward(ctx, hs, w, tl, t, alpha):
        # Four vocabulary slices: see train_lm._ce_sum (a ROCm bug with K = 49152 in the backward pass).
        wb = w.to(hs.dtype)
        s = torch.cat([hs @ wj.t() for wj in wb.chunk(4)], dim=1)
        loss, kl, ce, lse_s, lse_t = _rows_c(s, tl, t, alpha)
        ctx.save_for_backward(hs, w, s, tl, t, lse_s, lse_t)
        ctx.alpha = alpha
        return loss, kl, ce

    @staticmethod
    def backward(ctx, g, _kl, _ce):
        hs, w, s, tl, t, lse_s, lse_t = ctx.saved_tensors
        gs = _grad_c(s, tl, t, lse_s, lse_t, ctx.alpha, g)
        wb = w.to(gs.dtype)
        dh = sum(gj @ wj for gj, wj in zip(gs.chunk(4, dim=1), wb.chunk(4))).to(hs.dtype)
        dw = (gs.t() @ hs.to(gs.dtype)).to(w.dtype)
        return dh, dw, None, None, None


def targets(teacher, x, m, chunk=4096):
    """The teacher's logits for every position of x, in chunks of a fixed size (the last one
    padded, so the compiled loss sees one shape), and the next tokens (-100 where none)."""
    with torch.no_grad(), torch.autocast("cuda", dtype=torch.bfloat16):
        ht = teacher.model(input_ids=x).last_hidden_state.reshape(-1, teacher.config.hidden_size)
        t = torch.full_like(x, -100)
        t[:, :-1] = torch.where(m[:, 1:], x[:, 1:], -100)
        t = t.reshape(-1)
        pad = (-t.size(0)) % chunk
        if pad:
            ht = F.pad(ht, (0, 0, 0, pad))
            t = F.pad(t, (0, pad), value=-100)
        wt = teacher.lm_head.weight
        tls = [ht[i:i + chunk] @ wt.t() for i in range(0, ht.size(0), chunk)]
    return tls, t, pad


def kd_loss(student, x, tls, t, pad, alpha, chunk=4096):
    """The student's summed loss over the real tokens of x, and its KL and next-token parts
    (floats, for the log)."""
    with torch.autocast("cuda", dtype=torch.bfloat16):
        hs = student.hidden(x)
        hs = hs.reshape(-1, hs.size(-1)).to(torch.bfloat16)
        if pad:
            hs = F.pad(hs, (0, 0, 0, pad))
        total, kl, ce = 0.0, 0.0, 0.0
        for j, tl in enumerate(tls):
            i = j * chunk
            l, k, c = KD.apply(hs[i:i + chunk], student.emb.weight, tl, t[i:i + chunk], alpha)
            total, kl, ce = total + l, kl + k, ce + c
    return total, float(kl), float(ce)


class StudentEval(Eval):
    """train_lm.Eval for a student: same cases, same scores."""

    @torch.no_grad()
    def run(self, model, bos, batch=128, loss_batch=16):
        model.eval()
        res = {}
        for key, cases in self.cases.items():
            names, ids, owner = self.sets["bare" if key.endswith(".start") else "spaced"]
            ids, owner = ids.cuda(), owner.cuda()
            h1 = h3 = 0
            for i in range(0, len(cases), batch):
                chunk = cases[i:i + batch]
                seqs = [[bos] + (self.tok.encode(c, add_special_tokens=False) if c else []) for c, _ in chunk]
                seqs = [s[-64:] for s in seqs]
                x, _ = collate([np.array(s) for s in seqs])
                with torch.autocast("cuda", dtype=torch.bfloat16):
                    logits = model(x.cuda())
                last = torch.tensor([len(s) - 1 for s in seqs], device="cuda")
                p = logits[torch.arange(len(seqs), device="cuda"), last].float().softmax(-1)[:, ids]
                word_p = torch.zeros(len(seqs), len(names), device="cuda").index_add_(1, owner, p)
                top = word_p.topk(3, dim=-1).indices.tolist()
                for (c, target), t in zip(chunk, top):
                    ws = [names[k] for k in t]
                    h1 += ws[0] == target
                    h3 += target in ws
            res[key] = (100 * h1 / max(len(cases), 1), 100 * h3 / max(len(cases), 1))
        for name, msgs in self.loss_msgs.items():
            exs = [np.array([bos] + self.tok.encode(m, add_special_tokens=False)[:254] + [bos]) for m in msgs]
            tot = n = 0.0
            for i in range(0, len(exs), loss_batch):
                x, m = collate(exs[i:i + loss_batch])
                x, m = x.cuda(), m.cuda()
                with torch.autocast("cuda", dtype=torch.bfloat16):
                    lp = model(x).float().log_softmax(-1)
                t = x[:, 1:]
                ll = lp[:, :-1].gather(-1, t[..., None])[..., 0]
                mm = m[:, 1:]
                tot += float(-(ll * mm).sum())
                n += int(mm.sum())
            res[f"{name}.loss"] = tot / n
        torch.cuda.empty_cache()
        model.train()
        return res


def init_table(student, teacher):
    """The student's token table from the teacher's: its top principal components (as many as
    the table has columns), so tokens start out with the teacher's sense of which are alike."""
    w = teacher.lm_head.weight.detach().float()
    mu = w.mean(0, keepdim=True)
    u, s, v = torch.linalg.svd(w - mu, full_matrices=False)
    k = student.emb.weight.size(1)
    table = u[:, :k] * s[:k]
    table = table / table.std() * 0.02 * 2
    with torch.no_grad():
        student.emb.weight.copy_(table)


SHAPE = ("dim", "layers", "heads", "kv_heads", "ffn", "rank")


def parse_student(spec, a):
    """NAME:dim=384,layers=12,... (unset keys from the command line's --dim etc.)."""
    name, _, rest = spec.partition(":")
    shape = {k: getattr(a, k) for k in SHAPE}
    for kv in filter(None, rest.split(",")):
        k, v = kv.split("=")
        if k not in shape:
            raise SystemExit(f"--student {spec}: unknown {k} (one of {', '.join(SHAPE)})")
        shape[k] = int(v)
    return name, shape


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("data")
    ap.add_argument("out")
    ap.add_argument("--teacher", required=True)
    ap.add_argument("--dim", type=int, default=256)
    ap.add_argument("--layers", type=int, default=12)
    ap.add_argument("--heads", type=int, default=4)
    ap.add_argument("--kv-heads", type=int, default=2)
    ap.add_argument("--ffn", type=int, default=768)
    ap.add_argument("--rank", type=int, default=0, help="columns of the token table (0: the model width)")
    ap.add_argument("--student", action="append", default=[],
                    help="NAME:dim=..,layers=..,heads=..,kv_heads=..,ffn=..,rank=.. (others from the options above); "
                         "repeat to train several on the same batches and teacher pass, each in OUT_DIR/NAME")
    ap.add_argument("--pca-init", action="store_true", help="start the token table from the teacher's")
    ap.add_argument("--mix", default="soda=0.35,wildchat=0.32,fineweb=0.23,taskmaster=0.05,hh=0.03,oasst2=0.02")
    ap.add_argument("--tokens", type=float, default=1e9)
    ap.add_argument("--budget", type=int, default=8192, help="tokens per micro-batch, padding included")
    ap.add_argument("--accum", type=int, default=8)
    ap.add_argument("--lr", type=float, default=2e-3)
    ap.add_argument("--min-lr", type=float, default=0.1)
    ap.add_argument("--warmup", type=int, default=500)
    ap.add_argument("--wd", type=float, default=0.1)
    ap.add_argument("--alpha", type=float, default=0.9, help="weight of the teacher's distribution")
    ap.add_argument("--eval-every", type=int, default=1000)
    ap.add_argument("--keep-every", type=int, default=0, help="also keep the weights at every this many steps")
    ap.add_argument("--eval", default=os.environ.get("BUTTERFLY_EVAL", "eval.json"))
    ap.add_argument("--assets", default=os.path.join(HERE, "../../app/src/main/assets"))
    ap.add_argument("--seed", type=int, default=1)
    ap.add_argument("--compile", action="store_true")
    ap.add_argument("--eval-teacher", action="store_true", help="score the teacher first, for reference")
    a = ap.parse_args()

    torch.cuda.set_per_process_memory_fraction(0.85)
    torch.manual_seed(a.seed)
    random.seed(a.seed)
    specs = [parse_student(sp, a) for sp in a.student] or [("", {k: getattr(a, k) for k in SHAPE})]
    if len({n for n, _ in specs}) != len(specs):
        raise SystemExit("--student names must differ")
    os.makedirs(a.out, exist_ok=True)
    mix = {k: float(v) for k, v in (kv.split("=") for kv in a.mix.split(","))}
    tok = AutoTokenizer.from_pretrained(a.teacher)
    teacher = AutoModelForCausalLM.from_pretrained(a.teacher, dtype=torch.bfloat16, attn_implementation="sdpa").cuda().eval()
    teacher.config.use_cache = False
    for p in teacher.parameters():
        p.requires_grad_(False)
    runs = []
    for name, shape in specs:
        c = Config.make(vocab=teacher.config.vocab_size, **shape)
        st = Student(c).cuda()
        if a.pca_init:
            init_table(st, teacher)
        d = os.path.join(a.out, name) if name else a.out
        os.makedirs(d, exist_ok=True)
        print(f"student {name or a.out} {dict(c)}: {st.size() / 1e6:.2f}M parameters "
              f"(table {st.emb.weight.numel() / 1e6:.2f}M)", flush=True)
        decay = [p for p in st.parameters() if p.dim() >= 2]
        no_decay = [p for p in st.parameters() if p.dim() < 2]
        opt = torch.optim.AdamW([{"params": decay, "weight_decay": a.wd}, {"params": no_decay, "weight_decay": 0.0}],
                                lr=a.lr, betas=(0.9, 0.95), eps=1e-8, fused=True)
        runs.append(dict(name=name, config=c, model=st, opt=opt, dir=d, best=-1.0, log=open(f"{d}/log.jsonl", "a")))
    bos = tok.bos_token_id if tok.bos_token_id is not None else 0
    ev = StudentEval(tok, a.eval, a.assets)
    if a.eval_teacher:
        r = Eval.run(ev, teacher, bos)
        print("teacher", json.dumps(r), flush=True)
    ckpt = f"{a.out}/ckpt.pt"
    resume = torch.load(ckpt, weights_only=False) if os.path.exists(ckpt) else None
    data = Data(a.data, mix, a.seed + (resume["step"] if resume else 0))

    info = dict(teacher=a.teacher, mix=mix, lr=a.lr, alpha=a.alpha, seed=a.seed, budget=a.budget, accum=a.accum)

    def save(run, path, step, seen):
        torch.save({"config": dict(run["config"]), "model": run["model"].state_dict(),
                    "info": dict(info, step=step, tokens=seen)}, path + ".tmp")
        os.replace(path + ".tmp", path)

    if resume:
        # One student: the old layout ("model", "opt", "best"); several: one entry per name.
        states = resume["students"] if "students" in resume else {"": resume}
        for run in runs:
            s = states[run["name"]]
            run["model"].load_state_dict(s["model"])
            run["opt"].load_state_dict(s["opt"])
            run["best"] = s["best"]
        step, seen = resume["step"], resume["seen"]
        print(f"resumed at step {step}, {seen / 1e6:.1f}M tokens", flush=True)
        del resume, states
    else:
        step = seen = 0
    if a.compile:
        for run in runs:
            run["model"].hidden = torch.compile(run["model"].hidden, dynamic=True)
        teacher.model = torch.compile(teacher.model, dynamic=True)
    students = [run["model"] for run in runs]
    t0 = time.time()

    def fresh():
        return dict(tokens=0, n=0, per=[dict(loss=0.0, kl=0.0, ce=0.0, gnorm=0.0) for _ in runs])

    win = fresh()
    micro = data.batches(a.budget)
    stop = []
    signal.signal(signal.SIGTERM, lambda *_: stop.append(1))
    pause_file = f"{a.out}/pause"

    def checkpoint():
        if len(runs) == 1 and not runs[0]["name"]:
            state = {"model": runs[0]["model"].state_dict(), "opt": runs[0]["opt"].state_dict(), "best": runs[0]["best"]}
        else:
            state = {"students": {run["name"]: {"model": run["model"].state_dict(), "opt": run["opt"].state_dict(),
                                                "best": run["best"]} for run in runs}}
        torch.save(dict(state, step=step, seen=seen), ckpt + ".tmp")
        os.replace(ckpt + ".tmp", ckpt)

    while True:
        frac = seen / a.tokens
        if step < a.warmup:
            lr = a.lr * (step + 1) / a.warmup
        else:
            lr = a.lr * (a.min_lr + (1 - a.min_lr) * 0.5 * (1 + math.cos(math.pi * min(frac, 1.0))))
        for run in runs:
            for g in run["opt"].param_groups:
                g["lr"] = lr
        parts = [collate(next(micro)) for _ in range(a.accum)]
        n_real = sum(int(m.sum()) - len(m) for _, m in parts)
        sums = [[0.0, 0.0, 0.0] for _ in runs]
        for x, m in parts:
            x, m = x.cuda(non_blocking=True), m.cuda(non_blocking=True)
            tls, t, pad = targets(teacher, x, m)
            # One student at a time, so only one holds its activations.
            for st, acc in zip(students, sums):
                total, kl, ce = kd_loss(st, x, tls, t, pad, a.alpha)
                (total / n_real).backward()
                acc[0] += float(total.detach()) / n_real
                acc[1] += kl / n_real
                acc[2] += ce / n_real
            del tls
        for run, (loss, kl, ce), w in zip(runs, sums, win["per"]):
            gnorm = float(torch.nn.utils.clip_grad_norm_(run["model"].parameters(), 1.0))
            if not math.isfinite(loss) or not math.isfinite(gnorm):
                print(f"step {step} {run['name']}: loss {loss}, grad norm {gnorm}: skipped", flush=True)
            else:
                run["opt"].step()
            run["opt"].zero_grad(set_to_none=True)
            w["loss"] += loss
            w["kl"] += kl
            w["ce"] += ce
            w["gnorm"] = max(w["gnorm"], gnorm)
        seen += n_real
        step += 1
        win["tokens"] += n_real
        win["n"] += 1
        if step % 100 == 0:
            dt = time.time() - t0
            k = win["n"]
            each = " | ".join(f"{run['name'] + ' ' if run['name'] else ''}loss {w['loss'] / k:.3f} kl {w['kl'] / k:.3f} "
                              f"ce {w['ce'] / k:.3f} max grad norm {w['gnorm']:.2f}" for run, w in zip(runs, win["per"]))
            print(f"step {step} tokens {seen / 1e6:.1f}M {each} lr {lr:.2e} {win['tokens'] / dt:.0f} tok/s "
                  f"GPU memory {torch.cuda.max_memory_allocated() / 2**30:.1f} GB "
                  f"epochs {[s['epochs'] for s in data.src.values()]}", flush=True)
            t0 = time.time()
            win = fresh()
        done = seen >= a.tokens
        if step % a.eval_every == 0 or done:
            for run in runs:
                r = ev.run(run["model"], bos)
                r.update(step=step, tokens=seen)
                if run["name"]:
                    r["student"] = run["name"]
                print(json.dumps(r), flush=True)
                run["log"].write(json.dumps(r) + "\n")
                run["log"].flush()
                if score(r) > run["best"]:
                    run["best"] = score(r)
                    save(run, f"{run['dir']}/best.pt", step, seen)
                    print(f"saved best {run['name']} ({run['best']:.2f})", flush=True)
                if a.keep_every and step % a.keep_every == 0:
                    save(run, f"{run['dir']}/step{step}.pt", step, seen)
            checkpoint()
            t0 = time.time()
        if done:
            break
        if stop or os.path.exists(pause_file):
            checkpoint()
            if os.path.exists(pause_file):
                os.remove(pause_file)
            print(f"paused at step {step}, {seen / 1e6:.1f}M tokens", flush=True)
            sys.exit(3)
    for run in runs:
        save(run, f"{run['dir']}/last.pt", step, seen)


if __name__ == "__main__":
    main()
