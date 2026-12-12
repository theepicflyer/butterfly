# Butterfly

Two-thumb swipe keyboard (Android IME) for foldables, built for the Pixel 10 Pro Fold. Split layout when unfolded (halves at the screen edges, empty middle over the hinge), full layout when folded. User-facing docs are in `README.md`.

## Workflow

- Work on a branch and open a PR into `main`. Don't push to `main` directly.
- CI (`.github/workflows/build.yml`) runs on every PR and push to `main`: a `test` job and a `build` job (APK, artifact `butterfly-apk`) in parallel, so a PR can be merged once `test` passes. A new push to a PR cancels its older run. The `test` job keeps the Robolectric screenshots as the `screenshots` artifact.
- A PR's description shows what a reviewer needs to see of its change, picked for that PR; nothing is added automatically (the owner found a CI before/after of every changed screenshot useless). Decide per PR:
  - A visible change: the one or two pictures that show it. A before/after pair when something moved or changed look, the new screen alone when it is new, a GIF for motion (a new animation or gesture), a crop when the change is one row of a long screen. Not every screenshot the change touches, and not the unchanged keyboard.
  - Nothing to see (decoder, model, build, docs): no pictures; say in a line what was measured instead, if anything.
  - Make sure a test renders what you want to show: extend `KeyboardViewTest.screenshots()`, `SettingsScreenshotTest` or the like, or add a test that writes a PNG to `app/build/screenshots/` (motion: numbered frames `000.png`, `001.png`, ... in a subfolder, with an `fps.txt` if not 30). Look at them before picking.
  - `tools/pr_visuals.py` helps: `diff --before <main's screenshots> --after app/build/screenshots --out <dir>` lists what changed and writes before/after copies and GIFs of changed frame folders; `gif --dir <frames> --out x.gif` makes one GIF; `publish --pr <N> --dir <dir> --dest <name>` pushes a folder to the `pr-visuals` branch and prints the URLs to put in the description (`<img src="..." width="400">`; a table with Before and After columns for a pair). Needs Pillow. For main's screenshots, run the tests in a worktree of `origin/main`, or download the `screenshots` artifact of main's latest run.
  - For what Robolectric can't show (see `app/src/test/CLAUDE.md`), use a phone screenshot when the owner's phone is connected (see "On the phone"). Otherwise say it is untested on device.
  - `pr-visuals` is one commit with no history, rewritten by each publish; folders of closed PRs are dropped. Don't merge it or branch from it.
- The language model package is a separate release (`lm-3`; the older `lm-1` and `lm-2` are ONNX packages for app versions before 0.16; none marked latest); see `tools/CLAUDE.md` before publishing another. `docs/language-model.md` is the public account of it (lineage, training data and licenses, tests and results, credits), linked from the README, NOTICE and the package's README.txt: the owner wants the method and the acknowledgements open, so update it with every new package or training change.
- A push to `main` publishes a GitHub release `v<versionName>` with the APK, but only if that tag doesn't exist yet and both jobs passed (`release` job). Bump `versionCode` and `versionName` in `app/build.gradle.kts` in each PR that should ship.
- `README.md` is a short landing page: pitch, demo video, features, install, privacy, how it's built, credits. The owner wants it promotional and brief, with no usage details or settings list (those are in the app): one short sentence per feature or privacy bullet, nothing stuffed in. Keep its feature and privacy claims true when behavior changes. Keep the CLAUDE.md files up to date (see below).
- Sessions usually can't reach a real phone. When the owner connects theirs over wireless adb, see "On the phone" below. Otherwise, when a change depends on device behavior (window insets, system bars, haptics), say it is untested on device.

## Build and test

```
./gradlew testDebugUnitTest assembleRelease
./gradlew :app:testDebugUnitTest --tests '*KeyboardViewTest*' --tests '*EditingTest*'   # fast UI/editing tests
```

