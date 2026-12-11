# Butterfly

Two-thumb swipe keyboard (Android IME) for foldables, built for the Pixel 10 Pro Fold. Split layout when unfolded (halves at the screen edges, empty middle over the hinge), full layout when folded. User-facing docs are in `README.md`.

## Workflow

- Work on a branch and open a PR into `main`. Don't push to `main` directly.
- CI (`.github/workflows/build.yml`) runs on every PR and push to `main`: a `test` job and a `build` job (APK, artifact `butterfly-apk`) in parallel, so a PR can be merged once `test` passes. A new push to a PR cancels its older run. On a PR, `screenshots-main` runs the tests on `main` too and `visuals` compares the screenshots (below).
- Every PR shows its change in its description, in screenshots or a short clip. CI does it: the `visuals` job (`tools/pr_visuals.py`) compares the PR's Robolectric screenshots and animation frames with `main`'s, pushes the changed ones (before and after PNGs, GIFs of changed frame folders) to the `pr-visuals` branch, and writes them into a section of the description between `<!-- butterfly-visuals:start -->` and `<!-- butterfly-visuals:end -->`, with the keyboard as the PR renders it. It rewrites that section on every push, so write the rest of the description around it and keep it when you edit the description. For that:
  - When a change is visible, make sure a test renders it: extend `KeyboardViewTest.screenshots()`, `SettingsScreenshotTest` or the like, or add a test that writes a PNG to `app/build/screenshots/`. For motion (a new animation or gesture), write numbered frames (`000.png`, `001.png`, ...) to a subfolder, with an `fps.txt` if not 30; CI turns a changed frame folder into a GIF. Look at the PNGs locally first (`python3 tools/pr_visuals.py render --before <main's screenshots> --after app/build/screenshots --out /tmp/v --base-url file:///tmp/v` lists what changed; needs Pillow).
  - After CI runs, read the description back and check the section shows the change. If it says nothing changed for a visible change, add the test. For a change with nothing to see (decoder, model, build), the section saying so is enough; say why in a line.
  - For what Robolectric can't show (see `app/src/test/CLAUDE.md`), use a phone screenshot when the owner's phone is connected (see "On the phone"): `python3 tools/pr_visuals.py publish --pr <N> --dir <folder> --dest manual` pushes it and prints its URL for the description (CI keeps `pr-<N>/manual/`). Otherwise say it is untested on device.
  - A fork's PR gets no section (its token can't write); the `screenshots` artifact of the `test` job still has the PNGs. `pr-visuals` is one commit with no history, rewritten by each run; folders of closed PRs are dropped. Don't merge it or branch from it.
- The language model package is a separate release (`lm-2`, and the older `lm-1`; not marked latest); see `tools/CLAUDE.md` before publishing another.
- A push to `main` publishes a GitHub release `v<versionName>` with the APK, but only if that tag doesn't exist yet and both jobs passed (`release` job). Bump `versionCode` and `versionName` in `app/build.gradle.kts` in each PR that should ship.
- `README.md` is a short landing page: pitch, demo video, features, install, privacy, how it's built, credits. The owner wants it promotional and brief, with no usage details or settings list (those are in the app): one short sentence per feature or privacy bullet, nothing stuffed in. Keep its feature and privacy claims true when behavior changes. Keep the CLAUDE.md files up to date (see below).
- Sessions usually can't reach a real phone. When the owner connects theirs over wireless adb, see "On the phone" below. Otherwise, when a change depends on device behavior (window insets, system bars, haptics), say it is untested on device.

## Build and test

```
./gradlew testDebugUnitTest assembleRelease
./gradlew :app:testDebugUnitTest --tests '*KeyboardViewTest*' --tests '*EditingTest*'   # fast UI/editing tests
```

- Needs JDK 17+ and Android SDK platform 36 (`local.properties` → `/opt/android-sdk` in the cloud environment, `~/Android/Sdk` on the owner's Linux machine). `local.properties` isn't checked in, so a new worktree needs its own `sdk.dir=` line.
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
- `app/src/main/java/io/github/theepicflyer/butterfly/lm/`: the optional on-device language model (tokenizer, ONNX runner, word scores). Its package is downloaded by the user, not in the APK; built by `tools/lm/`. Notes: `lm/CLAUDE.md`.
- `app/src/main/java/io/github/theepicflyer/butterfly/SettingsActivity.kt`: settings screen (Compose, Material 3). The owner wants terse copy: a summary is one short line or none. The setup card shows only until Butterfly is enabled and selected. `Intro.kt` is the animated intro to two-thumb swiping: the real `SuggestionStrip` and `KeyboardView` at unfolded size, offscreen and scaled down, fed scripted multi-touch events (so trails, previews and colors are the keyboard's own), with thumb circles in the trail colors on top. It types one sentence, "Smooth like butter, fly like a butterfly" (the owner's pick over one word per page). Thumbs land off-center and move in curves (Catmull-Rom through the aim points, bowed away from the thumb's base): the owner asked for less perfect swipes than key center to key center. A scripted thumb must never rest alone on a letter for 350 ms, or the long-press popup opens. The owner rejected a flat drawing on a blue panel with gesture tips (hold for symbols, slide space): show the keyboard, focus on two thumbs. One-row is switched only from the suggestion bar, not in settings. The intro sits near the top until finished or skipped (`Prefs.introSeen`), then lives behind "How to swipe" at the bottom. Sliders save on every step so the keyboard, open over "Try it", changes live.
- `app/src/test/`: Robolectric and decoder tests. Notes: `app/src/test/CLAUDE.md`.
- `tools/`: dictionary and emoji asset generators. Notes: `tools/CLAUDE.md`.
