# lm: the on-device language model

Optional (issue #17). Kotlin (tokenizer, word scores) plus a small C runtime (`app/src/main/cpp`) through JNI, no Android dependencies, so it runs in plain JVM tests with the runtime built for the desktop. The keyboard side (installing, the background thread, the cache of results) is `ime/Lm.kt`.

## Files

- `Bpe.kt`: SmolLM2's tokenizer (byte-level BPE, GPT-2 pattern; ASCII digits split one by one first; Unicode digits are not, checked against `tokenizers`). `BpeTest` has golden ids from the Python tokenizer: regenerate them with `tokenizers` if the model changes. The pattern spells out Unicode White_Space instead of using `Pattern.UNICODE_CHARACTER_CLASS`: Android's `Pattern` throws "Unsupported flags" for it (JVM tests passed, the phone showed "Couldn't load: l4.a", a `NoClassDefFoundError` for the shrunk `Bpe`). Android's regex is ICU, so JVM tests don't catch such differences; `BpePatternTest` checks the flags. Merges are an open-addressing table of primitive longs, and a plain word (letters after at most one space) skips the regex: mapping the dictionary at load took 2.7 s on the phone with boxed `HashMap<Long, Int>` lookups and the regex, now under 0.4 s. `BpeWordsTest` checks every dictionary spelling against plain BPE.
- `LanguageModel.kt`: runs `model.bin` through the runtime and returns the next token's log-softmax. The runtime keeps the keys and values of the last call; `next` reuses the longest common token prefix, so typing one more word runs only its tokens. Not thread-safe; `Lm` calls it from one thread.
- `NativeLm.kt`: the JNI functions (`lm_jni.c`). Loads `libbutterflylm.so`, or in unit tests a copy of the desktop build named by `-Dlm.native` (see `app/src/test/CLAUDE.md`).
- `WordScores.kt`: next-token log-probabilities to P(word | text) for every lexicon entry, and from that the decoders' priors. It takes `exp` once per token it reads (about 32,000, the word-starting ones), not once per spelling.
- `app/src/main/cpp/`: `lm.c` (the runtime; its header comment documents the file format), `lm_dot.c` (the ARM dot-product kernel), `lm_jni.c`, `CMakeLists.txt` (arm64 only, `-O2 -ffp-contract=off`, 16 KB pages).

## The runtime

ONNX Runtime ran lm-1 and lm-2 until 0.16. It was 36 MB of the 39.7 MB APK, prepacked the weights into another 120 MB of heap, and kept a thread pool. The replacement is about 600 lines of C for this one model design (a Llama-style decoder; sizes come from the file's header), and the APK is 3.2 MB.
- Weights: every matrix (the token table too) is int8 in blocks of 32 along a row, with an fp16 scale per block, as `build_lm.py` writes them; the file is `mmap`ed, so its pages are the page cache's, not the heap's. Scales are converted to float at load (one float per 32 weights). Vectors (norms) are f32.
- Products: the input of each matrix product is quantized per block of 32 (scale max / 127), each block's dot product is an integer, and the blocks are scaled and added in floats. The ARM kernel (`lm_dot.c`, four rows at a time with `SDOT`) and the plain C kernel add in the same order, and the build turns off fused multiply-add (`-ffp-contract=off`), so both give the same bits: the unit tests' desktop build gives what the phone gives. `tools/lm/check_arm.sh` checks it under qemu (an emulated Cortex-A53 picks the plain kernel, a Neoverse-N1 the dot-product one; same checksum as the desktop).
- Kernel choice at load: `SDOT` when `getauxval(AT_HWCAP)` has `HWCAP_ASIMDDP` (the ARMv8.2 dot product: Cortex-A55/A75 and later, phones from about 2018 on), else the plain kernel. `lm_set_kernel` (`NativeLm.setKernel`) forces one, for `LmBench`.
- One thread. Up to 64 tokens run together, each block of four weight rows read once for all of them (a field opened on existing text, or a pasted word). The key/value cache is float32, grows as needed, up to 4,096 positions (the keyboard sends at most 400 characters).
- lm-2 through the runtime, against PyTorch (bf16 on the GPU): next-word eval mean BST top-3 37.1 vs 37.3; the swipe tests as with ONNX Runtime or a little better (simulated phrases 97.9 / 96.0 / 91.0 / 89.8%, recordings 85.9%). On the desktop the plain kernel took 29 ms a token for lm-2 (only what the compiler vectorizes; ONNX Runtime has AVX2 kernels and took 5): the desktop build is for tests.
- arm64 only (`abiFilters`), like the APK before.
- 8 bits, not 4: with lm-1 on ONNX Runtime, the next-word harness (BST top-3) gave fp32 42.5, 8-bit weights 42.3, 4-bit body with an 8-bit output layer 40.8 (HQQ 41.1), int8 dynamic quantization 38.4.

## How words are scored

- A word's spellings: its display form, lowercase and capitalized ("claude", "Claude"), each with a leading space (after a space) or bare (at the start of a line). Every spelling that is one token adds that token's probability.
- A word with no one-token spelling gets its first token's probability times its share of that token among the dictionary words that start with it (by frequency): " chat" is mostly "chat", a little "chatgpt". A lone space token (" icing" is " " + "icing") is skipped: it mostly starts numbers (digits are split off, so " 4th" is " " + "4" + "th") and after "Happy" it had 10% of the mass, which went to "icing" and "iced". 44 rare words have no usable spelling; they keep their frequency (`known`).
- Probabilities are divided by the mass of word-starting tokens, so punctuation the model also expects doesn't lower every word alike (normalizing over the whole vocabulary would make priors depend on how likely a comma is).
- Prior = ln(λ·P·1e9 + (1 − λ)·frequency per billion), λ = `LAMBDA` 0.8: the same scale as `Lexicon.Entry.basePrior`, so the decoders' weights still fit. `TuneLmTest` (with `-Dtune=true`) grid-searches λ and the decoder's prior weight: 0.9 and 0.95 were a point better on the phrases and recordings, but those are all everyday words; 0.8 keeps rarer words reachable. A higher prior weight helped there too, with and without the model, but it costs the uniform top-10k words, so it stayed 1.1.

## The model package

- `butterfly-lm-3.zip`, release `lm-3` (not marked latest; the app's own releases are `v*`). ⟪TBD size, params, shape⟫, distilled from lm-2 (below), `starts_text=true`. The checksum, size and URL are in `app/build.gradle.kts`; `Lm.KNOWN` takes them from there.
- lm-1 (stock SmolLM2-135M, 160 MB) and lm-2 (SmolLM2-135M fine-tuned for messages, 168 MB) were ONNX packages. 0.16 can't run them: `Lm` deletes an installed one and settings ask for lm-3 (`Lm.outdated`). A package needs a new name whenever the app stops reading the old one.
- The stock model knows web pages, not messages: after BOS alone it expects "Chapter", "Bob", and "Let me" is followed by "start" before "know". So the keyboard doesn't ask a model for a field's first word unless it says it was trained on messages (`LanguageModel.startsText`, `starts_text` in `lm.properties`, false unless `build_lm.py --starts-text`). lm-2 and lm-3 set it: after BOS they expect "I", "That", "Yeah", "Hey".

## Distillation (lm-3)

⟪TBD⟫

## On the phone

⟪TBD lm-3 on the phone: untested⟫

Pixel 10 Pro Fold (Tensor G5, 8 cores) with lm-2 on ONNX Runtime (0.14–0.15), measured over adb (see the root CLAUDE.md):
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
- Candidates were all within noise of each other on the swipe tests (1229 simulated words, 156 recordings: 0.1 and 0.6 points per word); lm-2 was picked for the best BST harness score (45.5 vs 44.7–45.1). Simulated phrases with lm-1 → lm-2: two thumbs split 97.0 → 97.6%, one finger full 93.7 → 95.6%, one row split 88.3 → 90.6%, one row full 84.7 → 89.0%; recordings 84.6 → 85.3%. Harness (`onnx_eval.py`, since removed): BST top-3 42.3 → 45.5, SODA 58.1 → 69.4; speed unchanged.
- SODA is GPT-written dialogue, so some of its habits show: "Hey, are you" → "okay" 0.44.
- `TuneLmTest` with lm-2 has the same shape as with lm-1: λ 0.9–0.95 and prior weight 1.4 score a point or two higher on these everyday phrases; kept 0.8 and 1.1 for rarer words.

## Measured with lm-1 (stock SmolLM2-135M, 8-bit)

- Collection phrases, simulated, top-1 without → with the words before (`DecoderAccuracyTest.withContext`): two thumbs split 92.6 → 97.0%, one finger full 86.7 → 93.7%, one row split 76.6 → 88.3%, one row full 65.2 → 84.7%. Some breakage from web-text taste: "The [kids]" → "Kurds", "the [tickets]" → "Vickers".
- Collected recordings (`RecordedSwipesTest.recordedSwipesWithContext`): 78.8 → 84.6% top-1.
