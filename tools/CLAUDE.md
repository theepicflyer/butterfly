# tools: asset generators

Run by hand; their outputs are checked in under `app/src/main/assets/` (and `res/drawable/` for icons).

- `build_dictionary.py`: builds `words_en.txt` (word, tab, zipf×100; most frequent first) from the `wordfreq` package. Keeps 80,000 words, drops junk two-letter tokens and letters-only spellings of apostrophe words ("dont" when "don't" dominates). Needs `pip install wordfreq`.
- `build_emoji.py`: builds `emoji.txt` (one category per line) from Unicode's `emoji-test.txt`. Fully-qualified emoji only, no skin tones. Usage is in the file's docstring.
- `build_font.py`: builds `fonts/GoogleSansFlex-Rounded.ttf` (about 270 KB) from the variable Google Sans Flex in google/fonts. Pins roundness 100, width 100, slant 0; keeps weight 400-700 and optical size 10-32; keeps Latin, punctuation and the keyboard's symbols. Subset before instancing: the other order crashes in fontTools 4.69 (gvar `KeyError` on dropped glyphs). Needs `pip install fonttools`.
- `build_icons.py`: downloads Material Symbols Rounded SVGs (weight 600; filled except backspace) from `fonts.gstatic.com` and writes `res/drawable/key_*.xml`. `key_enter`, `key_go`, `key_prev`, `key_done` are hand-drawn (Material has no solid versions) and the script leaves them alone.
- `build_shift_icons.py`: draws the three shift icons as a round-joined stroke along the middle of the arrow, so the outlined one has the same line width on every edge and the filled ones (stroke plus fill) have the same silhouette. Longer arrowhead than Material's (`HEAD_FRAC` 0.64 vs about 0.58). Material's outlined shift had uneven lines and sharp inner corners that showed as white slivers. No network needed.

After regenerating the dictionary, rerun `DecoderAccuracyTest` and update the README table if the numbers move.
