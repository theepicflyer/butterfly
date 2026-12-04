# ime: the keyboard service and its views

Plain Android Views (no Compose here). Built in `ButterflyIME.onCreateInputView` as a vertical `LinearLayout`: `SuggestionStrip`, `KeyboardView`, `EmojiPanel` (hidden unless open).

## Files

- `ButterflyIME.kt`: text editing. The current word is composing text (`composing`), so a suggestion can replace it. Reads the field in `readField` (password, incognito, multi-line, enter action). `applyTheme` runs on every `onStartInputView` because the theme depends on the field.
- `KeyboardView.kt`: drawing and touch. Letter touches form a word session that ends `graceMs` after every finger is up. No slide means taps (`onTaps`), any slide means one swipe (`onGesture`). Non-letter keys are queued until the session finishes.
- `KeyboardModel.kt`: `Layouts.build` gives keys in layout units (x/w in key widths, y in rows, `half` 0/1). `KeyboardModel.place` converts them to pixels; split halves are pinned to the screen edges. Split letter rows are staggered half a key per row by default (`Prefs.splitStagger`; the left A row pokes into the middle, the right H row ends half a key short of the edge). Off, they line up. No apostrophe key on the split letters page: it's on hold-period and the symbols page.
- `SuggestionStrip.kt`: best word in the middle, others alternate outwards. Room for the privacy icon / recording dot is always reserved on the left (and mirrored on the right), so slots stay put when it appears. In split mode `gap` (from `KeyboardView.centerGap`, set by a layout listener in the service) keeps slots off the middle: best word next to the gap on the left, second on the right.
- `KeyboardTheme.kt`: Material You colors for light/dark, a fixed palette for private fields, `Privacy` and `PrivacyIcon`.
- `Core.kt`: `Prefs` (SharedPreferences keys) and `Core` (dictionary, decoders, learned words; shared with the settings screen).
- `SwipeLog.kt`: opt-in swipe recording (JSON lines, no-backup storage).
- `CollectLog.kt`: swipes made on the collection screen (`CollectActivity`), each with its intended word. The activity and the IME share a process, so `CollectLog.phrase` is plain in-process state; the IME only uses it when `EditorInfo.packageName` is our own package. The label is the phrase word at index "words before the cursor", so it relies on the previous swiped word (still composing) counting as written.
- `KeyStyle.kt`: `KeyFont` (the bundled rounded Google Sans Flex, cached per weight and optical size) and `KeyIcon` (a tinted `res/drawable/key_*.xml`). All three views draw text with `KeyFont`.
- `EmojiPanel.kt`, `Haptics.kt`.

## Behaviors to keep

- Holding comma opens emoji unless `Prefs.emojiKey` is on (then it opens settings and the letters page has an emoji key).
- Private fields (`Privacy`: password variations, or `IME_FLAG_NO_PERSONALIZED_LEARNING`): no learning, no swipe recording, no emoji recents, private theme, icon in the strip, label on the space bar.
- While swipe recording is on (and the field isn't private) the strip shows a red dot. It is not tappable (the reserved space is too narrow for a good target).
- After a swipe the strip shows only the alternatives, none bold; the swiped word is already in the text (as in Gboard). Picking one swaps it in and the swiped word joins the alternatives. Tapped words still show the typed word and its correction, with the one space would keep in bold.

## Look

- Every key label uses `KeyFont.WEIGHT` (530). Symbols one step heavier than letters and digits looked visibly heavier, so don't give them their own weight. Suggestions use 500, the best one 650.
- Roundness barely shows at key-label size; most of the soft look comes from the font itself and the filled icons.
- Icons are filled (one-letter shift, caps lock, emoji, gear), except shift when off and backspace, which are outlined: a solid black arrow on a grey key read as shift being on. The enter key draws `KeyboardView.enterIcon`, set by `ButterflyIME.enterIcon()` from the field's action.

## Gotchas

- The root has `clipChildren = false` so key previews and long-press popups can draw over the strip. Never `canvas.drawColor` in these views: it fills the parent's area and once hid the whole suggestion bar. Draw a rect of the view's own bounds.
- Bottom inset (hide/switch buttons with gesture navigation, or the 3-button bar): the root pads by the larger of the reported insets and `navigation_bar_frame_height`. Insets often arrive after the window was sized; Android then re-measures inside the old height and drops the layout request. After a padding change the service posts a `requestLayout()`, otherwise the bottom row is clipped.
- Those system buttons are drawn dark only when the IME window sets `APPEARANCE_LIGHT_NAVIGATION_BARS` (`setNavigationBarInk`). Keep it in step with `KeyboardTheme.isLight`.
- None of the window and inset behavior can be checked in Robolectric. Say so when changing it.
