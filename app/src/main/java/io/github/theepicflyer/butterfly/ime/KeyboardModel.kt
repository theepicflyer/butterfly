package io.github.theepicflyer.butterfly.ime

import io.github.theepicflyer.butterfly.decoder.KeyGeometry
import kotlin.math.max
import kotlin.math.sqrt

/** Key codes for non-character keys. Character keys use their Unicode code point. */
object Codes {
    const val SHIFT = -1
    const val DELETE = -2
    const val ENTER = -3
    const val SYMBOLS = -4
    const val LETTERS = -5
    const val SYMBOLS2 = -6
    const val EMOJI = -7
    const val SPACE = ' '.code
}

/** A key in layout units: x/w in key widths, y/h in rows. [half] is 0 (left/whole) or 1 (right). */
class KeySpec(val label: String, val code: Int, val half: Int, val x: Float, val y: Float, val w: Float = 1f) {
    val isLetter: Boolean get() = code in 'a'.code..'z'.code

    /** Types a character (letters, digits, punctuation), as opposed to space and function keys. */
    val isChar: Boolean get() = code > ' '.code

    /** Small label in the corner: what a long press types first. */
    var hint: String? = null

    /** Characters offered by a long press, first one preselected. */
    var popup: List<String> = emptyList()

    /**
     * On the one-row layout, letters of one QWERTY column (q a z, w s x, ...) share a group: a
     * swipe is felt once per group ([KeyboardModel.feelKeyAt]). -1 elsewhere.
     */
    var group: Int = -1
}

enum class Page { LETTERS, SYMBOLS, SYMBOLS2 }

/**
 * Static key layouts: a split one for the unfolded screen and a full one for narrow screens,
 * each also as a one-row ("compact") letters page.
 */
object Layouts {
    const val SPLIT_UNITS = 5f
    const val FULL_UNITS = 10f

    /**
     * Letters of the one-row layout, as QWERTY's typing columns (q-a-z, w-s-x, ...) left to
     * right: each column's top-row letter first. Split, the row is cut between g and b, so each
     * half has the same letters as on the split layout. Spaces separate the groups that a swipe
     * is felt by ([KeySpec.group]); P, alone in its column, joins O-L.
     */
    const val ROW_FULL = "qaz wsx edc rfv tgb yhn ujm ik olp"
    const val ROW_LEFT = "qaz wsx edc rfv tg"
    const val ROW_RIGHT = "byhn ujm ik olp"

    /** The one-row letter row is this many times as tall as a regular row, by default ([Prefs.oneRowHeight]). */
    const val ONE_ROW_HEIGHT = 1.65f

    /** Extra space at the screen edges on the split one-row letters page, in dp, on top of the usual. */
    const val ONE_ROW_EDGE_DP = 10f

    /** The row a letter has on the full layout: 0 for q-p, 1 for a-l, 2 for z-m. */
    fun qwertyRow(c: Char): Int = when (c.lowercaseChar()) {
        in "qwertyuiop" -> 0
        in "asdfghjkl" -> 1
        else -> 2
    }

    private class RowBuilder(val half: Int, val y: Float) {
        val keys = ArrayList<KeySpec>()
        var x = 0f
        fun key(label: String, code: Int = label[0].code, w: Float = 1f): RowBuilder {
            keys.add(KeySpec(label, code, half, x, y, w))
            x += w
            return this
        }
        fun chars(s: String): RowBuilder {
            for (c in s.split(' ')) if (c.isNotEmpty()) key(c, c.codePointAt(0))
            return this
        }
        fun skip(w: Float): RowBuilder { x += w; return this }
    }

    /** Corner hint on the comma key when holding it opens emoji. */
    const val EMOJI_HINT = "☺\uFE0E"

