#!/usr/bin/env python3
"""train_lm.py's next-word eval on a keyboard package, run by the app's runtime (lmrt.py, the
8-bit C code) instead of PyTorch: what quantization costs, and what the phone will compute.

Usage:
    python3 tools/lm/bin_eval.py PACKAGE.zip [...] [--n 3000] [--procs 6]

Prints top-1/top-3 per case group (bst/soda x word/punct/start) and the mean BST top-3 that
train_lm.py and distill_lm.py keep the best checkpoint by. Run from the directory with eval.json.
"""
import argparse
import json
import multiprocessing as mp
import os
import sys
import tempfile
import time
import zipfile

import numpy as np

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)

_W = {}


def _init(bin_path):
    from lmrt import Runtime
    _W["rt"] = Runtime(bin_path)


def _top3(job):
    seqs, ids, owner, nwords = job
    rt = _W["rt"]
    out = []
    for s in seqs:
        lp = rt.next(s)
        word_p = np.bincount(owner, weights=np.exp(lp[ids].astype(np.float64)), minlength=nwords)
        out.append(np.argsort(-word_p)[:3].tolist())
    return out


def evaluate(pkg, n, procs, tok, ev):
    z = zipfile.ZipFile(pkg)
    props = dict(l.split("=", 1) for l in z.read("lm.properties").decode().splitlines() if "=" in l)
    bos = int(props["bos"])
    work = tempfile.mkdtemp()
    z.extract("model.bin", work)
    path = os.path.join(work, "model.bin")
    res = {}
    t0 = time.time()
    from lmrt import library
    library()  # compiled once, before the workers load it
    with mp.Pool(procs, initializer=_init, initargs=(path,)) as pool:
        for key, cases in ev.cases.items():
            cases = cases[:n]
            names, ids, owner = ev.sets["bare" if key.endswith(".start") else "spaced"]
            ids, owner = ids.numpy(), owner.numpy()
            seqs = [([bos] + (tok.encode(c, add_special_tokens=False) if c else []))[-64:] for c, _ in cases]
            # Similar texts together, so the runtime's cache helps; in chunks for the workers.
            order = sorted(range(len(seqs)), key=lambda i: seqs[i])
            jobs = [([seqs[i] for i in order[j:j + 50]], ids, owner, len(names)) for j in range(0, len(order), 50)]
            tops = [t for part in pool.map(_top3, jobs) for t in part]
            h1 = h3 = 0
            for i, t in zip(order, tops):
                target = cases[i][1]
                ws = [names[k] for k in t]
                h1 += ws[0] == target
                h3 += target in ws
            res[key] = (100 * h1 / max(len(cases), 1), 100 * h3 / max(len(cases), 1))
    os.remove(path)
    os.rmdir(work)
    mean = (res["bst.word"][1] + res["bst.punct"][1] + res["bst.start"][1]) / 3
    print(f"{os.path.basename(pkg)}: " + "  ".join(f"{k} {a:.1f}/{b:.1f}" for k, (a, b) in res.items())
          + f"  mean BST top-3 {mean:.2f}  ({time.time() - t0:.0f} s)", flush=True)
    return res


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("packages", nargs="+")
    ap.add_argument("--n", type=int, default=3000, help="cases per group")
    ap.add_argument("--procs", type=int, default=6)
    ap.add_argument("--tokenizer", default="HuggingFaceTB/SmolLM2-135M")
    ap.add_argument("--eval", default=os.environ.get("BUTTERFLY_EVAL", "eval.json"))
    ap.add_argument("--assets", default=os.path.join(HERE, "../../app/src/main/assets"))
    a = ap.parse_args()
    from transformers import AutoTokenizer
    from train_lm import Eval
    tok = AutoTokenizer.from_pretrained(a.tokenizer)
    ev = Eval(tok, a.eval, a.assets)
    for p in a.packages:
        evaluate(p, a.n, a.procs, tok, ev)


if __name__ == "__main__":
    main()
