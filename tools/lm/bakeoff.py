"""Runs the next-word harness on Hugging Face causal LMs on the GPU (bf16, batched)."""
import re, sys
import torch
from transformers import AutoModelForCausalLM, AutoTokenizer
from harness import WORDS, norm, load_cases, evaluate

WORD_TOKEN = re.compile(r"[a-z]+(?:'[a-z]+)?")


class HfLM:
    def __init__(self, repo, max_tokens=48, dtype=torch.bfloat16, **kw):
        self.tok = AutoTokenizer.from_pretrained(repo, trust_remote_code=True)
        self.model = AutoModelForCausalLM.from_pretrained(repo, torch_dtype=dtype, trust_remote_code=True, **kw).cuda().eval()
        self.max_tokens = max_tokens
        bos = self.tok.bos_token_id
        if bos is None:
            bos = self.tok.eos_token_id
        self.bos = bos
        ids, words = [], []
        vocab = self.tok.get_vocab()
        for t, i in vocab.items():
            s = self.tok.decode([i])
            if len(s) > 1 and s[0] == " ":
                w = norm(s[1:])
                if WORD_TOKEN.fullmatch(w) and w in WORDS:
                    ids.append(i); words.append(w)
        self.ids = torch.tensor(ids, device="cuda")
        self.words = words
        print(f"{repo}: {sum(p.numel() for p in self.model.parameters())/1e6:.0f}M params, "
              f"{len(set(words))} dictionary words as single tokens, bos={self.bos}", flush=True)

    @torch.no_grad()
    def predict_batch(self, items, k=3):
        seqs = []
        for ctx, _ in items:
            ids = self.tok.encode(ctx, add_special_tokens=False) if ctx else []
            ids = ([self.bos] + ids)[-self.max_tokens:]
            seqs.append(ids)
        L = max(len(s) for s in seqs)
        pad = self.tok.pad_token_id if self.tok.pad_token_id is not None else 0
        x = torch.full((len(seqs), L), pad, dtype=torch.long)
        m = torch.zeros((len(seqs), L), dtype=torch.long)
        for j, s in enumerate(seqs):
            x[j, :len(s)] = torch.tensor(s); m[j, :len(s)] = 1
        out = self.model(input_ids=x.cuda(), attention_mask=m.cuda()).logits
        last = torch.tensor([len(s) - 1 for s in seqs], device="cuda")
        logits = out[torch.arange(len(seqs), device="cuda"), last].float()
        sub = logits[:, self.ids].softmax(-1)
        top = sub.topk(16, dim=-1)
        res = []
        for pv, iv in zip(top.values.tolist(), top.indices.tolist()):
            best = {}
            for p, i in zip(pv, iv):
                w = self.words[i]
                best[w] = best.get(w, 0) + p
            res.append([w for w, _ in sorted(best.items(), key=lambda x: -x[1])][:k])
        return res


if __name__ == "__main__":
    cases = load_cases()
    for repo in sys.argv[1:]:
        try:
            lm = HfLM(repo)
            evaluate(repo, lm.predict_batch, cases)
            del lm; torch.cuda.empty_cache()
        except Exception as e:
            print(f"{repo}: FAILED {type(e).__name__}: {str(e)[:300]}", flush=True)