    /**
     * Keys for [page]. With [numberRow], the letters page gets a row of digits on top. With
     * [emojiKey], the letters page has an emoji key; without it, holding comma opens emoji. With
     * [stagger], split letter rows step half a key per row; without it they line up. With
     * [apostrophe], the split letters page has an apostrophe key after L. With
     * [compact], the letters page is one row of letters above the bottom row ([buildCompact]);
     * other pages are unchanged.
     * Hints and long-press characters are filled in from [LETTER_HINTS], [ACCENTS] and [ALTERNATES].
     */
    fun build(
        page: Page,
        split: Boolean,
        numberRow: Boolean = false,
        emojiKey: Boolean = false,
        stagger: Boolean = true,
        compact: Boolean = false,
        apostrophe: Boolean = false,
    ): List<KeySpec> {
        val oneRow = compact && page == Page.LETTERS
        val keys = when {
            oneRow -> buildCompact(split, emojiKey)
            split -> buildSplit(page, numberRow, emojiKey, stagger, apostrophe)
            else -> buildFull(page, numberRow, emojiKey)
        }
        val digitsOnTop = numberRow && page == Page.LETTERS
        for (k in keys) {
            if (k.isLetter) {
                val c = k.code.toChar()
                val hint = LETTER_HINTS[c]
                // One-row letters are too narrow for a corner hint; holding them still works.
                k.hint = if (oneRow || digitsOnTop && hint != null && hint[0].isDigit()) null else hint
                k.popup = listOfNotNull(hint) + (ACCENTS[c]?.split(' ') ?: emptyList())
            } else if (k.isChar) {
                k.popup = ALTERNATES[k.label]?.split(' ') ?: emptyList()
                if (k.label == "'") k.hint = "\""
                if (k.label == "," && !emojiKey) k.hint = EMOJI_HINT
            }
        }
        return keys
    }

    /** Number of rows on [page]. */
    fun rows(page: Page, numberRow: Boolean, compact: Boolean = false): Int = when {
        page != Page.LETTERS -> 4
        compact -> 2
        numberRow -> 5
        else -> 4
    }

    /**
     * The one-row letters page: every letter in one row ([ROW_FULL], or [ROW_LEFT] and
     * [ROW_RIGHT] when split), all letters the same width, then the bottom row with shift and
     * delete added. No number row: the digits are on hold, as on the other layouts.
     */
    private fun buildCompact(split: Boolean, emojiKey: Boolean): List<KeySpec> {
        val out = ArrayList<KeySpec>()
        var group = 0
        fun letters(half: Int, columns: String, units: Float) {
            val cols = columns.split(' ')
            val w = units / cols.sumOf { it.length }
            val row = RowBuilder(half, 0f)
            for (col in cols) {
                for (c in col) row.key(c.toString(), c.code, w).keys.last().group = group
                group++
            }
            out.addAll(row.keys)
        }
        if (split) {
            letters(0, ROW_LEFT, SPLIT_UNITS)
            letters(1, ROW_RIGHT, SPLIT_UNITS)
            out.addAll(
                RowBuilder(0, 1f).key("shift", Codes.SHIFT).key("?123", Codes.SYMBOLS).key(",").apply {
                    if (emojiKey) key("emoji", Codes.EMOJI).key("space", Codes.SPACE) else key("space", Codes.SPACE, 2f)
                }.keys,
            )
            out.addAll(
                RowBuilder(1, 1f).key("space", Codes.SPACE, 1.5f).key(".")
                    .key("del", Codes.DELETE, 1.25f).key("enter", Codes.ENTER, 1.25f).keys,
            )
        } else {
            letters(0, ROW_FULL, FULL_UNITS)
            out.addAll(
                RowBuilder(0, 1f).key("shift", Codes.SHIFT, 1.25f).key("?123", Codes.SYMBOLS, 1.25f).key(",").apply {
                    if (emojiKey) key("emoji", Codes.EMOJI).key("space", Codes.SPACE, 2f) else key("space", Codes.SPACE, 3f)
                }.key(".").key("del", Codes.DELETE, 1.25f).key("enter", Codes.ENTER, 1.25f).keys,
            )
        }
        return out
    }

