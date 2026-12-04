package io.github.theepicflyer.butterfly.ime

import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.exp
import kotlin.math.hypot

/**
 * Reads one moving finger for haptic feedback ([Haptics.swipeKey] and friends), so a swipe
 * can be felt, not just seen. Three kinds of event, from soft to strong:
 *
 * - **Key**: the finger moved onto another key, like running a finger over keycaps. Ticks
 *   come as fast as keys go by, so speed is felt as their rate.
 * - **Corner**: the path bent by [CORNER_DEG] or more. Swiped letters sit at corners.
 * - **Turn**: the path bent by [TURN_DEG] or more, doubling back (the E-R-E of "there").
 *
 * Distances are in key widths, so folded and split feel the same. Positions are view pixels.
 * On the one-row layout a "key" is a QWERTY column (q a z, ...; [KeyboardModel.feelKeyAt]), so
 * a swipe ticks about as often as on the other layouts, not once per narrow letter.
 */
class SwipeFeel(private val out: Out) {

    interface Out {
        /** Moved onto another key, at [speed] key widths per second. */
        fun key(speed: Float, t: Long)

        /** The path bent by [degrees], between [CORNER_DEG] and [TURN_DEG]. */
        fun corner(degrees: Float, t: Long)

        /** The path doubled back. */
        fun turn(t: Long)
    }

    private var key: PlacedKey? = null

    // The finger's position smoothed over about SMOOTH_MS, which takes out touch jitter.
    private var sx = 0f
    private var sy = 0f
    private var lastT = 0L
    private var started = false

    /** Key widths per second, smoothed over about [SPEED_MS]. */
    var speed = 0f
        private set

    // The path resampled every STEP key widths (newest last), for finding bends.
    private val px = FloatArray(RING)
    private val py = FloatArray(RING)
    private var n = 0
    private var armed = true
    private var peak = 0f
    private var peakAge = 0

    /**
     * The finger is at ([x], [y]) at time [t]. The first call is where it landed. Events are
     * reported only while [live] (once the touch has become a swipe), but the path is
     * followed from the start.
     */
    fun move(x: Float, y: Float, t: Long, model: KeyboardModel, live: Boolean) {
        val unit = model.keyW
        if (!started) {
            started = true
            key = model.feelKeyAt(x, y)
            sx = x; sy = y; lastT = t
            push(x, y)
            return
        }
        val dt = t - lastT
        if (dt > 0) {
            val a = 1f - exp(-dt / SMOOTH_MS)
            val nx = sx + a * (x - sx)
            val ny = sy + a * (y - sy)
            val inst = hypot(nx - sx, ny - sy) / unit / (dt / 1000f)
            speed += (1f - exp(-dt / SPEED_MS)) * (inst - speed)
            sx = nx; sy = ny
            lastT = t
        }

        // A new key counts once the finger is clearly off the old one, so a path along the
        // line between two keys doesn't buzz.
        val k = model.feelKeyAt(x, y)
        if (k !== key && (key?.distanceTo(x, y) ?: Float.MAX_VALUE) > MARGIN * unit) {
            key = k
            if (k != null && live) out.key(speed, t)
        }

        // Resample the smoothed path, then compare the heading into each new point with the
        // heading out of it.
        val step = STEP * unit
        while (true) {
            val i = (n - 1) % RING
            val dx = sx - px[i]
            val dy = sy - py[i]
            val d = hypot(dx, dy)
            if (d < step) break
            push(px[i] + dx / d * step, py[i] + dy / d * step)
            bend(live, t)
        }
    }

    private fun push(x: Float, y: Float) {
        px[n % RING] = x
        py[n % RING] = y
        n++
    }

    private fun bend(live: Boolean, t: Long) {
        if (n < 2 * SPAN + 1) return
        val a = (n - 1 - 2 * SPAN) % RING
        val b = (n - 1 - SPAN) % RING
        val c = (n - 1) % RING
        val inX = px[b] - px[a]
        val inY = py[b] - py[a]
        val outX = px[c] - px[b]
        val outY = py[c] - py[b]
        val deg = abs(Math.toDegrees(atan2(inX * outY - inY * outX, inX * outX + inY * outY).toDouble()).toFloat())
        if (!armed) {
            if (deg < REARM_DEG) armed = true
            return
        }
        if (peak == 0f) {
            if (deg >= CORNER_DEG) {
                peak = deg
                peakAge = 0
            }
        } else {
            peak = maxOf(peak, deg)
            peakAge++
        }
        // Report at the sharpest point of the bend: when the angle stops growing, or at once
        // for a turn (it can't get any more definite).
        if (peak > 0f && (peak >= TURN_DEG || deg < peak || peakAge >= SPAN)) {
            if (live) {
                if (peak >= TURN_DEG) out.turn(t) else out.corner(peak, t)
            }
            peak = 0f
            armed = false
        }
    }

    companion object {
        // Measured over rounded, sampled paths, a sharp 60° bend reads as about 50°.
        const val CORNER_DEG = 40f
        const val TURN_DEG = 130f
        private const val REARM_DEG = 20f

        /** Resampling step, in key widths. */
        private const val STEP = 0.1f

        /** Steps on each side of a point when measuring a bend (0.3 key widths). */
        private const val SPAN = 3
        private const val RING = 4 * SPAN

        /** How far past a key's edge the finger must be before the next key counts. */
        private const val MARGIN = 0.15f
        private const val SPEED_MS = 40f
        private const val SMOOTH_MS = 12f
    }
}
