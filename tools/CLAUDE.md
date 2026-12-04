# tools: asset generators

Run by hand; their outputs are checked in under `app/src/main/assets/` (and `res/drawable/` for icons).

- `build_dictionary.py`: builds `words_en.txt` (word, tab, zipf×100; most frequent first) from the `wordfreq` package. Keeps 80,000 words, drops junk two-letter tokens and letters-only spellings of apostrophe words ("dont" when "don't" dominates). Needs `pip install wordfreq`.
- `build_emoji.py`: builds `emoji.txt` (one category per line) from Unicode's `emoji-test.txt`. Fully-qualified emoji only, no skin tones. Usage is in the file's docstring.
- `build_font.py`: builds `fonts/GoogleSansFlex-Rounded.ttf` (about 270 KB) from the variable Google Sans Flex in google/fonts. Pins roundness 100, width 100, slant 0; keeps weight 400-700 and optical size 10-32; keeps Latin, punctuation and the keyboard's symbols. Subset before instancing: the other order crashes in fontTools 4.69 (gvar `KeyError` on dropped glyphs). Needs `pip install fonttools`.
- `build_icons.py`: downloads Material Symbols Rounded SVGs (filled, weight 600) from `fonts.gstatic.com` and writes `res/drawable/key_*.xml`. `key_enter`, `key_go`, `key_prev`, `key_done` are hand-drawn (Material has no solid versions), and so is `key_shift_off` (Material's outlined shift with a rounder hole: the original's sharp inner corners showed as white slivers). The script leaves them alone.

After regenerating the dictionary, rerun `DecoderAccuracyTest` and update the README table if the numbers move.