    private fun buildSplit(page: Page, numberRow: Boolean, emojiKey: Boolean, stagger: Boolean, apostrophe: Boolean): List<KeySpec> {
        val step = if (stagger) 0.5f else 0f
        // The second rows (A, H) start this far in.
        val inset = if (stagger) 0.75f else 0f
        val out = ArrayList<KeySpec>()
        val top = if (numberRow && page == Page.LETTERS) 1 else 0
        fun l(y: Int) = RowBuilder(0, (y + top).toFloat())
        fun r(y: Int) = RowBuilder(1, (y + top).toFloat())
        if (top == 1) {
            out.addAll(RowBuilder(0, 0f).chars("1 2 3 4 5").keys)
            out.addAll(RowBuilder(1, 0f).chars("6 7 8 9 0").keys)
        }
        val rows: List<RowBuilder> = when (page) {
            Page.LETTERS -> listOf(
                // Staggered: each row right of the one above, as on a normal keyboard: A three
                // quarters of a key right of Q, Z a key and a half behind a 1.5-wide shift.
                l(0).chars("q w e r t"),
                l(1).skip(inset).chars("a s d f g"),
                l(2).key("shift", Codes.SHIFT, 1f + step).chars("z x c v"),
                // ?123 as wide as enter, and the two spaces the same width.
                l(3).key("?123", Codes.SYMBOLS, BOTTOM_SIDE).key(",").apply {
                    if (emojiKey) key("emoji", Codes.EMOJI).key("space", Codes.SPACE, BOTTOM_SPACE - 1f) else key("space", Codes.SPACE, BOTTOM_SPACE)
                },
                r(0).chars("y u i o p"),
                // Right: H as far in as A. Staggered, delete is as wide as shift and B N M sit
                // next to it; lined up, B is under Y and delete is 2 wide.
                // With the apostrophe key, H steps in only half a key and the apostrophe is as
                // wide as what is left after L (half a key; a whole one when not staggered).
                if (apostrophe) r(1).skip(step).chars("h j k l").key("'", w = SPLIT_UNITS - 4f - step) else r(1).skip(inset).chars("h j k l"),
                r(2).skip(step).chars("b n m").key("del", Codes.DELETE, 2f - step),
                rightBottom(r(3)),
            )
            Page.SYMBOLS -> listOf(
                l(0).chars("1 2 3 4 5"),
                l(1).chars("@ # $ _ &"),
                l(2).key("=\\<", Codes.SYMBOLS2).chars("* \" : ;"),
                l(3).key("ABC", Codes.LETTERS, BOTTOM_SIDE).key(",").key("space", Codes.SPACE, BOTTOM_SPACE),
                r(0).chars("6 7 8 9 0"),
                r(1).chars("- + ( ) /"),
                r(2).chars("! ? '").key("del", Codes.DELETE, 2f),
                rightBottom(r(3)),
            )
            Page.SYMBOLS2 -> listOf(
                l(0).chars("~ ` | • √"),
                l(1).chars("π ÷ × ¶ ∆"),
                l(2).key("?123", Codes.SYMBOLS).chars("£ € ¥ ^"),
                l(3).key("ABC", Codes.LETTERS, BOTTOM_SIDE).key(",").key("space", Codes.SPACE, BOTTOM_SPACE),
                r(0).chars("° = { } \\"),
                r(1).chars("© ® ™ % ["),
                r(2).chars("] < >").key("del", Codes.DELETE, 2f),
                rightBottom(r(3)),
            )
        }
        rows.forEach { out.addAll(it.keys) }
        return out
    }

    /** Split bottom rows: ?123 (or ABC) and enter this wide, each space [BOTTOM_SPACE]. */
    private const val BOTTOM_SIDE = 1.5f
    private const val BOTTOM_SPACE = SPLIT_UNITS - 1f - BOTTOM_SIDE

