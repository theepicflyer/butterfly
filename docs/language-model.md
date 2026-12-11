# Butterfly's language model

Butterfly can use a small language model to rank the words a swipe might be, and to suggest the next word. This page explains where the model comes from, what it was trained on, how it was tested, and whose work it builds on.

The model is optional and is not in the app. You download the package (`butterfly-lm-3.zip`, a release of this repository) in your browser and import it in settings, and Butterfly checks its SHA-256. The app has no internet permission. The model runs on the phone, only scores words (it never writes text), and was never trained on anyone's typing in Butterfly.

## Where it comes from

1. **[SmolLM2-135M](https://huggingface.co/HuggingFaceTB/SmolLM2-135M)** by Hugging Face (Apache License 2.0): a 135 million parameter model pretrained on web text, code and math. This was the first package, lm-1.
2. **lm-2**: SmolLM2-135M fine-tuned on 27 million tokens of short messages (sources below), so that it predicts what people type rather than web pages. For example, it learned to guess a message's first word: "I", "Hey", "Yeah". The training was a full fine-tune with AdamW, learning rate 5e-5, on a cosine schedule (`tools/lm/train_lm.py`).
3. **lm-3** (the current package): a new 44 million parameter model trained to predict what lm-2 predicts. This is called knowledge distillation (`tools/lm/distill_lm.py`).
   - At every position, its loss is 0.9 × cross-entropy against lm-2's whole next-token distribution, plus 0.1 × cross-entropy against the actual next token.
   - lm-2 runs in the same training loop, so its predictions are fresh for every batch.
   - The data is 2 billion tokens drawn from the same sources as lm-2's. The smaller sources repeat many times.
   - The model is a Llama-style decoder (RMSNorm, rotary positions, grouped-query attention, SwiGLU) with 16 layers of width 384, 6 attention heads sharing 2 key/value heads, and a feed-forward width of 1,024. It shares one token table between input and output, and it uses SmolLM2's tokenizer.
   - Its token table started as lm-2's, projected onto its top principal components.
   - Three sizes trained side by side on the same batches: 25M, 44M and 70M parameters.
     - The 70M model scored the same as the 44M one after 62 million tokens and was dropped.
     - The 25M model stayed about a point behind lm-2 on the swipe tests from 190 million tokens on, while the 44M model kept closing in. The 25M model stopped at 585 million tokens, and the 44M one went on alone.

All of this was trained on one desktop GPU (AMD Radeon RX 9070 XT). lm-3's distillation took about 11 hours, after an hour of pilot runs. The released model is the run's last checkpoint, not the one that happened to score best on the tests below.

## Training data

Only text with a clear license that allows this use:

| Source | By | License | What is used | Share of tokens (lm-2 / lm-3) |
|---|---|---|---|---|
| [SODA](https://huggingface.co/datasets/allenai/soda) | Ai2 | CC BY 4.0 | every turn of its dialogues | 35% / 37% |
| [WildChat-4.8M](https://huggingface.co/datasets/allenai/WildChat-4.8M) | Ai2 | ODC-BY 1.0 | English messages people sent to a chatbot, not flagged toxic, no code; never the chatbot's replies | 32% / 30% |
| [FineWeb](https://huggingface.co/datasets/HuggingFaceFW/fineweb) | Hugging Face | ODC-BY 1.0, and [Common Crawl's Terms of Use](https://commoncrawl.org/terms-of-use) | the start of each web page, to keep general English | 23% / 27% |
| [Taskmaster-1/2/3](https://github.com/google-research-datasets/Taskmaster) | Google | CC BY 4.0 | the user's turns (and both sides of TM-1's self-dialogs, which one person wrote) | 5% / 3% |
| [hh-rlhf](https://huggingface.co/datasets/Anthropic/hh-rlhf) | Anthropic | MIT | the human turns of the helpful-* sets | 3% / 2% |
| [oasst2](https://huggingface.co/datasets/OpenAssistant/oasst2) | OpenAssistant | Apache 2.0 | English prompter messages | 2% / 1% |

- Each example is one message, as the keyboard sees a text field. Each source is deduplicated, and texts that appear in the test sets are removed. `tools/lm/prep_data.py` does all of this.
- SODA's dialogues are machine-written: its authors generated them with InstructGPT from commonsense prompts. That shows in some habits, such as "Hey, are you" → "okay".
- No Reddit or other text of unclear license, and nothing typed in Butterfly.
- The package contains none of this text, only the model's weights and SmolLM2's tokenizer.

## How it was tested

- **Next word**: top-3 accuracy among one-token dictionary words, measured after a word, after punctuation, and for a message's first word. The test sets are [Blended Skill Talk](https://huggingface.co/datasets/ParlAI/blended_skill_talk) (people chatting, by Meta AI, never trained on) and SODA's test split.
- **Simulated swipes**: 1,229 words from 161 phrases, swiped by a simulator on four layouts (two thumbs split, one finger, and one row of each), with and without the words before them.
- **Real swipes**: 556 swipes recorded by the developer on Butterfly's collection screen, each labeled with the word meant.
  - The phrases were written before the training data was chosen. 21 of the 161 happen to occur word for word in the training data, mostly in SODA.
  - Leaving those 21 out changes the scores by 0.1–0.3 points.
- The model is stored in 8 bits and tested as the app runs it: through the app's C runtime, from the same package.

| | lm-2 | lm-3 |
|---|---|---|
| Parameters | 135M | 44M |
| Package | 168 MB | 45 MB |
| Next word, Blended Skill Talk, top-3 (mean of the three) | 37.1% | 36.4% |
| Real swipes, top-1 | 83.1% | 82.9% |
| Simulated, two thumbs split / one finger / one row split / one row | 97.9 / 96.0 / 91.0 / 89.8% | 97.8 / 95.8 / 90.5 / 89.8% |
| Time per token, one desktop core (plain C) | 29 ms | 13.5 ms |

On swipes, lm-3 is within half a point of lm-2: one of the 556 real swipes, and up to six of the 1,229 simulated words. Without a model, Butterfly ranks words by frequency alone: 75.4% on the real swipes, and 92.8 / 87.2 / 76.4 / 66.6% on the simulated ones.

## On the phone

The app runs the model with its own few hundred lines of C (`app/src/main/cpp`), not a general inference library.
- Weights are 8-bit integers in blocks of 32, each block with its own scale. The file is memory-mapped.
- On phones with the ARMv8.2 dot product instruction (about 2018 on), the runtime uses it. On older arm64 phones it falls back to plain C, which gives exactly the same results.
- Dropping ONNX Runtime took the APK from 39.7 MB to 3.2 MB.
- The weights the phone reads for each token went from about 140 MB (lm-2) to 47 MB. Speed and battery on a phone haven't been measured yet for lm-3.

## Reproducing it

The scripts are in [`tools/lm`](../tools/lm), and [`tools/CLAUDE.md`](../tools/CLAUDE.md) documents each one:
- `prep_data.py`: data
- `train_lm.py`: lm-2
- `distill_lm.py`: lm-3
- `build_lm.py`: the package
- `bin_eval.py`: the next-word test through the runtime

The swipe tests are `DecoderAccuracyTest` and `RecordedSwipesTest` in `app/src/test`.

## Credits and licenses

The package is under the Apache License 2.0, SmolLM2's license, and carries it as `LICENSE.txt`. Its `README.txt` credits the data.

Thanks to:
- Hugging Face, for SmolLM2 and FineWeb.
- Ai2, for SODA and WildChat, and the people whose chats WildChat collected.
- Google, for Taskmaster.
- Anthropic, for hh-rlhf.
- OpenAssistant and its volunteers, for oasst2.
- Common Crawl, whose crawl FineWeb is built on.
- Meta AI, for Blended Skill Talk, used only for testing.
