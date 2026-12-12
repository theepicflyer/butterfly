#!/usr/bin/env python3
"""Fine-tunes SmolLM2 on short typed texts (from prep_data.py) for the keyboard.

Usage:
    python3 tools/lm/train_lm.py DATA_DIR OUT_DIR [--tokens 150e6] [--lr 5e-5] [--mix soda=0.35,...]
        [--keep]

lm-2 is OUT_DIR/step-1000 (27M tokens) of a run with the defaults and --keep: the BST scores
stop improving after 10-30M tokens (see the lm CLAUDE.md).

Every example is BOS + one text + EOS, as the keyboard reads a field: so the model learns how
messages start, and positions start at 0 as on the phone. Examples are right-padded in batches
of similar length; with causal attention real tokens never see the padding, so no mask is
needed, only the loss skips it. AdamW, bf16 autocast, linear warmup then cosine decay.

Every --eval-every steps (and at the end) it scores the next-word eval (eval.json, see
fetch_eval.py) three ways, top-1/top-3 among dictionary words that are one token: after a word
and a space (as harness.py), after punctuation and a space, and the first word of a message. The
best checkpoint by the mean of the BST top-3 scores is kept in OUT_DIR/best (Hugging Face
format plus train_info.json, for build_lm.py), the final one in OUT_DIR/last; OUT_DIR/log.jsonl
has every evaluation.
"""
import argparse
import json
import math
import os
import random
import re
import time

import numpy as np
import torch
import torch.nn.functional as F
from torch.utils.checkpoint import checkpoint
from transformers import AutoModelForCausalLM, AutoTokenizer

WORD = re.compile(r"[a-z]+(?:'[a-z]+)?")
TOKEN_RE = re.compile(r"[A-Za-z]+(?:['’][A-Za-z]+)*|[^\sA-Za-z]")
HERE = os.path.dirname(os.path.abspath(__file__))


def norm(w):
    return w.lower().replace("’", "'")


class Data:
    """Examples from each source, drawn so that each gets its share of the tokens."""

    def __init__(self, data_dir, mix, seed):
        self.rng = np.random.default_rng(seed)
        self.src = {}
        for name, share in mix.items():
            z = np.load(f"{data_dir}/{name}.npz")
            off = z["offsets"]
            self.src[name] = dict(tokens=z["tokens"], off=off, share=share, n=len(off) - 1,
                                  perm=self.rng.permutation(len(off) - 1), pos=0, epochs=0,
                                  mean=float(off[-1]) / (len(off) - 1))
        # Pick a source per example with probability share / mean length: token shares then match.
        names = list(self.src)
        w = np.array([self.src[n]["share"] / self.src[n]["mean"] for n in names])
        self.names, self.p = names, w / w.sum()

    def example(self, name):
        s = self.src[name]
        if s["pos"] >= s["n"]:
            s["perm"], s["pos"], s["epochs"] = self.rng.permutation(s["n"]), 0, s["epochs"] + 1
        i = s["perm"][s["pos"]]
        s["pos"] += 1
        return s["tokens"][s["off"][i]:s["off"][i + 1]]

    def batches(self, budget, pool=20000):
        """Endless batches of at most `budget` tokens (padding included), similar lengths together."""
        while True:
            picks = self.rng.choice(len(self.names), size=pool, p=self.p)
            exs = sorted((self.example(self.names[k]) for k in picks), key=len)
            out, cur = [], []
            for e in exs:
                L = max(len(cur[-1]) if cur else 0, len(e))
                if cur and L * (len(cur) + 1) > budget:
                    out.append(cur)
                    cur = []
                cur.append(e)
            if cur:
                out.append(cur)
            random.shuffle(out)
            yield from out


