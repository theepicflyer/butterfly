# lm: the on-device language model

Optional (issue #17). Pure Kotlin plus ONNX Runtime, no Android dependencies, so it runs in plain JVM tests with the desktop runtime. The keyboard side (installing, the background thread, the cache of results) is `ime/Lm.kt`.

## Files

- `Bpe.kt`: SmolLM2's tokenizer (byte-level BPE, GPT-2 pattern; ASCII digits split one by one first; Unicode digits are not, checked against `tokenizers`). `BpeTest` has golden ids from the Python tokenizer: regenerate them with `tokenizers` if the model changes. The pattern spells out Unicode White_Space instead of using `Pattern.UNICODE_CHARACTER_CLASS`: Android's `Pattern` throws "Unsupported flags" for it (JVM tests passed, the phone showed "Couldn't load: l4.a", a `NoClassDefFoundError` for the shrunk `Bpe`). Android's regex is ICU, so JVM tests don't catch such differences; `BpePatternTest` checks the flags. Merges are an open-addressing table of primitive longs, and a plain word (letters after at most one space) skips the regex: mapping the dictionary at load took 2.7 s on the phone with boxed `HashMap<Long, Int>` lookups and the regex, now under 0.4 s. `BpeWordsTest` checks every dictionary spelling against plain BPE.
- `LanguageModel.kt`: runs the ONNX graph from `tools/lm/build_lm.py` (inputs `input_ids`, `past_k`, `past_v`; outputs the last position's log-softmax and the new cache). Keeps the cache of the last call and reuses the longest common token prefix, so typing one more word runs only its tokens. Not thread-safe; `Lm` calls it from one thread.
- `WordScores.kt`: next-token log-probabilities to P(word | text) for every lexicon entry, and from that the decoders' priors.

## How words are scored

- A word's spellings: its display form, lowercase and capitalized ("claude", "Claude"), each with a leading space (after a space) or bare (at the start of a line). Every spelling that is one token adds that token's probability.
- A word with no one-token spelling gets its first token's probability times its share of that token among the dictionary words that start with it (by frequency): " chat" is mostly "chat", a little "chatgpt". A lone space token (" icing" is " " + "icing") is skipped: it mostly starts numbers (digits are split off, so " 4th" is " " + "4" + "th") and after "Happy" it had 10% of the mass, which went to "icing" and "iced". 44 rare words have no usable spelling; they keep their frequency (`known`).
- Probabilities are divided by the mass of word-starting tokens, so punctuation the model also expects doesn't lower every word alike (normalizing over the whole vocabulary would make priors depend on how likely a comma is).
- Prior = ln(λ·P·1e9 + (1 − λ)·frequency per billion), λ = `LAMBDA` 0.8: the same scale as `Lexicon.Entry.basePrior`, so the decoders' weights still fit. `TuneLmTest` (with `-Dtune=true`) grid-searches λ and the decoder's prior weight: 0.9 and 0.95 were a point better on the phrases and recordings, but those are all everyday words; 0.8 keeps rarer words reachable. A higher prior weight helped there too, with and without the model, but it costs the uniform top-10k words, so it stayed 1.1.

## The model package

- `butterfly-lm-2.zip`, release `lm-2` (not marked latest; the app's own releases are `v*`). 168 MB. SmolLM2-135M fine-tuned on messages (below), int8 per-row embedding, all MatMuls 8-bit weights in blocks of 32 (MatMulNBits) with `accuracy_level` 4 (int8 compute), `starts_text=true`. The checksum, size and URL are in `app/build.gradle.kts`; `Lm.KNOWN` takes the newest from there and lists `butterfly-lm-1` (lm-1, the stock model, 160 MB) by hand, so an installed lm-1 keeps working and settings offer the newer one. A new package needs a new name (`butterfly-lm-3`) and release.
- `accuracy_level` 4 matters: without it the CPU kernels dequantize weights to float on every call, and the 8-bit output layer took 55 ms a token on x86 (90% of a step). With it a cached step is about 5 ms on a desktop core. ONNX Runtime 1.32 has NEON int8 kernels for 8-bit MatMulNBits (`sqnbitgemm_kernel_neon_int8.cpp`); on the phone a step takes about 15 ms back to back (see "On the phone").
- Next-word harness for the stock model (`tools/lm/onnx_eval.py`, Blended Skill Talk / SODA, top-3): fp32 42.5 / -, int8 weights 42.3 / 58.1, int4 body + 8-bit head 40.8 / 54.7 (108 MB), int4 with HQQ 41.1 / 55.6, int8 dynamic quantization 38.4. Picked 8-bit: +1.5 / +3.4 points for 50 MB more.
- Memory with ONNX Runtime on desktop, after `malloc_trim`: about 240 MB for the 8-bit package (185 MB for int4). Prepacking the weights for the int8 kernels is about 120 MB of that and can't be turned off without a 15x slowdown.
- Results depend slightly on whether tokens run one at a time or together (different int8 kernels): up to about 0.02 in probability. `LanguageModelTest.cacheGivesTheSameAsAFreshRun` allows 0.05.
- The stock model knows web pages, not messages: after BOS alone it expects "Chapter", "Bob", and "Let me" is followed by "start" before "know". So the keyboard doesn't ask it for a field's first word (`LanguageModel.startsText`, `starts_text` in `lm.properties`, false unless `build_lm.py --starts-text`). lm-2 sets it: after BOS it expects "I" (0.17), "That", "Yeah", "Hey".

## On the phone

Pixel 10 Pro Fold (Tensor G5, 8 cores) with lm-2, measured over adb (see the root CLAUDE.md):
- About 30 ms per word while typing (the settings figure: requests that ran 1–4 tokens; the model 29 ms median, word scores 3 ms), against about 5 ms for the model alone on a desktop core. No swipe or autocorrection in a first session went without the scores.
- Loading took 3.6 s in 0.14.0 (model 0.8 s, mapping the dictionary 2.7 s, first run 20 ms) and churned about 640 MB of short-lived Java objects; the main thread once waited 90 ms on a GC. Since the `Bpe` change about 1.05 s (0.65, 0.37, 0.015).
- `LmBench` (`adb shell setprop log.tag.Butterfly VERBOSE`; runs before each load, about 40 s, on a fixed sentence): one more token takes 14.5 ms back to back on one thread. With 400 ms idle before each step, as between words, it takes 28–35 ms whatever the threads (1–4), nice (0 or 10) or an ADPF hint session (28 vs 35 ms on one thread, one run each): the clocks come down between words. Two threads stay (better at reading many tokens at once).
- Where a step goes (ONNX Runtime's profiler, one thread): 14.2 ms in kernels, of which MatMulNBits 9.3 ms (8-bit weights, about 134 MB read per token: memory-bound), the KV cache's Concat 1 ms, the rest small ops; about 7 ms outside kernels with profiling on. Fewer bytes (4-bit weights) is the lever, at the accuracy cost measured below.
- NPU (Tensor TPU): only through LiteRT with a model compiled ahead of time by the Google Tensor SDK (beta in Dec 2026; on-device compilation is refused for third-party apps, LiteRT issue 11251), so the model would need converting to LiteRT and compiling per chip, and only Gemma builds are reported running. Not tried: one-token steps are memory-bound and already well under the time between words. Worth a look only for a bigger model.
- Native heap 25 → 254 MB once loaded, as on desktop; the process was about 390 MB PSS with settings open.
- `adb shell setprop log.tag.Butterfly DEBUG` (until reboot) logs each request (tokens, tokens run, model ms, word scores ms) and whether a swipe or autocorrection found the scores ready (`Lm.debug`; counts and times, never text). The load time's split (model, word mapping, first run) is always logged.

## Fine-tuning (lm-2)

Tools and data are in `tools/CLAUDE.md`. Every example is BOS + one message + EOS, as the keyboard reads a field. Measured with `train_lm.py`'s eval (top-3 among one-token dictionary words, BST = Blended Skill Talk, held out, never trained on; SODA's test split is in-domain) and with the Kotlin tests through an exported package.
- What moves: a message's first word (BST top-3 0.6% → 31%: the stock model never guessed "I"), after punctuation (32 → 35), after a word (43 → 45.5). All of it within the first 7–15M tokens. After that BST stays flat (its loss creeps up: 3.74 at 28M → 3.78 at 150M) while SODA keeps improving: more training only fits the training data's style.
- Learning rate: 5e-5 and 1e-4 beat 3e-4 and 1e-3 on BST loss (3.69, 3.72, 3.78, 3.89 after 7M tokens); top-3 is about the same. Full fine-tune, AdamW, cosine.
- Mix (token shares): lm-2 is soda 0.35, wildchat 0.32, fineweb 0.23, taskmaster 0.05, hh 0.03, oasst2 0.02, lr 5e-5, the checkpoint at 27M tokens of a 150M run. More SODA (0.6, FineWeb 0.1) gave slightly better simulated phrases but lost "I'll ask Claude" to "clause" (`LanguageModelTest`): newer words come from WildChat and FineWeb. More WildChat (0.4) was the same as 0.25.
- Candidates were all within noise of each other on the swipe tests (1229 simulated words, 156 recordings: 0.1 and 0.6 points per word); lm-2 was picked for the best BST harness score (45.5 vs 44.7–45.1). Simulated phrases with lm-1 → lm-2: two thumbs split 97.0 → 97.6%, one finger full 93.7 → 95.6%, one row split 88.3 → 90.6%, one row full 84.7 → 89.0%; recordings 84.6 → 85.3%. Harness (`onnx_eval.py`): BST top-3 42.3 → 45.5, SODA 58.1 → 69.4; speed unchanged.
- SODA is GPT-written dialogue, so some of its habits show: "Hey, are you" → "okay" 0.44.
- `TuneLmTest` with lm-2 has the same shape as with lm-1: λ 0.9–0.95 and prior weight 1.4 score a point or two higher on these everyday phrases; kept 0.8 and 1.1 for rarer words.

## Measured with lm-1 (stock SmolLM2-135M, 8-bit)

- Collection phrases, simulated, top-1 without → with the words before (`DecoderAccuracyTest.withContext`): two thumbs split 92.6 → 97.0%, one finger full 86.7 → 93.7%, one row split 76.6 → 88.3%, one row full 65.2 → 84.7%. Some breakage from web-text taste: "The [kids]" → "Kurds", "the [tickets]" → "Vickers".
- Collected recordings (`RecordedSwipesTest.recordedSwipesWithContext`): 78.8 → 84.6% top-1.
