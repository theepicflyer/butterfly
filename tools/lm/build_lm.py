#!/usr/bin/env python3
"""Exports a Llama-architecture causal LM (SmolLM2) to the keyboard's model package.

Usage:
    python3 tools/lm/build_lm.py HF_MODEL_OR_DIR OUT.zip [--quant int8w|int4|int4-hqq|fp32]
        [--name NAME] [--starts-text]

The ONNX graph is written for the keyboard, not for text generation:
    inputs   input_ids  int64 [1, T]          the new tokens
             past_k     float [L, KV, P, D]   keys of the P tokens before them (P may be 0)
             past_v     float [L, KV, P, D]
    outputs  logprobs   float [V]             log P(next token) after the last new token
             present_k  float [L, KV, P+T, D]
             present_v  float [L, KV, P+T, D]
Positions are P..P+T-1, so the cache must hold exactly the tokens before input_ids. Only the
last position goes through the output layer.

The package is a zip of:
    model.onnx     weights quantized (see quantize; the embedding table is int8 per row)
    tokens.txt     the vocabulary in id order, byte-level BPE strings (one per line)
    merges.txt     BPE merges in rank order ("a b")
    lm.properties  name, layer count, KV heads, head size, BOS id, starts_text
    LICENSE.txt    the model's license (Apache 2.0, as SmolLM2's)
    README.txt     where the model comes from (with the fine-tuning data, from the checkpoint's
                   train_info.json, see train_lm.py) and what was changed
"""
import argparse
import hashlib
import json
import math
import os
import shutil
import sys
import tempfile
import zipfile

import torch
import torch.nn as nn
import torch.nn.functional as F


