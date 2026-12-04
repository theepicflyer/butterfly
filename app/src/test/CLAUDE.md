# Tests

JUnit 4 + Robolectric (`@Config(sdk = [35], qualifiers = "w790dp-h820dp-420dpi")`, about the unfolded Pixel Fold). 2076 px wide is the unfolded screen; 1080 px is the cover screen.

- `ime/EditingTest.kt`: runs the real service (`TestIME` overrides the input connection and editor info) against an `EditText` and checks the resulting text. Use it for anything that edits text or depends on the field type. Set prefs with `commit()`, then idle the main looper.
- `ime/KeyboardViewTest.kt`: drives `KeyboardView` with real multi-touch `MotionEvent`s (`Touch` helper) and renders screenshots to `app/build/screenshots/`. Look at the PNGs after UI changes. README images in `docs/` are copies of some of them (see the root CLAUDE.md).
- `ime/SwipeFeelTest.kt`: swipe haptics events on synthetic paths (plain JUnit). `KeyboardViewTest.swipeFeelReachesTheMotor` checks `Haptics` against Robolectric's vibrator, which keeps only the last vibration: call `ShadowVibrator.reset()` before each effect and read `primitiveSegmentsInPrimitiveEffects` (`primitiveEffects` stays empty for compositions).
- `SettingsScreenshotTest.kt`: renders the settings screen and the collection screen.
- `CollectActivityTest.kt`: the collection screen moves to the next phrase (with a buzz) once every word has had a swipe or been tapped, and renders `collect-done.png` of a finished phrase.
- `CollectPhrasesTest.kt`: every phrase on the collection screen is in the dictionary. Its labels are checked in `EditingTest.collectionScreenLabelsEachSwipe`.
- `decoder/`: decoder accuracy, simulator and replay; see `decoder/CLAUDE.md` under `app/src/main`. `RecordedSwipesTest` replays the real, labeled swipes in `recordings/` and has an accuracy floor.

Things Robolectric can't show: window sizing, system bar insets, the system's hide/switch buttons, and how haptics feel (it only records which effects were asked for). Changes there are untested until tried on the phone.
