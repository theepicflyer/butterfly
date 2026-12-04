# ime: the keyboard service and its views

Plain Android Views (no Compose here). Built in `ButterflyIME.onCreateInputView` as a vertical `LinearLayout`: `SuggestionStrip`, `KeyboardView`, `EmojiPanel` (hidden unless open).

## Files

- `ButterflyIME.kt`: text editing. The current word is composing text (`composing`), so a suggestion can replace it. Reads the field in `readField` (password, incognito, multi-line, enter action). `applyTheme` runs on every `onStartInputView` because the theme depends on the field.
- `KeyboardView.kt`: drawing and touch. Letter touches form a word session that ends `graceMs` after every finger is up. No slide means taps (`onTaps`), any slide means one swipe (`onGesture`). Non-letter keys are queued until the session finishes.
- `KeyboardModel.kt`: `Layouts.build` gives keys in layout units (x/w in key widths, y in rows, `half` 0/1). `KeyboardModel.place` converts them to pixels; split halves are pinned to the screen edges. Split letter rows are staggered by default (`Prefs.splitStagger`): A half a key right of Q, and Z a whole key right of A behind a 1.5-wide shift, as on the full layout, so V ends under G (the A and Z rows poke half a key into the middle; the right H row ends half a key short of the edge). Off, the rows line up and shift is 1 wide. Split halves keep `Prefs.splitEdge` dp (12 by default; 3 dp was too close to the edge on the phone) from the sides of the screen; the full layout keeps 3 dp. Simulated split accuracy didn't move with the 1.5 shift (92.8 → 92.2% top-1, within noise). No apostrophe key on the split letters page: it's on hold-period and the symbols page.
- `SuggestionStrip.kt`: best word in the middle, others alternate outwards. Room for the privacy icon / recording dot is always reserved on the left (and mirrored on the right), so slots stay put when it appears. In split mode `gap` (from `KeyboardView.centerGap`, set by a layout listener in the service) keeps slots off the middle: best word next to the gap on the left, second on the right.
- `KeyboardTheme.kt`: Material You colors for light/dark, a fixed palette for private fields, `Privacy` and `PrivacyIcon`.
- `Core.kt`: `Prefs` (SharedPreferences keys) and `Core` (dictionary, decoders, learned words; shared with the settings screen).
- `SwipeLog.kt`: opt-in swipe recording (JSON lines, no-backup storage).
- `CollectLog.kt`: swipes made on the collection screen (`CollectActivity`), each with its intended word. The activity and the IME share a process, so the phrase and word index are plain in-process state; the IME only uses them when `EditorInfo.packageName` is our own package. Every swipe is the next word (`CollectLog.word`, advanced by the IME), right or wrong, and so is a tapped word (at the end of the tap session that started it; not saved). Two thumbs tap short words like "the", "is", "of" without sliding: counting only swipes made the labels slip. Deleting the word steps back. The label used to be "words before the cursor", which slipped by one when unfolding mid-phrase lost a word from the field, so don't go back to reading the field.
- `KeyStyle.kt`: `KeyFont` (the bundled rounded Google Sans Flex, cached per weight and optical size) and `KeyIcon` (a tinted `res/drawable/key_*.xml`). All three views draw text with `KeyFont`.
- `Haptics.kt`: one motor, and a new vibration cuts off the playing one. Every effect holds the motor briefly with a rank (swipe key tick < corner < turn < key press); a weaker swipe effect arriving meanwhile is dropped. Swipe effects use event times, so tests can drive them.
- `SwipeFeel.kt`: turns a moving letter touch into swipe haptics: a soft `LOW_TICK` per key entered (hysteresis: off the old key by 0.15 key widths), a `TICK` at a bend of 40°+, a `CLICK` at 130°+. Bends are measured on the path smoothed (12 ms) and resampled every 0.1 key widths, 0.3 key widths each side, at the sharpest point. Nothing until the touch has slid past `TAP_SLOP`. On the first collected recording a word gets about 4.5 key ticks, 0.5 corners and 0.4 turns; ticks are 25 ms apart at the 10th percentile, 59 ms at the median. Only with haptic primitives (Pixels have them); the predefined effects are too coarse for a texture. The strengths are first guesses, untested on the phone.
- `EmojiPanel.kt`.

## Behaviors to keep

- Holding comma opens emoji unless `Prefs.emojiKey` is on (then it opens settings and the letters page has an emoji key).
- Private fields (`Privacy`: password variations, or `IME_FLAG_NO_PERSONALIZED_LEARNING`): no learning, no swipe recording, no emoji recents, private theme, icon in the strip, label on the space bar.
- While swipe recording is on (and the field isn't private) the strip shows a red dot. It is not tappable (the reserved space is too narrow for a good target).
- Typing a letter right after a word (cursor at its end, no letter after it) or backspacing into or onto a word makes that word the composing text again (`resumeWord`; its letters count as taps on key centers), so suggestions and autocorrect cover the whole word. A resumed word isn't autocorrected or learned again unless letters were added. Letters typed inside a word stay a separate piece and are never autocorrected. Backspace deletes a simple character before the cursor with `deleteSurroundingText` so the word before it can be read at once; a key event would be handled later. Emoji, combining marks and selections still go by `KEYCODE_DEL`.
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
