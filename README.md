# Butterfly

A two-thumb swipe keyboard for Android foldables, built for the Pixel 10 Pro Fold and inspired by KeyMonk.

When the phone is unfolded, the keyboard splits into two halves at the screen edges, with the gap over the hinge. Your left thumb swipes the left half and your right thumb swipes the right half, both at the same time. When folded, it is a normal full keyboard that you can swipe with one finger.

To give the app more of the screen, the letters can collapse into a single row (inspired by Minuum), folded or unfolded. Swiping and tapping still work.

![Unfolded: split layout with a two-thumb swipe in progress](docs/keyboard-unfolded.png)

![Folded: full layout](docs/keyboard-folded.png)

## Install

1. Download `butterfly-<version>.apk` from the latest release (**Releases** on the repo page) and open it on the phone. Allow installs from that app if Android asks. Builds of open pull requests are under the **Actions** tab (artifact `butterfly-apk`).
2. Open **Butterfly** from the app drawer.
3. Tap **Turn on**, enable Butterfly, then come back and tap **Switch**. The card goes away once Butterfly is your keyboard.
4. Watch the short animated intro to two-thumb swiping (it moves to **How to swipe** at the bottom once dismissed), and try it in the test box on the same screen.

Every build is signed with the same key (`keystore/debug.keystore`), so a newer APK installs over an older one.

A release is published automatically when a change that bumps `versionName` in `app/build.gradle.kts` lands on `main`.

## How two-thumb swiping works

