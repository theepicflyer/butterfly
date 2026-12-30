#!/usr/bin/env python3
"""Builds app/src/main/assets/words_en.txt from the `wordfreq` package and recent text.

Usage:
    pip install wordfreq
    python3 tools/count_words.py wildchat COUNTS/wildchat.tsv ...   (see its docstring)
    python3 tools/count_words.py fineweb COUNTS/fineweb.tsv ...
    python3 tools/build_dictionary.py COUNTS
    python3 tools/build_dictionary.py --extras     (only adds extra_words.txt to the current list)

Output format: one word per line, "word<TAB>zipf*100", most frequent first, in the case the
word is usually written ("Claude", "iPhone", "Thursday", "the").
Zipf = log10(occurrences per billion words).

wordfreq's data ends around 2021 and is lowercase. The counts from recent text (WildChat user
turns, a 2025 FineWeb crawl) give two things:
- Case: the form used at least CASE_SHARE of the time mid-sentence, from FineWeb (edited text)
  or, for words FineWeb rarely has, WildChat. Words often written both ways stay lowercase.
- New words: frequent in FineWeb, typed in WildChat, missing from wordfreq's list ("chatgpt",
  "airpods"). Their zipf is FineWeb's (calibrated on words both have) minus NEW_PENALTY.
Words wordfreq has keep its frequencies. Nudging them toward the recent sources was tried and
made the list more formal: FineWeb is edited web prose and WildChat is chatbot prompts, so
"lol", "idk", "gotta" fell by half a zipf point while "ensure", "provide", "expertise" rose.
wordfreq mixes in subtitles, Twitter and Reddit, which are closer to typing on a phone.

wordfreq's lists come from web text, so the rare end is full of acronyms, typos and
fragments ("gte", "tge", "thay") that the swipe decoder then offers as words. Of the
MAX_WORDS most frequent, words below KEEP_ANY_ZIPF are kept only if a spelling dictionary
knows them: SCOWL's English lists up to
size 70 (npm package `wordlist-english`) or Hunspell en_US (npm `dictionary-en`), which also
has proper names. Both are downloaded from the npm registry once and cached.

extra_words.txt holds words picked by hand (Singapore, food, family, chat, brands), with a zipf.
"""
import collections
import io
import json
import math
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
    ok os pc id ai"""
    .split()
)
# Letters-only spellings that are really a dropped apostrophe ("dont", "im") are dropped
# when the apostrophe form is this many zipf points more frequent (1.3 ~= 20x).
APOSTROPHE_DOMINANCE = 1.3
# Words at least this frequent are kept even if no spelling dictionary has them ("lol", "omg").
# 3.0 = once per million words.
KEEP_ANY_ZIPF = 3.0

# Display case: the top form needs this share of a word's mid-sentence uses, out of at least
# MIN_CASE_USES. 0.8 keeps "apple", "jack", "internet" lowercase. Words a spelling list has as
# common words need COMMON_CASE_SHARE: "creek", "institute", "republic" are capitalized in
# web text mostly inside names. 0.92 still gives "God", "Bible", "TV".
CASE_SHARE = 0.8
COMMON_CASE_SHARE = 0.92
MIN_CASE_USES = 20
# Words never given a capital, whatever the counts say (both forms are common).
KEEP_LOWER = set("""may march june august will bill mark rose""".split())
# New words: FineWeb's zipf minus NEW_PENALTY must reach NEW_MIN_ZIPF, and people must type
# them too (MIN_TYPED uses in WildChat). FineWeb is the larger sample; WildChat alone inflates
# code words and role-play names.
NEW_PENALTY = 0.3
NEW_MIN_ZIPF = 2.8
MIN_TYPED = 10
# Acronyms among new words ("NFT", "SSL") need more: most are jargon.
NEW_MIN_ACRONYM_ZIPF = 3.3
# Slang the sources under-count (no social media in them), added at NEW_MIN_ZIPF.
EXTRA = "rizz delulu situationship".split()
# More words picked by hand, each with its zipf.
EXTRA_FILE = os.path.join(os.path.dirname(__file__), "extra_words.txt")
# Latin-script languages whose words leak into both sources ("trong", "untuk", "mga", "esta").
# A new word more frequent in one of them than in English is left out.
FOREIGN = "ca cs da de es fi fil fr hu id it lt lv ms nb nl pl pt ro sk sl sv tr vi".split()
# In wordfreq, but nearly always a slip when typed; as a word it would never be corrected.
NOT_WORDS = {"teh"}
# Frequent in recent text but not words to offer: file types, units, spam.
NOT_NEW = set("""apk vms dbt idp ltc sqm sarms rtp epub""".split())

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


def common_words():
    """Lowercase words SCOWL lists as common words (its lists leave out proper names)."""
    out = set()
    for name, data in npm_files(SCOWL_PACKAGE).items():
        if re.fullmatch(r"[a-z]+-words-\d+\.json", name):
            out.update(w.lower() for w in json.loads(data))
    return out


def known_words():
    """Lowercase words a spelling dictionary knows, including proper names."""
    known = set(common_words())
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


def read_counts(path):
    """{word: (count, {form: count})} and the total from a count_words.py file."""
    out = {}
    total = 0
    for line in open(path, encoding="utf-8"):
        parts = line.rstrip("\n").split("\t")
        if parts[0] == "#total":
            total = int(parts[1])
            continue
        forms = {}
        if len(parts) > 2 and parts[2]:
            for item in parts[2].split(","):
                form, _, n = item.rpartition(":")
                forms[form] = int(n)
        out[parts[0]] = (int(parts[1]), forms)
    return out, total


class Source:
    def __init__(self, path, base):
        self.counts, self.total = read_counts(path)
        # Calibrate on words both have: wordfreq zipf minus this source's raw zipf, median.
        gaps = sorted(z - self.raw(w) for w, z in base.items() if 3.0 <= z <= 6.0 and self.count(w) >= 20)
        self.offset = gaps[len(gaps) // 2]

    def count(self, w):
        c = self.counts.get(w)
        return c[0] if c else 0

    def raw(self, w):
        return math.log10(self.count(w) / self.total * 1e9)

    def zipf(self, w):
        return self.raw(w) + self.offset if self.count(w) else None

    def forms(self, w):
        c = self.counts.get(w)
        return c[1] if c else {}


def display_case(w, sources, common):
    """The form [w] is usually written in, from the first source with enough uses."""
    if w in KEEP_LOWER:
        return w
    share = COMMON_CASE_SHARE if w in common else CASE_SHARE
    for src in sources:
        forms = collections.Counter()
        for form, n in src.forms(w).items():
            forms[form.replace("’", "'")] += n
        uses = sum(forms.values())
        if uses < MIN_CASE_USES:
            continue
        form, n = forms.most_common(1)[0]
        return form if n >= share * uses and form.lower() == w else w
    return w


def read_extras():
    """[(word in its case, zipf)] from extra_words.txt."""
    out = []
    zipf = None
    seen = set()
    for line in open(EXTRA_FILE, encoding="utf-8"):
        line = line.strip()
        if not line or line.startswith("#"):
            continue
        if line.startswith("@"):
            zipf = float(line[1:])
            continue
        for w in line.split():
            assert zipf is not None and WORD_RE.match(w.lower()) and w.lower() not in seen, w
            seen.add(w.lower())
            out.append((w, zipf))
    return out


def with_extras(shown, freq):
    """[shown] ((word in its case, zipf), most frequent first) with the hand-picked words: added,
    or raised to their zipf if they are there already. Those keep the case they have, except that
    a lowercase one here undoes capitals ("BRB"). [freq]: wordfreq's zipf by lowercase word, used
    where it is higher."""
    place = {w.lower(): i for i, (w, _) in enumerate(shown)}
    out = list(shown)
    added = raised = 0
    for w, z in read_extras():
        i = place.get(w.lower())
        if i is None:
            out.append((w, max(z, freq.get(w.lower(), 0.0))))
            added += 1
        else:
            shout = out[i][0].isupper() and w.islower()
            raised += out[i][1] < z
            out[i] = (w if shout else out[i][0], max(z, out[i][1]))
    out.sort(key=lambda p: -round(p[1] * 100))  # stable: the rest keeps its order
    print(f"extra_words.txt: {added} added, {raised} raised")
    return out


def write(shown):
    os.makedirs(os.path.dirname(out_path), exist_ok=True)
    with open(out_path, "w", encoding="utf-8") as f:
        for d, z in shown:
            f.write(f"{d}\t{int(round(z * 100))}\n")


def add_extras_only():
    shown = []
    for line in open(out_path, encoding="utf-8"):
        w, z = line.rstrip("\n").split("\t")
        if w not in NOT_WORDS:
            shown.append((w, int(z) / 100))
    top = wordfreq.top_n_list("en", 250_000, wordlist="large")
    extras = {w.lower() for w, _ in read_extras()}
    freq = {w: wordfreq.zipf_frequency(w, "en", wordlist="large") for w in top if w in extras}
    shown = with_extras(shown, freq)
    write(shown)
    print(f"wrote {len(shown)} words to {os.path.normpath(out_path)}")
    return 0


def main() -> int:
    if len(sys.argv) != 2:
        print(__doc__)
        return 2
    if sys.argv[1] == "--extras":
        return add_extras_only()
    counts_dir = sys.argv[1]
    raw = wordfreq.top_n_list("en", 250_000, wordlist="large")
    freq = {}
    for w in raw:
        if not WORD_RE.match(w) or len(w) > 24:
            continue
        if len(w) == 1 and w not in SINGLE_LETTERS:
            continue
        if len(w) == 2 and w not in TWO_LETTER_WORDS or w in NOT_WORDS:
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
    base = dict(kept)

    fineweb = Source(os.path.join(counts_dir, "fineweb.tsv"), base)
    wildchat = Source(os.path.join(counts_dir, "wildchat.tsv"), base)
    sources = [fineweb, wildchat]
    for name, src in (("fineweb", fineweb), ("wildchat", wildchat)):
        print(f"{name}: {src.total / 1e6:.0f}M words, zipf offset {src.offset:+.2f}")

    def foreign(w):
        return max(wordfreq.zipf_frequency(w, lang, wordlist="best") for lang in FOREIGN)

    words = dict(base)

    # New words. Letters-only spellings of apostrophe words ("dont", "im") stay out.
    apostrophe_words = {w.replace("'", "") for w in words if "'" in w}
    new = []
    for w in fineweb.counts:
        if w in words or not WORD_RE.match(w) or len(w) > 24 or w in NOT_NEW or w in apostrophe_words:
            continue
        if len(w) == 1 or len(w) == 2 and w not in TWO_LETTER_WORDS:
            continue
        if wildchat.count(w) < MIN_TYPED:
            continue
        z = fineweb.zipf(w) - NEW_PENALTY
        acronym = display_case(w, sources, set()).isupper()
        if z >= (NEW_MIN_ACRONYM_ZIPF if acronym else NEW_MIN_ZIPF) and foreign(w) < z:
            new.append((w, z))
    new += [(w, NEW_MIN_ZIPF) for w in EXTRA if w not in words]
    for w, z in new:
        words[w] = z

    out = sorted(words.items(), key=lambda p: (-p[1], p[0]))
    common = common_words()
    shown = [(display_case(w, sources, common), z) for w, z in out]
    cased = sum(1 for (d, _), (w, _) in zip(shown, out) if d != w)
    shown = with_extras(shown, freq)
    write(shown)
    print(f"wrote {len(shown)} words to {os.path.normpath(out_path)} (min zipf {out[-1][1]:.2f}; "
          f"dropped {unknown} rare words no spelling dictionary knows; {len(new)} new words; {cased} cased)")
    print("new:", " ".join(d for d, z in shown if d.lower() in dict(new)))
    return 0


if __name__ == "__main__":
    sys.exit(main())
