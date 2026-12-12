package io.github.theepicflyer.butterfly.decoder

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Centers of the 26 letter keys in "key units": x is measured in key widths and y in key
 * heights, so every letter key is a 1x1 cell. Index 0 = 'a' ... 25 = 'z'.
 *
 * Split, each half also has invisible keys for the other half's nearest letters ([SEAM]): the
 * left half types Y, H and B just past T, G and V, the right half T, G and V just before Y, H
 * and B, as on the iPad's split keyboard. A thumb used to another split keyboard (B on the left)
 * or reaching across finds them there. [altX]/[altY] are their centers (NaN for other letters),
 * derived from the letters' own centers ([seamCopies]) unless given (moved by
 * [TouchOffsets.apply]).
 */
class KeyGeometry(val cx: FloatArray, val cy: FloatArray, alt: Pair<FloatArray, FloatArray>? = null) {
    init {
        require(cx.size == 26 && cy.size == 26)
    }

    val altX: FloatArray
    val altY: FloatArray

    init {
        val a = alt ?: seamCopies(cx, cy)
        altX = a.first
        altY = a.second
    }

    /** True if a letter has a second key ([altX]): the split layout, with room in the middle. */
    val hasSeam: Boolean = altX.any { !it.isNaN() }

    fun hasAlt(key: Int): Boolean = !altX[key].isNaN()

    /** The half a letter's second key is on: the other half from its own ([SIDE]). */
    fun altSide(key: Int): Int = 1 - SIDE[key]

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

    /** Distance from (x, y) to the letter's key, or to its second key ([altX]) if that is nearer. */
    fun dist(key: Int, x: Float, y: Float): Float {
        val dx = cx[key] - x
        val dy = cy[key] - y
        val d = sqrt(dx * dx + dy * dy)
        if (altX[key].isNaN()) return d
        val ax = altX[key] - x
        val ay = altY[key] - y
        return min(d, sqrt(ax * ax + ay * ay))
    }

    /** Which half (0 = left) the key nearest (x, y) is on, a second key counting for its own half. */
    fun sideAt(x: Float, y: Float): Int {
        var best = Float.MAX_VALUE
        var side = 0
        for (k in 0 until 26) {
            val dx = cx[k] - x
            val dy = cy[k] - y
            val d = dx * dx + dy * dy
            if (d < best) { best = d; side = SIDE[k] }
            if (altX[k].isNaN()) continue
            val ax = altX[k] - x
            val ay = altY[k] - y
            val e = ax * ax + ay * ay
            if (e < best) { best = e; side = altSide(k) }
        }
        return side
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

        /**
         * The letters next to the gap that the other half has a second key for, each with the
         * letter beside which its second key sits and that letter's neighbor away from the gap:
         * the second key is one step past the letter, the way the row runs.
         */
        val SEAM: List<Triple<Char, Char, Char>> = listOf(
            Triple('y', 't', 'r'), Triple('h', 'g', 'f'), Triple('b', 'v', 'c'),
            Triple('t', 'y', 'u'), Triple('g', 'h', 'j'), Triple('v', 'b', 'n'),
        )

        /**
         * T and Y at least this many keys apart (center to center) leave room in the middle for
         * both halves' second keys and a key between them.
         */
        const val SEAM_GAP = 4f

        /** Second keys' centers ([SEAM]) for these letter centers; all NaN unless split with room. */
        fun seamCopies(cx: FloatArray, cy: FloatArray): Pair<FloatArray, FloatArray> {
            val ax = FloatArray(26) { Float.NaN }
            val ay = FloatArray(26) { Float.NaN }
            val t = 't' - 'a'
            val y = 'y' - 'a'
            val oneRow = cy.all { abs(it - cy[0]) < 1e-3f }
            if (oneRow || cx[y] - cx[t] < SEAM_GAP) return ax to ay
            for ((letter, beside, away) in SEAM) {
                val k = letter - 'a'
                val b = beside - 'a'
                val w = away - 'a'
                ax[k] = 2 * cx[b] - cx[w]
                ay[k] = 2 * cy[b] - cy[w]
            }
            return ax to ay
        }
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