- Each thumb traces only the letters on its own half, in order. For "the": the left thumb lands on T, the right thumb taps H, then the left thumb slides to E.
- The order in which the thumbs reach their letters decides how the two halves interleave. "from" and "form" use the same keys per thumb; only the timing differs, and the keyboard tells them apart.
- The word ends when both thumbs are off the screen. A space is added automatically.
- A thumb can rest on a key while the other works, which also types a repeated letter ("people": the left thumb holds E).
- Taps still work for typing letter by letter, with autocorrect. A corrected word flashes briefly, as in Gboard (the app's text box draws this, so some apps may not). Backspace right after an autocorrection undoes it.
- Backspace right after a swipe deletes the whole word.
- You can feel a swipe as it moves: a soft tick for each key your thumb passes (quicker when you move faster), a firmer tick where the path bends and a click where it turns back. Turn off "Feel the swipe" in settings to stop it.
- To fix a word, put the cursor at its end or backspace into it: it becomes the word being typed again, with suggestions, and letters you add join it, so autocorrect looks at the whole word. A word you only backspace onto is left as it is.
- After a swipe, the suggestion bar shows the other likely words (not the one already typed); tap one to swap it in. Long-press a suggestion to stop it from appearing. When split, suggestions sit above the two halves, not over the middle where thumbs can't reach.
- Once a word is finished (with a space, or by tapping a suggestion), the bar suggests the next word; tap one to add it, and the bar suggests the one after that. Word pairs you type are learned and move up quickly. With the [language model](#language-model) installed, suggestions follow everything before the cursor, also after a period. Without it they come from built-in word pairs: only the one word before counts, they lean formal until it learns yours, and there is nothing after "it's" or "I'll" or at the start of a sentence. Nothing is suggested in address fields.
- Hold a key for the symbol in its corner (digits on the top row, `@#$_&-+()` and `*"':;!?` below) and accented letters; slide to pick. Hold period for more punctuation, and symbol keys for their variants (½, €, ±, «…). Right after a swiped or picked word, a digit or symbol gets a space before it ("hello 5"); punctuation that ends a word (`. , ! ? ; : ) ' " - /` and similar) doesn't.
- Slide left from backspace to select whole words (about one key width per word); lift to delete them. Backspace deletes when you lift (or once held), so sliding left and back deletes nothing. Slides on space and backspace cover the same distance folded and split.
- Hold comma for emoji (recently used first). Turn on "Emoji key" in settings for a dedicated emoji key instead; holding comma then opens settings.
- Slide along the space bar to move the cursor. Long-press space to switch keyboards. The gear in the suggestion bar opens settings.
- The enter key shows what the app's field will do: search, send, go/next, previous or done. Otherwise it is a plain enter arrow.
- In password fields, and in fields an app marks as incognito (such as a browser's incognito tab), the keyboard turns dark gray and shows a lock or incognito icon. Nothing typed there is learned or recorded, and emoji used there are not added to recents.

![Incognito field](docs/keyboard-incognito.png)

Left half: `q w e r t / a s d f g / z x c v`. Right half: `y u i o p / h j k l / b n m`. Rows are staggered as on a regular keyboard: A and H three quarters of a key in, Z behind a wide shift key, and B N M next to an equally wide backspace (turn off "Stagger split rows" to line them up). ?123 and enter are the same width, and so are the two space bars. The halves sit a little in from the screen edges ("Split edge margin"). Apostrophe is on the symbols page and on hold-period; turn on "Apostrophe key" for one next to L (the H row then steps in only half a key).

![Unfolded with the apostrophe key](docs/keyboard-apostrophe.png)

## One-row letters

Tap the arrows at the right end of the suggestion bar to put all the letters in one row, and again to bring the rows back; the keys slide into place. The keyboard is then about two thirds as tall. It stays the way you left it, folded and unfolded. "One-row height" sets how tall the row is (165% of a key row by default); the letters' up-and-down offset grows with it. Unfolded, the letters sit a little further in from the screen edges.

![Folded, one row](docs/keyboard-onerow-folded.png)

![Unfolded, one row with two thumbs](docs/keyboard-onerow-unfolded.png)

- The row is QWERTY squashed flat: each column of the keyboard (`q a z`, `w s x`, `e d c`, …) becomes a group of letters, top-row letter first, so every letter stays about where your thumb expects it left to right. Letters sit slightly higher or lower to show their usual row, but only left-right position counts. The row is a bit taller than a normal key row. Unfolded, the row is cut between `g` and `b`, so each thumb has the same letters as on the split layout.
- Swipe along the row as usual, with one finger or two thumbs. Only left-right movement counts; drifting up or down doesn't matter. Where the path turns and ends says the most; letters passed on a straight run are mostly left to the dictionary.
- Taps are corrected more boldly than on the full layout: a tap that hits the letter next door and spells another real word ("oh" for "on") is fixed when the intended word is clearly more likely. Backspace right after undoes it, as usual.
- Only the letters change. The bottom row is the same as with all rows: space bars, comma and period in the same places and sizes. Shift and backspace sit next to ?123 and enter, which give them half their width; turn on "Shift and delete in the bar" to put them at the two ends of the suggestion bar instead and keep ?123 and enter full width.
- ?123 opens the symbols at full size, and ABC brings the row back, both with the same sliding animation. Emoji open at full size too.
- Holding a letter types just the letter: no symbols or accents (there is no room for their hints). Digits and symbols are on ?123.
- One row is less accurate than the full layout, since letters are packed closer and only one direction carries information (see the table below), so check the suggestion bar more often.

## Settings

Split mode (auto when the screen is at least 600 dp wide, always, or never), one-row height, key height, split width, split edge margin, staggered or aligned split rows, how long both thumbs may be up mid-word, number row, emoji key (off: hold comma for emoji), apostrophe key (split), shift and delete in the suggestion bar (one row), symbol hints, key popup, long-press delay, auto-capitalization (follows each app's sentence-caps setting; also "i" → "I", and tapped names get their usual capitals: "monday" → "Monday", "iphone" → "iPhone"), double-space period, vibration strength (off, light, medium, strong), feeling the swipe as it moves, a double tick when a swiped word is recognized, swipe trails, autocorrect, next-word suggestions, offensive-word filter, word learning, and the language model (download, import, update, remove). Sliders apply as you drag, so with the keyboard open over the test box you see sizes change live. Words you type twice that aren't in the dictionary are learned; names you capitalize twice stay capitalized.

## Language model

Butterfly can use a small language model that reads the text before the cursor to pick words: which swiped word you meant ("ask Claude", "this clause", "from"/"form"), the order of suggestions and corrections, the next word, and the first word of an empty field. It runs on the phone: [SmolLM2 135M](https://huggingface.co/HuggingFaceTB/SmolLM2-135M), fine-tuned on messages, exported to ONNX with 8-bit weights and run by [ONNX Runtime](https://onnxruntime.ai).

The model (168 MB) isn't in the APK. In settings, under **Language model**, tap **Download**: the browser downloads `butterfly-lm-2.zip` from this repo's `lm-2` release. Then tap **Import…** and pick that file. Butterfly checks its SHA-256 and unpacks it into storage excluded from backups; the download can be deleted afterwards. **Remove** deletes the model. Butterfly itself still has no internet permission. The first package, `butterfly-lm-1.zip` (the stock model), still works; with it installed, settings offer the newer one.

How much it helps, top-1 on the same swipes decoded without the words before them, with the stock model, and with the tuned one:

| | without | stock | tuned |
|---|---|---|---|
| Collection phrases, two thumbs, split (simulated) | 93% | 97% | 98% |
| Collection phrases, one finger, folded (simulated) | 87% | 94% | 96% |
| Collection phrases, one row, two thumbs, split (simulated) | 77% | 88% | 91% |
| Collection phrases, one row, one finger, folded (simulated) | 65% | 85% | 89% |
| Collected recordings (156 real swipes) | 79% | 85% | 86% |

The model's probability of each word after the text is mixed with the word's frequency (80/20), so words it doesn't expect stay reachable. The stock model knows web pages: after "Let me" it expected "tell", and a message's first word was "The", "Chapter" or "How". Fine-tuning on 27 million tokens of messages (chat turns, dialogues, requests, and some web text so it keeps its general English; see [Credits](#license-and-credits)) moved it to "see" and "check", and to "I", "That", "Yeah" for the first word. On held-out chat messages (Blended Skill Talk) the next word is in its top three 45% of the time, up from 42%. Scoring the text after each word takes about 5 ms on a desktop CPU and about 30 ms on a Pixel 10 Pro Fold, where the model loads in about 1 s and takes about 240 MB of memory while loaded. The ONNX Runtime library makes the APK about 40 MB.

## Privacy and swipe recording

Butterfly has no internet permission. It stores only the learned words and word pairs and, if you use them, a swipe recording and collected test swipes. With the language model installed, up to the last 400 characters before the cursor are read on the phone to pick words; they are kept in memory only, and forgotten when the keyboard closes. Fields that get no suggestions (passwords, addresses) aren't read.

"Record swipes" (off by default) shows a red dot on the left of the suggestion bar while it's on, and saves each swiped word to app storage that is excluded from backups: the stroke points, the key positions, the candidates shown, and the outcome (`kept`, `picked` another suggestion, or `deleted` plus the word written instead within 30 s). Nothing else typed is saved, and password, incognito and no-learning fields are never recorded. "Save recording…" exports it as JSON lines. To measure the decoder against a recording:

```
./gradlew :app:testDebugUnitTest --tests '*ReplayTest*' -Dreplay=/path/to/butterfly-swipes.jsonl -i
```

Add `-Dgrid='sigma=0.3;lm=1.2|sigma=0.4'` to compare decoder settings, or `-Dexplain='12:the,tge'` to see why a recorded swipe (line 12, from 0) scored those words as it did.

"Collect test swipes" opens a screen that shows ready-made everyday phrases (`assets/phrases_en.txt`) to swipe one word at a time. Each swipe in that screen's text field is saved as the next word of the phrase (`label`), whatever it was read as, so the file holds nothing you wrote yourself and the labels need no checking. The word to swipe is highlighted and moves on with every swipe, and with every tapped word (short words often get tapped with two thumbs; those aren't saved). When every word has had a swipe, the phone buzzes and the next phrase slides in. Deleting a swiped word steps back one word; "Skip phrase" moves on without finishing. "Save…" exports the file. Collected files go in `app/src/test/recordings/`, where `RecordedSwipesTest` replays them on every test run.

## How the decoder works

Code: `app/src/main/java/io/github/theepicflyer/butterfly/decoder/`.

1. Touches from the first finger down until every finger has been up for a short gap (90 ms by default) form one word. If no finger slid, they were taps.
2. With two or more strokes, every letter of a candidate word is typed by one of the strokes, and each stroke traces its letters in order. A stroke normally types the letters on the half it started on, but a thumb may cross to the other half for a letter its path passes over (small cost per crossed letter). The decoder tries the possible ways to share the letters between strokes and keeps the cheapest. A stroke that rests on a key and then drifts toward the next letter, which the other thumb types, may be read as ending at the rest.
3. Each stroke is compared with the ideal path through its letters' key centers using dynamic time warping. Extra terms check the start and end keys and penalize sharp turns with no key nearby (e.g. retracing E→R→E in "there").
4. That spatial score is combined with how likely the word is: its frequency or, with the [language model](#language-model), mostly its probability after the text before the cursor. The dictionary has about 59,000 English words with frequencies from [wordfreq](https://github.com/rspeer/wordfreq); rare ones are kept only if a spelling dictionary knows them, so web-text junk like "gte" is left out. Words come out in the case they're usually written ("Claude", "iPhone", "Thursday"), and a couple hundred newer ones ("ChatGPT", "AirPods", "pickleball") are added, both counted in recent text: people's messages to a chatbot ([WildChat](https://huggingface.co/datasets/allenai/WildChat-4.8M)) and a 2025 web crawl ([FineWeb](https://huggingface.co/datasets/HuggingFaceFW/fineweb)). See `tools/build_dictionary.py`.
5. The best 40 are re-ranked by timing: for each place where the word switches strokes, the earlier letter should have been reached before the later one.

Accuracy on simulated noisy swipes (`DecoderAccuracyTest`):

| | top-1 | top-3 |
|---|---|---|
| Two thumbs, split, common words | 93% | 98% |
| Two thumbs, split, random words from the top 10k | 86% | 96% |
| One finger, full layout, common words | 88% | 96% |
| One row, two thumbs, split, common words | 79% | 90% |
| One row, two thumbs, split, random words from the top 10k | 53% | 77% |
| One row, one finger, folded, common words | 66% | 82% |
| One row, two thumbs, folded, common words | 79% | 89% |

On one row, the decoder moves every touch onto the row and reads only left-right position. The same settings scored best there; none of the decoder's tuning knobs moved one-row accuracy by more than a point or two. Tapped words on one row are corrected right 97% of the time in simulation (taps aimed within 0.2 key widths).

On a real recording of 186 two-thumb swipes on the folded phone (intended words checked by hand), top-1 is 80%; before strokes could cross the middle it was 60%. On the collected recordings (156 swipes, folded and split) it is 79%. On 470 everyday swipes recorded on the phone it is 76% (83% folded, 68% split), without the language model. `RecordedSwipesTest` replays the collected recordings in `app/src/test/recordings/` and fails if top-1 drops below a floor.

Decoding takes about 3 ms per word on a desktop JVM, two to three times that on one row (more words fit a one-dimensional path).

## Build

Requires JDK 17+ and the Android SDK (platform 36). The settings screen uses Jetpack Compose (Material 3); the keyboard itself is plain Views.

```
./gradlew testDebugUnitTest   # decoder accuracy, touch handling, text editing
./gradlew assembleRelease     # app/build/outputs/apk/release/app-release.apk
```

The tests download the language model package to `~/.cache/butterfly-lm` the first time; without it (offline) the model's tests are skipped.

## License and credits

Butterfly is licensed under the [Apache License 2.0](LICENSE). It bundles files from other projects under their own licenses; [NOTICE](NOTICE) lists them:

- Word list: derived from [wordfreq](https://github.com/rspeer/wordfreq) by Robyn Speer (data under CC BY-SA 4.0, so `words_en.txt` is too), with case and newer words counted in [WildChat-4.8M](https://huggingface.co/datasets/allenai/WildChat-4.8M) (Ai2, ODC-BY) and [FineWeb](https://huggingface.co/datasets/HuggingFaceFW/fineweb) (Hugging Face, ODC-BY). `tools/count_words.py` and `tools/build_dictionary.py` regenerate it.
- Font: key labels use [Google Sans Flex](https://github.com/googlefonts/googlesans-flex) at full roundness, under the SIL Open Font License (`app/src/main/assets/fonts/OFL.txt`). `tools/build_font.py` regenerates it.
- Icons: [Material Symbols Rounded](https://github.com/google/material-design-icons) (Apache 2.0); the enter, arrow and check icons are drawn to match. `tools/build_icons.py` regenerates them.
- Emoji list: from Unicode's `emoji-test.txt` (Unicode License v3). `tools/build_emoji.py` regenerates it.
- Next-word pairs: from Peter Norvig's word-pair counts of the Google Web Trillion Word Corpus, as packaged in [wordsegment](https://github.com/grantjenks/python-wordsegment) (Apache 2.0). `tools/build_bigrams.py` regenerates `bigrams_en.txt`.
- [ONNX Runtime](https://github.com/microsoft/onnxruntime) (MIT), bundled to run the language model.
- Language model (downloaded separately, not in the APK): [SmolLM2-135M](https://huggingface.co/HuggingFaceTB/SmolLM2-135M) by Hugging Face (Apache 2.0), fine-tuned by `tools/lm/train_lm.py` on text from [WildChat-4.8M](https://huggingface.co/datasets/allenai/WildChat-4.8M) (Ai2, ODC-BY), [SODA](https://huggingface.co/datasets/allenai/soda) (Ai2, CC BY 4.0), [FineWeb](https://huggingface.co/datasets/HuggingFaceFW/fineweb) (Hugging Face, ODC-BY), [Taskmaster](https://github.com/google-research-datasets/Taskmaster) (Google, CC BY 4.0), [hh-rlhf](https://huggingface.co/datasets/Anthropic/hh-rlhf) (Anthropic, MIT) and [oasst2](https://huggingface.co/datasets/OpenAssistant/oasst2) (OpenAssistant, Apache 2.0), and converted by `tools/lm/build_lm.py`.

## Known gaps

- Tuned mostly on simulated swipes and two real recordings; more collected test swipes (see above) will help. One-row letters are tuned only on simulated swipes and taps so far; collected one-row swipes are marked `oneRow` in the file.
- English only. No emoji search, skin tones, GIFs, clipboard or voice typing (long-press space to switch to Gboard for those).
- No emoji suggestions. Without the language model, next-word suggestions look only at the one word before.
- The language model learned messages from written dialogues and chatbot prompts, not real texts (no clearly licensed source has those): it likes "Hey, are you okay".
