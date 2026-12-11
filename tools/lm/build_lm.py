#!/usr/bin/env python3
"""Packages a language model for the keyboard.

Usage:
    python3 tools/lm/build_lm.py MODEL OUT.zip --name NAME [--starts-text]

MODEL is a distill_lm.py checkpoint (best.pt or last.pt: a student.py model) or a Hugging Face
Llama model with tied embeddings (SmolLM2, or a train_lm.py checkpoint of it).

The package is a zip of:
    model.bin      the weights for the app's runtime (app/src/main/cpp/lm.c, which describes the
                   format): every matrix in 8 bits, blocks of 32 with an fp16 scale each
    tokens.txt     the vocabulary in id order, byte-level BPE strings (one per line)
    merges.txt     BPE merges in rank order ("a b")
    lm.properties  name, vocabulary size, BOS id, starts_text
    LICENSE.txt    Apache 2.0 (SmolLM2's license; the small model is trained on its outputs)
    README.txt     where the model comes from and what data trained it

Checks the file with the runtime itself (lmrt.py) against the PyTorch model before zipping.
"""
import argparse
import hashlib
import json
import os
import struct
import sys
import tempfile
import zipfile

import numpy as np
import torch

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)

BLOCK = 32
VERSION = 1

README = """Butterfly keyboard language model package

model.bin is {name}: {origin}
Every weight matrix is stored in 8 bits (blocks of 32 values with a 16-bit scale) for the app's
own runtime. tokens.txt and merges.txt are SmolLM2's tokenizer (Apache License 2.0).

Built by tools/lm/build_lm.py in https://github.com/theepicflyer/butterfly. How it was made and
tested: https://github.com/theepicflyer/butterfly/blob/main/docs/language-model.md
"""

ORIGIN = "https://huggingface.co/{base}, under the Apache License 2.0 (LICENSE.txt).\n"

TUNED = """fine-tuned from https://huggingface.co/{base} (Apache License 2.0, LICENSE.txt) by
tools/lm/train_lm.py on {tokens:.0f} million tokens of short texts, one message each, from:
{sources}No text from them is included in the package.
"""

DISTILLED = """a {params:.1f} million parameter model trained by tools/lm/distill_lm.py to
predict what a larger model predicts, on {tokens} tokens of short texts, one message each,
from:
{sources}No text from them is included in the package. Its token table started from the larger
model's.

The larger model (the teacher) is {teacher}:
{teacher_origin}
"""

# Training data, by prep_data.py's source names.
CREDITS = {
    "wildchat": "WildChat-4.8M by Ai2 (huggingface.co/datasets/allenai/WildChat-4.8M), ODC-BY 1.0:\n"
                "    English user messages to a chatbot",
    "soda": "SODA by Ai2 (huggingface.co/datasets/allenai/soda), CC BY 4.0: turns of its dialogues,\n"
            "    which its authors generated with InstructGPT",
    "oasst2": "oasst2 by OpenAssistant (huggingface.co/datasets/OpenAssistant/oasst2), Apache 2.0:\n"
              "    English user messages",
    "hh": "hh-rlhf by Anthropic (huggingface.co/datasets/Anthropic/hh-rlhf), MIT: the human turns of\n"
          "    the helpful-* sets",
    "taskmaster": "Taskmaster-1/2/3 by Google (github.com/google-research-datasets/Taskmaster), CC BY 4.0:\n"
                  "    user turns",
    "fineweb": "FineWeb by Hugging Face (huggingface.co/datasets/HuggingFaceFW/fineweb), ODC-BY 1.0\n"
               "    (its use also subject to Common Crawl's Terms of Use, commoncrawl.org/terms-of-use):\n"
               "    the starts of web pages",
}


def sources(mix):
    return "".join(f"  - {CREDITS[s]}\n" for s, share in mix.items() if share > 0)


def count(n):
    return f"{n / 1e9:.1f} billion" if n >= 1e9 else f"{n / 1e6:.0f} million"


def hf_origin(model_dir):
    """Where a Hugging Face model's weights come from: the model itself, or train_lm.py's
    checkpoint of one (train_info.json)."""
    info = os.path.join(model_dir, "train_info.json")
    if not os.path.exists(info):
        return ORIGIN.format(base=model_dir).strip(), "from " + ORIGIN.format(base=model_dir)
    t = json.load(open(info))
    return (f"{t['base']} fine-tuned for messages",
            TUNED.format(base=t["base"], tokens=t["tokens"] / 1e6, sources=sources(t["mix"])))


