"""Next-word evaluation: for each dictionary word that follows a word and a space in the eval
messages, does the predictor rank it first / in its top 3?"""
import json, os, random, re, time

HERE = os.path.dirname(os.path.abspath(__file__))
ASSETS = os.environ.get("BUTTERFLY_ASSETS", os.path.join(HERE, "../../app/src/main/assets"))
EVAL = os.environ.get("BUTTERFLY_EVAL", "eval.json")  # from fetch_eval.py
WORDS = set()
for line in open(f"{ASSETS}/words_en.txt", encoding="utf-8"):
    WORDS.add(line.split("\t")[0].lower())
TOKEN_RE = re.compile(r"[A-Za-z]+(?:['’][A-Za-z]+)*|[^\sA-Za-z]")


def norm(w):
    return w.lower().replace("’", "'")


def positions(msg):
    """(context text, previous word or None, target word, after_word) for each dictionary word."""
    toks = [(m.group(), m.start(), m.end()) for m in TOKEN_RE.finditer(msg)]
    for i, (w, s, e) in enumerate(toks):
        if not w[0].isalpha() or norm(w) not in WORDS:
            continue
        if i == 0:
            yield "", None, norm(w), False
            continue
        p, ps, pe = toks[i - 1]
        after_word = p[0].isalpha() and msg[pe:s] == " "
        yield msg[:s].rstrip(), norm(p) if p[0].isalpha() else None, norm(w), after_word


def load_cases(n_per_set=3000, seed=7):
    ev = json.load(open(EVAL))
    out = {}
    for name, msgs in ev.items():
        cases = [c for m in msgs for c in positions(m)]
        random.Random(seed).shuffle(cases)
        out[name] = cases[:n_per_set]
    return out


def evaluate(name, predict_batch, cases_by_set, k=3, only_after_word=True, batch=64):
    """predict_batch(list of (ctx, prev)) -> list of ranked word lists."""
    res = {}
    t0 = time.perf_counter()
    for ds, cases in cases_by_set.items():
        cs = [c for c in cases if c[3] or not only_after_word]
        hit1 = hit3 = 0
        for i in range(0, len(cs), batch):
            chunk = cs[i:i + batch]
            preds = predict_batch([(c[0], c[1]) for c in chunk])
            for c, p in zip(chunk, preds):
                p = p[:k]
                hit1 += bool(p) and p[0] == c[2]
                hit3 += c[2] in p
        n = len(cs)
        res[ds] = (n, 100 * hit1 / max(n, 1), 100 * hit3 / max(n, 1))
    secs = time.perf_counter() - t0
    line = f"{name:34s} " + "  ".join(f"{ds}: n={n} top1={a:5.1f} top3={b:5.1f}" for ds, (n, a, b) in res.items()) + f"  ({secs:.0f} s)"
    print(line, flush=True)
    return res
