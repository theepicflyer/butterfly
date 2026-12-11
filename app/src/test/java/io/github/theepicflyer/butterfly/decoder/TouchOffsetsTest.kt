package io.github.theepicflyer.butterfly.decoder

import io.github.theepicflyer.butterfly.ime.KeyboardModel
import io.github.theepicflyer.butterfly.ime.Page
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class TouchOffsetsTest {
    private fun geo(split: Boolean, stagger: Boolean = true, compact: Boolean = false, numberRow: Boolean = false) =
        KeyboardModel.place(Page.LETTERS, split, if (split) 2076f else 1080f, 140f, 0.34f, 8f, 0f, 0f,
            numberRow = numberRow, stagger = stagger, compact = compact).geometry

    private fun k(c: Char) = c - 'a'

    /** One finger from [a] to [b], landing [dx], [dy] off both. */
    private fun stroke(g: KeyGeometry, a: Char, b: Char, dx: Float, dy: Float) = Stroke(
        floatArrayOf(g.cx[k(a)] + dx, g.cx[k(b)] + dx), floatArrayOf(g.cy[k(a)] + dy, g.cy[k(b)] + dy), longArrayOf(0, 200),
    )

    @Test
    fun layoutsAreToldApart() {
        assertTrue(TouchOffsets.isSplit(geo(true)))
        assertTrue(TouchOffsets.isSplit(geo(true, compact = true)))
        assertFalse(TouchOffsets.isSplit(geo(false)))
        assertFalse(TouchOffsets.isSplit(geo(false, compact = true)))
        val keys = listOf(geo(true), geo(true, stagger = false), geo(false), geo(true, compact = true), geo(false, compact = true))
            .map { TouchOffsets.layoutKey(it) }
        assertEquals(keys.size, keys.toSet().size)
        // The number row moves every letter alike.
        assertEquals(TouchOffsets.layoutKey(geo(true)), TouchOffsets.layoutKey(geo(true, numberRow = true)))
        // And the width doesn't matter, only where the keys are in key units.
        val narrow = KeyboardModel.place(Page.LETTERS, true, 1800f, 120f, 0.34f, 8f, 0f, 0f).geometry
        assertEquals(TouchOffsets.layoutKey(geo(true)), TouchOffsets.layoutKey(narrow))
    }

    @Test
    fun learnsWhereEachThumbLands() {
        val g = geo(true)
        val o = TouchOffsets()
        assertSame(g, o.apply(g))
        // Right thumb lands 0.6 right on H and L ("hill" one-thumbed), left thumb on target.
        repeat(20) {
            o.learn(listOf(stroke(g, 'h', 'l', 0.6f, 0f)), g, "hill")
            o.learn(listOf(stroke(g, 'w', 'e', 0f, 0f)), g, "we")
        }
        val a = o.apply(g)
        assertEquals(g.cx[k('h')] + 0.6f, a.cx[k('h')], 0.06f)
        assertEquals(g.cx[k('w')], a.cx[k('w')], 0.01f)
        // A right-hand key with no samples of its own follows its half.
        assertTrue(a.cx[k('p')] - g.cx[k('p')] > 0.3f)
        assertEquals(g.cx[k('q')], a.cx[k('q')], 0.01f)
        // Another layout is untouched.
        val other = geo(true, stagger = false)
        assertSame(other, o.apply(other))
        // Saved and restored, it moves keys the same.
        val back = TouchOffsets().apply { restore(o.save()) }.apply(g)
        for (i in 0 until 26) assertEquals(a.cx[i], back.cx[i], 1e-4f)
        o.clear()
        assertSame(g, o.apply(g))
    }

    @Test
    fun oneRowMovesKeysAlongTheRowOnly() {
        val g = geo(false, compact = true)
        assertNotEquals(null, g.rowY)
        val o = TouchOffsets()
        repeat(10) { o.learn(listOf(stroke(g, 'h', 'l', 0.3f, 0.4f)), g, "hill") }
        val a = o.apply(g)
        assertEquals(g.rowY, a.rowY)
        assertTrue(a.cx[k('h')] > g.cx[k('h')] + 0.2f)
    }

    @Test
    fun oldHabitsFade() {
        val g = geo(false)
        val o = TouchOffsets()
        repeat(200) { o.learn(listOf(stroke(g, 'h', 'l', -0.5f, 0f)), g, "hill") }
        repeat(100) { o.learn(listOf(stroke(g, 'h', 'l', 0.5f, 0f)), g, "hill") }
        assertTrue(o.apply(g).cx[k('h')] > g.cx[k('h')] + 0.3f)
    }
}