def q8(w):
    """int8 values (rows x cols) and fp16 scales (one per block of 32 along a row)."""
    w = np.asarray(w, np.float32)
    rows, cols = w.shape
    assert cols % BLOCK == 0, w.shape
    b = w.reshape(rows, cols // BLOCK, BLOCK)
    scale = (np.abs(b).max(-1) / 127).astype(np.float16)
    assert np.isfinite(scale).all()
    s = scale.astype(np.float32)
    q = np.rint(b / np.where(s > 0, s, 1)[..., None]).clip(-127, 127).astype(np.int8)
    return q.reshape(rows, cols), scale.reshape(-1)


class Model:
    """Weights in the runtime's order, and a PyTorch reference: logprobs(ids) -> last position's."""

    def __init__(self, cfg, tensors, reference, origin, params):
        self.cfg, self.tensors, self.reference, self.origin, self.params = cfg, tensors, reference, origin, params


def from_student(path):
    from student import Config, Student
    ck = torch.load(path, map_location="cpu", weights_only=False)
    c = Config(ck["config"])
    s = Student(c)
    s.load_state_dict(ck["model"])
    s.eval()
    sd = {k: v.float().numpy() for k, v in s.state_dict().items()}
    t = [("m", sd["emb.weight"])]
    if c.rank:
        t += [("m", sd["inp.weight"]), ("m", sd["out.weight"])]
    for i in range(c.layers):
        p = f"layers.{i}."
        t += [("v", sd[p + "attn_norm.weight"]), ("m", sd[p + "wq.weight"]), ("m", sd[p + "wk.weight"]),
              ("m", sd[p + "wv.weight"]), ("m", sd[p + "wo.weight"]), ("v", sd[p + "mlp_norm.weight"]),
              ("m", sd[p + "w_gate.weight"]), ("m", sd[p + "w_up.weight"]), ("m", sd[p + "w_down.weight"])]
    t.append(("v", sd["norm.weight"]))
    cfg = dict(vocab=c.vocab, dim=c.dim, layers=c.layers, heads=c.heads, kv_heads=c.kv_heads, head_dim=c.head_dim,
               ffn=c.ffn, rank=c.rank, theta=c.theta, eps=c.eps)
    info = ck["info"]
    teacher_name, teacher_origin = hf_origin(info["teacher"])
    origin = DISTILLED.format(params=s.size() / 1e6, teacher=teacher_name, teacher_origin=teacher_origin.strip(),
                              tokens=count(info["tokens"]), sources=sources(info["mix"]))

    def ref(ids):
        with torch.no_grad():
            return s(torch.tensor([ids]))[0, -1].float().log_softmax(-1).numpy()
    return Model(cfg, t, ref, origin, s.size())


def from_hf(model_id):
    from transformers import AutoModelForCausalLM
    hf = AutoModelForCausalLM.from_pretrained(model_id, dtype=torch.float32).eval()
    c = hf.config
    assert c.tie_word_embeddings, "the runtime shares the token table with the output layer"
    hd = getattr(c, "head_dim", None) or c.hidden_size // c.num_attention_heads
    theta = getattr(c, "rope_theta", None) or (getattr(c, "rope_parameters", None) or {}).get("rope_theta", 10000.0)
    m = hf.model
    t = [("m", m.embed_tokens.weight)]
    for y in m.layers:
        a, f = y.self_attn, y.mlp
        t += [("v", y.input_layernorm.weight), ("m", a.q_proj.weight), ("m", a.k_proj.weight), ("m", a.v_proj.weight),
              ("m", a.o_proj.weight), ("v", y.post_attention_layernorm.weight), ("m", f.gate_proj.weight),
              ("m", f.up_proj.weight), ("m", f.down_proj.weight)]
    t.append(("v", m.norm.weight))
    t = [(k, v.detach().float().numpy()) for k, v in t]
    cfg = dict(vocab=c.vocab_size, dim=c.hidden_size, layers=c.num_hidden_layers, heads=c.num_attention_heads,
               kv_heads=c.num_key_value_heads, head_dim=hd, ffn=c.intermediate_size, rank=0, theta=float(theta),
               eps=float(c.rms_norm_eps))

    def ref(ids):
        with torch.no_grad():
            return hf(torch.tensor([ids])).logits[0, -1].log_softmax(-1).numpy()
    params = sum(p.numel() for p in hf.parameters())
    return Model(cfg, t, ref, "from " + hf_origin(model_id)[1] if os.path.isdir(model_id) else "from " + ORIGIN.format(base=model_id), params)


def write_bin(path, cfg, tensors):
    with open(path, "wb") as f:
        head = struct.pack("<4s9I2f", b"BFLM", VERSION, cfg["vocab"], cfg["dim"], cfg["layers"], cfg["heads"],
                           cfg["kv_heads"], cfg["head_dim"], cfg["ffn"], cfg["rank"], cfg["theta"], cfg["eps"])
        f.write(head.ljust(256, b"\0"))

        def pad():
            f.write(b"\0" * (-f.tell() % 64))
        for kind, w in tensors:
            pad()
            if kind == "v":
                f.write(np.asarray(w, "<f4").tobytes())
            else:
                q, s = q8(w)
                f.write(q.tobytes())
                pad()
                f.write(s.astype("<f2").tobytes())


def check(model, bin_path, tok, bos):
    """The runtime against PyTorch, from scratch and with a cache."""
    from lmrt import Runtime
    rt = Runtime(bin_path)
    worst = 0.0
    for text in ["I asked Claude about", "Hey, are you free tomorrow? I was thinking we could", "ok"]:
        ids = [bos] + tok.encode(text, add_special_tokens=False)
        ref = model.reference(ids)
        got = rt.run(ids, 0)
        cached = rt.run(ids[-1:], len(ids) - 1)
        assert np.array_equal(got, cached), "the cache changes the result"
        top = np.argsort(-ref)[:20]
        d = float(np.abs(got[top] - ref[top]).max())
        worst = max(worst, d)
        same = len(set(np.argsort(-got)[:10]) & set(np.argsort(-ref)[:10]))
        print(f"  {text!r}: top-20 log-prob difference {d:.3f}, top 10 shared {same}/10, "
              f"top: {tok.decode([int(np.argmax(ref))])!r} / {tok.decode([int(np.argmax(got))])!r}")
    rt.close()
    assert worst < 0.5, f"8-bit runtime too far from PyTorch ({worst:.3f})"


def export(model_path, out_zip, name, starts_text=False):
    from transformers import AutoTokenizer
    if model_path.endswith(".pt"):
        model = from_student(model_path)
        tok_dir = torch.load(model_path, map_location="cpu", weights_only=False)["info"]["teacher"]
    else:
        model = from_hf(model_path)
        tok_dir = model_path
    tok = AutoTokenizer.from_pretrained(tok_dir)
    bos = tok.bos_token_id if tok.bos_token_id is not None else 0
    work = tempfile.mkdtemp()
    bin_path = os.path.join(work, "model.bin")
    write_bin(bin_path, model.cfg, model.tensors)
    print(f"model.bin: {os.path.getsize(bin_path) / 1e6:.1f} MB, {model.params / 1e6:.1f}M parameters, {model.cfg}")
    check(model, bin_path, tok, bos)

    tj = json.loads(tok.backend_tokenizer.to_str())
    vocab = dict(tj["model"]["vocab"])
    for a in tj.get("added_tokens", []):
        vocab.setdefault(a["content"], a["id"])
    n = max(vocab.values()) + 1
    assert n == model.cfg["vocab"], (n, model.cfg["vocab"])
    tokens = [""] * n
    for t_, i in vocab.items():
        tokens[i] = t_
    assert all(t_ and "\n" not in t_ for t_ in tokens)
    merges = [m if isinstance(m, str) else " ".join(m) for m in tj["model"]["merges"]]
    props = {"name": name, "vocab": n, "bos": bos, "format": f"bin{VERSION}"}
    if starts_text:
        props["starts_text"] = "true"
    os.makedirs(os.path.dirname(os.path.abspath(out_zip)), exist_ok=True)
    with zipfile.ZipFile(out_zip, "w", zipfile.ZIP_DEFLATED) as z:
        z.write(bin_path, "model.bin")
        z.writestr("tokens.txt", "\n".join(tokens) + "\n")
        z.writestr("merges.txt", "\n".join(merges) + "\n")
        z.writestr("lm.properties", "".join(f"{k}={v}\n" for k, v in props.items()))
        z.write(os.path.join(HERE, "LICENSE-APACHE-2.0.txt"), "LICENSE.txt")
        z.writestr("README.txt", README.format(name=name, origin=model.origin))
    os.remove(bin_path)
    os.rmdir(work)
    h = hashlib.sha256(open(out_zip, "rb").read()).hexdigest()
    print(f"wrote {out_zip}: {os.path.getsize(out_zip):,} bytes, sha256 {h}")


if __name__ == "__main__":
    ap = argparse.ArgumentParser()
    ap.add_argument("model")
    ap.add_argument("out")
    ap.add_argument("--name", required=True)
    ap.add_argument("--starts-text", action="store_true",
                    help="the model was trained to start messages after BOS (the keyboard then asks it for a field's first word)")
    a = ap.parse_args()
    export(a.model, a.out, a.name, a.starts_text)
