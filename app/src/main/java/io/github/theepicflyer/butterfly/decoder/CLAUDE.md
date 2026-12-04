# decoder: swipes and taps to words

Pure Kotlin, no Android dependencies, so it runs fast in JVM unit tests. Coordinates are in key units (1 = one key width or one row height), not pixels.

## Files

- `GestureDecoder.kt`: swipe decoding. Two or more strokes means two thumbs: each stroke belongs to the half it started on, and a word's letters are split by `KeyGeometry.SIDE`. Each stroke is compared with the ideal path through its letters by DTW, plus endpoint and corner terms, combined with the frequency prior. The top `rerank` candidates are re-ranked by thumb timing ("from" vs "form"). Tunables are in `GestureDecoder.Params`.
- `TapCorrector.kt`: corrections for tapped words, from tap positions.
- `Lexicon.kt`: the dictionary (`assets/words_en.txt`, built by `tools/build_dictionary.py`), learned words, blocked words, completions.
- `KeyGeometry.kt`: letter key centers and which half each letter is on.

## Changing the decoder

- Measure before and after with `DecoderAccuracyTest` (simulated noisy swipes from `GestureSimulator`). The README accuracy table comes from it; update the table if the numbers move.
- Grid search over `Params`: `./gradlew :app:testDebugUnitTest --tests '*DecoderAccuracyTest.tune' -Dtune=true -Dgrid='sigma=0.3;lm=1.2|sigma=0.4' -i`. The `tune`, breakdown, timing and retrace helpers are skipped unless `-Dtune=true`.
- Real swipes: `ReplayTest` re-decodes a recording exported from the settings screen (`-Dreplay=/path/to/butterfly-swipes.jsonl`). Prefer real recordings over the simulator when they're available.
- Decoding should stay a few ms per word on a desktop JVM.