def collate(exs, pad_to=16):
    L = max(len(e) for e in exs)
    L = (L + pad_to - 1) // pad_to * pad_to
    x = np.zeros((len(exs), L), dtype=np.int64)
    m = np.zeros((len(exs), L), dtype=np.bool_)
    for i, e in enumerate(exs):
        x[i, :len(e)] = e
        m[i, :len(e)] = True
    return torch.from_numpy(x), torch.from_numpy(m)


def _ce_sum(h, w, t):
    # The output layer in four slices of the vocabulary. In one piece its backward pass is a bf16
    # GEMM with K = 49152, which rocBLAS (HIP 7.15, RX 9070 XT) cuts into hipBLASLt calls with
    # K = 21845, 21845, 5462: those read past the end of their buffers (8-wide loads), a GPU
    # memory fault or NaN weights now and then. K = 12288 isn't cut.
    logits = torch.cat([h @ wj.t() for wj in w.chunk(4)], dim=1)
    return F.cross_entropy(logits.float(), t, reduction="sum", ignore_index=-100)


def lm_loss(model, x, m, chunk=2048):
    """Summed next-token loss over the real tokens of x, and their count. The output layer runs on
    chunks of positions (recomputed in the backward pass), so the logits of a whole batch
    (32k positions x 49k tokens) never sit in memory at once.

    Every position goes through the output layer, padding too (its target is ignored), so the
    matrix sizes stay multiples of 16."""
    with torch.autocast("cuda", dtype=torch.bfloat16):
        hid = model.model(input_ids=x).last_hidden_state
        h = hid.reshape(-1, hid.size(-1))
        t = torch.full_like(x, -100)
        t[:, :-1] = torch.where(m[:, 1:], x[:, 1:], -100)
        t = t.reshape(-1)
        w = model.lm_head.weight
        total = 0.0
        for i in range(0, h.size(0), chunk):
            if torch.is_grad_enabled():
                total = total + checkpoint(_ce_sum, h[i:i + chunk], w, t[i:i + chunk], use_reentrant=False)
            else:
                total = total + _ce_sum(h[i:i + chunk], w, t[i:i + chunk])
    return total, int(m[:, 1:].sum())


class Eval:
    """Next-word eval on eval.json: top-1/top-3 over dictionary words that are one token."""

    def __init__(self, tok, eval_path, assets, n=3000, seed=7):
        words = {line.split("\t")[0].lower() for line in open(f"{assets}/words_en.txt", encoding="utf-8")}
        self.tok = tok
        spaced, bare = {}, {}
        for t, i in tok.get_vocab().items():
            s = tok.decode([i])
            for table, text in ((spaced, s[1:] if len(s) > 1 and s[0] == " " else None), (bare, s if s[:1].isalpha() else None)):
                if text is not None:
                    w = norm(text)
                    if WORD.fullmatch(w) and w in words:
                        table.setdefault(w, []).append(i)
        self.sets = {}
        for kind, table in (("spaced", spaced), ("bare", bare)):
            names = sorted(table)
            ids = [i for w in names for i in table[w]]
            owner = [k for k, w in enumerate(names) for _ in table[w]]
            self.sets[kind] = (names, torch.tensor(ids), torch.tensor(owner))
        ev = json.load(open(eval_path))
        self.cases = {}
        for name, msgs in ev.items():
            groups = {"word": [], "punct": [], "start": []}
            for m in msgs:
                toks = [(t.group(), t.start(), t.end()) for t in TOKEN_RE.finditer(m)]
                for i, (w, s, e) in enumerate(toks):
                    if not w[0].isalpha() or norm(w) not in words:
                        continue
                    if i == 0:
                        if s == 0:
                            groups["start"].append(("", norm(w)))
                        continue
                    p, ps, pe = toks[i - 1]
                    if m[pe:s] != " ":
                        continue
                    groups["word" if p[0].isalpha() else "punct"].append((m[:pe], norm(w)))
            for g, cs in groups.items():
                random.Random(seed).shuffle(cs)
                self.cases[f"{name}.{g}"] = cs[:n]
        # Held-out loss: whole eval messages as training examples.
        self.loss_msgs = {name: msgs[:500] for name, msgs in ev.items()}

    @torch.no_grad()
    def run(self, model, bos, batch=128):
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
                    logits = model(input_ids=x.cuda()).logits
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
            for i in range(0, len(exs), batch):
                x, m = collate(exs[i:i + batch])
                l, k = lm_loss(model, x.cuda(), m.cuda())
                tot += float(l)
                n += k
            res[f"{name}.loss"] = tot / n
        torch.cuda.empty_cache()
        model.train()
        return res


