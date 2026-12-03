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
    const val SPACE = ' '.code
}

/** A key in layout units: x/w in key widths, y/h in rows. [half] is 0 (left/whole) or 1 (right). */
class KeySpec(val label: String, val code: Int, val half: Int, val x: Float, val y: Float, val w: Float = 1f) {
    val isLetter: Boolean get() = code in 'a'.code..'z'.code
}

enum class Page { LETTERS, SYMBOLS, SYMBOLS2 }

/** Static key layouts: a split one for the unfolded screen and a full one for narrow screens. */
object Layouts {
    const val ROWS = 4
    const val SPLIT_UNITS = 5f
    const val FULL_UNITS = 10f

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

    fun build(page: Page, split: Boolean): List<KeySpec> = if (split) buildSplit(page) else buildFull(page)

    private fun buildSplit(page: Page): List<KeySpec> {
        val out = ArrayList<KeySpec>()
        fun l(y: Int) = RowBuilder(0, y.toFloat())
        fun r(y: Int) = RowBuilder(1, y.toFloat())
        val rows: List<RowBuilder> = when (page) {
            Page.LETTERS -> listOf(
                l(0).chars("q w e r t"),
                l(1).chars("a s d f g"),
                l(2).key("shift", Codes.SHIFT).chars("z x c v"),
                l(3).key("?123", Codes.SYMBOLS).key(",").key("space", Codes.SPACE, 3f),
                r(0).chars("y u i o p"),
                r(1).chars("h j k l '"),
                r(2).chars("b n m").key("del", Codes.DELETE, 2f),
                r(3).key("space", Codes.SPACE, 2f).key(".").key("enter", Codes.ENTER, 2f),
            )
            Page.SYMBOLS -> listOf(
                l(0).chars("1 2 3 4 5"),
                l(1).chars("@ # $ _ &"),
                l(2).key("=\\<", Codes.SYMBOLS2).chars("* \" : ;"),
                l(3).key("ABC", Codes.LETTERS).key(",").key("space", Codes.SPACE, 3f),
                r(0).chars("6 7 8 9 0"),
                r(1).chars("- + ( ) /"),
                r(2).chars("! ? '").key("del", Codes.DELETE, 2f),
                r(3).key("space", Codes.SPACE, 2f).key(".").key("enter", Codes.ENTER, 2f),
            )
            Page.SYMBOLS2 -> listOf(
                l(0).chars("~ ` | • √"),
                l(1).chars("π ÷ × ¶ ∆"),
                l(2).key("?123", Codes.SYMBOLS).chars("£ € ¥ ^"),
                l(3).key("ABC", Codes.LETTERS).key(",").key("space", Codes.SPACE, 3f),
                r(0).chars("° = { } \\"),
                r(1).chars("© ® ™ % ["),
                r(2).chars("] < >").key("del", Codes.DELETE, 2f),
                r(3).key("space", Codes.SPACE, 2f).key(".").key("enter", Codes.ENTER, 2f),
            )
        }
        rows.forEach { out.addAll(it.keys) }
        return out
    }

    private fun buildFull(page: Page): List<KeySpec> {
        fun row(y: Int) = RowBuilder(0, y.toFloat())
        val bottom = { label: String, code: Int ->
            row(3).key(label, code, 1.5f).key(",").key("space", Codes.SPACE, 5f).key(".").key("enter", Codes.ENTER, 1.5f)
        }
        val rows: List<RowBuilder> = when (page) {
            Page.LETTERS -> listOf(
                row(0).chars("q w e r t y u i o p"),
                row(1).skip(0.5f).chars("a s d f g h j k l"),
                row(2).key("shift", Codes.SHIFT, 1.5f).chars("z x c v b n m").key("del", Codes.DELETE, 1.5f),
                bottom("?123", Codes.SYMBOLS),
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
) {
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
         * @param keyH row height in px
         * @param halfFraction width of each split half as a fraction of [width]
         * @param edgePad horizontal padding at the screen edges in px
         * @param topPad vertical padding above the first row in px
         */
        fun place(
            page: Page,
            split: Boolean,
            width: Float,
            keyH: Float,
            halfFraction: Float,
            edgePad: Float,
            topPad: Float,
            bottomPad: Float,
        ): KeyboardModel {
            val specs = Layouts.build(page, split)
            val placed = ArrayList<PlacedKey>(specs.size)
            val keyW: Float
            if (split) {
                val halfW = width * halfFraction
                keyW = halfW / Layouts.SPLIT_UNITS
                val origin = floatArrayOf(edgePad, width - edgePad - halfW)
                for (s in specs) {
                    val l = origin[s.half] + s.x * keyW
                    val t = topPad + s.y * keyH
                    placed.add(PlacedKey(s, l, t, l + s.w * keyW, t + keyH))
                }
            } else {
                keyW = (width - 2 * edgePad) / Layouts.FULL_UNITS
                for (s in specs) {
                    val l = edgePad + s.x * keyW
                    val t = topPad + s.y * keyH
                    placed.add(PlacedKey(s, l, t, l + s.w * keyW, t + keyH))
                }
            }
            val height = topPad + Layouts.ROWS * keyH + bottomPad
            return KeyboardModel(placed, keyW, keyH, width, height, split, page)
        }
    }
}
