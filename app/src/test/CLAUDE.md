# Tests

JUnit 4 + Robolectric (`@Config(sdk = [35], qualifiers = "w790dp-h820dp-420dpi")`, about the unfolded Pixel Fold). 2076 px wide is the unfolded screen; 1080 px is the cover screen.

- `ime/EditingTest.kt`: runs the real service (`TestIME` overrides the input connection and editor info) against an `EditText` and checks the resulting text. Use it for anything that edits text or depends on the field type. Set prefs with `commit()`, then idle the main looper.
- `ime/KeyboardViewTest.kt`: drives `KeyboardView` with real multi-touch `MotionEvent`s (`Touch` helper) and renders screenshots to `app/build/screenshots/`. Look at the PNGs after UI changes. README images in `docs/` are copies of some of them (see the root CLAUDE.md).
- `ime/SwipeFeelTest.kt`: swipe haptics events on synthetic paths (plain JUnit). `KeyboardViewTest.swipeFeelReachesTheMotor` checks `Haptics` against Robolectric's vibrator, which keeps only the last vibration: call `ShadowVibrator.reset()` before each effect and read `primitiveSegmentsInPrimitiveEffects` (`primitiveEffects` stays empty for compositions).
- `SettingsScreenshotTest.kt`: renders the settings screen (first visit with the intro, and `settings-after-intro.png`), the collection screen, and frames of the intro in `intro/` (`IntroScene` takes the time, so frames are exact). It sets `introLoops = false`: an infinite Compose animation keeps Robolectric's looper from ever going idle and the test hangs.
- Animations in `KeyboardViewTest` (`shown()`): the view must be attached to a window (an activity) or it skips animating. In plain mode Robolectric runs all of an animator's frames in one `idle()`; `ShadowChoreographer.setPaused(true)` plus stepping the clock 16 ms at a time (`frames()`) gives real frames. Reset it with `setPaused(false)` before setting up the next activity, or its first layout never runs.
- `CollectActivityTest.kt`: the collection screen moves to the next phrase (with a buzz) once every word has had a swipe or been tapped, and renders `collect-done.png` of a finished phrase.
- `CollectPhrasesTest.kt`: every phrase on the collection screen is in the dictionary. Its labels are checked in `EditingTest.collectionScreenLabelsEachSwipe`.
- `decoder/`: decoder accuracy, simulator and replay; see `decoder/CLAUDE.md` under `app/src/main`. `RecordedSwipesTest` replays the real, labeled swipes in `recordings/` and has an accuracy floor.

Things Robolectric can't show: window sizing, system bar insets, the system's hide/switch buttons, and how haptics feel (it only records which effects were asked for). Changes there are untested until tried on the phone.
