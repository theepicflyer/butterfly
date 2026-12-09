<div align="center">

<img src="docs/icon.svg" width="88" alt="">

# Butterfly

**A swipe keyboard for foldables that you type on with both thumbs.**

It splits in two when the phone is open, turns back into a full keyboard when it's closed, and shrinks to a single row when you want the screen back.

[![Latest release](https://img.shields.io/github/v/release/theepicflyer/butterfly?style=flat-square&color=445e91)](https://github.com/theepicflyer/butterfly/releases/latest)
[![CI](https://img.shields.io/github/actions/workflow/status/theepicflyer/butterfly/build.yml?branch=main&style=flat-square&label=CI)](https://github.com/theepicflyer/butterfly/actions/workflows/build.yml)
[![Android 10+](https://img.shields.io/badge/Android-10%2B-3ddc84?style=flat-square&logo=android&logoColor=white)](#install)
[![License: Apache 2.0](https://img.shields.io/github/license/theepicflyer/butterfly?style=flat-square)](LICENSE)

<img src="docs/promo.gif" width="640" alt="Butterfly on a foldable: one finger swipes on the folded phone, the phone unfolds, the keyboard splits and two thumbs swipe at once, then the letters slide into one row">

**[Download the APK](https://github.com/theepicflyer/butterfly/releases/latest)** · [Video in full quality](docs/promo.mp4)

</div>

## Features

- **Two thumbs at once.** Unfolded, the keyboard splits to the edges of the screen, away from the hinge. Each thumb swipes the letters on its own half, both at the same time, and Butterfly works out the word from the two paths and their timing. "from" and "form" use the same keys; the order your thumbs reach them tells them apart.
- **A full keyboard when folded.** Close the phone and you get a regular keyboard you can swipe with one finger. Butterfly was built for the Pixel 10 Pro Fold.
- **One row when you need the screen.** Tap the arrows in the suggestion bar and the letters slide into a single row. The keyboard is a third shorter, and you can still swipe and tap.
- **Feel the swipe.** Each key your thumb crosses gives a soft tick, and corners give a firmer one.
- **Suggestions that learn.** You get next-word suggestions and corrections, and backspace undoes an autocorrect. Words you type twice are learned. An optional language model runs on the phone and reads the text before the cursor to pick the word you meant: "ask Claude", "this clause".
- **Hold and slide.** Hold a key for symbols and accents, slide along the space bar to move the cursor, slide left from backspace to delete whole words, and hold comma for emoji.

<table>
  <tr>
    <td><img src="docs/keyboard-unfolded.png" alt="Split keyboard with a two-thumb swipe in progress"></td>
    <td><img src="docs/keyboard-onerow-unfolded.png" alt="One-row letters"></td>
  </tr>
  <tr>
    <td><img src="docs/keyboard-popup.png" alt="Holding a key for its symbol and accents"></td>
    <td><img src="docs/emoji-unfolded.png" alt="Emoji panel"></td>
  </tr>
</table>

## Install

1. Download `butterfly-<version>.apk` from the [latest release](https://github.com/theepicflyer/butterfly/releases/latest) and open it on your phone.
2. Open **Butterfly**, tap **Turn on**, then **Switch**.
3. Watch the short intro, then try it in the test box on the same screen.

New versions install over old ones. For the language model, go to **Language model** in settings: **Download** fetches the 168 MB file in your browser, and **Import** loads it.

Butterfly only types English. It has no voice typing, clipboard or GIFs; long-press the space bar to switch to another keyboard for those.

## Privacy

- Butterfly has no internet permission, so it can't send anything anywhere. The only permission it asks for is vibration.
- On the phone it stores the words and word pairs it learns from you, your recent emoji and your settings.
- Swipes are saved only while "Record swipes" is on (it's off by default, and a red dot shows while it records) or on the "Collect test swipes" screen. Both exist to tune the decoder, and the files leave the phone only when you export them yourself.
- In password and incognito fields the keyboard turns dark gray and shows a lock or incognito icon. Nothing typed there is learned or recorded.
- The language model runs offline. It reads up to 400 characters before the cursor, keeps them in memory only, and forgets them when the keyboard closes. It never reads fields that get no suggestions, such as passwords and addresses. Butterfly checks the downloaded model's SHA-256 before installing it.

<img src="docs/keyboard-incognito.png" alt="The keyboard in an incognito field">

## How it's built

Butterfly is written in Kotlin. The keyboard is drawn with plain Android Views in your Material You colors, and the settings screen uses Jetpack Compose with Material 3. Swipes go through Butterfly's own decoder. It compares each stroke with the path through a word's keys (dynamic time warping), decides which thumb typed which letter, and weighs the result against how common the word is, using a 59,000-word dictionary built from [wordfreq](https://github.com/rspeer/wordfreq). The optional language model is [SmolLM2 135M](https://huggingface.co/HuggingFaceTB/SmolLM2-135M), fine-tuned on messages, quantized to 8 bits and run with [ONNX Runtime](https://onnxruntime.ai).

Robolectric tests drive the real keyboard with multi-touch events. They check decoder accuracy on simulated and recorded swipes, and they render the screenshots and the video above (`tools/make_promo.sh`).

```
./gradlew testDebugUnitTest   # tests
./gradlew assembleRelease     # app/build/outputs/apk/release/app-release.apk
```

You need JDK 17+ and the Android SDK (platform 36).

## License and credits

Butterfly is licensed under the [Apache License 2.0](LICENSE). The data and assets it bundles keep their own licenses, listed in [NOTICE](NOTICE):

- Word list from [wordfreq](https://github.com/rspeer/wordfreq) by Robyn Speer (CC BY-SA 4.0, so `words_en.txt` is too), with case and newer words counted in [WildChat-4.8M](https://huggingface.co/datasets/allenai/WildChat-4.8M) (Ai2, ODC-BY) and [FineWeb](https://huggingface.co/datasets/HuggingFaceFW/fineweb) (Hugging Face, ODC-BY).
- Key labels in [Google Sans Flex](https://github.com/googlefonts/googlesans-flex) (SIL Open Font License) and icons from [Material Symbols Rounded](https://github.com/google/material-design-icons) (Apache 2.0).
- Emoji list from Unicode's `emoji-test.txt` (Unicode License v3).
- Next-word pairs from Peter Norvig's counts of the Google Web Trillion Word Corpus, as packaged in [wordsegment](https://github.com/grantjenks/python-wordsegment) (Apache 2.0).
- [ONNX Runtime](https://github.com/microsoft/onnxruntime) (MIT).
- The language model (downloaded separately, not in the APK) is [SmolLM2-135M](https://huggingface.co/HuggingFaceTB/SmolLM2-135M) by Hugging Face (Apache 2.0), fine-tuned on [WildChat-4.8M](https://huggingface.co/datasets/allenai/WildChat-4.8M) (Ai2, ODC-BY), [SODA](https://huggingface.co/datasets/allenai/soda) (Ai2, CC BY 4.0), [FineWeb](https://huggingface.co/datasets/HuggingFaceFW/fineweb) (Hugging Face, ODC-BY), [Taskmaster](https://github.com/google-research-datasets/Taskmaster) (Google, CC BY 4.0), [hh-rlhf](https://huggingface.co/datasets/Anthropic/hh-rlhf) (Anthropic, MIT) and [oasst2](https://huggingface.co/datasets/OpenAssistant/oasst2) (OpenAssistant, Apache 2.0).

Inspired by KeyMonk (two-thumb swiping) and Minuum (one-row letters).
