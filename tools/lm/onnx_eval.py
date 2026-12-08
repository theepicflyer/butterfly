"""Next-word harness on a keyboard model package (ONNX Runtime, CPU, 1 thread), plus step timing."""
import re, sys, time, zipfile, io
import numpy as np
import onnxruntime as ort
from tokenizers import Tokenizer
from harness import WORDS, norm, load_cases, evaluate

WORD_TOKEN = re.compile(r"[a-z]+(?:'[a-z]+)?")


class PackageLM:
    def __init__(self, path, tokenizer="HuggingFaceTB/SmolLM2-135M", threads=4, max_tokens=48):
        z = zipfile.ZipFile(path)
        self.props = dict(l.split("=", 1) for l in z.read("lm.properties").decode().split("\n") if "=" in l)
        so = ort.SessionOptions(); so.intra_op_num_threads = threads; so.inter_op_num_threads = 1
        self.s = ort.InferenceSession(z.read("model.onnx"), so, providers=["CPUExecutionProvider"])
        self.tok = Tokenizer.from_pretrained(tokenizer)
        self.L, self.KV, self.D = int(self.props["layers"]), int(self.props["kv_heads"]), int(self.props["head_dim"])
        self.bos = int(self.props["bos"])
        self.max_tokens = max_tokens
        ids, words = [], []
        for t, i in self.tok.get_vocab().items():
            s = self.tok.decode([i])
            if len(s) > 1 and s[0] == " ":
                w = norm(s[1:])
                if WORD_TOKEN.fullmatch(w) and w in WORDS:
                    ids.append(i); words.append(w)
        self.ids = np.array(ids); self.words = words

    def run(self, ids, pk=None, pv=None):
        if pk is None:
            pk = np.zeros((self.L, self.KV, 0, self.D), np.float32); pv = pk
        return self.s.run(None, {"input_ids": np.array([ids], np.int64), "past_k": pk, "past_v": pv})

    def predict_batch(self, items, k=3):
        res = []
        for ctx, _ in items:
            ids = ([self.bos] + (self.tok.encode(ctx, add_special_tokens=False).ids if ctx else []))[-self.max_tokens:]
            lp = self.run(ids)[0]
            sub = lp[self.ids]
            best = {}
            for j in np.argsort(-sub)[:16]:
                best[self.words[j]] = best.get(self.words[j], 0) + np.exp(sub[j])
            res.append([w for w, _ in sorted(best.items(), key=lambda x: -x[1])][:k])
        return res


if __name__ == "__main__":
    cases = load_cases()
    for path in sys.argv[1:]:
        lm = PackageLM(path)
        evaluate(path.split("/")[-1], lm.predict_batch, cases)
        ids = [lm.bos] + lm.tok.encode("so I was thinking we could go to the beach this weekend if the weather is", add_special_tokens=False).ids
        t = time.perf_counter(); n = 10
        for _ in range(n): lp, pk, pv = lm.run(ids)
        full = (time.perf_counter() - t) / n * 1000
        t = time.perf_counter()
        for _ in range(50): lm.run([lm.tok.token_to_id("Ġnice")], pk, pv)
        step = (time.perf_counter() - t) / 50 * 1000
        print(f"  {len(ids)} tokens from scratch: {full:.1f} ms; one more token with cache: {step:.1f} ms (1 thread)", flush=True)
