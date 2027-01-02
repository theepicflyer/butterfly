<div align="center">

<img src="docs/icon.svg" width="88" alt="">

# Butterfly

**A swipe keyboard for foldables that you type on with both thumbs.**

[![Latest release](https://img.shields.io/github/v/release/theepicflyer/butterfly?style=flat-square&color=445e91)](https://github.com/theepicflyer/butterfly/releases/latest)
[![CI](https://img.shields.io/github/actions/workflow/status/theepicflyer/butterfly/build.yml?branch=main&style=flat-square&label=CI)](https://github.com/theepicflyer/butterfly/actions/workflows/build.yml)
[![Android 10+](https://img.shields.io/badge/Android-10%2B-3ddc84?style=flat-square&logo=android&logoColor=white)](#install)
[![License: Apache 2.0](https://img.shields.io/github/license/theepicflyer/butterfly?style=flat-square)](LICENSE)

<img src="docs/promo.gif" width="640" alt="Butterfly on a foldable: one finger swipes on the folded phone, the phone unfolds, the keyboard splits and two thumbs swipe at once, then the letters slide into one row">

**[Download the APK](https://github.com/theepicflyer/butterfly/releases/latest)** · [Video in full quality](docs/promo.mp4)

</div>

## Features

- Swipe with both thumbs at once, on a keyboard split to the edges of the screen.
- Close the phone and it's a full keyboard you swipe with one finger.
- Shrink the letters to a single row when you need the screen.
- Feel a soft tick for each key your thumb crosses.
- Swipe your own way: it learns where your thumbs actually land.
- Reach past the middle: each half also types the three letters just beyond it.
- Get suggestions that learn your words, plus an optional on-phone language model that picks the word that fits the sentence.
- Hold a key for symbols and accents, or slide along the space bar to move the cursor.
- Get a number pad in fields that ask for a number, phone number or date.
- Paste what you just copied, or fill in a login from your password manager, straight from the suggestion bar.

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

1. Download the APK from the [latest release](https://github.com/theepicflyer/butterfly/releases/latest) and open it on your phone.
2. Open **Butterfly**, tap **Turn on**, then **Switch**.
3. Watch the short intro and try it out.

Butterfly is built for the Pixel 10 Pro Fold and types English only. Add the language model from **Language model** in settings.

## Privacy

- Butterfly has no internet permission; the only one it asks for is vibration.
- Learned words, where your thumbs land, recent emoji and settings stay on the phone and in your own Google backup, if you have that on.
- Swipe recording is off by default, and recordings leave the phone only if you export them.
- Nothing typed in password or incognito fields is learned or recorded.
- The language model runs offline and forgets your text when the keyboard closes.

## How it's built

Butterfly is written in Kotlin, with plain Android Views for the keyboard and Jetpack Compose for settings. Swipes go through its own decoder, which matches each thumb's path against a 59,000-word dictionary from [wordfreq](https://github.com/rspeer/wordfreq). The language model is a small model [distilled](docs/language-model.md) from [SmolLM2 135M](https://huggingface.co/HuggingFaceTB/SmolLM2-135M) fine-tuned on messages, and runs on Butterfly's own few hundred lines of C. Robolectric tests drive the real keyboard and render the screenshots and video above (`tools/make_promo.sh`).

```
./gradlew testDebugUnitTest   # tests, needs JDK 17+, Android SDK platform 36, the NDK and a C compiler
./gradlew assembleRelease     # app/build/outputs/apk/release/app-release.apk
```

## License and credits

Butterfly is licensed under the [Apache License 2.0](LICENSE). It bundles the [wordfreq](https://github.com/rspeer/wordfreq) word list by Robyn Speer (CC BY-SA 4.0), [Google Sans Flex](https://github.com/googlefonts/googlesans-flex), [Material Symbols](https://github.com/google/material-design-icons), Unicode emoji data and word pairs from [wordsegment](https://github.com/grantjenks/python-wordsegment). The optional language model builds on [SmolLM2](https://huggingface.co/HuggingFaceTB/SmolLM2-135M) by Hugging Face (Apache 2.0) and was trained on openly licensed text from Ai2, Hugging Face, Google, Anthropic and OpenAssistant: [how it was made](docs/language-model.md). [NOTICE](NOTICE) lists all licenses.

Inspired by KeyMonk (two-thumb swiping) and Minuum (one-row letters).
