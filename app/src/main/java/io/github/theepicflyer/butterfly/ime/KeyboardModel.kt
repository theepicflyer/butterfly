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

/**
 * A key in layout units: x/w in key widths, y/h in rows. [half] is 0 (left/whole) or 1 (right).
 * A [seam] key is a split half's second key for a letter of the other half
 * ([KeyGeometry.altX], [KeyboardModel.seamKeys]): it types like the letter's own key, but is
 * drawn only if asked ([KeyboardModel.seamShown]).
 */
class KeySpec(val label: String, val code: Int, val half: Int, val x: Float, val y: Float, val w: Float = 1f, val seam: Boolean = false) {
    val isLetter: Boolean get() = code in 'a'.code..'z'.code

    /** Types a character (letters, digits, punctuation), as opposed to space and function keys. */
    val isChar: Boolean get() = code > ' '.code

    /** In the suggestion bar, above the keyboard ([Layouts.BAR_ROW]): one-row shift and delete, if set so. */
    val inBar: Boolean get() = y < 0f

    /** Small label in the corner: what a long press types first. */
    var hint: String? = null

    /** Characters offered by a long press, row by row from the one nearest the key. */
    var popup: List<String> = emptyList()

    /** Index in [popup] of the preselected character, placed over the key when there is room. */
    var popupFirst: Int = 0

    /**
     * On the one-row layout, letters of one QWERTY column (q a z, w s x, ...) share a group: a
     * swipe is felt once per group ([KeyboardModel.feelKeyAt]). -1 elsewhere.
     */
    var group: Int = -1
}

/** The pages of keys. [NUMBERS], [PHONE] and [DATE_TIME] are number pads, for fields that ask for them. */
enum class Page {
    LETTERS, SYMBOLS, SYMBOLS2, NUMBERS, PHONE, DATE_TIME;

