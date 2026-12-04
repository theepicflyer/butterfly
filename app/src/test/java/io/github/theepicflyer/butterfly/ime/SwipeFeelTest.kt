package io.github.theepicflyer.butterfly.ime

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random
import kotlin.math.hypot
import kotlin.math.max

/** What a moving finger feels like: keys passing, corners, turns. */
class SwipeFeelTest {

    private class Rec : SwipeFeel.Out {
        val events = ArrayList<String>()
        val speeds = ArrayList<Float>()
        val times = ArrayList<Long>()
        override fun key(speed: Float, t: Long) {
            events.add("key"); speeds.add(speed); times.add(t)
        }
        override fun corner(degrees: Float, t: Long) { events.add("corner") }
        override fun turn(t: Long) { events.add("turn") }
        fun count(kind: String) = events.count { it == kind }
    }

    // The folded (cover screen) layout: 1080 px wide.
    private val m = KeyboardModel.place(Page.LETTERS, false, 1080f, 147f, 0.34f, 8f, 10f, 10f)

    private fun center(c: Char): Pair<Float, Float> = m.keys.single { it.code == c.code }.let { it.cx to it.cy }

    /** Slides through the centers of [keys] at [speed] key widths per second, sampled every 8 ms. */
    private fun slide(keys: String, speed: Float = 8f, jitterPx: Float = 0f, live: Boolean = true): Rec {
        val rec = Rec()
        val feel = SwipeFeel(rec)
        val rnd = Random(3)
        var t = 1000L
        val pts = keys.map(::center)
        feel.move(pts[0].first, pts[0].second, t, m, live)
        for (i in 1 until pts.size) {
            val (x0, y0) = pts[i - 1]
            val (x1, y1) = pts[i]
            val ms = hypot(x1 - x0, y1 - y0) / m.keyW / speed * 1000
            val steps = max(1, (ms / 8).toInt())
            for (s in 1..steps) {
                t += 8
                val f = s.toFloat() / steps
                val jx = (rnd.nextGaussian() * jitterPx).toFloat()
                val jy = (rnd.nextGaussian() * jitterPx).toFloat()
                feel.move(x0 + (x1 - x0) * f + jx, y0 + (y1 - y0) * f + jy, t, m, live)
            }
        }
        return rec
    }

    @Test
    fun aStraightSlideTicksOncePerKey() {
        val r = slide("qp", jitterPx = 2f)
        assertEquals(listOf("key"), r.events.distinct())
        assertEquals(9, r.count("key")) // w e r t y u i o p
    }

    @Test
    fun fasterSlidesTickSoonerAndHarder() {
        val slow = slide("qp", speed = 4f)
        val fast = slide("qp", speed = 20f)
        assertEquals(slow.count("key"), fast.count("key"))
        assertTrue(fast.times.last() - fast.times.first() < (slow.times.last() - slow.times.first()) / 3)
        assertTrue(fast.speeds.average() > 3 * slow.speeds.average())
    }

    @Test
    fun aBendIsACorner() {
        // Along the top row, then down to B.
        val r = slide("qtb", jitterPx = 2f)
        assertEquals(1, r.count("corner"))
        assertEquals(0, r.count("turn"))
    }

    @Test
    fun goingBackIsATurn() {
        // The E-R-E of "there", one key each way, then on to W.
        val r = slide("erw", jitterPx = 2f)
        assertEquals(1, r.count("turn"))
        assertEquals(0, r.count("corner"))
        val zig = slide("qtqt")
        assertEquals(2, zig.count("turn"))
    }

    @Test
    fun aRestingFingerFeelsNothing() {
        val rec = Rec()
        val feel = SwipeFeel(rec)
        val rnd = Random(5)
        val (x, y) = center('g')
        for (i in 0..100) {
            feel.move(x + (rnd.nextGaussian() * 3).toFloat(), y + (rnd.nextGaussian() * 3).toFloat(), 1000L + 8 * i, m, true)
        }
        assertTrue(rec.events.isEmpty())
    }

    @Test
    fun nothingBeforeTheTouchIsASwipe() {
        assertTrue(slide("qtb", live = false).events.isEmpty())
    }
}