    private fun rightBottom(r: RowBuilder) =
        r.key("space", Codes.SPACE, BOTTOM_SPACE).key(".").key("enter", Codes.ENTER, BOTTOM_SIDE)

    private fun buildFull(page: Page, numberRow: Boolean, emojiKey: Boolean): List<KeySpec> {
        val top = if (numberRow && page == Page.LETTERS) 1 else 0
        fun row(y: Int) = RowBuilder(0, (y + top).toFloat())
        val bottom = { label: String, code: Int ->
            row(3).key(label, code, 1.5f).key(",").key("space", Codes.SPACE, 5f).key(".").key("enter", Codes.ENTER, 1.5f)
        }
        val rows: List<RowBuilder> = when (page) {
            Page.LETTERS -> listOfNotNull(
                if (top == 1) RowBuilder(0, 0f).chars("1 2 3 4 5 6 7 8 9 0") else null,
                row(0).chars("q w e r t y u i o p"),
                row(1).skip(0.5f).chars("a s d f g h j k l"),
                row(2).key("shift", Codes.SHIFT, 1.5f).chars("z x c v b n m").key("del", Codes.DELETE, 1.5f),
                if (emojiKey) {
                    row(3).key("?123", Codes.SYMBOLS, 1.5f).key(",").key("emoji", Codes.EMOJI)
                        .key("space", Codes.SPACE, 4f).key(".").key("enter", Codes.ENTER, 1.5f)
                } else {
                    bottom("?123", Codes.SYMBOLS)
                },
            )
            Page.SYMBOLS -> listOf(
                row(0).chars("1 2 3 4 5 6 7 8 9 0"),
                row(1).chars("@ # $ _ & - + ( ) /"),
                row(2).key("=\\<", Codes.SYMBOLS2, 1.5f).chars("* \" ' : ; ! ?").key("del", Codes.DELETE, 1.5f),
                bottom("ABC", Codes.LETTERS),
            )
            Page.SYMBOLS2 -> listOf(
                row(0).chars("~ ` | • √ π ÷ × ¶ ∆"),
                row(1).chars("£ € ¥ ^ ° = { } \\ %"),
                row(2).key("?123", Codes.SYMBOLS, 1.5f).chars("© ® ™ [ ] < >").key("del", Codes.DELETE, 1.5f),
                bottom("ABC", Codes.LETTERS),
            )
        }
        return rows.flatMap { it.keys }
    }

    /** Gboard's long-press symbols for each letter. */
    val LETTER_HINTS: Map<Char, String> = mapOf(
        'q' to "1", 'w' to "2", 'e' to "3", 'r' to "4", 't' to "5",
        'y' to "6", 'u' to "7", 'i' to "8", 'o' to "9", 'p' to "0",
        'a' to "@", 's' to "#", 'd' to "$", 'f' to "_", 'g' to "&",
        'h' to "-", 'j' to "+", 'k' to "(", 'l' to ")",
        'z' to "*", 'x' to "\"", 'c' to "'", 'v' to ":", 'b' to ";", 'n' to "!", 'm' to "?",
    )

    /** Accented letters offered after the symbol. */
    val ACCENTS: Map<Char, String> = mapOf(
        'a' to "à á â ä æ ã å ā",
        'c' to "ç ć č",
        'e' to "è é ê ë ē ė ę",
        'i' to "î ï í ī į ì",
        'l' to "ł",
        'n' to "ñ ń",
        'o' to "ô ö ò ó œ ø ō õ",
        's' to "ß ś š",
        'u' to "û ü ù ú ū",
        'y' to "ÿ",
        'z' to "ž ź ż",
    )