    val isPad: Boolean get() = this == NUMBERS || this == PHONE || this == DATE_TIME
}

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
     * [compact], the letters page is one row of letters above the bottom row ([buildCompact]),
     * with shift and delete in the bottom row, or above the keys in the suggestion bar with
     * [barKeys]; other pages are unchanged.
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
        barKeys: Boolean = false,
    ): List<KeySpec> {
        val oneRow = compact && page == Page.LETTERS
        val keys = when {
            page.isPad -> buildPad(page, split)
            oneRow -> buildCompact(split, emojiKey, barKeys)
            split -> buildSplit(page, numberRow, emojiKey, stagger, apostrophe)
            else -> buildFull(page, numberRow, emojiKey)
        }
        // Nothing to hold on a pad: number fields refuse "½" and the like, so a digit pressed a
        // little long would be lost.
        if (page.isPad) return keys
        val digitsOnTop = numberRow && page == Page.LETTERS
        for (k in keys) {
            if (oneRow && k.isLetter) {
                // One-row letters have no hint (no room) and holding them opens nothing: a thumb
                // resting on a narrow letter would otherwise type a symbol it can't see.
                continue
            } else if (k.isLetter) {
                val c = k.code.toChar()
                val hint = LETTER_HINTS[c]
                k.hint = if (digitsOnTop && hint != null && hint[0].isDigit()) null else hint
                k.popup = listOfNotNull(hint) + (ACCENTS[c]?.split(' ') ?: emptyList())
            } else if (k.isChar) {
                k.popup = ALTERNATES[k.label]?.split(' ') ?: emptyList()
                k.popupFirst = ALTERNATE_FIRST[k.label] ?: 0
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

    /** Layout row of the keys that sit in the suggestion bar, above the keyboard ([KeySpec.inBar]). */
    const val BAR_ROW = -1f

    /** Width of a key in the suggestion bar, in key widths. */
    const val BAR_KEY_W = 1.25f

    /**
     * The one-row letters page: every letter in one row ([ROW_FULL], or [ROW_LEFT] and
     * [ROW_RIGHT] when split), all letters the same width, then a bottom row with shift and
     * delete. Split, it is the bottom row of the letters page with all rows, unchanged, so
     * thumbs find space, comma and period where they always are: shift and delete take half of
     * ?123 and enter. Full width, the space bar gives up two keys instead, and shift, ?123,
     * delete and enter are 1.25 keys each. With [barKeys], shift and delete go into the
     * suggestion bar ([BAR_ROW]: one each end) and the bottom row is unchanged on both. No
     * number row: the digits are on the symbols page.
     */
    private fun buildCompact(split: Boolean, emojiKey: Boolean, barKeys: Boolean): List<KeySpec> {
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
        } else {
            letters(0, ROW_FULL, FULL_UNITS)
        }
        if (!split && !barKeys) {
            out.addAll(
                RowBuilder(0, 1f).key("shift", Codes.SHIFT, 1.25f).key("?123", Codes.SYMBOLS, 1.25f).key(",").apply {
                    if (emojiKey) key("emoji", Codes.EMOJI).key("space", Codes.SPACE, 2f) else key("space", Codes.SPACE, 3f)
                }.key(".").key("del", Codes.DELETE, 1.25f).key("enter", Codes.ENTER, 1.25f).keys,
            )
            return out
        }
        val bottom = if (split) splitBottom(Page.LETTERS, 1f, emojiKey) else fullBottom(Page.LETTERS, 1f, emojiKey)
        for (k in bottom) {
            val halfW = k.w / 2
            when {
                barKeys -> out.add(k)
                k.code == Codes.SYMBOLS -> {
                    out.add(KeySpec("shift", Codes.SHIFT, k.half, k.x, k.y, halfW))
                    out.add(KeySpec(k.label, k.code, k.half, k.x + halfW, k.y, halfW))
                }
                k.code == Codes.ENTER -> {
                    out.add(KeySpec("del", Codes.DELETE, k.half, k.x, k.y, halfW))
                    out.add(KeySpec(k.label, k.code, k.half, k.x + halfW, k.y, halfW))
                }
                else -> out.add(k)
            }
        }
        if (barKeys) {
            out.add(KeySpec("shift", Codes.SHIFT, 0, 0f, BAR_ROW))
            out.add(KeySpec("del", Codes.DELETE, if (split) 1 else 0, 0f, BAR_ROW))
        }
        return out
    }

    /**
     * The characters of a number pad around its digits. [folded] are the keys left of 1 and 4
     * and [foldedEnd] the key right of 9; [unfolded] are the rows of the split layout's left
     * half and [unfoldedEnd] the key right of 6. [bottom] is the row under 7 8 9.
     */
    private class Pad(val folded: List<String>, val foldedEnd: String, val unfolded: List<String>, val unfoldedEnd: String, val bottom: String)

    private val PADS = mapOf(
        Page.NUMBERS to Pad(listOf("+", "-"), "%", listOf("+ * / =", "( ) % ^", "$ # : ;"), "-", ", 0 ."),
        Page.PHONE to Pad(listOf("+", "-"), ",", listOf("+ ( )", "/ .", ", ;"), "-", "* 0 #"),
        Page.DATE_TIME to Pad(listOf("-", "."), ",", listOf(". ,", "+ _", "( )"), "-", "/ 0 :"),
    )

    /**
     * A number pad: 1 2 3 on top, 0 at the bottom, delete and enter on the right. Full width, the
     * pad is five equal columns, with the digits in the middle. Split, all the digits are on the
     * right half, so one thumb types a number, and the symbols are on the left one. ABC leads to
     * the letters, whose ?123 leads back in number fields, and !?# to the symbols.
     */
    private fun buildPad(page: Page, split: Boolean): List<KeySpec> {
        val pad = PADS.getValue(page)
        val out = ArrayList<KeySpec>()
        val digits = listOf("1 2 3", "4 5 6", "7 8 9", pad.bottom)
        fun RowBuilder.spread(s: String, units: Float): RowBuilder {
            val chars = s.split(' ')
            for (c in chars) key(c, w = units / chars.size)
            return this
        }
        fun RowBuilder.end(y: Int, w: Float): RowBuilder = when (y) {
            0 -> key("del", Codes.DELETE, w)
            1 -> if (split) key(pad.unfoldedEnd, w = w) else key("space", Codes.SPACE, w)
            2 -> if (split) key("space", Codes.SPACE, w) else key(pad.foldedEnd, w = w)
            else -> key("enter", Codes.ENTER, w)
        }
        for (y in 0..3) {
            val row = RowBuilder(0, y.toFloat())
            if (split) {
                val w = SPLIT_UNITS / 4
                if (y < 3) row.spread(pad.unfolded[y], SPLIT_UNITS)
                else row.key("ABC", Codes.LETTERS, w).key("!?#", Codes.SYMBOLS, w).key("space", Codes.SPACE, 2 * w)
                out.addAll(row.keys)
                out.addAll(RowBuilder(1, y.toFloat()).spread(digits[y], SPLIT_UNITS * 0.75f).end(y, SPLIT_UNITS / 4).keys)
            } else {
                when (y) {
                    2 -> row.key("!?#", Codes.SYMBOLS, 2f)
                    3 -> row.key("ABC", Codes.LETTERS, 2f)
                    else -> row.key(pad.folded[y], w = 2f)
                }
                out.addAll(row.spread(digits[y], 6f).end(y, 2f).keys)
            }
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
                r(0).chars("y u i o p"),
                // Right: H as far in as A. Staggered, delete is as wide as shift and B N M sit
                // next to it; lined up, B is under Y and delete is 2 wide.
                // With the apostrophe key, H steps in only half a key and the apostrophe is as
                // wide as what is left after L (half a key; a whole one when not staggered).
                if (apostrophe) r(1).skip(step).chars("h j k l").key("'", w = SPLIT_UNITS - 4f - step) else r(1).skip(inset).chars("h j k l"),
                r(2).skip(step).chars("b n m").key("del", Codes.DELETE, 2f - step),
            )
            Page.SYMBOLS -> listOf(
                l(0).chars("1 2 3 4 5"),
                l(1).chars("@ # $ _ &"),
                l(2).key("=\\<", Codes.SYMBOLS2).chars("* \" : ;"),
                r(0).chars("6 7 8 9 0"),
                r(1).chars("- + ( ) /"),
                r(2).chars("! ? '").key("del", Codes.DELETE, 2f),
            )
            Page.SYMBOLS2 -> listOf(
                l(0).chars("~ ` | • √"),
                l(1).chars("π ÷ × ¶ ∆"),
                l(2).key("?123", Codes.SYMBOLS).chars("£ € ¥ ^"),
                r(0).chars("° = { } \\"),
                r(1).chars("© ® ™ % ["),
                r(2).chars("] < >").key("del", Codes.DELETE, 2f),
            )
            else -> error("$page is a pad")
        }
        rows.forEach { out.addAll(it.keys) }
        out.addAll(splitBottom(page, (3 + top).toFloat(), emojiKey))
        return out
    }

    /** Split bottom rows: ?123 (or ABC) and enter this wide, each space [BOTTOM_SPACE]. */
    private const val BOTTOM_SIDE = 1.5f
    private const val BOTTOM_SPACE = SPLIT_UNITS - 1f - BOTTOM_SIDE

    /**
     * The split bottom row of [page] at layout row [y], the same on every page: ?123 (ABC on the
     * symbol pages) as wide as enter, and the two spaces the same width. The one-row letters page
     * uses it too ([buildCompact]).
     */
    private fun splitBottom(page: Page, y: Float, emojiKey: Boolean): List<KeySpec> {
        val left = RowBuilder(0, y)
        if (page == Page.LETTERS) left.key("?123", Codes.SYMBOLS, BOTTOM_SIDE) else left.key("ABC", Codes.LETTERS, BOTTOM_SIDE)
        left.key(",")
        if (emojiKey && page == Page.LETTERS) left.key("emoji", Codes.EMOJI).key("space", Codes.SPACE, BOTTOM_SPACE - 1f) else left.key("space", Codes.SPACE, BOTTOM_SPACE)
        val right = RowBuilder(1, y).key("space", Codes.SPACE, BOTTOM_SPACE).key(".").key("enter", Codes.ENTER, BOTTOM_SIDE)
        return left.keys + right.keys
    }

    /** The full layout's bottom row of [page] at layout row [y] (also on the one-row letters page). */
    private fun fullBottom(page: Page, y: Float, emojiKey: Boolean): List<KeySpec> {
        val row = RowBuilder(0, y)
        if (page == Page.LETTERS) row.key("?123", Codes.SYMBOLS, 1.5f) else row.key("ABC", Codes.LETTERS, 1.5f)
        row.key(",")
        if (emojiKey && page == Page.LETTERS) row.key("emoji", Codes.EMOJI).key("space", Codes.SPACE, 4f) else row.key("space", Codes.SPACE, 5f)
        return row.key(".").key("enter", Codes.ENTER, 1.5f).keys
    }

    private fun buildFull(page: Page, numberRow: Boolean, emojiKey: Boolean): List<KeySpec> {
        val top = if (numberRow && page == Page.LETTERS) 1 else 0
        fun row(y: Int) = RowBuilder(0, (y + top).toFloat())
        val rows: List<RowBuilder> = when (page) {
            Page.LETTERS -> listOfNotNull(
                if (top == 1) RowBuilder(0, 0f).chars("1 2 3 4 5 6 7 8 9 0") else null,
                row(0).chars("q w e r t y u i o p"),
                row(1).skip(0.5f).chars("a s d f g h j k l"),
                row(2).key("shift", Codes.SHIFT, 1.5f).chars("z x c v b n m").key("del", Codes.DELETE, 1.5f),
            )
            Page.SYMBOLS -> listOf(
                row(0).chars("1 2 3 4 5 6 7 8 9 0"),
                row(1).chars("@ # $ _ & - + ( ) /"),
                row(2).key("=\\<", Codes.SYMBOLS2, 1.5f).chars("* \" ' : ; ! ?").key("del", Codes.DELETE, 1.5f),
            )
            Page.SYMBOLS2 -> listOf(
                row(0).chars("~ ` | • √ π ÷ × ¶ ∆"),
                row(1).chars("£ € ¥ ^ ° = { } \\ %"),
                row(2).key("?123", Codes.SYMBOLS, 1.5f).chars("© ® ™ [ ] < >").key("del", Codes.DELETE, 1.5f),
            )
            else -> error("$page is a pad")
        }
        return rows.flatMap { it.keys } + fullBottom(page, (3 + top).toFloat(), emojiKey)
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

    /**
     * Long-press characters for punctuation, digits and symbols, keyed by key label. Rows hold 8;
     * period's are Gboard's, in Gboard's places (the owner asked): the row nearest the key, then
     * the one above, with comma preselected ([ALTERNATE_FIRST]).
     */
    val ALTERNATES: Map<String, String> = mapOf(
        "." to "; / ( ) # ! , ? & % + \" - : ' @",
        "'" to "\" ‘ ’ “ ” ‚ „ `",
        "1" to "¹ ½ ⅓ ¼ ⅛", "2" to "² ⅔", "3" to "³ ¾ ⅜", "4" to "⁴", "5" to "⅝",
        "7" to "⅞", "0" to "ⁿ ∅",
        "$" to "¢ € £ ¥ ₹ ₩ ₱", "-" to "– — _ ·", "+" to "±", "(" to "< { [", ")" to "> } ]",
        "*" to "† ‡ ★", "\"" to "„ “ ” « »", "!" to "¡", "?" to "¿", "%" to "‰",
        "=" to "≠ ≈ ∞", "/" to "\\", "&" to "§", "#" to "№", "•" to "♣ ♠ ♪ ♥ ♦",
        "^" to "← ↑ ↓ →", "°" to "′ ″", "<" to "≤ « ‹", ">" to "≥ » ›", "€" to "£ $ ¥ ¢",
    )

    /** Preselected long-press character other than the first, by key label: see [KeySpec.popupFirst]. */
    val ALTERNATE_FIRST: Map<String, Int> = mapOf("." to 6)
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
    /** Split letters page: the seam keys ([KeySpec.seam]), not among [keys]. They type, drawn or not. */
    val seamKeys: List<PlacedKey> = emptyList(),
    /** [seamKeys] are drawn. */
    val seamShown: Boolean = false,
) {
    /** The keys drawn: [keys], and the seam keys if shown. */
    val drawn: List<PlacedKey> = if (seamShown) keys + seamKeys else keys

    /** Every key a touch can land on: [keys] and [seamKeys]. */
    private val targets: List<PlacedKey> = keys + seamKeys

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

    /** Keys drawn in the suggestion bar, above the view ([KeySpec.inBar]). */
    val barKeys: List<PlacedKey> = keys.filter { it.spec.inBar }

    /** True when the letters are in one row (the one-row layout on its letters page). */
    val oneRow: Boolean get() = strips.isNotEmpty()

    /** The strip a one-row letter is drawn on, or null. */
    fun stripOf(key: PlacedKey): PlacedKey? = if (key.spec.group >= 0) strips.getOrNull(key.spec.half) else null

    /**
     * What a moving finger feels as one key ([SwipeFeel]): the key under it, or on the one-row
     * layout its letter's column, so a swipe ticks about as often as on the other layouts.
     */
    fun feelKeyAt(x: Float, y: Float): PlacedKey? =
        keyAt(x, y)?.takeIf { it in drawn }?.let { columns.getOrNull(it.spec.group) ?: it }

    /** Letter key centers in key units, for the decoders; it derives the seam keys from them. */
    val geometry: KeyGeometry by lazy { geometryOf(keys, keyW, keyH) }

    val hasLetters: Boolean get() = page == Page.LETTERS

    /**
     * Key under (x, y), or the nearest one within half a key. Keys in the suggestion bar
     * ([KeySpec.inBar], above the view), if any, are found only from above the view, and only
     * they are.
     */
    fun keyAt(x: Float, y: Float): PlacedKey? {
        var best: PlacedKey? = null
        var bestD = Float.MAX_VALUE
        val inBar = y < 0f && barKeys.isNotEmpty()
        for (k in targets) {
            if (k.spec.inBar != inBar) continue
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
         * @param oneRowEdge one-row letters page: extra horizontal padding for the letters at the
         *   screen edges in px (the bottom row stays where it is on the other layouts)
         * @param barKeys one-row letters page: shift and delete go in the suggestion bar
         * @param barH height of the suggestion bar in px; keys there are placed above the view
         * @param barInset space at each end of the suggestion bar kept for its own icons, in px
         * @param seamShown split letters page: draw the seam keys ([KeySpec.seam]), which type either way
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
            barKeys: Boolean = false,
            barH: Float = 0f,
            barInset: Float = 0f,
            seamShown: Boolean = false,
        ): KeyboardModel {
            val specs = Layouts.build(page, split, numberRow, emojiKey, stagger, compact, apostrophe, barKeys)
            // Every page is as tall as the letters page, except on the one-row layout: there the
            // symbol pages keep their usual size (one-row symbols would be too small to hit).
            val rowsHigh =
                if (compact && page != Page.LETTERS) Layouts.rows(page, false) else Layouts.rows(Page.LETTERS, numberRow, compact)
            val oneRow = compact && page == Page.LETTERS
            // One-row letters page: the letter row is taller ([oneRowHeight] rows), and the letters
            // keep [oneRowEdge] more from the screen edges. The bottom row is placed as on the
            // other layouts.
            val firstH = letterRowH * oneRowHeight
            val totalH = if (oneRow) firstH + letterRowH else letterRowH * rowsHigh
            val keyH = if (oneRow) letterRowH else totalH / Layouts.rows(page, numberRow, compact)
            fun rowTop(y: Float) = topPad + if (oneRow && y >= 1f) firstH + (y - 1f) * keyH else y * keyH
            fun rowH(y: Float) = if (oneRow && y < 1f) firstH else keyH
            val placed = ArrayList<PlacedKey>(specs.size)
            val keyW = if (split) width * halfFraction / Layouts.SPLIT_UNITS else (width - 2 * edgePad) / Layouts.FULL_UNITS
            for (s in specs) {
                if (s.inBar) {
                    // One at each end of the bar, inside the room the bar keeps for its icons.
                    val w = keyW * Layouts.BAR_KEY_W
                    val l = if (s.code == Codes.SHIFT) barInset else width - barInset - w
                    placed.add(PlacedKey(s, l, -barH, l + w, 0f))
                    continue
                }
                val pad = if (oneRow && s.y < 1f) edgePad + oneRowEdge else edgePad
                val t = rowTop(s.y)
                if (split) {
                    val halfW = width * halfFraction
                    val l = (if (s.half == 0) pad else width - pad - halfW) + s.x * keyW
                    placed.add(PlacedKey(s, l, t, l + s.w * keyW, t + rowH(s.y)))
                } else {
                    val unit = (width - 2 * pad) / Layouts.FULL_UNITS
                    val l = pad + s.x * unit
                    placed.add(PlacedKey(s, l, t, l + s.w * unit, t + rowH(s.y)))
                }
            }
            val seams = if (split && page == Page.LETTERS && !oneRow) seamKeys(placed, keyW, keyH) else emptyList()
            val height = topPad + totalH + bottomPad
            return KeyboardModel(placed, keyW, keyH, width, height, split, page, compact, seams, seamShown)
        }

        private fun geometryOf(keys: List<PlacedKey>, keyW: Float, keyH: Float): KeyGeometry {
            val cx = FloatArray(26)
            val cy = FloatArray(26)
            for (k in keys) if (k.spec.isLetter) {
                val i = k.code - 'a'.code
                cx[i] = k.cx / keyW
                cy[i] = k.cy / keyH
            }
            return KeyGeometry(cx, cy)
        }

        /**
         * The seam keys, where the decoder has them ([KeyGeometry.seamCopies]): a key's size,
         * centered there, with the letter's hint and long-press characters.
         */
        private fun seamKeys(placed: List<PlacedKey>, keyW: Float, keyH: Float): List<PlacedKey> {
            val geo = geometryOf(placed, keyW, keyH)
            if (!geo.hasSeam) return emptyList()
            val out = ArrayList<PlacedKey>()
            for (k in 0 until 26) {
                if (!geo.hasAlt(k)) continue
                val own = placed.first { it.code == 'a'.code + k && it.spec.isLetter }
                val spec = KeySpec(own.spec.label, own.code, geo.altSide(k), own.spec.x, own.spec.y, seam = true)
                spec.hint = own.spec.hint
                spec.popup = own.spec.popup
                spec.popupFirst = own.spec.popupFirst
                val x = geo.altX[k] * keyW
                val y = geo.altY[k] * keyH
                out.add(PlacedKey(spec, x - keyW / 2, y - (own.bottom - own.top) / 2, x + keyW / 2, y + (own.bottom - own.top) / 2))
            }
            return out
        }
    }
}
