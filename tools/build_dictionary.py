#!/usr/bin/env python3
"""Builds app/src/main/assets/words_en.txt from the `wordfreq` package.

Usage:
    pip install wordfreq
    python3 tools/build_dictionary.py

Output format: one word per line, "word<TAB>zipf*100", most frequent first.
Zipf = log10(occurrences per billion words).
"""
import os
import re
import sys

import wordfreq

MAX_WORDS = 80_000
WORD_RE = re.compile(r"^[a-z]+(?:'[a-z]+)?$")
SINGLE_LETTERS = {"a", "i"}
# Two-letter tokens in web text are mostly junk ("th", "nd", "ur"); keep real words only.
TWO_LETTER_WORDS = set(
    """am an as at be by do go he hi if in is it me my no of oh ok on or so to up us we
    ad ah aw ax eh ex ha hm id ma mi mo mu nu ow ox pa pi uh um yo ya ye tv uk dc la pm
    ok os pc id"""
    .split()
)
# Letters-only spellings that are really a dropped apostrophe ("dont", "im") are dropped
# when the apostrophe form is this many zipf points more frequent (1.3 ~= 20x).
APOSTROPHE_DOMINANCE = 1.3

out_path = os.path.join(os.path.dirname(__file__), "..", "app", "src", "main", "assets", "words_en.txt")


def main() -> int:
    raw = wordfreq.top_n_list("en", 250_000, wordlist="large")
    freq = {}
    for w in raw:
        if not WORD_RE.match(w) or len(w) > 24:
            continue
        if len(w) == 1 and w not in SINGLE_LETTERS:
            continue
        if len(w) == 2 and w not in TWO_LETTER_WORDS:
            continue
        freq[w] = wordfreq.zipf_frequency(w, "en", wordlist="large")

    apostrophe_best = {}
    for w, z in freq.items():
        if "'" in w:
            key = w.replace("'", "")
            apostrophe_best[key] = max(apostrophe_best.get(key, 0.0), z)

    kept = []
    for w, z in freq.items():
        if "'" not in w and w in apostrophe_best and apostrophe_best[w] - z >= APOSTROPHE_DOMINANCE:
            continue
        kept.append((w, z))

    kept.sort(key=lambda p: (-p[1], p[0]))
    kept = kept[:MAX_WORDS]

    os.makedirs(os.path.dirname(out_path), exist_ok=True)
    with open(out_path, "w", encoding="utf-8") as f:
        for w, z in kept:
            f.write(f"{w}\t{int(round(z * 100))}\n")
    print(f"wrote {len(kept)} words to {os.path.normpath(out_path)} (min zipf {kept[-1][1]})")
    return 0


if __name__ == "__main__":
    sys.exit(main())
