package io.github.theepicflyer.butterfly.decoder

import io.github.theepicflyer.butterfly.ime.KeyboardModel
import io.github.theepicflyer.butterfly.ime.Page
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The split halves' second keys for the letters next to the gap ([KeyGeometry.SEAM]). */
class SeamKeysTest {
    private fun geo(split: Boolean = true, stagger: Boolean = true, compact: Boolean = false, width: Float = 2076f, half: Float = 0.34f) =
        KeyboardModel.place(Page.LETTERS, split, width, 140f, half, 31f, 0f, 0f, stagger = stagger, compact = compact).geometry

    private fun k(c: Char) = c - 'a'

    private fun plain(g: KeyGeometry) = KeyGeometry(g.cx, g.cy, FloatArray(26) { Float.NaN } to FloatArray(26) { Float.NaN })

    /** One stroke through these points, 60 ms apart. */
    private fun stroke(vararg p: Pair<Float, Float>) =
        Stroke(FloatArray(p.size) { p[it].first }, FloatArray(p.size) { p[it].second }, LongArray(p.size) { 60L * it })

    private fun KeyGeometry.at(c: Char) = cx[k(c)] to cy[k(c)]

    @Test
    fun secondKeysSitOneStepPastTheGapLetters() {
        for (stagger in listOf(true, false)) {
            val g = geo(stagger = stagger)
            assertTrue(g.hasSeam)
            // Left: Y, H, B one key past T, G, V along their rows; right: T, G, V one key before Y, H, B.
            for ((letter, beside, away) in KeyGeometry.SEAM) {
                assertEquals(2 * g.cx[k(beside)] - g.cx[k(away)], g.altX[k(letter)], 1e-4f)
                assertEquals(g.cy[k(beside)], g.altY[k(letter)], 1e-4f)
                assertEquals(1 - KeyGeometry.SIDE[k(letter)], g.altSide(k(letter)))
            }
            assertEquals(6, (0 until 26).count { g.hasAlt(it) })
            // Nearer the gap than the letter's own half.
            assertTrue(g.altX[k('b')] < g.cx[k('b')] && g.altX[k('t')] > g.cx[k('t')])
        }
        // Not on the full layout, one row, or with halves too wide to fit them in the middle. The
        // folded screen split (the default 34%) has room.
        assertFalse(geo(split = false, width = 1080f).hasSeam)
        assertFalse(geo(compact = true).hasSeam)
        assertFalse(geo(half = 0.45f).hasSeam)
        assertTrue(geo(width = 1080f).hasSeam)
    }

    @Test
    fun distancesAndSidesCountTheSecondKey() {
        val g = geo()
        val (bx, by) = g.altX[k('b')] to g.altY[k('b')]
        assertEquals(0f, g.dist(k('b'), bx, by), 1e-4f)
        assertEquals(0, g.sideAt(bx, by))
        assertEquals(1, g.sideAt(g.cx[k('b')], g.cy[k('b')]))
        // A touch just past V counts B among the keys it may mean.
        val (vx, vy) = g.at('v')
        val mask = g.candidateMask(vx + 0.6f, vy, 0.9f, 1.5f)
        assertTrue(mask and (1 shl k('b')) != 0 && mask and (1 shl k('v')) != 0)
    }

    /** The owner's left thumb typed B just past V, as on their desktop split keyboard, and read as "verse". */
    @Test
    fun theLeftThumbTypesBPastV() {
        val dec = GestureDecoder(DecoderAccuracyTest.lex)
        val g = geo()
        val (vx, vy) = g.at('v')
        val (ex, ey) = g.at('e')
        val be = listOf(stroke(vx + 0.7f to vy, (vx + ex) / 2 to (vy + ey) / 2, ex to ey))
        assertEquals("be", dec.decode(be, g).first().entry.display)
        assertNotEquals("be", dec.decode(be, plain(g)).firstOrNull()?.entry?.display)
    }

    /** Mirror: the right thumb starts just before Y for T, then goes on to H I N K. */
    @Test
    fun theRightThumbTypesTBeforeY() {
        val dec = GestureDecoder(DecoderAccuracyTest.lex)
        val g = geo()
        val (yx, yy) = g.at('y')
        val think = listOf(stroke(yx - 0.7f to yy, g.at('h'), g.at('i'), g.at('n'), g.at('k')))
        assertEquals("think", dec.decode(think, g).first().entry.display)
        assertNotEquals("think", dec.decode(think, plain(g)).firstOrNull()?.entry?.display)
    }

    /** Two thumbs: the left one types T H E with H on its second key, the right one isn't needed. */
    @Test
    fun aSecondKeyIsNoCrossing() {
        val dec = GestureDecoder(DecoderAccuracyTest.lex)
        val g = geo()
        val h = g.altX[k('h')] to g.altY[k('h')]
        val left = stroke(g.at('t'), h, g.at('e'))
        val right = Stroke(floatArrayOf(g.cx[k('y')]), floatArrayOf(g.cy[k('y')]), longArrayOf(400))
        // "they": left thumb T H E, then the right thumb taps Y.
        assertEquals("they", dec.decode(listOf(left, right), g).first().entry.display)
    }

    @Test
    fun theLeftThumbsBIsLearnedApart() {
        val g = geo()
        val o = TouchOffsets()
        val (bx, by) = g.altX[k('b')] to g.altY[k('b')]
        val (ex, ey) = g.at('e')
        // The left thumb lands 0.4 left of its B (on V's edge) for "be", 20 times.
        repeat(20) { o.learn(listOf(stroke(bx - 0.4f to by, ex to ey)), g, "be") }
        val a = o.apply(g)
        assertTrue(a.altX[k('b')] - bx < -0.25f)
        // The right half's B hasn't moved.
        assertEquals(g.cx[k('b')], a.cx[k('b')], 0.01f)
        // Saved and restored, the same.
        val back = TouchOffsets().apply { restore(o.save()) }.apply(g)
        assertEquals(a.altX[k('b')], back.altX[k('b')], 1e-4f)
    }
}
