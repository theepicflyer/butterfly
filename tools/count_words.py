#!/usr/bin/env python3
"""Counts words, with their case, in recent text: input for build_dictionary.py.

Usage:
    pip install pyarrow
    python3 tools/count_words.py wildchat OUT.tsv data/wildchat/*.parquet
    python3 tools/count_words.py fineweb OUT.tsv data/fineweb/*.parquet

Sources (Hugging Face parquet shards, both ODC-BY):
    wildchat  allenai/WildChat-4.8M: English user turns that aren't flagged toxic, without
              code or pasted documents (people typing to a chatbot, 2023-25).
    fineweb   HuggingFaceFW/fineweb, a 2025 crawl (e.g. data/CC-MAIN-2025-26/000_00000.parquet).

A word is a run of letters with inner apostrophes, between spaces or punctuation. Pieces with
digits, @, #, _ or a URL are skipped, and hyphenated words count as their parts.

Output: one line per lowercase word seen at least MIN_COUNT times:
    word<TAB>count<TAB>form:count,form:count
`count` counts every use. The forms count only uses that say something about case: not at the
start of a line or sentence, not after an opening quote or bracket, and not in lines that are
mostly capitals or mostly Capitalized Words (headings, titles, shouting). The first line is
"#total<TAB>words" (every word counted).
"""
import collections
import multiprocessing as mp
import re
import sys

import pyarrow.parquet as pq

MIN_COUNT = 3
# Turns longer than this are mostly pasted documents, not typed text.
MAX_TURN_CHARS = 1500
CODE_RE = re.compile(r"```|[{};]\s*$|^\s*(def|class|import|from|return|public|private|function|const|let|var)\b|</?[a-z]+[ >]|\w+\(.*\)\s*[{:;]", re.M)
URLISH = re.compile(r"\S*(?:https?://|www\.|@)\S*")
PIECE = re.compile(r"[^\s\-–—/\\|]+")
LEAD = "\"'“‘([{<*_~"
TRAIL = "\"'”’)]}>*_~.,!?;:…"
WORD = re.compile(r"[A-Za-z]+(?:'[A-Za-z]+)*")
OPENERS = set("\"“‘([{<")
ENDS = set(".!?:…")


def count_text(text, total, forms):
    for line in text.split("\n"):
        line = URLISH.sub(" ", line)  # links, emails and handles
        letters = sum(c.isalpha() for c in line)
        if letters == 0:
            continue
        upper = sum(c.isupper() for c in line)
        pieces = PIECE.findall(line)
        words = []
        for p in pieces:
            core = p.lstrip(LEAD)
            opened = len(core) < len(p) and any(c in OPENERS for c in p[:len(p) - len(core)])
            core = core.rstrip(TRAIL).replace("’", "'").replace("‘", "'")
            ended = p[-1:] in ENDS or p.rstrip("\"'”’)]}")[-1:] in ENDS
            if WORD.fullmatch(core):
                words.append((core, opened, ended))
            elif any(c.isalnum() for c in p):
                words.append((None, ended))  # "1." ends a sentence, "mp3" doesn't
            else:
                words.append((None, None))  # emoji, bullets: the state carries over
        real = [w for w in words if w[0] is not None]
        if not real:
            continue
        caps = sum(1 for w in real if w[0][0].isupper() and len(w[0]) > 3)
        long_words = sum(1 for w in real if len(w[0]) > 3)
        shouting = letters >= 8 and upper > 0.5 * letters
        title = long_words >= 3 and caps > 0.6 * long_words
        casing = not shouting and not title
        prev_ended = True
        for w in words:
            if w[0] is None:
                if w[1] is not None:
                    prev_ended = w[1]
                continue
            word, opened, ended = w
            key = word.lower()
            total[key] += 1
            if casing and not prev_ended and not opened:
                forms[word] += 1
            prev_ended = ended


def wildchat_texts(table):
    for conv in table.column("conversation").to_pylist():
        for turn in conv or ():
            if turn.get("role") != "user" or turn.get("language") != "English" or turn.get("toxic"):
                continue
            t = turn.get("content") or ""
            if len(t) > MAX_TURN_CHARS or CODE_RE.search(t):
                continue
            yield t


def fineweb_texts(table):
    langs = table.column("language").to_pylist() if "language" in table.column_names else None
    for i, t in enumerate(table.column("text").to_pylist()):
        if langs is None or langs[i] == "en":
            yield t


def work(args):
    source, path, rg = args
    f = pq.ParquetFile(path)
    cols = ["conversation"] if source == "wildchat" else [c for c in ("text", "language") if c in f.schema_arrow.names]
    table = f.read_row_group(rg, columns=cols)
    texts = wildchat_texts(table) if source == "wildchat" else fineweb_texts(table)
    total, forms = collections.Counter(), collections.Counter()
    for t in texts:
        count_text(t, total, forms)
    # Drop what a row group saw once: rare tokens are junk, and this keeps memory bounded.
    total = collections.Counter({k: v for k, v in total.items() if v > 1})
    forms = collections.Counter({k: v for k, v in forms.items() if v > 1 or k.lower() in total})
    return total, forms


def main() -> int:
    if len(sys.argv) < 4 or sys.argv[1] not in ("wildchat", "fineweb"):
        print(__doc__)
        return 2
    source, out, paths = sys.argv[1], sys.argv[2], sys.argv[3:]
    tasks = [(source, p, rg) for p in paths for rg in range(pq.ParquetFile(p).num_row_groups)]
    total, forms = collections.Counter(), collections.Counter()
    with mp.Pool(8, maxtasksperchild=20) as pool:
        for i, (t, fo) in enumerate(pool.imap_unordered(work, tasks)):
            total.update(t)
            forms.update(fo)
            if i % 50 == 0:
                print(f"{i + 1}/{len(tasks)} row groups, {sum(total.values()) / 1e6:.0f}M words", file=sys.stderr, flush=True)
    by_key = collections.defaultdict(list)
    for form, n in forms.items():
        by_key[form.lower()].append((n, form))
    with open(out, "w", encoding="utf-8") as f:
        f.write(f"#total\t{sum(total.values())}\n")
        for key, n in total.most_common():
            if n < MIN_COUNT:
                break
            fs = sorted(by_key.get(key, ()), reverse=True)[:6]
            f.write(f"{key}\t{n}\t{','.join(f'{form}:{c}' for c, form in fs)}\n")
    print(f"wrote {out}: {sum(total.values()) / 1e6:.0f}M words", file=sys.stderr)
    return 0


if __name__ == "__main__":
    sys.exit(main())
