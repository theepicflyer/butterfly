# ime: the keyboard service and its views

Plain Android Views (no Compose here). Built in `ButterflyIME.onCreateInputView` as a vertical `LinearLayout`: `SuggestionStrip`, `KeyboardView`, `EmojiPanel` (hidden unless open).

## Files

- `ButterflyIME.kt`: text editing. The current word is composing text (`composing`), so a suggestion can replace it. Reads the field in `readField` (password, incognito, multi-line, enter action). `applyTheme` runs on every `onStartInputView` because the theme depends on the field.
- `KeyboardView.kt`: drawing and touch. Letter touches form a word session that ends `graceMs` after every finger is up. No slide means taps (`onTaps`), any slide means one swipe (`onGesture`). Non-letter keys are queued until the session finishes.
- `KeyboardModel.kt`: `Layouts.build` gives keys in layout units (x/w in key widths, y in rows, `half` 0/1). `KeyboardModel.place` converts them to pixels; split halves are pinned to the screen edges. Split letter rows are staggered half a key per row by default (`Prefs.splitStagger`; the left A row pokes into the middle, the right H row ends half a key short of the edge). Off, they line up. No apostrophe key on the split letters page: it's on hold-period and the symbols page.
- One-row letters (`compact`, `Prefs.oneRow`, switched by the button at the right end of the strip): `Layouts.buildCompact`. The letters page is one row of equal-width letters in QWERTY column order (`Layouts.ROW_FULL`; split cuts it between g and b, `ROW_LEFT`/`ROW_RIGHT`, matching `KeyGeometry.SIDE`) over the bottom row, which gains shift and delete. The letter row is `Layouts.ONE_ROW_HEIGHT` (1.25) rows tall. Letters of a column share a `KeySpec.group`; swipe feel ticks per group (`KeyboardModel.columns`, `feelKeyAt`), not per letter. Only the letters page is one row: symbol pages and the emoji panel keep full size (`KeyboardView.fullHeight`). Only horizontal sliding turns a letter touch into a swipe. No corner hints (no room). The keyboard window changes height when toggled; untested on the phone.
- One-row look (`KeyboardView.drawRowBackdrop`/`drawRowLetter`): no key caps. Letters sit on the background; each group gets an accent tint fading left to right and a grey divider; grey rules above and below each half's strip (`KeyboardModel.strips`) set it apart from the suggestions and the bottom keys. Rejected by the owner: one cap per group (looked like a few big squashed buttons), and one white strip per half with letters raised or lowered to their QWERTY row. Of the tints tried, a vertical one read as one band, and a glow in the middle of each group looked metallic.
- `SuggestionStrip.kt`: best word in the middle, others alternate outwards. Room for the privacy icon / recording dot is always reserved on the left, and on the right for the one-row button (`onToggleCompact`), so slots stay put when the icon appears. The idle gear sits just left of that button. In split mode `gap` (from `KeyboardView.centerGap`, set by a layout listener in the service) keeps slots off the middle: best word next to the gap on the left, second on the right.
- `KeyboardTheme.kt`: Material You colors for light/dark, a fixed palette for private fields, `Privacy` and `PrivacyIcon`.
- `Core.kt`: `Prefs` (SharedPreferences keys) and `Core` (dictionary, decoders, learned words; shared with the settings screen).
- `SwipeLog.kt`: opt-in swipe recording (JSON lines, no-backup storage).
- `CollectLog.kt`: swipes made on the collection screen (`CollectActivity`), each with its intended word. The activity and the IME share a process, so the phrase and word index are plain in-process state; the IME only uses them when `EditorInfo.packageName` is our own package. Every swipe is the next word (`CollectLog.word`, advanced by the IME), right or wrong; deleting the swiped word steps back. The label used to be "words before the cursor", which slipped by one when unfolding mid-phrase lost a word from the field, so don't go back to reading the field.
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
