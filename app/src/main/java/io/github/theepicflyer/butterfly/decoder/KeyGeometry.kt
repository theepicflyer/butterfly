package io.github.theepicflyer.butterfly.decoder

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Centers of the 26 letter keys in "key units": x is measured in key widths and y in key
 * heights, so every letter key is a 1x1 cell. Index 0 = 'a' ... 25 = 'z'.
 */
class KeyGeometry(val cx: FloatArray, val cy: FloatArray) {
    init {
        require(cx.size == 26 && cy.size == 26)
    }

    /**
     * The row's y when every letter is on one row (the one-row layout), else null. Then only
     * x carries information: the decoders read touches as if they were on that row.
     */
    val rowY: Float? = cy[0].takeIf { y -> cy.all { abs(it - y) < 1e-3f } }

    /** [ys] moved onto the row when the letters are on one row; otherwise [ys] itself. */
    fun onRow(ys: FloatArray): FloatArray {
        val r = rowY ?: return ys
        return FloatArray(ys.size) { r }
    }

    /** [s] moved onto the row when the letters are on one row; otherwise [s] itself. */
    fun onRow(s: Stroke): Stroke = if (rowY == null) s else Stroke(s.xs, onRow(s.ys), s.ts)

    fun dist(key: Int, x: Float, y: Float): Float {
        val dx = cx[key] - x
        val dy = cy[key] - y
        return sqrt(dx * dx + dy * dy)
    }

    fun nearestKey(x: Float, y: Float): Int {
        var best = 0
        var bestD = Float.MAX_VALUE
        for (k in 0 until 26) {
            val d = dist(k, x, y)
            if (d < bestD) {
                bestD = d
                best = k
            }
        }
        return best
    }

    /**
     * Bitmask of keys the user plausibly meant with a touch at (x, y): the nearest key plus
     * any key at most [margin] farther away, capped at [maxRadius].
     */
    fun candidateMask(x: Float, y: Float, margin: Float, maxRadius: Float): Int {
        var best = Float.MAX_VALUE
        for (k in 0 until 26) best = min(best, dist(k, x, y))
        val limit = max(min(best + margin, maxRadius), best + 1e-3f)
        var mask = 0
        for (k in 0 until 26) if (dist(k, x, y) <= limit) mask = mask or (1 shl k)
        return mask
    }

    companion object {
        /** Letters typed by the left thumb in two-thumb mode; everything else is the right thumb. */
        const val LEFT_LETTERS = "qwertasdfgzxcv"

        /** Which thumb owns each letter: 0 = left, 1 = right. */
        val SIDE: IntArray = IntArray(26) { if (LEFT_LETTERS.indexOf('a' + it) >= 0) 0 else 1 }

        fun keyIndex(c: Char): Int = if (c in 'a'..'z') c - 'a' else -1
    }
}

/** One finger's continuous touch, in key units, with timestamps in milliseconds. */
class Stroke(val xs: FloatArray, val ys: FloatArray, val ts: LongArray) {
    init {
        require(xs.isNotEmpty() && xs.size == ys.size && xs.size == ts.size)
    }

    val size: Int get() = xs.size
    val startTime: Long get() = ts[0]
    val endTime: Long get() = ts[size - 1]

    /** Largest distance from the touch-down point, in key units. */
    fun maxDisplacement(): Float {
        var m = 0f
        for (i in 1 until size) {
            val dx = xs[i] - xs[0]
            val dy = ys[i] - ys[0]
            m = max(m, sqrt(dx * dx + dy * dy))
        }
        return m
    }

    fun pathLength(): Float {
        var l = 0f
        for (i in 1 until size) {
            val dx = xs[i] - xs[i - 1]
            val dy = ys[i] - ys[i - 1]
            l += sqrt(dx * dx + dy * dy)
        }
        return l
    }
}
