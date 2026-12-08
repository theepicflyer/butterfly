# lm: the on-device language model

Optional (issue #17). Pure Kotlin plus ONNX Runtime, no Android dependencies, so it runs in plain JVM tests with the desktop runtime. The keyboard side (installing, the background thread, the cache of results) is `ime/Lm.kt`.

## Files

- `Bpe.kt`: SmolLM2's tokenizer (byte-level BPE, GPT-2 pattern; ASCII digits split one by one first; Unicode digits are not, checked against `tokenizers`). `BpeTest` has golden ids from the Python tokenizer: regenerate them with `tokenizers` if the model changes. The pattern spells out Unicode White_Space instead of using `Pattern.UNICODE_CHARACTER_CLASS`: Android's `Pattern` throws "Unsupported flags" for it (JVM tests passed, the phone showed "Couldn't load: l4.a", a `NoClassDefFoundError` for the shrunk `Bpe`). Android's regex is ICU, so JVM tests don't catch such differences; `BpePatternTest` checks the flags.
- `LanguageModel.kt`: runs the ONNX graph from `tools/lm/build_lm.py` (inputs `input_ids`, `past_k`, `past_v`; outputs the last position's log-softmax and the new cache). Keeps the cache of the last call and reuses the longest common token prefix, so typing one more word runs only its tokens. Not thread-safe; `Lm` calls it from one thread.
- `WordScores.kt`: next-token log-probabilities to P(word | text) for every lexicon entry, and from that the decoders' priors.

## How words are scored

- A word's spellings: its display form, lowercase and capitalized ("claude", "Claude"), each with a leading space (after a space) or bare (at the start of a line). Every spelling that is one token adds that token's probability.
- A word with no one-token spelling gets its first token's probability times its share of that token among the dictionary words that start with it (by frequency): " chat" is mostly "chat", a little "chatgpt". A lone space token (" icing" is " " + "icing") is skipped: it mostly starts numbers (digits are split off, so " 4th" is " " + "4" + "th") and after "Happy" it had 10% of the mass, which went to "icing" and "iced". 44 rare words have no usable spelling; they keep their frequency (`known`).
- Probabilities are divided by the mass of word-starting tokens, so punctuation the model also expects doesn't lower every word alike (normalizing over the whole vocabulary would make priors depend on how likely a comma is).
- Prior = ln(λ·P·1e9 + (1 − λ)·frequency per billion), λ = `LAMBDA` 0.8: the same scale as `Lexicon.Entry.basePrior`, so the decoders' weights still fit. `TuneLmTest` (with `-Dtune=true`) grid-searches λ and the decoder's prior weight: 0.9 and 0.95 were a point better on the phrases and recordings, but those are all everyday words; 0.8 keeps rarer words reachable. A higher prior weight helped there too, with and without the model, but it costs the uniform top-10k words, so it stayed 1.1.

## The model package

- `butterfly-lm-1.zip`, release `lm-1` (not marked latest; the app's own releases are `v*`). 160 MB. SmolLM2-135M, int8 per-row embedding, all MatMuls 8-bit weights in blocks of 32 (MatMulNBits) with `accuracy_level` 4 (int8 compute). The checksum, size and URL are in `app/build.gradle.kts`; `Lm.KNOWN` comes from there. A new package needs a new name (`butterfly-lm-2`) and release, and `Lm.KNOWN` can list old ones so installed packages keep working.
- `accuracy_level` 4 matters: without it the CPU kernels dequantize weights to float on every call, and the 8-bit output layer took 55 ms a token on x86 (90% of a step). With it a cached step is about 5 ms on a desktop core. ONNX Runtime 1.32 has NEON int8 kernels for 8-bit MatMulNBits (`sqnbitgemm_kernel_neon_int8.cpp`), but speed on the phone is untested.
- Next-word harness (`tools/lm/onnx_eval.py`, Blended Skill Talk / SODA, top-3): fp32 42.5 / -, int8 weights 42.3 / 58.1, int4 body + 8-bit head 40.8 / 54.7 (108 MB), int4 with HQQ 41.1 / 55.6, int8 dynamic quantization 38.4. Picked 8-bit: +1.5 / +3.4 points for 50 MB more.
- Memory with ONNX Runtime on desktop, after `malloc_trim`: about 240 MB for the 8-bit package (185 MB for int4). Prepacking the weights for the int8 kernels is about 120 MB of that and can't be turned off without a 15x slowdown.
- Results depend slightly on whether tokens run one at a time or together (different int8 kernels): up to about 0.02 in probability. `LanguageModelTest.cacheGivesTheSameAsAFreshRun` allows 0.05.
- The stock model knows web pages, not messages: after BOS alone it expects "Chapter", "Bob", and "Let me" is followed by "start" before "know". So the keyboard doesn't ask it for a field's first word (`LanguageModel.startsText`, `starts_text` in `lm.properties`, false unless `build_lm.py --starts-text`). A model fine-tuned on messages should set it.

## Measured (stock SmolLM2-135M, 8-bit)

- Collection phrases, simulated, top-1 without → with the words before (`DecoderAccuracyTest.withContext`): two thumbs split 92.6 → 97.0%, one finger full 86.7 → 93.7%, one row split 76.6 → 88.3%, one row full 65.2 → 84.7%. Some breakage from web-text taste: "The [kids]" → "Kurds", "the [tickets]" → "Vickers".
- Collected recordings (`RecordedSwipesTest.recordedSwipesWithContext`): 78.8 → 84.6% top-1.
