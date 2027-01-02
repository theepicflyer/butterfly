package io.github.theepicflyer.butterfly.ime

import android.app.Activity
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.os.VibrationEffect.Composition.PRIMITIVE_CLICK
import android.os.VibrationEffect.Composition.PRIMITIVE_LOW_TICK
import android.os.VibrationEffect.Composition.PRIMITIVE_TICK
import android.os.VibratorManager
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import androidx.test.core.app.ApplicationProvider
import io.github.theepicflyer.butterfly.R
import io.github.theepicflyer.butterfly.decoder.DecoderAccuracyTest
import io.github.theepicflyer.butterfly.decoder.GestureDecoder
import io.github.theepicflyer.butterfly.decoder.KeyGeometry
import io.github.theepicflyer.butterfly.decoder.Stroke
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowChoreographer
import org.robolectric.shadows.ShadowVibrator
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.time.Duration

/** Drives the real view with multi-touch events, and renders screenshots. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w790dp-h820dp-420dpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class KeyboardViewTest {

    private class Recorder : KeyboardView.Listener {
        val taps = ArrayList<String>()
        val gestures = ArrayList<List<Stroke>>()
        var geometry: KeyGeometry? = null
        val keys = ArrayList<Int>()
        override fun onTaps(taps: List<KeyboardView.Tap>, sessionDone: Boolean) {
            this.taps.add(taps.joinToString("") { it.ch.toString() } + if (sessionDone) "." else "")
        }
        override fun onGesture(strokes: List<Stroke>, geometry: KeyGeometry) {
            gestures.add(strokes)
            this.geometry = geometry
        }
        override fun onKey(code: Int) { keys.add(code) }
        val longPresses = ArrayList<Int>()
        override fun onKeyLongPress(code: Int) { longPresses.add(code) }
        override fun onCursorMove(steps: Int) {}
        val texts = ArrayList<String>()
        val deleteSelects = ArrayList<Int>()
        var deleteEnds = 0
        override fun onText(text: String) { texts.add(text) }
        override fun onDeleteSelect(words: Int) { deleteSelects.add(words) }
        override fun onDeleteSelectEnd() { deleteEnds++ }
    }

    /** Builds multi-pointer MotionEvents. */
    private class Touch(val view: View) {
        private val down = HashMap<Int, Pair<Float, Float>>()
        private var t0 = 0L

        private fun send(action: Int, time: Long) {
            val ids = down.keys.sorted()
            val props = Array(ids.size) { MotionEvent.PointerProperties().apply { id = ids[it]; toolType = MotionEvent.TOOL_TYPE_FINGER } }
            val coords = Array(ids.size) { MotionEvent.PointerCoords().apply { x = down[ids[it]]!!.first; y = down[ids[it]]!!.second; pressure = 1f; size = 1f } }
            val e = MotionEvent.obtain(t0, time, action, ids.size, props, coords, 0, 0, 1f, 1f, 0, 0, 0, 0)
            view.dispatchTouchEvent(e)
            e.recycle()
        }

        fun press(id: Int, x: Float, y: Float, time: Long) {
            if (down.isEmpty()) t0 = time
            down[id] = x to y
            val idx = down.keys.sorted().indexOf(id)
            val action = if (down.size == 1) MotionEvent.ACTION_DOWN
            else MotionEvent.ACTION_POINTER_DOWN or (idx shl MotionEvent.ACTION_POINTER_INDEX_SHIFT)
            send(action, time)
        }

        fun move(id: Int, x: Float, y: Float, time: Long) {
            down[id] = x to y
            send(MotionEvent.ACTION_MOVE, time)
        }

        fun slide(id: Int, x1: Float, y1: Float, from: Long, to: Long) {
            val (x0, y0) = down[id]!!
            var t = from
            while (t <= to) {
                val f = (t - from).toFloat() / (to - from)
                move(id, x0 + (x1 - x0) * f, y0 + (y1 - y0) * f, t)
                t += 8
            }
        }

        fun release(id: Int, time: Long) {
            val idx = down.keys.sorted().indexOf(id)
            val action = if (down.size == 1) MotionEvent.ACTION_UP
            else MotionEvent.ACTION_POINTER_UP or (idx shl MotionEvent.ACTION_POINTER_INDEX_SHIFT)
            send(action, time)
            down.remove(id)
        }
    }

    private fun keyboard(widthPx: Int, rec: Recorder): KeyboardView {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val kv = KeyboardView(ctx, rec)
        kv.measure(View.MeasureSpec.makeMeasureSpec(widthPx, View.MeasureSpec.EXACTLY), View.MeasureSpec.UNSPECIFIED)
        kv.layout(0, 0, widthPx, kv.measuredHeight)
        return kv
    }

    private fun KeyboardView.center(c: Char): Pair<Float, Float> {
        val k = keyFor(c.code)!!
        return k.cx to k.cy
    }

    @Test
    fun holdingCommaIsTheDefaultWayToEmoji() {
        for (width in listOf(2076, 1080)) {
            val rec = Recorder()
            val kv = keyboard(width, rec)
            assertEquals(null, kv.keyFor(Codes.EMOJI))
            val comma = kv.keyFor(','.code)!!
            assertEquals(Layouts.EMOJI_HINT, comma.spec.hint)
            val touch = Touch(kv)
            touch.press(0, comma.cx, comma.cy, 1000)
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(kv.longPressMs + 50))
            touch.release(0, 1000 + kv.longPressMs + 60)
            assertEquals(listOf(','.code), rec.longPresses)
            assertEquals(emptyList<Int>(), rec.keys) // no comma typed

            // A short tap still types a comma.
            touch.press(0, comma.cx, comma.cy, 3000)
            touch.release(0, 3080)
            assertEquals(listOf(','.code), rec.keys)

            // With the emoji key turned on, it is back and the comma loses its hint.
            kv.emojiKey = true
            kv.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY), View.MeasureSpec.UNSPECIFIED)
            kv.layout(0, 0, width, kv.measuredHeight)
            assertTrue(kv.keyFor(Codes.EMOJI) != null)
            assertEquals(null, kv.keyFor(','.code)!!.spec.hint)
        }
    }

    @Test
    fun keysDoNotPaintOverTheSuggestionStrip() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val strip = SuggestionStrip(ctx, object : SuggestionStrip.Listener {
            override fun onSuggestionPicked(word: String) {}
            override fun onSuggestionLongPress(word: String) {}
            override fun onOpenSettings() {}
        })
        val kv = KeyboardView(ctx, Recorder())
        val root = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            clipChildren = false // as in the keyboard service, so popups can reach over the strip
            addView(strip)
            addView(kv)
        }
        root.measure(View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY), View.MeasureSpec.UNSPECIFIED)
        root.layout(0, 0, 1080, root.measuredHeight)
        strip.setSuggestions(listOf("there", "three", "these"))
        val bmp = Bitmap.createBitmap(1080, root.measuredHeight, Bitmap.Config.ARGB_8888)
        root.draw(Canvas(bmp))
        var text = 0
        for (y in 0 until strip.height) for (x in 0 until 1080) if (bmp.getPixel(x, y) != strip.theme.background) text++
        assertTrue("suggestions should be visible", text > 500)
    }

    @Test
    fun flickingASuggestionUpForgetsItAndASmallDragStillPicks() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val picked = ArrayList<String>()
        val flicked = ArrayList<String>()
        val strip = SuggestionStrip(ctx, object : SuggestionStrip.Listener {
            override fun onSuggestionPicked(word: String) { picked.add(word) }
            override fun onSuggestionLongPress(word: String) {}
            override fun onSuggestionFlickedUp(word: String) { flicked.add(word) }
            override fun onOpenSettings() {}
        })
        strip.measure(View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY), View.MeasureSpec.UNSPECIFIED)
        strip.layout(0, 0, 1080, strip.measuredHeight)
        strip.setSuggestions(listOf("You", "your", "yes"))
        val (word, l, r) = strip.shownSlots().first { it.first == "You" }
        val x = (l + r) / 2
        val y = strip.height / 2f
        fun drag(up: Float) {
            for ((action, ty) in listOf(MotionEvent.ACTION_DOWN to y, MotionEvent.ACTION_MOVE to y - up / 2, MotionEvent.ACTION_MOVE to y - up, MotionEvent.ACTION_UP to y - up)) {
                val e = MotionEvent.obtain(1000, 1000, action, x, ty, 0)
                strip.dispatchTouchEvent(e)
                e.recycle()
            }
        }
        drag(strip.height * 2f)
        assertEquals(listOf(word), flicked)
        assertTrue(picked.isEmpty())
        drag(strip.height * 0.3f)
        assertEquals(listOf(word), picked)
        assertEquals(1, flicked.size)
    }

    @Test
    fun unfoldedScreenIsSplitAndCoverScreenIsNot() {
        val rec = Recorder()
        assertTrue(keyboard(2076, rec).isSplit)
        assertTrue(!keyboard(1080, rec).isSplit)
    }

    @Test
    fun twoThumbSwipeBecomesOneGesture() {
        val rec = Recorder()
        val kv = keyboard(2076, rec)
        val touch = Touch(kv)
        val (tx, ty) = kv.center('t')
        val (hx, hy) = kv.center('h')
        val (ex, ey) = kv.center('e')
        // Left thumb lands on T, right thumb taps H, left thumb slides to E.
        touch.press(0, tx, ty, 1000)
        touch.press(1, hx, hy, 1120)
        touch.release(1, 1180)
        touch.slide(0, ex, ey, 1200, 1330)
        touch.release(0, 1380)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(300))

        assertEquals(1, rec.gestures.size)
        val strokes = rec.gestures[0]
        assertEquals(2, strokes.size)
        val dec = GestureDecoder(DecoderAccuracyTest.lex)
        val words = dec.decode(strokes, rec.geometry!!, 3).map { it.entry.display }
        assertEquals("the", words.first())
    }

    @Test
    fun fromAndFormDependOnWhichThumbLandsFirst() {
        val dec = GestureDecoder(DecoderAccuracyTest.lex)
        fun run(rightFirst: Boolean): String {
            val rec = Recorder()
            val kv = keyboard(2076, rec)
            val touch = Touch(kv)
            val (fx, fy) = kv.center('f')
            val (rx, ry) = kv.center('r')
            val (ox, oy) = kv.center('o')
            val (mx, my) = kv.center('m')
            touch.press(0, fx, fy, 1000)
            if (rightFirst) {
                // form: f, o, r, m
                touch.press(1, ox, oy, 1100)
                touch.slide(0, rx, ry, 1150, 1230)
                touch.slide(1, mx, my, 1300, 1400)
            } else {
                // from: f, r, o, m
                touch.slide(0, rx, ry, 1050, 1130)
                touch.press(1, ox, oy, 1220)
                touch.slide(1, mx, my, 1260, 1360)
            }
            touch.release(0, 1420)
            touch.release(1, 1440)
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(300))
            return dec.decode(rec.gestures.single(), rec.geometry!!, 3).first().entry.display
        }
        assertEquals("from", run(rightFirst = false))
        assertEquals("form", run(rightFirst = true))
    }

    @Test
    fun tapsAreReportedLiveInOrder() {
        val rec = Recorder()
        val kv = keyboard(2076, rec)
        val touch = Touch(kv)
        val (hx, hy) = kv.center('h')
        val (ix, iy) = kv.center('i')
        touch.press(0, hx, hy, 1000)
        touch.release(0, 1060)
        touch.press(1, ix, iy, 1100)
        touch.release(1, 1150)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(300))
        assertEquals(listOf("h", "hi", "hi."), rec.taps)
        assertTrue(rec.gestures.isEmpty())
    }

    /**
     * Split, each half has hidden keys for the other half's letters next to the gap: a tap just
     * past V types B, just before Y types T. They sit where the decoder has them, and are drawn
     * only when asked.
     */
    @Test
    fun seamKeysTypeAndShowWhenAsked() {
        val rec = Recorder()
        val kv = keyboard(2076, rec)
        val touch = Touch(kv)
        val v = kv.keyFor('v'.code)!!
        val y = kv.keyFor('y'.code)!!
        val keyW = v.right - v.left
        val keyH = v.bottom - v.top
        touch.press(0, v.right + keyW * 0.2f, v.cy, 1000)
        touch.release(0, 1060)
        touch.press(1, y.left - keyW * 0.2f, y.cy, 1100)
        touch.release(1, 1150)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(300))
        assertEquals(listOf("b", "bt", "bt."), rec.taps)
        // On V itself, still V.
        touch.press(0, v.right - keyW * 0.1f, v.cy, 2000)
        touch.release(0, 2060)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(300))
        assertEquals("v.", rec.taps.last())
        val geo = kv.geometry!!
        for (c in "yhbtgv") {
            val k = kv.seamKeyFor(c.code)!!
            assertEquals(geo.altX[c - 'a'], k.cx / keyW, 0.01f)
            assertEquals(geo.altY[c - 'a'], k.cy / keyH, 0.01f)
        }
        // Folded, the full layout: none.
        assertEquals(null, keyboard(1080, Recorder()).seamKeyFor('b'.code))
        // The middle the bar keeps free is between the drawn keys.
        val gap = kv.centerGap!!
        kv.showSeamKeys = true
        kv.measure(View.MeasureSpec.makeMeasureSpec(2076, View.MeasureSpec.EXACTLY), View.MeasureSpec.UNSPECIFIED)
        kv.layout(0, 0, 2076, kv.measuredHeight)
        assertTrue(kv.centerGap!!.first > gap.first && kv.centerGap!!.second < gap.second)
        val bmp = Bitmap.createBitmap(2076, kv.measuredHeight, Bitmap.Config.ARGB_8888)
        kv.draw(Canvas(bmp))
        val out = File("build/screenshots").apply { mkdirs() }
        File(out, "keyboard-unfolded-seam-keys.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test
    fun keyPressDuringSwipeWaitsForTheWord() {
        val rec = Recorder()
        val kv = keyboard(2076, rec)
        val touch = Touch(kv)
        val (sx, sy) = kv.center('s')
        val (ex, ey) = kv.center('e')
        val dot = kv.keyFor('.'.code)!!
        touch.press(0, sx, sy, 1000)
        touch.slide(0, ex, ey, 1010, 1100)
        touch.press(1, dot.cx, dot.cy, 1120)
        touch.release(1, 1160)
        assertTrue(rec.keys.isEmpty())
        touch.release(0, 1200)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(300))
        assertEquals(1, rec.gestures.size)
        assertEquals(listOf('.'.code), rec.keys)
    }

    @Test
    fun holdingALetterOffersItsSymbolAndAccents() {
        val rec = Recorder()
        val kv = keyboard(2076, rec)
        val touch = Touch(kv)
        val looper = shadowOf(Looper.getMainLooper())
        val q = kv.keyFor('q'.code)!!
        touch.press(0, q.cx, q.cy, 1000)
        looper.idleFor(Duration.ofMillis(400))
        touch.release(0, 1400)
        assertEquals(listOf("1"), rec.texts)

        val e = kv.keyFor('e'.code)!!
        touch.press(0, e.cx, e.cy, 2000)
        looper.idleFor(Duration.ofMillis(400))
        touch.slide(0, e.cx + (e.right - e.left), e.cy, 2400, 2480) // one cell right: è
        touch.release(0, 2500)
        assertEquals(listOf("1", "è"), rec.texts)
        looper.idleFor(Duration.ofMillis(300))
        assertTrue(rec.gestures.isEmpty())
        assertTrue(rec.taps.none { it.trim('.').isNotEmpty() })
    }

    @Test
    fun holdingPeriodOffersGboardsSymbols() {
        val rec = Recorder()
        val kv = keyboard(2076, rec)
        val touch = Touch(kv)
        val looper = shadowOf(Looper.getMainLooper())
        val dot = kv.keyFor('.'.code)!!
        assertEquals("; / ( ) # ! , ? & % + \" - : ' @".split(' '), dot.spec.popup)
        touch.press(0, dot.cx, dot.cy, 1000)
        looper.idleFor(Duration.ofMillis(400))
        touch.release(0, 1400)
        assertEquals(listOf(","), rec.texts)

        touch.press(0, dot.cx, dot.cy, 2000)
        looper.idleFor(Duration.ofMillis(400))
        touch.slide(0, dot.cx + (dot.right - dot.left), dot.cy, 2400, 2480) // one cell right
        touch.release(0, 2500)
        assertEquals(listOf(",", "?"), rec.texts)
    }

    @Test
    fun holdingAOneRowLetterOpensNothing() {
        // No symbol (there's no hint to show it) and no accents: the letter is typed as a tap.
        val rec = Recorder()
        val kv = keyboard(2076, rec)
        kv.compact = true
        kv.remeasure(2076)
        val touch = Touch(kv)
        for ((i, c) in "qe".withIndex()) {
            val k = kv.keyFor(c.code)!!
            assertTrue(k.spec.popup.isEmpty() && k.spec.hint == null)
            val t = 1000L + i * 1000
            touch.press(0, k.cx, k.cy, t)
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(kv.longPressMs + 100))
            touch.release(0, t + kv.longPressMs + 100)
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(300))
        }
        assertTrue(rec.texts.isEmpty())
        assertEquals(listOf("q.", "e."), rec.taps.filter { it.endsWith(".") })
    }

    @Test
    fun aThumbRestingDuringATwoThumbWordOpensNoPopup() {
        val rec = Recorder()
        val kv = keyboard(2076, rec)
        val touch = Touch(kv)
        val looper = shadowOf(Looper.getMainLooper())
        val (tx, ty) = kv.center('t')
        val (hx, hy) = kv.center('h')
        val (ex, ey) = kv.center('e')
        touch.press(0, tx, ty, 1000)
        touch.press(1, hx, hy, 1050)
        touch.release(1, 1100)
        looper.idleFor(Duration.ofMillis(500)) // left thumb still resting on T
        touch.slide(0, ex, ey, 1500, 1600)
        touch.release(0, 1620)
        looper.idleFor(Duration.ofMillis(300))
        assertTrue(rec.texts.isEmpty())
        assertEquals(1, rec.gestures.size)
    }

    @Test
    fun numberRowKeepsEveryPageTheSameHeight() {
        val letters = KeyboardModel.place(Page.LETTERS, true, 2076f, 140f, 0.34f, 8f, 0f, 0f, numberRow = true)
        val symbols = KeyboardModel.place(Page.SYMBOLS, true, 2076f, 140f, 0.34f, 8f, 0f, 0f, numberRow = true)
        assertEquals(letters.height, symbols.height, 0.01f)
        assertEquals(0f, letters.keys.first { it.code == '1'.code }.top, 0.01f)
        assertEquals(140f, letters.keys.first { it.code == 'q'.code }.top, 0.01f)
        assertEquals(null, letters.keys.first { it.code == 'q'.code }.spec.hint) // digits are on top already
        assertEquals("@", letters.keys.first { it.code == 'a'.code }.spec.hint)
    }

    @Test
    fun splitRowsStaggerUnlessTurnedOff() {
        for (stagger in listOf(true, false)) {
            val m = KeyboardModel.place(Page.LETTERS, true, 2076f, 140f, 0.34f, 8f, 0f, 0f, stagger = stagger)
            fun left(c: Char) = m.keys.single { it.code == c.code }.left
            val inset = if (stagger) 0.75f else 0f
            assertEquals(inset, (left('a') - left('q')) / m.keyW, 1e-3f)
            assertEquals(inset, (left('h') - left('y')) / m.keyW, 1e-3f)
            // A 1.5-wide shift when staggered.
            assertEquals(if (stagger) 1.5f else 1f, (left('z') - left('q')) / m.keyW, 1e-3f)
            // Staggered, delete is as wide as shift, with B N M next to it; lined up, B is under Y.
            fun w(code: Int) = m.keys.single { it.code == code }.let { (it.right - it.left) / m.keyW }
            if (stagger) assertEquals(w(Codes.SHIFT), w(Codes.DELETE), 1e-3f)
            assertEquals(left('m') + m.keyW, m.keys.single { it.code == Codes.DELETE }.left, 1e-3f)
            assertEquals(if (stagger) 0.5f else 0f, (left('b') - left('y')) / m.keyW, 1e-3f)
            assertTrue(m.keys.none { it.code == '\''.code })
            // ?123 as wide as enter, both spaces the same width.
            fun width(code: Int) = m.keys.filter { it.code == code }.map { (it.right - it.left) / m.keyW }
            assertEquals(width(Codes.ENTER).single(), width(Codes.SYMBOLS).single(), 1e-3f)
            for (w in width(Codes.SPACE)) assertEquals(2.5f, w, 1e-3f)
        }
    }

    @Test
    fun apostropheKeyAfterL() {
        for (stagger in listOf(true, false)) {
            val m = KeyboardModel.place(Page.LETTERS, true, 2076f, 140f, 0.34f, 8f, 0f, 0f, stagger = stagger, apostrophe = true)
            fun key(c: Char) = m.keys.single { it.code == c.code }
            val apo = key('\'')
            assertEquals(key('l').right, apo.left, 1e-3f)
            assertEquals(key('p').right, apo.right, 1e-3f) // ends with the row above
            assertEquals(if (stagger) 0.5f else 1f, (apo.right - apo.left) / m.keyW, 1e-3f)
            assertEquals(if (stagger) 0.5f else 0f, (key('h').left - key('y').left) / m.keyW, 1e-3f)
            assertEquals("\"", apo.spec.hint)
        }
        // Not on the full layout.
        val full = KeyboardModel.place(Page.LETTERS, false, 1080f, 140f, 0.34f, 8f, 0f, 0f, apostrophe = true)
        assertTrue(full.keys.none { it.code == '\''.code })
        val kv = keyboard(2076, Recorder())
        kv.apostropheKey = true
        kv.remeasure(2076)
        val bmp = Bitmap.createBitmap(2076, kv.measuredHeight, Bitmap.Config.ARGB_8888)
        kv.draw(Canvas(bmp))
        File(File("build/screenshots").apply { mkdirs() }, "keyboard-unfolded-apostrophe.png").outputStream().use {
            bmp.compress(Bitmap.CompressFormat.PNG, 100, it)
        }
    }

    @Test
    fun splitHalvesKeepClearOfTheScreenEdges() {
        val kv = keyboard(2076, Recorder())
        val density = kv.resources.displayMetrics.density
        assertEquals(20 * density, kv.keyFor('q'.code)!!.left, 0.5f)
        assertEquals(2076 - 20 * density, kv.keyFor(Codes.ENTER)!!.right, 0.5f)
        kv.splitEdgeDp = 0f
        kv.rebuild()
        kv.measure(View.MeasureSpec.makeMeasureSpec(2076, View.MeasureSpec.EXACTLY), View.MeasureSpec.UNSPECIFIED)
        assertEquals(0f, kv.keyFor('q'.code)!!.left, 0.5f)
        // Folded, the full keyboard keeps its narrow edges.
        assertEquals(3 * density, keyboard(1080, Recorder()).keyFor('q'.code)!!.left, 0.5f)
    }

    @Test
    fun slidingLeftFromDeleteSelectsWords() {
        val rec = Recorder()
        val kv = keyboard(2076, rec)
        val touch = Touch(kv)
        val del = kv.keyFor(Codes.DELETE)!!
        val keyW = kv.keyFor('q'.code)!!.let { it.right - it.left }
        touch.press(0, del.cx, del.cy, 1000)
        touch.slide(0, del.cx - keyW * 2.5f, del.cy, 1010, 1200)
        touch.release(0, 1210)
        assertEquals(emptyList<Int>(), rec.keys) // sliding doesn't also delete a character
        assertEquals(listOf(1, 2), rec.deleteSelects)
        assertEquals(1, rec.deleteEnds)
    }

    @Test
    fun deleteFiresOnReleaseNotPress() {
        val rec = Recorder()
        val kv = keyboard(2076, rec)
        val touch = Touch(kv)
        val del = kv.keyFor(Codes.DELETE)!!
        val keyW = kv.keyFor('q'.code)!!.let { it.right - it.left }
        touch.press(0, del.cx, del.cy, 1000)
        assertEquals(emptyList<Int>(), rec.keys)
        touch.release(0, 1050)
        assertEquals(listOf(Codes.DELETE), rec.keys)
        // Sliding left and back again, then lifting: nothing is deleted.
        rec.keys.clear()
        touch.press(0, del.cx, del.cy, 2000)
        touch.slide(0, del.cx - keyW * 1.5f, del.cy, 2010, 2100)
        touch.slide(0, del.cx, del.cy, 2110, 2200)
        touch.release(0, 2210)
        assertEquals(emptyList<Int>(), rec.keys)
        assertEquals(listOf(1, 0), rec.deleteSelects)
    }

    @Test
    fun aSwipeCanStartOnDelete() {
        // Unfolded with and without the row stagger, and folded: a thumb meaning L lands on
        // delete below it and swipes "look".
        for ((width, stagger) in listOf(2076 to true, 2076 to false, 1080 to true)) {
            val rec = Recorder()
            val kv = keyboard(width, rec)
            kv.stagger = stagger
            kv.rebuild()
            kv.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY), View.MeasureSpec.UNSPECIFIED)
            kv.layout(0, 0, width, kv.measuredHeight)
            val touch = Touch(kv)
            val c = { ch: Char -> kv.center(ch) }
            val del = kv.keyFor(Codes.DELETE)!!
            val l = kv.keyFor('l'.code)!!
            val keyW = l.right - l.left
            val x0 = (l.cx + keyW * 0.2f).coerceIn(del.left + 1f, del.right - 1f)
            val y0 = del.top + (del.bottom - del.top) * 0.3f
            touch.press(0, x0, y0, 1000)
            touch.slide(0, c('l').first, c('l').second, 1010, 1080)
            touch.slide(0, c('o').first, c('o').second, 1090, 1220)
            touch.slide(0, c('k').first, c('k').second, 1230, 1330)
            if (width == 2076 && stagger) {
                val bmp = Bitmap.createBitmap(width, kv.measuredHeight, Bitmap.Config.ARGB_8888)
                kv.draw(Canvas(bmp))
                File(File("build/screenshots").apply { mkdirs() }, "keyboard-unfolded-swipe-from-delete.png").outputStream().use {
                    bmp.compress(Bitmap.CompressFormat.PNG, 100, it)
                }
            }
            touch.release(0, 1340)
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(300))
            val what = "width $width, stagger $stagger"
            assertEquals(what, emptyList<Int>(), rec.keys) // nothing deleted
            assertEquals(what, emptyList<Int>(), rec.deleteSelects)
            assertEquals(what, 1, rec.gestures.size)
            val stroke = rec.gestures[0].single()
            assertEquals(what, x0 / keyW, stroke.xs[0], 1e-3f) // from where it landed
            val words = GestureDecoder(DecoderAccuracyTest.lex).decode(rec.gestures[0], rec.geometry!!, 3).map { it.entry.display }
            assertEquals(what, "look", words.first())

            // A slide to delete words that turns up into the letters is undone and becomes a swipe.
            val density = kv.resources.displayMetrics.density
            touch.press(0, del.cx, del.cy, 3000)
            touch.slide(0, del.cx - 60 * density, del.cy, 3010, 3100)
            assertEquals(what, listOf(1), rec.deleteSelects)
            touch.slide(0, c('j').first, c('j').second, 3110, 3200)
            touch.slide(0, c('u').first, c('u').second, 3210, 3300)
            touch.release(0, 3310)
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(300))
            assertEquals(what, 0, rec.deleteSelects.last()) // the selection is put back
            assertEquals(what, 1, rec.deleteEnds)
            assertEquals(what, emptyList<Int>(), rec.keys)
            assertEquals(what, 2, rec.gestures.size)
        }
    }

    @Test
    fun swipesCanBeFeltButTapsCannot() {
        val kv = keyboard(1080, Recorder())
        val felt = ArrayList<String>()
        kv.feelOut = object : SwipeFeel.Out {
            override fun key(speed: Float, t: Long) { felt.add("key") }
            override fun corner(degrees: Float, t: Long) { felt.add("corner") }
            override fun turn(t: Long) { felt.add("turn") }
        }
        val touch = Touch(kv)
        val (qx, qy) = kv.center('q')
        val (tx, ty) = kv.center('t')
        touch.press(0, qx, qy, 1000)
        touch.release(0, 1060)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(300))
        assertTrue(felt.isEmpty())
        // Q to T and back: the keys on the way, and one turn.
        touch.press(0, qx, qy, 2000)
        touch.slide(0, tx, ty, 2000, 2400)
        touch.slide(0, qx, qy, 2400, 2800)
        touch.release(0, 2800)
        assertEquals(1, felt.count { it == "turn" })
        assertEquals(8, felt.count { it == "key" })
    }

    private fun KeyboardView.remeasure(widthPx: Int) {
        measure(View.MeasureSpec.makeMeasureSpec(widthPx, View.MeasureSpec.EXACTLY), View.MeasureSpec.UNSPECIFIED)
        layout(0, 0, widthPx, measuredHeight)
    }

    @Test
    fun oneRowHasEveryLetterInOneRowOnAShorterKeyboard() {
        for (width in listOf(2076, 1080)) {
            val kv = keyboard(width, Recorder())
            val tall = kv.measuredHeight
            kv.compact = true
            kv.remeasure(width)
            assertTrue(kv.isOneRow)
            val letters = ('a'..'z').map { kv.keyFor(it.code)!! }
            assertEquals(1, letters.map { it.cy }.distinct().size)
            assertEquals(Layouts.ROW_FULL.replace(" ", ""), letters.sortedBy { it.cx }.joinToString("") { it.spec.label })
            // Every letter is as wide as the others on its half.
            for ((_, ks) in letters.groupBy { it.spec.half }) assertTrue(ks.map { it.right - it.left }.let { it.max() - it.min() < 1f })
            // Split, each half has its own thumb's letters, as on the split layout.
            if (width == 2076) for (k in letters) assertEquals(KeyGeometry.SIDE[k.code - 'a'.code], k.spec.half)
            for (code in listOf(Codes.SHIFT, Codes.DELETE, Codes.ENTER, Codes.SYMBOLS, Codes.SPACE, ','.code, '.'.code)) {
                assertTrue("key $code", kv.keyFor(code) != null)
            }
            assertTrue(kv.measuredHeight < tall * 0.75f)
            // Split, a little further from the screen edges than the other layouts.
            val edge = if (width == 2076) 20f + Layouts.ONE_ROW_EDGE_DP else 3f
            assertEquals(edge * kv.resources.displayMetrics.density, kv.keyFor('q'.code)!!.left, 0.5f)
            assertEquals(tall, kv.fullHeight(width)) // for the emoji panel
            assertTrue(kv.geometry!!.rowY != null)
            // Symbols keep their usual size.
            kv.page = Page.SYMBOLS
            kv.remeasure(width)
            assertEquals(tall, kv.measuredHeight)
            assertTrue(!kv.isOneRow)
        }
    }

    @Test
    fun oneRowLetterHeightIsAdjustable() {
        val kv = keyboard(2076, Recorder())
        kv.compact = true
        kv.remeasure(2076)
        val row = kv.keyFor(Codes.SPACE)!!.let { it.bottom - it.top }
        fun letterH() = kv.keyFor('e'.code)!!.let { it.bottom - it.top }
        assertEquals(row * Layouts.ONE_ROW_HEIGHT, letterH(), 0.5f)
        val short = kv.measuredHeight
        kv.oneRowHeight = 2f
        kv.remeasure(2076)
        assertEquals(row * 2f, letterH(), 0.5f)
        assertEquals(short + row * (2f - Layouts.ONE_ROW_HEIGHT), kv.measuredHeight.toFloat(), 1f)
    }

    /**
     * One row changes only the letters: every key of the bottom row is where it is on the
     * letters page with all rows, measured from the bottom. Shift and delete take half of ?123
     * and of enter, or go into the suggestion bar.
     */
    @Test
    fun oneRowBottomRow() {
        for (width in listOf(2076, 1080)) for (emojiKey in listOf(false, true)) for (numberRow in listOf(false, true)) for (bar in listOf(false, true)) {
            val full = keyboard(width, Recorder()).apply { this.emojiKey = emojiKey; this.numberRow = numberRow; remeasure(width) }
            val row = keyboard(width, Recorder()).apply {
                this.emojiKey = emojiKey; this.numberRow = numberRow; barKeys = bar; compact = true; remeasure(width)
            }
            val case = "width $width emoji $emojiKey numbers $numberRow bar $bar"
            val fullBottom = full.keyFor(Codes.SPACE)!!.top
            val rowBottom = row.keyFor(Codes.SPACE)!!.top
            fun near(a: Float, b: Float) = kotlin.math.abs(a - b) < 0.5f
            // Folded without the bar keys, the space bar gives up two keys: shift, ?123, delete
            // and enter are 1.25 keys each, the rest 1 (or the space bar).
            val folded = width == 1080 && !bar
            if (folded) {
                val order = listOf(Codes.SHIFT, Codes.SYMBOLS, ','.code) + (if (emojiKey) listOf(Codes.EMOJI) else emptyList()) +
                    listOf(Codes.SPACE, '.'.code, Codes.DELETE, Codes.ENTER)
                val keys = order.map { row.keyFor(it)!! }
                val unit = row.keyFor(','.code)!!.let { it.right - it.left }
                for ((a, b) in keys.zipWithNext()) assertTrue("$case ${a.spec.label} before ${b.spec.label}", a.right <= b.left + 0.5f)
                for (k in keys) assertTrue("$case ${k.spec.label} row", near(k.top, rowBottom))
                for (c in listOf(Codes.SHIFT, Codes.SYMBOLS, Codes.DELETE, Codes.ENTER)) {
                    val k = row.keyFor(c)!!
                    assertTrue("$case ${k.spec.label} width", kotlin.math.abs((k.right - k.left) / unit - 1.25f) < 0.1f)
                }
                val space = row.keyFor(Codes.SPACE)!!
                assertTrue("$case space width", kotlin.math.abs((space.right - space.left) / unit - (if (emojiKey) 2f else 3f)) < 0.2f)
                continue
            }
            for (k in listOf(Codes.SYMBOLS, ','.code, Codes.EMOJI, Codes.SPACE, '.'.code, Codes.ENTER).flatMap { c -> listOf(0, 1).mapNotNull { h -> full.keyFor(c, h)?.takeIf { it.spec.half == h } } }.distinct()) {
                val r = row.keyFor(k.code, k.spec.half)!!
                assertTrue("$case ${k.spec.label} top", near(k.top - fullBottom, r.top - rowBottom) && near(k.bottom - fullBottom, r.bottom - rowBottom))
                when {
                    !bar && k.code == Codes.SYMBOLS -> {
                        val shift = row.keyFor(Codes.SHIFT)!!
                        assertTrue("$case shift then ?123", near(shift.left, k.left) && near(shift.right, r.left) && near(r.right, k.right))
                    }
                    !bar && k.code == Codes.ENTER -> {
                        val del = row.keyFor(Codes.DELETE)!!
                        assertTrue("$case delete then enter", near(del.left, k.left) && near(del.right, r.left) && near(r.right, k.right))
                    }
                    else -> assertTrue("$case ${k.spec.label} x", near(k.left, r.left) && near(k.right, r.right))
                }
            }
            // With the bar keys, the bottom row has nothing else, and shift and delete hang above the keys.
            val bottomRow = row.keyFor(Codes.SPACE)!!.top
            val others = listOf(Codes.SHIFT, Codes.DELETE).map { row.keyFor(it)!! }
            if (bar) assertTrue(case, others.all { it.bottom <= 0f && it.spec.inBar }) else assertTrue(case, others.all { near(it.top, bottomRow) })
        }
    }

    @Test
    fun keysInTheBarTakeTouchesFromThere() {
        val rec = Recorder()
        val kv = keyboard(2076, rec)
        kv.barKeys = true
        kv.compact = true
        kv.remeasure(2076)
        val stripH = SuggestionStrip.HEIGHT_DP * kv.resources.displayMetrics.density
        val zones = kv.barZones()
        assertEquals(2, zones.size)
        val del = kv.keyFor(Codes.DELETE)!!
        val shift = kv.keyFor(Codes.SHIFT)!!
        assertTrue(shift.right < kv.centerGap!!.first && del.left > kv.centerGap!!.second)
        // A touch on the bar, in the bar's own coordinates, reaches the keys.
        fun barTap(k: PlacedKey, t: Long) {
            val y = (k.top + k.bottom) / 2 + stripH
            for ((action, time) in listOf(MotionEvent.ACTION_DOWN to t, MotionEvent.ACTION_UP to t + 50)) {
                val e = MotionEvent.obtain(t, time, action, k.cx, y, 0)
                kv.touchFromBar(e, -stripH)
                e.recycle()
            }
        }
        barTap(shift, 1000)
        barTap(del, 2000)
        assertEquals(listOf(Codes.SHIFT, Codes.DELETE), rec.keys)
        // A touch at the very top of the keys, under shift, is a letter, not shift.
        Touch(kv).apply { press(0, shift.cx, 1f, 3000); release(0, 3050) }
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(300))
        assertEquals(listOf(Codes.SHIFT, Codes.DELETE), rec.keys)
        assertTrue(rec.taps.last().endsWith("."))
        // On the symbols page, delete is back on the keys and the bar is free.
        kv.page = Page.SYMBOLS
        kv.remeasure(2076)
        assertTrue(kv.barZones().isEmpty())
    }

    @Test
    fun oneRowSwipeIsReadAlongTheRow() {
        val rec = Recorder()
        val kv = keyboard(1080, rec)
        kv.compact = true
        kv.remeasure(1080)
        val touch = Touch(kv)
        val c = { ch: Char -> kv.center(ch) }
        val rowH = kv.keyFor('e'.code)!!.let { it.bottom - it.top }
        // One finger, "hello", wandering up and down on the way.
        touch.press(0, c('h').first, c('h').second, 1000)
        touch.slide(0, c('e').first, c('e').second - rowH * 0.3f, 1010, 1200)
        touch.slide(0, c('l').first, c('l').second + rowH * 0.3f, 1210, 1450)
        touch.slide(0, c('o').first, c('o').second, 1460, 1560)
        touch.release(0, 1570)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(300))
        assertEquals(1, rec.gestures.size)
        val words = GestureDecoder(DecoderAccuracyTest.lex).decode(rec.gestures[0], rec.geometry!!, 3).map { it.entry.display }
        assertEquals("hello", words.first())

        // Sliding up or down on a letter stays a tap: only sliding along the row is a swipe.
        touch.press(0, c('e').first, c('e').second, 3000)
        touch.slide(0, c('e').first, c('e').second - rowH * 0.4f, 3010, 3100)
        touch.release(0, 3110)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(300))
        assertEquals(1, rec.gestures.size)
        assertEquals("e.", rec.taps.last())
    }

    @Test
    fun oneRowSwipeIsFeltOncePerColumn() {
        val kv = keyboard(1080, Recorder())
        kv.compact = true
        kv.remeasure(1080)
        var keys = 0
        kv.feelOut = object : SwipeFeel.Out {
            override fun key(speed: Float, t: Long) { keys++ }
            override fun corner(degrees: Float, t: Long) {}
            override fun turn(t: Long) {}
        }
        val touch = Touch(kv)
        val (qx, qy) = kv.center('q')
        val (px, py) = kv.center('p')
        touch.press(0, qx, qy, 1000)
        touch.slide(0, px, py, 1000, 1800)
        touch.release(0, 1800)
        // 26 letters in 9 columns: one tick per column entered, not per letter.
        assertEquals(8, keys)
    }

    @Test
    fun swipeFeelReachesTheMotor() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val shadow = shadowOf(ctx.getSystemService(VibratorManager::class.java).defaultVibrator)
        shadow.setSupportedPrimitives(listOf(PRIMITIVE_CLICK, PRIMITIVE_TICK, PRIMITIVE_LOW_TICK))
        val h = Haptics(ctx)
        // Robolectric keeps only the last vibration: start afresh before each call.
        fun played(block: () -> Unit): List<Pair<Int, Float>> {
            ShadowVibrator.reset()
            block()
            return shadow.primitiveSegmentsInPrimitiveEffects!!.map { it.id to it.scale }
        }
        assertEquals(PRIMITIVE_CLICK, played { h.keyDown(1000) }.single().first)
        // Nothing cuts off the key press...
        assertTrue(played { h.swipeKey(5f, 1010) }.isEmpty())
        // ...then a soft tick per key, well below a key press, and no faster than the motor can play them.
        val tick = played { h.swipeKey(5f, 1040) }.single()
        assertEquals(PRIMITIVE_LOW_TICK, tick.first)
        assertTrue(tick.second < 0.3f)
        assertTrue(played { h.swipeKey(5f, 1050) }.isEmpty())
        // A faster finger ticks a little harder.
        assertTrue(played { h.swipeKey(15f, 1100) }.single().second > tick.second)
        // A corner may cut off a key tick, and a turn a corner, but not the other way round.
        assertEquals(PRIMITIVE_TICK, played { h.swipeCorner(80f, 1105) }.single().first)
        assertTrue(played { h.swipeKey(5f, 1110) }.isEmpty())
        assertEquals(PRIMITIVE_CLICK, played { h.swipeTurn(1115) }.single().first)
        assertTrue(played { h.swipeCorner(80f, 1120) }.isEmpty())
        // Off with the setting, or with vibration off.
        h.swipeFeel = false
        assertTrue(played { h.swipeKey(5f, 2000) }.isEmpty())
        h.swipeFeel = true
        h.strength = 0
        assertTrue(played { h.swipeKey(5f, 3000) }.isEmpty())
    }

    @Test
    fun oneRowScreenshots() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val out = File("build/screenshots").apply { mkdirs() }
        for ((name, width) in listOf("unfolded" to 2076, "folded" to 1080)) {
            val strip = SuggestionStrip(ctx, object : SuggestionStrip.Listener {
                override fun onSuggestionPicked(word: String) {}
                override fun onSuggestionLongPress(word: String) {}
                override fun onOpenSettings() {}
            })
            val kv = KeyboardView(ctx, Recorder())
            kv.compact = true
            strip.compact = true
            val root = LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                clipChildren = false
                addView(strip)
                addView(kv)
            }
            root.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY), View.MeasureSpec.UNSPECIFIED)
            root.layout(0, 0, width, root.measuredHeight)
            strip.gap = kv.centerGap
            strip.setSuggestions(listOf("there", "three", "these", "theme"))
            val touch = Touch(kv)
            val c = { ch: Char -> kv.center(ch) }
            // "there": left thumb T -> E -> R -> E, right thumb resting on H (one finger folded).
            touch.press(0, c('t').first, c('t').second, 1000)
            if (width == 2076) touch.press(1, c('h').first, c('h').second, 1100) else touch.slide(0, c('h').first, c('h').second, 1010, 1100)
            touch.slide(0, c('e').first, c('e').second - 10, 1150, 1260)
            touch.slide(0, c('r').first, c('r').second + 12, 1270, 1330)
            touch.slide(0, c('e').first + 10, c('e').second, 1340, 1400)
            val bmp = Bitmap.createBitmap(width, root.measuredHeight, Bitmap.Config.ARGB_8888)
            root.draw(Canvas(bmp))
            File(out, "keyboard-$name-onerow.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
            touch.release(0, 1500)
            if (width == 2076) touch.release(1, 1500)
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(300))

            // A tap preview on L with shift on, nothing suggested (gear and button side by side).
            strip.setSuggestions(emptyList())
            kv.shiftState = 1
            touch.press(0, c('l').first, c('l').second, 2000)
            val bmp2 = Bitmap.createBitmap(width, root.measuredHeight, Bitmap.Config.ARGB_8888)
            root.draw(Canvas(bmp2))
            File(out, "keyboard-$name-onerow-tap.png").outputStream().use { bmp2.compress(Bitmap.CompressFormat.PNG, 100, it) }
            touch.release(0, 2050)
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(300))

            // Shift and delete in the bar, with suggestions and without.
            kv.shiftState = 0
            kv.barKeys = true
            root.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY), View.MeasureSpec.UNSPECIFIED)
            root.layout(0, 0, width, root.measuredHeight)
            strip.barZones = kv.barZones()
            for ((suffix, words) in listOf("" to listOf("there", "three", "these", "theme"), "-idle" to emptyList())) {
                strip.setSuggestions(words)
                val bmp3 = Bitmap.createBitmap(width, root.measuredHeight, Bitmap.Config.ARGB_8888)
                root.draw(Canvas(bmp3))
                File(out, "keyboard-$name-onerow-bar$suffix.png").outputStream().use { bmp3.compress(Bitmap.CompressFormat.PNG, 100, it) }
            }
        }
    }

    /** Strip and keyboard in an activity's window, so the keyboard animates as it does on screen. */
    private fun shown(widthPx: Int, rec: Recorder = Recorder()): Pair<LinearLayout, KeyboardView> {
        ShadowChoreographer.setPaused(false)
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val strip = SuggestionStrip(activity, object : SuggestionStrip.Listener {
            override fun onSuggestionPicked(word: String) {}
            override fun onSuggestionLongPress(word: String) {}
            override fun onOpenSettings() {}
        })
        val kv = KeyboardView(activity, rec)
        val root = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            clipChildren = false
            addView(strip)
            addView(kv)
        }
        activity.setContentView(FrameLayout(activity).apply {
            addView(root, FrameLayout.LayoutParams(widthPx, ViewGroup.LayoutParams.WRAP_CONTENT))
        })
        shadowOf(Looper.getMainLooper()).idle()
        // Animation frames only as the clock moves on, so a test can stop halfway.
        ShadowChoreographer.setPaused(true)
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(16))
        return root to kv
    }

    /** Runs animation frames for [ms]. */
    private fun frames(ms: Long) {
        repeat((ms / 16).toInt()) { shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16)) }
    }

    @Test
    fun switchingToOneRowAnimates() {
        val (_, kv) = shown(2076)
        val tall = kv.measuredHeight
        val short = keyboard(2076, Recorder()).apply { compact = true; remeasure(2076) }.measuredHeight
        kv.compact = true
        kv.remeasure(2076)
        assertEquals(tall, kv.measuredHeight) // starts where it was
        frames(KeyboardView.MORPH_MS / 3)
        kv.remeasure(2076)
        assertTrue("${kv.measuredHeight}", kv.measuredHeight in (short + 1) until tall)
        frames(KeyboardView.MORPH_MS + 50)
        kv.remeasure(2076)
        assertEquals(short, kv.measuredHeight)
        assertTrue(kv.isOneRow)
        // And back.
        kv.compact = false
        frames(KeyboardView.MORPH_MS + 50)
        kv.remeasure(2076)
        assertEquals(tall, kv.measuredHeight)
    }

    @Test
    fun symbolsFromOneRowAnimateAndATouchEndsIt() {
        val rec = Recorder()
        val (_, kv) = shown(2076, rec)
        kv.compact = true
        frames(KeyboardView.MORPH_MS + 50)
        kv.remeasure(2076)
        val short = kv.measuredHeight
        val tall = keyboard(2076, Recorder()).measuredHeight
        kv.switchPage(Page.SYMBOLS)
        kv.remeasure(2076)
        assertEquals(short, kv.measuredHeight) // starts where it was
        frames(KeyboardView.MORPH_MS / 3)
        kv.remeasure(2076)
        assertTrue("${kv.measuredHeight}", kv.isSwitching && kv.measuredHeight in (short + 1) until tall)
        // A digit tapped while the keys move: the switch ends and the digit is typed where it
        // will be, measured from the keyboard's bottom.
        val five = kv.keyFor('5'.code)!!
        val y = five.cy - (tall - kv.height)
        Touch(kv).apply { press(0, five.cx, y, 5000); release(0, 5050) }
        assertTrue(!kv.isSwitching)
        assertEquals(listOf('5'.code), rec.keys)
        kv.remeasure(2076)
        assertEquals(tall, kv.measuredHeight)
        // And back to the letters, animated too.
        kv.switchPage(Page.LETTERS)
        frames(16)
        assertTrue(kv.isSwitching)
        frames(KeyboardView.MORPH_MS + 50)
        kv.remeasure(2076)
        assertEquals(short, kv.measuredHeight)
        // With all rows, pages switch at once (they are the same size).
        kv.compact = false
        frames(KeyboardView.MORPH_MS + 50)
        kv.switchPage(Page.SYMBOLS)
        assertTrue(!kv.isSwitching)
    }

    /** Frames of one-row letters to symbols and back, for a look at the animation. */
    @Test
    fun oneRowSymbolsFrames() {
        for ((name, width) in listOf("unfolded" to 2076, "folded" to 1080)) {
            val out = File("build/screenshots/morph-symbols-$name").apply { deleteRecursively(); mkdirs() }
            File(out, "fps.txt").writeText("60") // a frame every 16 ms; for the PR visuals' GIFs
            val (root, kv) = shown(width)
            val tall = root.measuredHeight
            kv.compact = true
            frames(KeyboardView.MORPH_MS + 50)
            var frame = 0
            fun snap() {
                root.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY), View.MeasureSpec.UNSPECIFIED)
                root.layout(0, 0, width, root.measuredHeight)
                val bmp = Bitmap.createBitmap(width, tall, Bitmap.Config.ARGB_8888)
                val c = Canvas(bmp)
                c.drawColor(0xFFFFFFFF.toInt())
                c.translate(0f, (tall - root.measuredHeight).toFloat())
                root.draw(c)
                File(out, "%03d.png".format(frame++)).outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
            }
            for (page in listOf(Page.SYMBOLS, Page.LETTERS)) {
                kv.switchPage(page)
                repeat((KeyboardView.MORPH_MS / 16).toInt() + 3) {
                    snap()
                    frames(16)
                }
                snap()
            }
        }
    }

    /** Frames of the switch to one row and back, for a look at the animation. */
    @Test
    fun oneRowSwitchFrames() {
        for ((name, width) in listOf("unfolded" to 2076, "folded" to 1080)) {
            val out = File("build/screenshots/morph-$name").apply { deleteRecursively(); mkdirs() }
            File(out, "fps.txt").writeText("60") // a frame every 16 ms; for the PR visuals' GIFs
            val (root, kv) = shown(width)
            val tall = root.measuredHeight
            var frame = 0
            fun snap() {
                root.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY), View.MeasureSpec.UNSPECIFIED)
                root.layout(0, 0, width, root.measuredHeight)
                // Bottom-aligned in a canvas of the tall height, as on screen.
                val bmp = Bitmap.createBitmap(width, tall, Bitmap.Config.ARGB_8888)
                val c = Canvas(bmp)
                c.drawColor(0xFFFFFFFF.toInt())
                c.translate(0f, (tall - root.measuredHeight).toFloat())
                root.draw(c)
                File(out, "%03d.png".format(frame++)).outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
            }
            for (compact in listOf(true, false)) {
                kv.compact = compact
                repeat((KeyboardView.MORPH_MS / 16).toInt() + 3) {
                    snap()
                    frames(16)
                }
                snap()
            }
        }
    }

    @Test
    fun numberPads() {
        for (width in listOf(2076, 1080)) for (page in Page.entries.filter { it.isPad }) {
            val rec = Recorder()
            val kv = keyboard(width, rec)
            val height = kv.height
            kv.page = page
            kv.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY), View.MeasureSpec.UNSPECIFIED)
            kv.layout(0, 0, width, kv.measuredHeight)
            assertEquals(height, kv.height)
            val keys = kv.placed!!.keys
            for (a in keys) for (b in keys) if (a !== b) {
                val apart = a.right <= b.left + 1 || b.right <= a.left + 1 || a.bottom <= b.top + 1 || b.bottom <= a.top + 1
                assertTrue("$page ${a.spec.label} over ${b.spec.label}", apart)
            }
            // No key is narrower than a digit.
            val digitW = kv.keyFor('1'.code)!!.let { it.right - it.left }
            for (k in keys) assertTrue("$page ${k.spec.label} is narrow", k.right - k.left > digitW - 1)
            // 1 2 3 on top, and 0 under 8.
            assertTrue(kv.keyFor('1'.code)!!.cy < kv.keyFor('7'.code)!!.cy)
            assertEquals(kv.keyFor('8'.code)!!.cx, kv.keyFor('0'.code)!!.cx, 1f)
            // Every digit types, and so do a digit and a comma held for long.
            val touch = Touch(kv)
            var t = 1000L
            for (c in "0123456789") {
                val (x, y) = kv.center(c)
                touch.press(0, x, y, t)
                touch.release(0, t + 50)
                t += 100
            }
            for (c in "1,") {
                val k = kv.keyFor(c.code) ?: continue
                touch.press(0, k.cx, k.cy, t)
                shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(600))
                touch.release(0, t + 600)
                t += 1000
            }
            val held = if (kv.keyFor(','.code) != null) "1," else "1"
            assertEquals("0123456789$held", rec.keys.map { it.toChar() }.joinToString(""))
            assertTrue(rec.longPresses.isEmpty())
        }
    }

    @Test
    fun screenshots() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val out = File("build/screenshots").apply { mkdirs() }
        for ((name, width) in listOf("unfolded" to 2076, "folded" to 1080)) {
            val rec = Recorder()
            val strip = SuggestionStrip(ctx, object : SuggestionStrip.Listener {
                override fun onSuggestionPicked(word: String) {}
                override fun onSuggestionLongPress(word: String) {}
                override fun onOpenSettings() {}
            })
            val kv = KeyboardView(ctx, rec)
            val root = LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                clipChildren = false // as in the keyboard service
                addView(strip)
                addView(kv)
            }
            root.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY), View.MeasureSpec.UNSPECIFIED)
            root.layout(0, 0, width, root.measuredHeight)
            strip.gap = kv.centerGap
            strip.setSuggestions(listOf("there", "three", "these", "theme"))
            // A two-thumb swipe in progress: left thumb T -> E -> R -> E, right thumb resting on H.
            val touch = Touch(kv)
            val c = { ch: Char -> kv.keyFor(ch.code)!!.let { it.cx to it.cy } }
            touch.press(0, c('t').first, c('t').second, 1000)
            touch.press(1, c('h').first, c('h').second, 1100)
            touch.slide(0, c('e').first, c('e').second, 1150, 1260)
            touch.slide(0, c('r').first, c('r').second + 15, 1270, 1330)
            touch.slide(0, c('e').first + 10, c('e').second - 10, 1340, 1400)
            val bmp = Bitmap.createBitmap(width, root.measuredHeight, Bitmap.Config.ARGB_8888)
            root.draw(Canvas(bmp))
            File(out, "keyboard-$name.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
            touch.release(0, 1500)
            touch.release(1, 1500)
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(300))

            // Incognito and password fields.
            for (privacy in listOf(Privacy.INCOGNITO, Privacy.PASSWORD)) {
                val t = KeyboardTheme.from(ctx, privacy)
                kv.theme = t
                strip.theme = t
                strip.privacy = privacy
                kv.spaceLabel = privacy.label.lowercase()
                strip.setSuggestions(if (privacy == Privacy.INCOGNITO) listOf("there", "three", "these") else emptyList())
                val bmpP = Bitmap.createBitmap(width, root.measuredHeight, Bitmap.Config.ARGB_8888)
                root.draw(Canvas(bmpP))
                File(out, "keyboard-$name-${privacy.name.lowercase()}.png").outputStream().use { bmpP.compress(Bitmap.CompressFormat.PNG, 100, it) }
                strip.setSuggestions(emptyList())
                val bmpE = Bitmap.createBitmap(width, root.measuredHeight, Bitmap.Config.ARGB_8888)
                root.draw(Canvas(bmpE))
                File(out, "keyboard-$name-${privacy.name.lowercase()}-idle.png").outputStream().use { bmpE.compress(Bitmap.CompressFormat.PNG, 100, it) }
            }
            kv.theme = KeyboardTheme.from(ctx)
            strip.theme = kv.theme
            strip.privacy = Privacy.NONE
            kv.spaceLabel = null

            // Swipe recording on.
            strip.recording = true
            for ((suffix, words) in listOf("" to listOf("there", "three", "these"), "-idle" to emptyList())) {
                strip.setSuggestions(words)
                val bmpR = Bitmap.createBitmap(width, root.measuredHeight, Bitmap.Config.ARGB_8888)
                root.draw(Canvas(bmpR))
                File(out, "keyboard-$name-recording$suffix.png").outputStream().use { bmpR.compress(Bitmap.CompressFormat.PNG, 100, it) }
            }
            strip.recording = false

            // Something was just copied.
            strip.paste = true
            for ((suffix, words) in listOf("" to listOf("I", "the", "thanks", "you"), "-idle" to emptyList())) {
                strip.setSuggestions(words)
                val bmpP = Bitmap.createBitmap(width, root.measuredHeight, Bitmap.Config.ARGB_8888)
                root.draw(Canvas(bmpP))
                File(out, "keyboard-$name-paste$suffix.png").outputStream().use { bmpP.compress(Bitmap.CompressFormat.PNG, 100, it) }
            }
            strip.paste = false

            // A tap preview on L, then holding E (long-press popup).
            kv.numberRow = true
            root.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY), View.MeasureSpec.UNSPECIFIED)
            root.layout(0, 0, width, root.measuredHeight)
            touch.press(1, c('l').first, c('l').second, 2000)
            val bmp1 = Bitmap.createBitmap(width, root.measuredHeight, Bitmap.Config.ARGB_8888)
            root.draw(Canvas(bmp1))
            File(out, "keyboard-$name-numbers-preview.png").outputStream().use { bmp1.compress(Bitmap.CompressFormat.PNG, 100, it) }
            touch.release(1, 2050)
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(300))
            kv.numberRow = false
            root.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY), View.MeasureSpec.UNSPECIFIED)
            root.layout(0, 0, width, root.measuredHeight)
            val e = c('e')
            touch.press(0, e.first, e.second, 3000)
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(400))
            touch.move(0, e.first + kv.keyFor('e'.code)!!.let { it.right - it.left } * 2, e.second, 3400)
            touch.press(1, c('l').first, c('l').second, 3410)
            val bmp2 = Bitmap.createBitmap(width, root.measuredHeight, Bitmap.Config.ARGB_8888)
            root.draw(Canvas(bmp2))
            File(out, "keyboard-$name-popup.png").outputStream().use { bmp2.compress(Bitmap.CompressFormat.PNG, 100, it) }
            touch.release(1, 3450)
            touch.release(0, 3460)
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(300))

            // Holding period (Gboard's symbols, comma preselected).
            val dot = kv.keyFor('.'.code)!!
            touch.press(0, dot.cx, dot.cy, 4000)
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(400))
            val bmpDot = Bitmap.createBitmap(width, root.measuredHeight, Bitmap.Config.ARGB_8888)
            root.draw(Canvas(bmpDot))
            File(out, "keyboard-$name-period-popup.png").outputStream().use { bmpDot.compress(Bitmap.CompressFormat.PNG, 100, it) }
            touch.release(0, 4450)
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(300))

            // One-letter shift, caps lock with a Send field, then the symbols page with a Search field.
            strip.setSuggestions(emptyList())
            kv.shiftState = 1
            val bmpShift = Bitmap.createBitmap(width, root.measuredHeight, Bitmap.Config.ARGB_8888)
            root.draw(Canvas(bmpShift))
            File(out, "keyboard-$name-shift.png").outputStream().use { bmpShift.compress(Bitmap.CompressFormat.PNG, 100, it) }
            kv.shiftState = 2
            kv.enterIcon = R.drawable.key_send
            val bmpC = Bitmap.createBitmap(width, root.measuredHeight, Bitmap.Config.ARGB_8888)
            root.draw(Canvas(bmpC))
            File(out, "keyboard-$name-caps.png").outputStream().use { bmpC.compress(Bitmap.CompressFormat.PNG, 100, it) }
            kv.shiftState = 0
            kv.page = Page.SYMBOLS
            kv.enterIcon = R.drawable.key_search
            root.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY), View.MeasureSpec.UNSPECIFIED)
            root.layout(0, 0, width, root.measuredHeight)
            val bmpS = Bitmap.createBitmap(width, root.measuredHeight, Bitmap.Config.ARGB_8888)
            root.draw(Canvas(bmpS))
            File(out, "keyboard-$name-symbols.png").outputStream().use { bmpS.compress(Bitmap.CompressFormat.PNG, 100, it) }
            kv.enterIcon = R.drawable.key_done
            for (page in Page.entries.filter { it.isPad }) {
                kv.page = page
                root.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY), View.MeasureSpec.UNSPECIFIED)
                root.layout(0, 0, width, root.measuredHeight)
                val bmpN = Bitmap.createBitmap(width, root.measuredHeight, Bitmap.Config.ARGB_8888)
                root.draw(Canvas(bmpN))
                File(out, "pad-$name-${page.name.lowercase()}.png").outputStream().use { bmpN.compress(Bitmap.CompressFormat.PNG, 100, it) }
            }
            kv.page = Page.LETTERS
            kv.enterIcon = R.drawable.key_enter

            // Emoji panel at the same size.
            val panel = EmojiPanel(ctx, object : EmojiPanel.Listener {
                override fun onEmoji(text: String) {}
                override fun onEmojiKey(code: Int) {}
            }, kv.haptics)
            panel.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(root.measuredHeight, View.MeasureSpec.EXACTLY))
            panel.layout(0, 0, width, root.measuredHeight)
            panel.open()
            val bmp3 = Bitmap.createBitmap(width, root.measuredHeight, Bitmap.Config.ARGB_8888)
            panel.draw(Canvas(bmp3))
            File(out, "emoji-$name.png").outputStream().use { bmp3.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
    }
}
