#!/usr/bin/env python3
"""Builds app/src/main/assets/words_en.txt from the `wordfreq` package.

Usage:
    pip install wordfreq
    python3 tools/build_dictionary.py

Output format: one word per line, "word<TAB>zipf*100", most frequent first.
Zipf = log10(occurrences per billion words).

wordfreq's lists come from web text, so the rare end is full of acronyms, typos and
fragments ("gte", "tge", "thay") that the swipe decoder then offers as words. Of the
MAX_WORDS most frequent, words below KEEP_ANY_ZIPF are kept only if a spelling dictionary
knows them: SCOWL's English lists up to
size 70 (npm package `wordlist-english`) or Hunspell en_US (npm `dictionary-en`), which also
has proper names. Both are downloaded from the npm registry once and cached.
"""
import io
import json
import os
import re
import sys
import tarfile
import urllib.request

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
# Words at least this frequent are kept even if no spelling dictionary has them ("lol", "omg").
# 3.0 = once per million words.
KEEP_ANY_ZIPF = 3.0

SCOWL_PACKAGE = ("wordlist-english", "1.2.1")
HUNSPELL_PACKAGE = ("dictionary-en", "4.0.0")
CACHE_DIR = os.path.join(os.path.expanduser("~"), ".cache", "butterfly-tools")

out_path = os.path.join(os.path.dirname(__file__), "..", "app", "src", "main", "assets", "words_en.txt")


def npm_files(package):
    """Files of a pinned npm package tarball: {path inside the package: bytes}."""
    name, version = package
    os.makedirs(CACHE_DIR, exist_ok=True)
    path = os.path.join(CACHE_DIR, f"{name}-{version}.tgz")
    if not os.path.exists(path):
        url = f"https://registry.npmjs.org/{name}/-/{name}-{version}.tgz"
        with urllib.request.urlopen(url) as r, open(path + ".part", "wb") as f:
            f.write(r.read())
        os.replace(path + ".part", path)
    out = {}
    with tarfile.open(path, "r:gz") as tar:
        for m in tar.getmembers():
            if m.isfile():
                out[m.name.removeprefix("package/")] = tar.extractfile(m).read()
    return out


def known_words():
    """Lowercase words a spelling dictionary knows, including proper names."""
    known = set()
    for name, data in npm_files(SCOWL_PACKAGE).items():
        if re.fullmatch(r"[a-z]+-words-\d+\.json", name):
            known.update(w.lower() for w in json.loads(data))
    dic = npm_files(HUNSPELL_PACKAGE)["index.dic"].decode("utf-8")
    for line in io.StringIO(dic).read().splitlines()[1:]:
        w = line.split("/")[0].strip()
        # All-caps entries are acronyms ("NHL"); keep words and names ("Kirby").
        if w and not (w.isupper() and len(w) > 1):
            known.add(w.lower())
    return known


def is_known(w, known):
    if w in known:
        return True
    return w.endswith("'s") and w[:-2] in known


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
    # Filtered after the cut, so dropped words are not replaced by even rarer ones.
    known = known_words()
    before = len(kept)
    kept = [(w, z) for w, z in kept if z >= KEEP_ANY_ZIPF or is_known(w, known)]
    unknown = before - len(kept)

    os.makedirs(os.path.dirname(out_path), exist_ok=True)
    with open(out_path, "w", encoding="utf-8") as f:
        for w, z in kept:
            f.write(f"{w}\t{int(round(z * 100))}\n")
    print(f"wrote {len(kept)} words to {os.path.normpath(out_path)} (min zipf {kept[-1][1]}; "
          f"dropped {unknown} rare words no spelling dictionary knows)")
    return 0


if __name__ == "__main__":
    sys.exit(main())