    /** Long-press characters for punctuation, digits and symbols, keyed by key label. */
    val ALTERNATES: Map<String, String> = mapOf(
        "." to "? ! , ' \" : ; - / @ & # ( ) % + = … *",
        "'" to "\" ‘ ’ “ ” ‚ „ `",
        "1" to "¹ ½ ⅓ ¼ ⅛", "2" to "² ⅔", "3" to "³ ¾ ⅜", "4" to "⁴", "5" to "⅝",
        "7" to "⅞", "0" to "ⁿ ∅",
        "$" to "¢ € £ ¥ ₹ ₩ ₱", "-" to "– — _ ·", "+" to "±", "(" to "< { [", ")" to "> } ]",
        "*" to "† ‡ ★", "\"" to "„ “ ” « »", "!" to "¡", "?" to "¿", "%" to "‰",
        "=" to "≠ ≈ ∞", "/" to "\\", "&" to "§", "#" to "№", "•" to "♣ ♠ ♪ ♥ ♦",
        "^" to "← ↑ ↓ →", "°" to "′ ″", "<" to "≤ « ‹", ">" to "≥ » ›", "€" to "£ $ ¥ ¢",
    )
}

/** A key placed in view pixels. */
class PlacedKey(val spec: KeySpec, val left: Float, val top: Float, val right: Float, val bottom: Float) {
    val cx: Float get() = (left + right) / 2
    val cy: Float get() = (top + bottom) / 2
    val code: Int get() = spec.code

    /** Distance from a point to this key's cell (0 inside). */
    fun distanceTo(x: Float, y: Float): Float {
        val dx = max(0f, max(left - x, x - right))
        val dy = max(0f, max(top - y, y - bottom))
        return sqrt(dx * dx + dy * dy)
    }
}

/**
 * Keys laid out for a given view size. Split layouts pin the two halves to the left and right
 * edges, leaving the middle (where the fold's hinge is) empty.
 */
