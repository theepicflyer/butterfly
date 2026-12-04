# tools: asset generators

Run by hand; their outputs are checked in under `app/src/main/assets/`.

- `build_dictionary.py`: builds `words_en.txt` (word, tab, zipf×100; most frequent first) from the `wordfreq` package. Keeps 80,000 words, drops junk two-letter tokens and letters-only spellings of apostrophe words ("dont" when "don't" dominates). Needs `pip install wordfreq`.
- `build_emoji.py`: builds `emoji.txt` (one category per line) from Unicode's `emoji-test.txt`. Fully-qualified emoji only, no skin tones. Usage is in the file's docstring.

After regenerating the dictionary, rerun `DecoderAccuracyTest` and update the README table if the numbers move.
