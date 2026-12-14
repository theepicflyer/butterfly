package io.github.theepicflyer.butterfly.ime

import android.content.Context
import android.os.Looper
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import androidx.test.core.app.ApplicationProvider
import io.github.theepicflyer.butterfly.decoder.KeyGeometry
import io.github.theepicflyer.butterfly.decoder.Stroke
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Duration

/**
 * Two thumbs, several strokes each, as the owner swipes: every point Android sends for a
 * thumb reaches the decoder, in order, whatever the pointer indices, reused pointer ids,
 * batched (historical) samples and timing. Events are played in real looper time, so the
 * grace period and long-press timers run as on the phone.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w790dp-h820dp-420dpi")
class TouchStreamTest {

    private class Recorder : KeyboardView.Listener {
        val gestures = ArrayList<List<Stroke>>()
        val taps = ArrayList<String>()
        override fun onTaps(taps: List<KeyboardView.Tap>, sessionDone: Boolean) {
            this.taps.add(taps.joinToString("") { it.ch.toString() })
        }
        override fun onGesture(strokes: List<Stroke>, geometry: KeyGeometry) { gestures.add(strokes) }
        override fun onKey(code: Int) {}
        override fun onKeyLongPress(code: Int) {}
        override fun onCursorMove(steps: Int) {}
        override fun onText(text: String) {}
        override fun onDeleteSelect(words: Int) {}
        override fun onDeleteSelectEnd() {}
    }

    /** One finger's touch: lands at the first waypoint, follows them, lifts at the last. */
    private class Finger(val id: Int, val path: List<Triple<Long, Float, Float>>) {
        val down get() = path.first().first
        val up get() = path.last().first
        val sent = ArrayList<Long>() // times of every sample sent for this finger
        val sentX = ArrayList<Float>()
        fun at(t: Long): Pair<Float, Float> {
            val i = path.indexOfLast { it.first <= t }.coerceAtLeast(0)
            val a = path[i]
            val b = path.getOrNull(i + 1) ?: return a.second to a.third
            val f = (t - a.first).toFloat() / (b.first - a.first)
            return a.second + (b.second - a.second) * f to a.third + (b.third - a.third) * f
        }
    }

    /**
     * Plays [fingers] (times relative to the start) as Android does: samples every 4 ms,
     * delivered every 8 ms as one ACTION_MOVE carrying the earlier sample as history.
     */
    private fun play(kv: View, fingers: List<Finger>) {
        val looper = shadowOf(Looper.getMainLooper())
        val t0 = SystemClock.uptimeMillis()
        var now = 0L
        fun advance(to: Long) {
            if (to > now) { looper.idleFor(Duration.ofMillis(to - now)); now = to }
        }
        val downNow = ArrayList<Finger>() // in Android's pointer order: by id
        var pending = ArrayList<Long>() // sample times not yet delivered
        var gestureStart = 0L

        fun event(action: Int, time: Long, samples: List<Long>, record: Boolean): MotionEvent {
            val ids = downNow.sortedBy { it.id }
            val props = Array(ids.size) { MotionEvent.PointerProperties().apply { id = ids[it].id; toolType = MotionEvent.TOOL_TYPE_FINGER } }
            fun coords(t: Long) = Array(ids.size) {
                val (x, y) = ids[it].at(t)
                if (record) { ids[it].sent.add(t); ids[it].sentX.add(x) }
                MotionEvent.PointerCoords().apply { this.x = x; this.y = y; pressure = 1f; size = 0.1f }
            }
            val first = samples.first()
            val e = MotionEvent.obtain(t0 + gestureStart, t0 + first, action, ids.size, props, coords(first), 0, 0, 1f, 1f, 0, 0, 0, 0)
            for (t in samples.drop(1)) e.addBatch(t0 + t, coords(t), 0)
            return e
        }

        fun send(e: MotionEvent) { kv.dispatchTouchEvent(e); e.recycle() }

        fun flush() {
            if (pending.isEmpty() || downNow.isEmpty()) { pending = ArrayList(); return }
            advance(pending.last())
            send(event(MotionEvent.ACTION_MOVE, pending.last(), pending, record = true))
            pending = ArrayList()
        }

        val end = fingers.maxOf { it.up }
        var t = fingers.minOf { it.down }
        while (t <= end) {
            for (f in fingers.filter { it.down == t }) {
                flush()
                advance(t)
                if (downNow.isEmpty()) gestureStart = t
                downNow.add(f)
                val idx = downNow.sortedBy { it.id }.indexOf(f)
                val action = if (downNow.size == 1) MotionEvent.ACTION_DOWN
                else MotionEvent.ACTION_POINTER_DOWN or (idx shl MotionEvent.ACTION_POINTER_INDEX_SHIFT)
                val e = event(action, t, listOf(t), record = false)
                f.sent.add(t); f.sentX.add(f.at(t).first)
                send(e)
            }
            for (f in fingers.filter { it.up == t }) {
                flush()
                advance(t)
                val idx = downNow.sortedBy { it.id }.indexOf(f)
                val action = if (downNow.size == 1) MotionEvent.ACTION_UP
                else MotionEvent.ACTION_POINTER_UP or (idx shl MotionEvent.ACTION_POINTER_INDEX_SHIFT)
                val e = event(action, t, listOf(t), record = false)
                f.sent.add(t); f.sentX.add(f.at(t).first)
                send(e)
                downNow.remove(f)
            }
            if (downNow.isNotEmpty() && fingers.none { it.down == t || it.up == t }) {
                pending.add(t)
                if (pending.size == 2) flush()
            }
            t += 4
        }
        flush()
        advance(end + 500)
    }

    private fun keyboard(widthPx: Int, rec: Recorder): KeyboardView {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val kv = KeyboardView(ctx, rec)
        kv.measure(View.MeasureSpec.makeMeasureSpec(widthPx, View.MeasureSpec.EXACTLY), View.MeasureSpec.UNSPECIFIED)
        kv.layout(0, 0, widthPx, kv.measuredHeight)
        return kv
    }

    private fun KeyboardView.p(c: Char, t: Long, dx: Float = 0f): Triple<Long, Float, Float> {
        val k = keyFor(c.code)!!
        return Triple(t, k.cx + dx, k.cy)
    }

    /** Each recorded stroke holds exactly the samples sent for its finger, in order. */
    private fun check(rec: Recorder, fingers: List<Finger>) {
        assertEquals("one word", 1, rec.gestures.size)
        val strokes = rec.gestures[0]
        assertEquals("one stroke per touch", fingers.size, strokes.size)
        // Strokes come in the order the touches landed.
        for ((f, s) in fingers.sortedBy { it.down }.zip(strokes)) {
            val t0 = s.ts[0] - f.sent[0]
            assertEquals("finger ${f.id} from ${f.down} ms: every sample, in order", f.sent, s.ts.map { it - t0 })
            val scale = s.xs[0] / f.sentX[0]
            for (i in f.sentX.indices) assertEquals(f.sentX[i] * scale, s.xs[i], 0.001f)
        }
    }

    /** "primarily" folded: right p-i-m, lift, i-l-y; left rests on r, then r-a-r. */
    @Test
    fun twoThumbsWithLiftsAndReusedIdsKeepEveryPoint() {
        for (width in listOf(1080, 2076)) {
            val rec = Recorder()
            val kv = keyboard(width, rec)
            val fingers = listOf(
                Finger(0, listOf(kv.p('p', 0), kv.p('i', 120), kv.p('m', 260), kv.p('m', 280))),
                Finger(1, listOf(kv.p('r', 80), kv.p('r', 300), kv.p('a', 420), kv.p('r', 540), kv.p('r', 560))),
                // Same id as the first right stroke, as Android reuses it.
                Finger(0, listOf(kv.p('i', 332), kv.p('l', 520), kv.p('y', 620), kv.p('y', 640))),
            )
            play(kv, fingers)
            check(rec, fingers)
        }
    }

    /** The left thumb rests on r for over the long-press time while the right one swipes. */
    @Test
    fun aRestingThumbIsNotCutByTheLongPress() {
        val rec = Recorder()
        val kv = keyboard(1080, rec)
        val fingers = listOf(
            Finger(0, listOf(kv.p('p', 0), kv.p('i', 300), kv.p('m', 600), kv.p('i', 800), kv.p('l', 900), kv.p('y', 1000))),
            Finger(1, listOf(kv.p('r', 40), kv.p('r', 600), kv.p('a', 700), kv.p('r', 800), kv.p('r', 820))),
        )
        play(kv, fingers)
        check(rec, fingers)
    }

    /** As in the video: the left touch ends near r and a new one lands on r 150 ms later. */
    @Test
    fun aThumbLiftedAndPutBackKeepsBothStrokes() {
        val rec = Recorder()
        val kv = keyboard(1080, rec)
        val fingers = listOf(
            Finger(0, listOf(kv.p('p', 0), kv.p('i', 150), kv.p('m', 300), kv.p('i', 450), kv.p('l', 560), kv.p('y', 660))),
            Finger(1, listOf(kv.p('r', 60), kv.p('r', 200), kv.p('r', 280, -30f))),
            Finger(1, listOf(kv.p('r', 432, 20f), kv.p('r', 520, 30f), kv.p('r', 540, 30f))),
        )
        play(kv, fingers)
        check(rec, fingers)
    }

    /** Both thumbs up together for less than the grace period: still one word. */
    @Test
    fun bothThumbsBrieflyUpIsStillOneWord() {
        val rec = Recorder()
        val kv = keyboard(1080, rec)
        val fingers = listOf(
            Finger(0, listOf(kv.p('p', 0), kv.p('i', 120), kv.p('m', 240))),
            Finger(1, listOf(kv.p('r', 60), kv.p('r', 180), kv.p('e', 240))),
            Finger(0, listOf(kv.p('i', 300), kv.p('l', 420), kv.p('y', 520))),
            Finger(1, listOf(kv.p('a', 304), kv.p('r', 420), kv.p('r', 440))),
        )
        play(kv, fingers)
        check(rec, fingers)
    }
}