class KeyboardModel(
    val keys: List<PlacedKey>,
    val keyW: Float,
    val keyH: Float,
    val width: Float,
    val height: Float,
    val split: Boolean,
    val page: Page,
    /** The one-row layout was asked for (it shows only on the letters page). */
    val compact: Boolean = false,
) {
    /**
     * One-row letters page: the area of each letter group ([KeySpec.group]), indexed by group.
     * Empty on other layouts.
     */
    val columns: List<PlacedKey> = spans(keys.filter { it.spec.group >= 0 }.groupBy { it.spec.group })

    /** One-row letters page: the strip each half's letters are drawn on, indexed by half. */
    val strips: List<PlacedKey> = spans(keys.filter { it.spec.group >= 0 }.groupBy { it.spec.half })

    private fun spans(by: Map<Int, List<PlacedKey>>): List<PlacedKey> {
        if (by.isEmpty()) return emptyList()
        return List(by.keys.max() + 1) { i ->
            val ks = by.getValue(i)
            val first = ks.first().spec
            PlacedKey(
                KeySpec("", 0, first.half, first.x, first.y), ks.minOf { it.left }, ks.minOf { it.top },
                ks.maxOf { it.right }, ks.maxOf { it.bottom },
            )
        }
    }

    /** True when the letters are in one row (the one-row layout on its letters page). */
    val oneRow: Boolean get() = strips.isNotEmpty()

    /** The strip a one-row letter is drawn on, or null. */
    fun stripOf(key: PlacedKey): PlacedKey? = if (key.spec.group >= 0) strips.getOrNull(key.spec.half) else null

    /**
     * What a moving finger feels as one key ([SwipeFeel]): the key under it, or on the one-row
     * layout its letter's column, so a swipe ticks about as often as on the other layouts.
     */
    fun feelKeyAt(x: Float, y: Float): PlacedKey? = keyAt(x, y)?.let { columns.getOrNull(it.spec.group) ?: it }

    /** Letter key centers in key units, for the decoders. */
    val geometry: KeyGeometry by lazy {
        val cx = FloatArray(26)
        val cy = FloatArray(26)
        for (k in keys) if (k.spec.isLetter) {
            val i = k.code - 'a'.code
            cx[i] = k.cx / keyW
            cy[i] = k.cy / keyH
        }
        KeyGeometry(cx, cy)
    }

    val hasLetters: Boolean get() = page == Page.LETTERS

    /** Key under (x, y), or the nearest one within half a key. */
    fun keyAt(x: Float, y: Float): PlacedKey? {
        var best: PlacedKey? = null
        var bestD = Float.MAX_VALUE
        for (k in keys) {
            val d = k.distanceTo(x, y)
            if (d < bestD) {
                bestD = d
                best = k
            }
        }
        return if (bestD <= keyW * 0.5f) best else null
    }

    fun unitX(px: Float) = px / keyW
    fun unitY(py: Float) = py / keyH

    companion object {
        /**
         * @param width view width in px
         * @param letterRowH height of a letters-page row in px; pages with fewer rows get taller
         *   rows so every page has the same height
         * @param halfFraction width of each split half as a fraction of [width]
         * @param edgePad horizontal padding at the screen edges in px
         * @param topPad vertical padding above the first row in px
         * @param oneRowHeight one-row letters page: the letter row's height in rows
         * @param oneRowEdge one-row letters page: extra horizontal padding at the screen edges in px
         */
        fun place(
            page: Page,
            split: Boolean,
            width: Float,
            letterRowH: Float,
            halfFraction: Float,
            edgePad: Float,
            topPad: Float,
            bottomPad: Float,
            numberRow: Boolean = false,
            emojiKey: Boolean = false,
            stagger: Boolean = true,
            compact: Boolean = false,
            apostrophe: Boolean = false,
            oneRowHeight: Float = Layouts.ONE_ROW_HEIGHT,
            oneRowEdge: Float = 0f,
        ): KeyboardModel {
            val specs = Layouts.build(page, split, numberRow, emojiKey, stagger, compact, apostrophe)
            // Every page is as tall as the letters page, except on the one-row layout: there the
            // symbol pages keep their usual size (one-row symbols would be too small to hit).
            val rowsHigh =
                if (compact && page != Page.LETTERS) Layouts.rows(page, false) else Layouts.rows(Page.LETTERS, numberRow, compact)
            val oneRow = compact && page == Page.LETTERS
            // One-row letters page: the letter row is taller ([oneRowHeight] rows), and the keys
            // keep [oneRowEdge] more from the screen edges.
            val firstH = letterRowH * oneRowHeight
            val pad = if (oneRow) edgePad + oneRowEdge else edgePad
            val totalH = if (oneRow) firstH + letterRowH else letterRowH * rowsHigh
            val keyH = if (oneRow) letterRowH else totalH / Layouts.rows(page, numberRow, compact)
            fun rowTop(y: Float) = topPad + if (oneRow && y >= 1f) firstH + (y - 1f) * keyH else y * keyH
            fun rowH(y: Float) = if (oneRow && y < 1f) firstH else keyH
            val placed = ArrayList<PlacedKey>(specs.size)
            val keyW: Float
            if (split) {
                val halfW = width * halfFraction
                keyW = halfW / Layouts.SPLIT_UNITS
                val origin = floatArrayOf(pad, width - pad - halfW)
                for (s in specs) {
                    val l = origin[s.half] + s.x * keyW
                    val t = rowTop(s.y)
                    placed.add(PlacedKey(s, l, t, l + s.w * keyW, t + rowH(s.y)))
                }
            } else {
                keyW = (width - 2 * pad) / Layouts.FULL_UNITS
                for (s in specs) {
                    val l = pad + s.x * keyW
                    val t = rowTop(s.y)
                    placed.add(PlacedKey(s, l, t, l + s.w * keyW, t + rowH(s.y)))
                }
            }
            val height = topPad + totalH + bottomPad
            return KeyboardModel(placed, keyW, keyH, width, height, split, page, compact)
        }
    }
}
