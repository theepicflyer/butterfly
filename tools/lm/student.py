"""The keyboard's small language model: a Llama-style decoder (RMSNorm, rotary positions,
grouped-query attention, SwiGLU), with the token table shared by input and output.

With `rank`, the token table has `rank` columns instead of `dim`: a token's input is its row
times `inp` (rank -> dim), and the output is the final hidden state times `out` (dim -> rank)
times the table. It keeps SmolLM2's 49,152 tokens in a fraction of the bytes.

The phone runs the same arithmetic in C (app/src/main/cpp/lm.c), from the file
build_lm.py writes; `forward` here is the reference.
"""
import math

import torch
import torch.nn as nn
import torch.nn.functional as F


class Config(dict):
    __getattr__ = dict.__getitem__

    @staticmethod
    def make(vocab=49152, dim=256, layers=12, heads=4, kv_heads=2, ffn=768, rank=0, theta=10000.0, eps=1e-5):
        return Config(vocab=vocab, dim=dim, layers=layers, heads=heads, kv_heads=kv_heads, ffn=ffn, rank=rank,
                      theta=theta, eps=eps, head_dim=dim // heads)


class RMSNorm(nn.Module):
    def __init__(self, d, eps):
        super().__init__()
        self.weight = nn.Parameter(torch.ones(d))
        self.eps = eps

    def forward(self, x):
        xf = x.float()
        return (xf * torch.rsqrt(xf.pow(2).mean(-1, keepdim=True) + self.eps)).to(x.dtype) * self.weight.to(x.dtype)


def rope(x, cos, sin):
    """Rotates pairs (i, i + head_dim / 2) (Hugging Face Llama's layout, not adjacent pairs);
    cos and sin are (positions, head_dim / 2)."""
    h = x.size(-1) // 2
    x1, x2 = x[..., :h], x[..., h:]
    return torch.cat([x1 * cos - x2 * sin, x2 * cos + x1 * sin], dim=-1)


class Block(nn.Module):
    def __init__(self, c):
        super().__init__()
        hd = c.head_dim
        self.c = c
        self.attn_norm = RMSNorm(c.dim, c.eps)
        self.wq = nn.Linear(c.dim, c.heads * hd, bias=False)
        self.wk = nn.Linear(c.dim, c.kv_heads * hd, bias=False)
        self.wv = nn.Linear(c.dim, c.kv_heads * hd, bias=False)
        self.wo = nn.Linear(c.heads * hd, c.dim, bias=False)
        self.mlp_norm = RMSNorm(c.dim, c.eps)
        self.w_gate = nn.Linear(c.dim, c.ffn, bias=False)
        self.w_up = nn.Linear(c.dim, c.ffn, bias=False)
        self.w_down = nn.Linear(c.ffn, c.dim, bias=False)

    def forward(self, x, cos, sin):
        c = self.c
        B, L, _ = x.shape
        h = self.attn_norm(x)
        q = self.wq(h).view(B, L, c.heads, c.head_dim).transpose(1, 2)
        k = self.wk(h).view(B, L, c.kv_heads, c.head_dim).transpose(1, 2)
        v = self.wv(h).view(B, L, c.kv_heads, c.head_dim).transpose(1, 2)
        q, k = rope(q, cos, sin), rope(k, cos, sin)
        a = F.scaled_dot_product_attention(q, k, v, is_causal=True, enable_gqa=True)
        x = x + self.wo(a.transpose(1, 2).reshape(B, L, -1))
        h = self.mlp_norm(x)
        return x + self.w_down(F.silu(self.w_gate(h)) * self.w_up(h))


class Student(nn.Module):
    def __init__(self, c):
        super().__init__()
        self.c = c
        width = c.rank or c.dim
        self.emb = nn.Embedding(c.vocab, width)
        self.inp = nn.Linear(c.rank, c.dim, bias=False) if c.rank else None
        self.out = nn.Linear(c.dim, c.rank, bias=False) if c.rank else None
        self.layers = nn.ModuleList(Block(c) for _ in range(c.layers))
        self.norm = RMSNorm(c.dim, c.eps)
        inv = 1.0 / (c.theta ** (torch.arange(0, c.head_dim, 2).float() / c.head_dim))
        self.register_buffer("inv_freq", inv, persistent=False)
        self.reset()

    def reset(self):
        std = 0.02
        for n, p in self.named_parameters():
            if n.endswith("norm.weight"):
                nn.init.ones_(p)
            elif n.endswith(("wo.weight", "w_down.weight")):
                nn.init.normal_(p, 0, std / math.sqrt(2 * self.c.layers))
            else:
                nn.init.normal_(p, 0, std)

    def hidden(self, ids):
        """Final hidden states (B, L, rank or dim): the logits are these times the table."""
        B, L = ids.shape
        pos = torch.arange(L, device=ids.device).float()
        f = torch.outer(pos, self.inv_freq)
        cos, sin = f.cos()[None, None], f.sin()[None, None]
        x = self.emb(ids)
        if self.inp is not None:
            x = self.inp(x)
        cos, sin = cos.to(x.dtype), sin.to(x.dtype)
        for blk in self.layers:
            x = blk(x, cos, sin)
        x = self.norm(x)
        if self.out is not None:
            x = self.out(x)
        return x

    def forward(self, ids):
        return self.hidden(ids) @ self.emb.weight.t()

    def size(self):
        return sum(p.numel() for p in self.parameters())
