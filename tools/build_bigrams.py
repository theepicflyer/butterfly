#!/usr/bin/env python3
"""Builds app/src/main/assets/bigrams_en.txt: the likely next words after each word.

Usage:
    python3 tools/build_bigrams.py

Source: the `wordsegment` package (Apache 2.0) on PyPI, whose bigrams.txt and unigrams.txt
are Peter Norvig's counts from the Google Web Trillion Word Corpus (the 1/3 million most
frequent word pairs). The wheel is downloaded once and cached in ~/.cache/butterfly-tools.
Web text from 2006, so it's formal and full of spam; NOT_PREDICTED drops the worst of it.

The corpus is lowercase and has no apostrophes ("dont know"), so a token that isn't in
words_en.txt but spells an apostrophe word there is read as that word ("dont" -> "don't").
Tokens that are words themselves stay as they are, so "its" also holds "it's" and "ill" holds
"I'll"; "it's" and "I'll" get no next words from the table.
Pairs are kept only when both words are in words_en.txt (compared lowercase; the output is
lowercase too, and the keyboard looks words up without case). Sentence starts ("<s>") are left out:
they're mostly fragments ("and", "of").

Output format: one line per word, "word<TAB>next:p next:p ...", most likely first, where p is
P(next | word) in thousandths (at least 1). Words in the order of words_en.txt.
"""
import collections
import hashlib
import io
import json
import os
import sys
import urllib.request
import zipfile

PACKAGE = ("wordsegment", "1.3.1")
CACHE_DIR = os.path.join(os.path.expanduser("~"), ".cache", "butterfly-tools")
# Next words kept per word: enough for the strip's five slots after blocked words are dropped.
PER_WORD = 8
# Web spam is all over the corpus ("free sex", "hot teens", "nice ass"). Pairs with any of
# these words are dropped; the words can still be typed and swiped, just never predicted.
NOT_PREDICTED = set("""
    sex sexy sexual porn porno pornography xxx nude nudes naked nudity ass asses arse butt booty
    teen teens teenage gay gays lesbian lesbians milf milfs cock cocks pussy pussies dick dicks
    tits titties boobs boob breasts nipples penis vagina anal cum horny slut sluts whore
    whores incest orgasm orgasms masturbation masturbating ejaculation fetish bdsm bondage hentai
    erotic erotica babes babe blowjob blowjobs handjob hardcore softcore fuck fucking fucked
    fucker shit bitch bitches bastard upskirt voyeur shemale shemales tranny feminization
    domination rape raped bestiality escort escorts stripper strippers flashing chicks busty
    dildo vibrator gangbang threesome horny hooker hookers sexo nympho cunt cunts
    twat wank wanker fag fags faggot nigger niggers nigga niggas retard retards jizz boner
    spanking pantyhose panties lingerie bikini thong viagra cialis casino
    poker bingo gambling tit butts naturals penetration squirting enhancement
""".split())
# Web-page words that crowd out everyday ones ("my products", "your browser", "please click").
WEB_WORDS = set("""
    products product item items password browser site sites website websites click visit
    download downloads shipping posted online checking clips clip rss forum forums login
    username affiliates
""".split())

assets = os.path.join(os.path.dirname(__file__), "..", "app", "src", "main", "assets")
words_path = os.path.join(assets, "words_en.txt")
out_path = os.path.join(assets, "bigrams_en.txt")


def wheel_files(package):
    """Text files of a pinned PyPI wheel: {file name: str}."""
    name, version = package
    os.makedirs(CACHE_DIR, exist_ok=True)
    path = os.path.join(CACHE_DIR, f"{name}-{version}.whl")
    if not os.path.exists(path):
        with urllib.request.urlopen(f"https://pypi.org/pypi/{name}/{version}/json") as r:
            meta = json.load(r)
        wheel = next(u for u in meta["urls"] if u["packagetype"] == "bdist_wheel")
        with urllib.request.urlopen(wheel["url"]) as r:
            data = r.read()
        if hashlib.sha256(data).hexdigest() != wheel["digests"]["sha256"]:
            raise SystemExit("checksum mismatch for " + wheel["url"])
        with open(path + ".part", "wb") as f:
            f.write(data)
        os.replace(path + ".part", path)
    out = {}
    with zipfile.ZipFile(path) as z:
        for n in z.namelist():
            if n.endswith(".txt"):
                out[os.path.basename(n)] = z.read(n).decode("utf-8")
    return out


def main() -> int:
    order = {}
    for i, line in enumerate(open(words_path, encoding="utf-8")):
        order[line.split("\t")[0].lower()] = i  # the corpus is lowercase
    # Letters-only spelling -> the most frequent apostrophe word ("dont" -> "don't").
    apostrophe = {}
    for w in order:
        if "'" in w:
            apostrophe.setdefault(w.replace("'", ""), w)

    def word(token):
        if token in order:
            return token
        return apostrophe.get(token)

    files = wheel_files(PACKAGE)
    unigram = collections.Counter()
    for line in io.StringIO(files["unigrams.txt"]):
        token, count = line.rstrip("\n").split("\t")
        w = word(token)
        if w:
            unigram[w] += int(count)

    pairs = collections.defaultdict(collections.Counter)
    for line in io.StringIO(files["bigrams.txt"]):
        tokens, count = line.rstrip("\n").split("\t")
        a, b = tokens.split(" ")
        wa, wb = word(a), word(b)
        if not wa or not wb or wa == wb or unigram[wa] == 0:
            continue
        if wa in NOT_PREDICTED or wb in NOT_PREDICTED or wb in WEB_WORDS:
            continue
        pairs[wa][wb] += int(count)

    lines = []
    total = 0
    for a in sorted(pairs, key=order.get):
        top = pairs[a].most_common(PER_WORD)
        nexts = " ".join(f"{b}:{max(1, round(1000 * c / unigram[a]))}" for b, c in top)
        lines.append(f"{a}\t{nexts}\n")
        total += len(top)
    with open(out_path, "w", encoding="utf-8") as f:
        f.writelines(lines)
    print(f"wrote {len(lines)} words, {total} pairs to {os.path.normpath(out_path)}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
