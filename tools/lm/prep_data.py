#!/usr/bin/env python3
"""Builds the fine-tuning data for the keyboard's language model: short texts that people type,
each one training example (BOS + text + EOS), from clearly licensed sources.

Usage:
    python3 tools/lm/prep_data.py DATA_DIR OUT_DIR

DATA_DIR holds the downloaded sources (see tools/CLAUDE.md):
    wildchat/*.parquet         allenai/WildChat-4.8M (ODC-BY): English user turns, not toxic, no code
    soda/train.parquet         allenai/soda (CC BY 4.0): every turn of the train split's dialogues
    oasst2/ready.messages.jsonl.gz   OpenAssistant/oasst2 (Apache 2.0): English prompter turns
    hh/*/train.jsonl.gz        Anthropic/hh-rlhf helpful-* (MIT): the human turns
    taskmaster/TM-*/...json    google-research-datasets/Taskmaster (CC BY 4.0): user turns, and both
                               sides of TM-1's self-dialogs (one person wrote both)
    fineweb/*.parquet          HuggingFaceFW/fineweb (ODC-BY): the start of each document, to keep
                               the model's general English

Writes OUT_DIR/<source>.npz with "tokens" (uint16, all examples back to back) and "offsets"
(int64, n + 1). Texts that are in the eval sets (eval.json, from fetch_eval.py) are left out, and
each source is deduplicated. Needs pyarrow and tokenizers.
"""
import glob
import gzip
import json
import os
import re
import sys

import numpy as np
import pyarrow.parquet as pq
from tokenizers import Tokenizer

MAX_TOKENS = 256  # per example, BOS and EOS included; longer texts keep their start
MAX_CHARS = 1500
CODE_RE = re.compile(r"```|[{};]\s*$|^\s*(def|class|import|from|return|public|private|function|const|let|var)\b|</?[a-z]+[ >]|\w+\(.*\)\s*[{:;]", re.M)
SPACES = re.compile(r"[ \t]+")


def clean(t):
    """The keyboard types straight apostrophes and quotes."""
    t = t.replace("’", "'").replace("‘", "'").replace("“", '"').replace("”", '"')
    t = SPACES.sub(" ", t.replace("\r\n", "\n").replace("\r", "\n"))
    t = re.sub(r"\n{3,}", "\n\n", t)
    return t.strip()


def english(t):
    letters = [c for c in t if c.isalpha()]
    return len(letters) >= 2 and sum(c.isascii() for c in letters) / len(letters) > 0.97


def wildchat(d):
    for path in sorted(glob.glob(f"{d}/wildchat/*.parquet")):
        f = pq.ParquetFile(path)
        for rg in range(f.num_row_groups):
            for conv in f.read_row_group(rg, columns=["conversation"]).column("conversation").to_pylist():
                for turn in conv or ():
                    if turn.get("role") != "user" or turn.get("language") != "English" or turn.get("toxic"):
                        continue
                    t = turn.get("content") or ""
                    if len(t) <= MAX_CHARS and not CODE_RE.search(t):
                        yield t


def soda(d):
    f = pq.ParquetFile(f"{d}/soda/train.parquet")
    for rg in range(f.num_row_groups):
        for dlg in f.read_row_group(rg, columns=["dialogue"]).column("dialogue").to_pylist():
            yield from dlg or ()


def oasst2(d):
    with gzip.open(f"{d}/oasst2/ready.messages.jsonl.gz", "rt") as f:
        for line in f:
            m = json.loads(line)
            if m.get("lang") == "en" and m.get("role") == "prompter" and not m.get("deleted"):
                yield m["text"]


def hh(d):
    for path in sorted(glob.glob(f"{d}/hh/helpful-*/train.jsonl.gz")):
        with gzip.open(path, "rt") as f:
            for line in f:
                for part in json.loads(line)["chosen"].split("\n\nHuman: ")[1:]:
                    yield part.split("\n\nAssistant:")[0]


def taskmaster(d):
    for path in sorted(glob.glob(f"{d}/taskmaster/TM-*/**/*.json", recursive=True)):
        if "ontology" in path or "sample" in path:
            continue
        both = path.endswith("self-dialogs.json")
        for dlg in json.load(open(path)):
            for u in dlg.get("utterances") or ():
                if both or u.get("speaker") == "USER":
                    yield u.get("text") or ""


def fineweb(d, limit=1_500_000):
    n = 0
    for path in sorted(glob.glob(f"{d}/fineweb/*.parquet")):
        f = pq.ParquetFile(path)
        for rg in range(f.num_row_groups):
            for t in f.read_row_group(rg, columns=["text"]).column("text").to_pylist():
                yield t[:MAX_CHARS]
                n += 1
                if n >= limit:
                    return


SOURCES = {"wildchat": wildchat, "soda": soda, "oasst2": oasst2, "hh": hh, "taskmaster": taskmaster, "fineweb": fineweb}


def main(data, out):
    os.makedirs(out, exist_ok=True)
    tok = Tokenizer.from_pretrained("HuggingFaceTB/SmolLM2-135M")
    bos = eos = 0  # <|endoftext|>
    ev = json.load(open(os.environ.get("BUTTERFLY_EVAL", "eval.json")))
    held_out = {clean(m) for msgs in ev.values() for m in msgs}
    for name, fn in SOURCES.items():
        if os.path.exists(f"{out}/{name}.npz"):
            print(f"{name}: exists, skipped", flush=True)
            continue
        seen = set()
        texts = []
        dropped = 0
        for t in fn(data):
            t = clean(t)
            if len(t) < 2 or t in seen or t in held_out or not english(t):
                dropped += 1
                continue
            seen.add(t)
            texts.append(t)
        del seen
        chunks, offsets, total = [], [0], 0
        for i in range(0, len(texts), 20000):
            for enc in tok.encode_batch(texts[i:i + 20000], add_special_tokens=False):
                ids = [bos] + enc.ids[:MAX_TOKENS - 2] + [eos]
                chunks.append(np.asarray(ids, dtype=np.uint16))
                total += len(ids)
                offsets.append(total)
        np.savez(f"{out}/{name}.npz", tokens=np.concatenate(chunks), offsets=np.asarray(offsets, dtype=np.int64))
        print(f"{name}: {len(texts):,} texts, {total / 1e6:.1f}M tokens ({dropped:,} dropped)", flush=True)


if __name__ == "__main__":
    main(sys.argv[1], sys.argv[2])