def score(r):
    return (r["bst.word"][1] + r["bst.punct"][1] + r["bst.start"][1]) / 3


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("data")
    ap.add_argument("out")
    ap.add_argument("--model", default="HuggingFaceTB/SmolLM2-135M")
    ap.add_argument("--mix", default="soda=0.35,wildchat=0.32,fineweb=0.23,taskmaster=0.05,hh=0.03,oasst2=0.02",
                    help="each source's share of the tokens")
    ap.add_argument("--tokens", type=float, default=150e6)
    ap.add_argument("--budget", type=int, default=4096, help="tokens per micro-batch, padding included")
    ap.add_argument("--accum", type=int, default=7, help="micro-batches per optimizer step")
    ap.add_argument("--lr", type=float, default=5e-5)
    ap.add_argument("--min-lr", type=float, default=0.1, help="final LR as a fraction of --lr")
    ap.add_argument("--warmup", type=int, default=200)
    ap.add_argument("--wd", type=float, default=0.01)
    ap.add_argument("--eval-every", type=int, default=500)
    ap.add_argument("--eval", default=os.environ.get("BUTTERFLY_EVAL", "eval.json"))
    ap.add_argument("--assets", default=os.path.join(HERE, "../../app/src/main/assets"))
    ap.add_argument("--seed", type=int, default=1)
    ap.add_argument("--compile", action="store_true")
    ap.add_argument("--keep", action="store_true", help="also keep every evaluated checkpoint, in OUT_DIR/step-N")
    ap.add_argument("--grad-ckpt", action="store_true",
                    help="recompute each layer in the backward pass instead of keeping its activations (bigger models)")
    a = ap.parse_args()

    # Leave room for the display, which shares the card.
    torch.cuda.set_per_process_memory_fraction(0.85)
    torch.manual_seed(a.seed)
    random.seed(a.seed)
    os.makedirs(a.out, exist_ok=True)
    mix = {k: float(v) for k, v in (kv.split("=") for kv in a.mix.split(","))}
    tok = AutoTokenizer.from_pretrained(a.model)
    model = AutoModelForCausalLM.from_pretrained(a.model, torch_dtype=torch.float32, attn_implementation="sdpa").cuda()
    model.config.use_cache = False
    if a.grad_ckpt:
        model.gradient_checkpointing_enable(gradient_checkpointing_kwargs={"use_reentrant": False})
    bos = tok.bos_token_id if tok.bos_token_id is not None else 0
    ev = Eval(tok, a.eval, a.assets)
    ckpt = f"{a.out}/ckpt.pt"
    resume = torch.load(ckpt, weights_only=False) if os.path.exists(ckpt) else None
    # A resumed run draws new examples (the data order isn't saved): a few repeat, a few are missed.
    data = Data(a.data, mix, a.seed + (resume["step"] if resume else 0))
    print({n: f"{s['n']:,} texts, {s['mean']:.0f} tokens avg" for n, s in data.src.items()}, flush=True)

    decay = [p for n, p in model.named_parameters() if p.dim() >= 2]
    no_decay = [p for n, p in model.named_parameters() if p.dim() < 2]
    opt = torch.optim.AdamW([{"params": decay, "weight_decay": a.wd}, {"params": no_decay, "weight_decay": 0.0}],
                            lr=a.lr, betas=(0.9, 0.95), eps=1e-8, fused=True)
    if a.compile:
        model.model = torch.compile(model.model, dynamic=True)

    log = open(f"{a.out}/log.jsonl", "a")
    if resume:
        model.load_state_dict(resume["model"])
        opt.load_state_dict(resume["opt"])
        step, seen, best = resume["step"], resume["seen"], resume["best"]
        snap = resume
        print(f"resumed at step {step}, {seen / 1e6:.1f}M tokens", flush=True)
        del resume
    else:
        r = ev.run(model, bos)
        r.update(step=0, tokens=0)
        print(json.dumps(r), flush=True)
        log.write(json.dumps(r) + "\n")
        log.flush()
        best = score(r)
        snap = snapshot(model, opt, 0)
        # Steps are estimated from the batch fill; the schedule runs on tokens seen.
        step = seen = 0
    t0 = time.time()
    win_tokens, win_loss, win_n, win_gnorm = 0, 0.0, 0, 0.0
    bad = 0
    safe = SafeStep(model, opt)
    micro = data.batches(a.budget)
    while True:
        frac = seen / a.tokens
        if step < a.warmup:
            lr = a.lr * (step + 1) / a.warmup
        else:
            lr = a.lr * (a.min_lr + (1 - a.min_lr) * 0.5 * (1 + math.cos(math.pi * min(frac, 1.0))))
        for g in opt.param_groups:
            g["lr"] = lr
        # Per-token mean over the whole step: weigh each micro-batch by its share of the tokens.
        parts = [collate(next(micro)) for _ in range(a.accum)]
        n_real = sum(int(m.sum()) - len(m) for _, m in parts)  # targets: every real token but the first
        step_loss = 0.0
        for x, m in parts:
            total, n = lm_loss(model, x.cuda(non_blocking=True), m.cuda(non_blocking=True))
            (total / n_real).backward()
            step_loss += float(total) / n_real
        gnorm = float(torch.nn.utils.clip_grad_norm_(model.parameters(), 1.0))
        if not math.isfinite(step_loss) or not math.isfinite(gnorm):
            # One bad batch must not poison the weights: skip it, keep it for a look.
            bad += 1
            print(f"step {step}: loss {step_loss}, grad norm {gnorm}: skipped "
                  f"(batches {[tuple(x.shape) for x, _ in parts]})", flush=True)
            torch.save(parts, f"{a.out}/bad-{step}.pt")
            opt.zero_grad(set_to_none=True)
            assert bad <= 10, "too many bad steps"
            if not all(bool(torch.isfinite(p).all()) for p in model.parameters()):
                # The weights themselves went bad (on the step before): back to the last eval.
                model.load_state_dict(snap["model"])
                opt.load_state_dict(snap["opt"])
                print(f"weights not finite: restored step {snap['step']}", flush=True)
            continue
        win_gnorm = max(win_gnorm, gnorm)
        if not safe.step():
            bad += 1
            assert bad <= 10, "too many bad steps"
            model.load_state_dict(snap["model"])
            opt.load_state_dict(snap["opt"])
            print(f"step {step}: optimizer state not finite: restored step {snap['step']}", flush=True)
        opt.zero_grad(set_to_none=True)
        seen += n_real
        step += 1
        win_tokens += n_real
        win_loss += step_loss
        win_n += 1
        if step % 100 == 0:
            dt = time.time() - t0
            print(f"step {step} tokens {seen / 1e6:.1f}M loss {win_loss / win_n:.3f} lr {lr:.2e} "
                  f"max grad norm {win_gnorm:.2f} redone {safe.retries} {win_tokens / dt:.0f} tok/s "
                  f"GPU memory {torch.cuda.max_memory_allocated() / 2**30:.1f}/{torch.cuda.memory_reserved() / 2**30:.1f} GB "
                  f"epochs {[s['epochs'] for s in data.src.values()]}", flush=True)
            t0, win_tokens, win_loss, win_n, win_gnorm = time.time(), 0, 0.0, 0, 0.0
        done = seen >= a.tokens
        if step % a.eval_every == 0 or done:
            r = ev.run(model, bos)
            r.update(step=step, tokens=seen)
            print(json.dumps(r), flush=True)
            log.write(json.dumps(r) + "\n")
            log.flush()
            better = score(r) > best
            if better:
                best = score(r)
            if math.isfinite(r["bst.loss"]):
                # For a crash too: a rerun with the same OUT_DIR goes on from here.
                snap = snapshot(model, opt, step)
                torch.save(dict(snap, seen=seen, best=best), ckpt + ".tmp")
                os.replace(ckpt + ".tmp", ckpt)
            if a.keep:
                save(f"{a.out}/step-{step}", model, tok, a, mix, seen, step)
            if better:
                save(f"{a.out}/best", model, tok, a, mix, seen, step)
                print(f"saved best ({best:.2f})", flush=True)
            t0 = time.time()
        if done:
            break
    save(f"{a.out}/last", model, tok, a, mix, seen, step)


