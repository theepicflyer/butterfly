package io.github.theepicflyer.butterfly.ime

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.view.MotionEvent
import android.view.View
import android.widget.LinearLayout
import androidx.test.core.app.ApplicationProvider
import io.github.theepicflyer.butterfly.decoder.DecoderAccuracyTest
import io.github.theepicflyer.butterfly.decoder.GestureDecoder
import io.github.theepicflyer.butterfly.decoder.KeyGeometry
import io.github.theepicflyer.butterfly.decoder.Stroke
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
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
        override fun onKeyLongPress(code: Int) {}
        override fun onCursorMove(steps: Int) {}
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
                addView(strip)
                addView(kv)
            }
            root.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY), View.MeasureSpec.UNSPECIFIED)
            root.layout(0, 0, width, root.measuredHeight)
            strip.setSuggestions(listOf("there", "three", "these"))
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
        }
    }
}