class KeyboardLM(nn.Module):
    def __init__(self, hf, embed_int8=True):
        super().__init__()
        self.embed_int8 = embed_int8
        cfg = hf.config
        self.n_layers = cfg.num_hidden_layers
        self.n_heads = cfg.num_attention_heads
        self.n_kv = cfg.num_key_value_heads
        self.head_dim = getattr(cfg, "head_dim", None) or cfg.hidden_size // cfg.num_attention_heads
        self.eps = cfg.rms_norm_eps
        theta = getattr(cfg, "rope_theta", None) or (getattr(cfg, "rope_parameters", None) or {}).get("rope_theta", 10000.0)
        inv = 1.0 / (theta ** (torch.arange(0, self.head_dim, 2, dtype=torch.float32) / self.head_dim))
        self.register_buffer("inv_freq", inv, persistent=False)
        m = hf.model
        # The embedding table as int8 with one scale per row (ONNX Runtime's weight-only
        # quantizer has no 8-bit Gather); dequantized after the lookup.
        w = m.embed_tokens.weight.detach().float()
        self.embed = nn.Parameter(w.clone()) if not embed_int8 else None
        scale = w.abs().amax(1).clamp(min=1e-8) / 127
        self.register_buffer("embed_q", torch.round(w / scale[:, None]).clamp(-127, 127).to(torch.int8))
        self.register_buffer("embed_scale", scale)
        self.layers = m.layers
        self.norm_w = nn.Parameter(m.norm.weight.detach().float().clone())
        # Untied copy, transposed: the quantizer wants MatMul(x, constant [D, V]).
        self.head = nn.Parameter(hf.lm_head.weight.detach().float().t().contiguous().clone())

    def rms(self, x, w):
        return x * torch.rsqrt(x.pow(2).mean(-1, keepdim=True) + self.eps) * w

    def rope(self, x, cos, sin):  # x [H, T, D]
        x1, x2 = x[..., : self.head_dim // 2], x[..., self.head_dim // 2:]
        return x * cos + torch.cat((-x2, x1), -1) * sin

    def forward(self, input_ids, past_k, past_v):
        t = input_ids.shape[1]
        p = past_k.shape[2]
        pos = torch.arange(t, dtype=torch.float32) + p
        freqs = pos[:, None] * self.inv_freq[None, :]
        emb = torch.cat((freqs, freqs), -1)
        cos, sin = emb.cos()[None], emb.sin()[None]  # [1, T, D]
        # Token i (at position p + i) sees cache positions 0..p+i.
        cols = torch.arange(t + p)[None, :]
        rows = torch.arange(t)[:, None] + p
        mask = torch.where(cols <= rows, 0.0, float("-inf"))
        ids = input_ids[0]
        if self.embed_int8:
            x = self.embed_q[ids].float() * self.embed_scale[ids][:, None]  # [T, C]
        else:
            x = self.embed[ids]
        group = self.n_heads // self.n_kv
        pk, pv = [], []
        for i, layer in enumerate(self.layers):
            a = layer.self_attn
            h = self.rms(x, layer.input_layernorm.weight)
            q = (h @ a.q_proj.weight.t()).view(t, self.n_heads, self.head_dim).transpose(0, 1)
            k = (h @ a.k_proj.weight.t()).view(t, self.n_kv, self.head_dim).transpose(0, 1)
            v = (h @ a.v_proj.weight.t()).view(t, self.n_kv, self.head_dim).transpose(0, 1)
            q = self.rope(q, cos, sin)
            k = self.rope(k, cos, sin)
            k = torch.cat((past_k[i], k), 1)
            v = torch.cat((past_v[i], v), 1)
            pk.append(k)
            pv.append(v)
            kk = k.repeat_interleave(group, 0)
            vv = v.repeat_interleave(group, 0)
            att = (q @ kk.transpose(1, 2)) / math.sqrt(self.head_dim) + mask
            o = (att.softmax(-1) @ vv).transpose(0, 1).reshape(t, -1)
            x = x + o @ a.o_proj.weight.t()
            h = self.rms(x, layer.post_attention_layernorm.weight)
            f = layer.mlp
            x = x + (F.silu(h @ f.gate_proj.weight.t()) * (h @ f.up_proj.weight.t())) @ f.down_proj.weight.t()
        last = self.rms(x[-1:], self.norm_w)
        logits = (last @ self.head)[0]
        return logits.log_softmax(-1), torch.stack(pk), torch.stack(pv)


QUANT_TEXT = {
    "int8w": "the other weights in 8 bits",
    "int4": "the other weights in 4 bits, the output layer in 8",
    "int4-hqq": "the other weights in 4 bits (HQQ), the output layer in 8",
    "fp32": "the other weights in 32-bit floats",
}

README = """Butterfly keyboard language model package

model.onnx is {name}, {origin}
Changed for the keyboard: exported to ONNX with a key/value cache, giving only the
log-probabilities of the next token; the embedding table stored in 8 bits per row and {quant}
(ONNX Runtime MatMulNBits, blocks of 32). tokens.txt and merges.txt are its tokenizer.

Built by tools/lm/build_lm.py in https://github.com/theepicflyer/butterfly.
"""

ORIGIN = "from https://huggingface.co/{base}, under the Apache License 2.0 (LICENSE.txt).\n"

TUNED = """fine-tuned from https://huggingface.co/{base} (Apache License 2.0, LICENSE.txt) by
tools/lm/train_lm.py on {tokens:.0f} million tokens of short texts, one message each, from:
{sources}No text from them is included in the package.
"""

# Fine-tuning data, by prep_data.py's source names.
CREDITS = {
    "wildchat": "WildChat-4.8M by Ai2 (huggingface.co/datasets/allenai/WildChat-4.8M), ODC-BY 1.0:\n"
                "    English user messages to a chatbot",
    "soda": "SODA by Ai2 (huggingface.co/datasets/allenai/soda), CC BY 4.0: turns of its dialogues",
    "oasst2": "oasst2 by OpenAssistant (huggingface.co/datasets/OpenAssistant/oasst2), Apache 2.0:\n"
              "    English user messages",
    "hh": "hh-rlhf by Anthropic (huggingface.co/datasets/Anthropic/hh-rlhf), MIT: the human turns of\n"
          "    the helpful-* sets",
    "taskmaster": "Taskmaster-1/2/3 by Google (github.com/google-research-datasets/Taskmaster), CC BY 4.0:\n"
                  "    user turns",
    "fineweb": "FineWeb by Hugging Face (huggingface.co/datasets/HuggingFaceFW/fineweb), ODC-BY 1.0:\n"
               "    the starts of web pages",
}


def origin(model_dir):
    """Where the weights come from: a Hugging Face model, or train_lm.py's checkpoint of one."""
    info = os.path.join(model_dir, "train_info.json")
    if not os.path.exists(info):
        return model_dir, ORIGIN.format(base=model_dir)
    t = json.load(open(info))
    sources = "".join(f"  - {CREDITS[s]}\n" for s, share in t["mix"].items() if share > 0)
    return f"{t['base']}, fine-tuned", TUNED.format(base=t["base"], tokens=t["tokens"] / 1e6, sources=sources)


def quantize(src, dst, quant):
    """Weight-only quantization of the MatMuls, block 32 (the embedding is int8 already).
    int4: int4 (round to nearest) except the output layer, which gets 8 bits.
    int4-hqq: the same with HQQ for the int4 part. int8w: 8 bits everywhere. fp32: none."""
    import onnx
    if quant == "fp32":
        shutil.copy(src, dst)
        return
    from onnxruntime.quantization.matmul_nbits_quantizer import HQQWeightOnlyQuantConfig, MatMulNBitsQuantizer
    model = onnx.load(src)
    head = [n.name for n in model.graph.node if n.op_type == "MatMul" and "head" in n.input]
    assert len(head) == 1, head
    ops = ("MatMul",)
    if quant == "int8w":
        q = MatMulNBitsQuantizer(model, bits=8, block_size=32, is_symmetric=True, op_types_to_quantize=ops)
        q.process()
    else:
        cfg = HQQWeightOnlyQuantConfig(block_size=32, bits=4, op_types_to_quantize=ops) if quant == "int4-hqq" else None
        q = MatMulNBitsQuantizer(model, bits=4, block_size=32, is_symmetric=True, op_types_to_quantize=ops,
                                 nodes_to_exclude=head, algo_config=cfg)
        q.process()
        q = MatMulNBitsQuantizer(q.model.model, bits=8, block_size=32, is_symmetric=True, op_types_to_quantize=ops,
                                 nodes_to_include=head)
        q.process()
    model = q.model.model
    # Compute in int8 (activations quantized per block of 32). Without it the CPU kernels
    # dequantize the weights to float on every call; the 8-bit output layer then took 55 ms a
    # token on x86, 90% of a step, against 6 ms for the whole model with it.
    for n in model.graph.node:
        if n.op_type == "MatMulNBits":
            for a in list(n.attribute):
                if a.name == "accuracy_level":
                    n.attribute.remove(a)
            n.attribute.append(onnx.helper.make_attribute("accuracy_level", 4))
    onnx.save(model, dst)


def export(model_id, out_zip, quant, name, starts_text=False):
    from transformers import AutoModelForCausalLM, AutoTokenizer
    hf = AutoModelForCausalLM.from_pretrained(model_id, torch_dtype=torch.float32).eval()
    tok = AutoTokenizer.from_pretrained(model_id)
    source, origin_text = origin(model_id)
    exact = KeyboardLM(hf, embed_int8=False).eval()
    lm = KeyboardLM(hf).eval()
    L, KV, D = lm.n_layers, lm.n_kv, lm.head_dim

    # Check the rewrite (with the float embedding) against the Hugging Face model.
    ids = torch.tensor([[tok.bos_token_id or 0] + tok.encode("I asked Claude about", add_special_tokens=False)])
    with torch.no_grad():
        ref = hf(ids).logits[0, -1].log_softmax(-1)
        empty = torch.zeros(L, KV, 0, D)
        full, k, v = exact(ids, empty, empty)
        part, k2, v2 = exact(ids[:, :3], empty, empty)
        rest, _, _ = exact(ids[:, 3:], k2, v2)
        q8, _, _ = lm(ids, empty, empty)
    err = max((full - ref).abs().max().item(), (rest - ref).abs().max().item())
    print(f"max log-prob difference vs Hugging Face: {err:.2e} (int8 embedding: {(q8 - ref).abs().max().item():.2e})")
    assert err < 1e-3, err

    work = tempfile.mkdtemp()
    fp32 = os.path.join(work, "fp32.onnx")
    with torch.no_grad():
        torch.onnx.export(
            lm, (ids[:, :3], k2[:, :, :0], v2[:, :, :0]), fp32,
            input_names=["input_ids", "past_k", "past_v"],
            output_names=["logprobs", "present_k", "present_v"],
            dynamic_axes={"input_ids": {1: "t"}, "past_k": {2: "p"}, "past_v": {2: "p"},
                          "present_k": {2: "pt"}, "present_v": {2: "pt"}},
            opset_version=21, dynamo=False,
        )
    model_path = os.path.join(work, "model.onnx")
    quantize(fp32, model_path, quant)

    tj = json.loads(tok.backend_tokenizer.to_str())
    vocab = dict(tj["model"]["vocab"])
    for a in tj.get("added_tokens", []):
        vocab.setdefault(a["content"], a["id"])
    n = max(vocab.values()) + 1
    tokens = [""] * n
    for t_, i in vocab.items():
        tokens[i] = t_
    assert all(t_ and "\n" not in t_ for t_ in tokens)
    merges = [m if isinstance(m, str) else " ".join(m) for m in tj["model"]["merges"]]
    props = {
        "name": name, "layers": L, "kv_heads": KV, "head_dim": D, "vocab": n,
        "bos": tok.bos_token_id if tok.bos_token_id is not None else 0, "quant": quant,
        "source": source,
    }
    if starts_text:
        props["starts_text"] = "true"
    os.makedirs(os.path.dirname(os.path.abspath(out_zip)), exist_ok=True)
    with zipfile.ZipFile(out_zip, "w", zipfile.ZIP_DEFLATED) as z:
        z.write(model_path, "model.onnx")
        z.writestr("tokens.txt", "\n".join(tokens) + "\n")
        z.writestr("merges.txt", "\n".join(merges) + "\n")
        z.writestr("lm.properties", "".join(f"{k}={v}\n" for k, v in props.items()))
        z.write(os.path.join(os.path.dirname(os.path.abspath(__file__)), "LICENSE-APACHE-2.0.txt"), "LICENSE.txt")
        z.writestr("README.txt", README.format(name=name, origin=origin_text, quant=QUANT_TEXT[quant]))
    shutil.rmtree(work)
    h = hashlib.sha256(open(out_zip, "rb").read()).hexdigest()
    print(f"wrote {out_zip}: {os.path.getsize(out_zip) / 1e6:.1f} MB, sha256 {h}")


if __name__ == "__main__":
    ap = argparse.ArgumentParser()
    ap.add_argument("model")
    ap.add_argument("out")
    ap.add_argument("--quant", default="int8w", choices=["int8w", "int4", "int4-hqq", "fp32"])
    ap.add_argument("--name", default=None)
    ap.add_argument("--starts-text", action="store_true",
                    help="the model was trained to start messages after BOS (the keyboard then asks it for a field's first word)")
    a = ap.parse_args()
    export(a.model, a.out, a.quant, a.name or os.path.basename(a.model.rstrip("/")), a.starts_text)
    sys.exit(0)