class SafeStep:
    """opt.step(), checked: the weights and AdamW's state are copied (on the GPU, 1.6 GB) before
    each step and checked after it; a bad step is undone and done again. Insurance, from when the
    output layer's GEMM (see _ce_sum) turned weights to NaN now and then."""

    def __init__(self, model, opt):
        self.named = list(model.named_parameters())
        self.opt = opt
        self.back = None
        self.retries = 0

    def tensors(self):
        ts = [p for _, p in self.named]
        for _, p in self.named:
            st = self.opt.state.get(p)
            if st:
                ts += [st["exp_avg"], st["exp_avg_sq"], st["step"]]
        return ts

    @torch.no_grad()
    def step(self):
        """False if three tries all went bad (the state before the step is then back)."""
        before = self.tensors()
        had_state = len(before) > len(self.named)
        if self.back is None or len(self.back) != len(before):
            self.back = [torch.empty_like(t) for t in before]
        torch._foreach_copy_(self.back, before)
        for attempt in range(3):
            self.opt.step()
            after = self.tensors()
            if bool(torch.isfinite(torch.stack([n.float() for n in torch._foreach_norm(after)])).all()):
                return True
            self.retries += 1
            named = [(n, p) for n, p in self.named] + [(f"{n}.{k}", self.opt.state[p][k]) for n, p in self.named
                                                       for k in ("exp_avg", "exp_avg_sq") if self.opt.state.get(p)]
            report = [(n, int((~torch.isfinite(t)).sum()), t.numel()) for n, t in named if not bool(torch.isfinite(t).all())]
            print(f"not finite after the optimizer step (try {attempt + 1}): {len(report)} tensors, "
                  f"{report[:6]}", flush=True)
            if had_state:
                torch._foreach_copy_(before, self.back)
            else:
                torch._foreach_copy_(before[:len(self.named)], self.back[:len(self.named)])
                self.opt.state.clear()
        return False


def snapshot(model, opt, step):
    """A copy of the weights and optimizer state in CPU memory (about 1.6 GB)."""
    cpu = lambda d: {k: (cpu(v) if isinstance(v, dict) else v.detach().cpu().clone() if torch.is_tensor(v) else v)
                     for k, v in d.items()}
    return {"model": cpu(model.state_dict()), "opt": cpu(opt.state_dict()), "step": step}


def save(path, model, tok, a, mix, seen, step):
    """A Hugging Face checkpoint, with train_info.json for build_lm.py's README."""
    model.save_pretrained(path, safe_serialization=True)
    tok.save_pretrained(path)
    info = {"base": a.model, "mix": mix, "tokens": seen, "step": step, "lr": a.lr, "seed": a.seed}
    json.dump(info, open(f"{path}/train_info.json", "w"), indent=1)


if __name__ == "__main__":
    main()