- Needs JDK 17+ and Android SDK platform 36 (`local.properties` → `/opt/android-sdk` in the cloud environment, `~/Android/Sdk` on the owner's Linux machine). `local.properties` isn't checked in, so a new worktree needs its own `sdk.dir=` line.
- The language model runtime is C (`app/src/main/cpp`, built with CMake for arm64 only): the build needs NDK `28.2.13676358` and CMake 3.22.1 from the SDK (`sdkmanager "ndk;28.2.13676358" "cmake;3.22.1"`; AGP installs them itself when the SDK's licenses are accepted). Unit tests build the same C for the desktop with the system `cc` (`buildHostLm`, Linux only) and load it through `-Dlm.native`.
- Maven Central (`repo.maven.apache.org`) sometimes returns 429 in cloud sessions. The environment's setup script installs `~/.gradle/init.d/maven-mirror.gradle`, which tries Google's mirror first. It only covers dependencies, not Gradle plugins: if plugin resolution gets 429s, pass another init script with `-I` that adds the same mirror to `pluginManagement` in `beforeSettings` (and to `dependencyResolutionManagement` if the installed one is missing). The mirror is `https://maven-central.storage-download.googleapis.com/maven2`.
- Robolectric screenshot tests write PNGs to `app/build/screenshots/`. Look at them after UI changes. The README images in `docs/` are copies: `keyboard-unfolded.png`, `keyboard-popup.png` (from `keyboard-unfolded-popup.png`), `keyboard-incognito.png` (from `keyboard-unfolded-incognito.png`), `emoji-unfolded.png`, `keyboard-onerow-unfolded.png` (from `keyboard-unfolded-onerow.png`). The README's video, `docs/promo.gif` and `docs/promo.mp4`, comes from `tools/make_promo.sh` (`PromoVideoTest`, see `app/src/test/CLAUDE.md`); rerun it after visible keyboard changes. `docs/icon.svg` is `res/drawable/ic_butterfly.xml` on the launcher background, copied by hand. Animation frames land in `morph-unfolded/`, `morph-folded/` (one-row switch), `morph-symbols-unfolded/`, `morph-symbols-folded/` (one-row letters to symbols and back), `cursor-word/` (suggestions for the word at the cursor), `flick-to-forget/` and `intro/` (settings intro); `ffmpeg` is installed for turning them into preview videos.

## On the phone

Sometimes the owner pairs their Pixel 10 Pro Fold for wireless debugging. `adb mdns services` shows it, then `adb connect <ip:port>`. It is their daily phone: ask before changing settings or data, and don't tap through the intro.
- Release, debug and CI builds are all signed with the checked-in `keystore/debug.keystore`, so `adb install -r` keeps settings, learned words and the model. Without a local SDK, build a branch's APK in CI (`gh workflow run build.yml --ref <branch>`, then `gh run download <id> -n butterfly-apk`).
- The installed build isn't debuggable: no `run-as`, so the app's files (model, swipe recording) can't be read. Logcat, `dumpsys meminfo`, and per-thread CPU in `/proc/<pid>/task/*/stat` work. Model timings: `lm/CLAUDE.md`.
- Screenshots: `adb exec-out screencap -p -d <id>`, ids from `dumpsys SurfaceFlinger --display-id` (the inner and outer screens are separate displays; folded is 1080×2364).
- `uiautomator dump` sees the settings screen's text but not keys (the keyboard is one custom view): tap keys at coordinates read off a screenshot. `input tap` typing isn't saved by swipe recording, but it teaches word pairs and learned words. `input swipe` is one finger, so two-thumb swipes can't be scripted this way.

## Where things are

Dev notes live in CLAUDE.md files next to the code. Read the one for the area you're changing, and update the nearest one when you learn something a future session would need (a gotcha, a decision, a measurement).

- `app/src/main/java/io/github/theepicflyer/butterfly/ime/`: the keyboard service and its views. Notes: `ime/CLAUDE.md`.
- `app/src/main/java/io/github/theepicflyer/butterfly/decoder/`: swipe and tap decoding. Notes: `decoder/CLAUDE.md`.
- `app/src/main/java/io/github/theepicflyer/butterfly/lm/`: the optional on-device language model (tokenizer, the runtime's JNI binding, word scores); the runtime itself is `app/src/main/cpp/`. Its package is downloaded by the user, not in the APK; built by `tools/lm/`. Notes: `lm/CLAUDE.md`.
- `app/src/main/java/io/github/theepicflyer/butterfly/SettingsActivity.kt`: settings screen (Compose, Material 3). The owner wants terse copy: a summary is one short line or none. The setup card shows only until Butterfly is enabled and selected. `Intro.kt` is the animated intro to two-thumb swiping: the real `SuggestionStrip` and `KeyboardView` at unfolded size, offscreen and scaled down, fed scripted multi-touch events (so trails, previews and colors are the keyboard's own), with thumb circles in the trail colors on top. It types one sentence, "Smooth like butter, fly like a butterfly" (the owner's pick over one word per page). Thumbs land off-center and move in curves (Catmull-Rom through the aim points, bowed away from the thumb's base): the owner asked for less perfect swipes than key center to key center. A scripted thumb must never rest alone on a letter for 350 ms, or the long-press popup opens. The owner rejected a flat drawing on a blue panel with gesture tips (hold for symbols, slide space): show the keyboard, focus on two thumbs. One-row is switched only from the suggestion bar, not in settings. The intro sits near the top until finished or skipped (`Prefs.introSeen`), then lives behind "How to swipe" at the bottom. Sliders save on every step so the keyboard, open over "Try it", changes live.
- `app/src/test/`: Robolectric and decoder tests. Notes: `app/src/test/CLAUDE.md`.
- `tools/`: dictionary and emoji asset generators. Notes: `tools/CLAUDE.md`.
