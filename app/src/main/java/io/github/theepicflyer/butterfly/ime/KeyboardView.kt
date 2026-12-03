package io.github.theepicflyer.butterfly.ime

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import io.github.theepicflyer.butterfly.decoder.KeyGeometry
import io.github.theepicflyer.butterfly.decoder.Stroke
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.roundToInt

/**
 * Draws the keys and tracks fingers.
 *
 * Letter touches are grouped into a "word session": it starts with the first finger down and
 * ends once every finger has been up for [graceMs]. If no finger slid, the touches were taps
 * and are reported live through [Listener.onTaps]. If any finger slid, the whole session is
 * one swiped word, reported through [Listener.onGesture] with every stroke (both thumbs).
 */
@SuppressLint("ViewConstructor")
class KeyboardView(context: Context, private val listener: Listener) : View(context) {

    interface Listener {
        /** Taps of the current word session so far, in touch-down order. */
        fun onTaps(taps: List<Tap>, sessionDone: Boolean)

        /** A swiped word: every stroke of the session, in key units. */
        fun onGesture(strokes: List<Stroke>, geometry: KeyGeometry)

        /** A non-letter key was pressed (also repeats for delete). */
        fun onKey(code: Int)

        /** Long press on space or comma. */
        fun onKeyLongPress(code: Int)

        /** Space bar slid left/right by [steps] characters. */
        fun onCursorMove(steps: Int)
    }

    class Tap(val ch: Char, val ux: Float, val uy: Float, val downTime: Long)

    // ---- configuration ----
    var layoutMode = "auto"
    var halfFraction = 0.34f
    var keyHeightDp = 54f
    var haptics = true
    var trails = true
    var graceMs = 90L

    /** When false (password fields), sliding a finger never makes a swipe. */
    var gesturesEnabled = true

    var page = Page.LETTERS
        set(value) {
            if (field != value) {
                field = value
                cancelSession()
                rebuild()
            }
        }

    /** 0 = off, 1 = one letter, 2 = caps lock. */
    var shiftState = 0
        set(value) { if (field != value) { field = value; invalidate() } }
    var autoCaps = false
        set(value) { if (field != value) { field = value; invalidate() } }
    var enterLabel = "⏎"
        set(value) { if (field != value) { field = value; invalidate() } }

    var theme = KeyboardTheme.from(context)
        set(value) { field = value; invalidate() }

    private val density = resources.displayMetrics.density
    private var model: KeyboardModel? = null

    val geometry: KeyGeometry? get() = model?.takeIf { it.hasLetters }?.geometry
    val isSplit: Boolean get() = model?.split == true

    /** The placed key with this code, if shown (for tests). */
    fun keyFor(code: Int): PlacedKey? = model?.keys?.firstOrNull { it.code == code }

    fun rebuild() {
        model = null
        requestLayout()
        invalidate()
    }

    private fun splitFor(width: Int): Boolean = when (layoutMode) {
        "split" -> true
        "full" -> false
        else -> width / density >= 600f
    }

    private fun modelFor(width: Int): KeyboardModel {
        val split = splitFor(width)
        model?.let { if (it.width == width.toFloat() && it.split == split && it.page == page) return it }
        val m = KeyboardModel.place(
            page, split, width.toFloat(),
            keyH = keyHeightDp * density,
            halfFraction = halfFraction,
            edgePad = 3 * density,
            topPad = 4 * density,
            bottomPad = 4 * density,
        )
        model = m
        return m
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = MeasureSpec.getSize(widthMeasureSpec)
        val m = modelFor(width)
        setMeasuredDimension(width, m.height.roundToInt())
    }

    // ---- touch tracking ----

    private inner class Ptr(val id: Int, val key: PlacedKey, val downTime: Long, val x0: Float, val y0: Float) {
        val xs = ArrayList<Float>()
        val ys = ArrayList<Float>()
        val ts = ArrayList<Long>()
        val isLetter = key.spec.isLetter
        var slid = false
        var done = false
        var cancelled = false
        var cursorMode = false
        var cursorAnchor = x0
        var longFired = false
        var lastX = x0
        var lastY = y0
        val side: Int get() = if (isLetter) KeyGeometry.SIDE[key.code - 'a'.code] else 0

        fun add(x: Float, y: Float, t: Long) {
            xs.add(x); ys.add(y); ts.add(t)
            lastX = x; lastY = y
        }
    }

    private class Session {
        val strokes = ArrayList<Ptr>()
        var swiped = false
    }

    private val handler = Handler(Looper.getMainLooper())
    private val pointers = HashMap<Int, Ptr>()
    private var session: Session? = null
    private val queued = ArrayList<Int>()
    private val finalizeRunnable = Runnable { finalizeSession() }
    private var fading: List<Ptr> = emptyList()
    private var fadeStart = 0L

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> {
                val i = e.actionIndex
                down(e.getPointerId(i), e.getX(i), e.getY(i), e.eventTime)
            }
            MotionEvent.ACTION_MOVE -> {
                for (h in 0 until e.historySize) {
                    for (i in 0 until e.pointerCount) {
                        move(e.getPointerId(i), e.getHistoricalX(i, h), e.getHistoricalY(i, h), e.getHistoricalEventTime(h))
                    }
                }
                for (i in 0 until e.pointerCount) move(e.getPointerId(i), e.getX(i), e.getY(i), e.eventTime)
                invalidate()
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP -> {
                val i = e.actionIndex
                up(e.getPointerId(i), e.getX(i), e.getY(i), e.eventTime)
            }
            MotionEvent.ACTION_CANCEL -> cancelSession()
        }
        return true
    }

    private fun down(id: Int, x: Float, y: Float, t: Long) {
        val m = model ?: return
        val key = m.keyAt(x, y) ?: return
        val p = Ptr(id, key, t, x, y)
        p.add(x, y, t)
        pointers[id] = p
        if (haptics) performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
        if (p.isLetter) {
            handler.removeCallbacks(finalizeRunnable)
            val s = session ?: Session().also { session = it }
            s.strokes.add(p)
        } else {
            when (key.code) {
                Codes.DELETE -> {
                    fire(Codes.DELETE)
                    handler.postDelayed(RepeatDelete(p), 400)
                }
                Codes.SHIFT -> listener.onKey(Codes.SHIFT)
                Codes.SPACE, ','.code -> handler.postDelayed(LongPress(p), 450)
            }
        }
        invalidate()
    }

    private fun move(id: Int, x: Float, y: Float, t: Long) {
        val p = pointers[id] ?: return
        if (p.ts.isNotEmpty() && t < p.ts[p.ts.size - 1]) return
        p.add(x, y, t)
        val m = model ?: return
        val d = hypot(x - p.x0, y - p.y0)
        if (p.isLetter) {
            if (!p.slid && gesturesEnabled && d > m.keyW * TAP_SLOP) {
                p.slid = true
                session?.swiped = true
            }
        } else if (p.key.code == Codes.SPACE) {
            if (!p.cursorMode && abs(x - p.x0) > m.keyW * 0.6f) {
                p.cursorMode = true
                p.cursorAnchor = x
            }
            if (p.cursorMode) {
                val step = m.keyW * 0.33f
                val n = ((x - p.cursorAnchor) / step).toInt()
                if (n != 0) {
                    listener.onCursorMove(n)
                    p.cursorAnchor += n * step
                }
            }
        } else if (d > m.keyW * 1.2f) {
            p.cancelled = true
        }
    }

    private fun up(id: Int, x: Float, y: Float, t: Long) {
        val p = pointers.remove(id) ?: return
        if (p.ts.isEmpty() || t >= p.ts[p.ts.size - 1]) p.add(x, y, t)
        p.done = true
        if (p.isLetter) {
            val s = session
            if (s != null && s.strokes.all { it.done }) {
                // Show taps once no thumb is down, so a thumb resting mid-swipe doesn't flash letters.
                if (!s.swiped) listener.onTaps(tapsOf(s), sessionDone = false)
                handler.postDelayed(finalizeRunnable, graceMs)
            }
        } else if (!p.cancelled && !p.longFired && !p.cursorMode) {
            when (p.key.code) {
                Codes.DELETE, Codes.SHIFT -> {}
                else -> fire(p.key.code)
            }
        }
        invalidate()
    }

    /** Runs a key now, or after the word in progress has been handled. */
    private fun fire(code: Int) {
        if (session != null) {
            if (code != Codes.DELETE || queued.isEmpty()) queued.add(code)
        } else {
            listener.onKey(code)
        }
    }

    private fun tapsOf(s: Session): List<Tap> {
        val m = model ?: return emptyList()
        return s.strokes.filter { it.done }.sortedBy { it.downTime }.map {
            Tap(it.key.code.toChar(), m.unitX(it.x0), m.unitY(it.y0), it.downTime)
        }
    }

    private fun finalizeSession() {
        val s = session ?: return
        val m = model
        session = null
        if (m != null) {
            if (s.swiped) {
                val strokes = s.strokes.map { p ->
                    Stroke(
                        FloatArray(p.xs.size) { m.unitX(p.xs[it]) },
                        FloatArray(p.ys.size) { m.unitY(p.ys[it]) },
                        LongArray(p.ts.size) { p.ts[it] },
                    )
                }
                listener.onGesture(strokes, m.geometry)
                if (trails) {
                    fading = s.strokes
                    fadeStart = SystemClock.uptimeMillis()
                }
            } else {
                listener.onTaps(tapsOf(s), sessionDone = true)
            }
        }
        val keys = ArrayList(queued)
        queued.clear()
        keys.forEach { listener.onKey(it) }
        invalidate()
    }

    /** Drops any word in progress (e.g. when the editor changes). */
    fun cancelSession() {
        handler.removeCallbacksAndMessages(null)
        val s = session
        session = null
        pointers.clear()
        queued.clear()
        if (s != null && !s.swiped) listener.onTaps(tapsOf(s), sessionDone = true)
        invalidate()
    }

    private inner class RepeatDelete(val p: Ptr) : Runnable {
        override fun run() {
            if (pointers[p.id] !== p || p.cancelled) return
            fire(Codes.DELETE)
            handler.postDelayed(this, 50)
        }
    }

    private inner class LongPress(val p: Ptr) : Runnable {
        override fun run() {
            if (pointers[p.id] !== p || p.cursorMode || p.cancelled) return
            p.longFired = true
            if (haptics) performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
            listener.onKeyLongPress(p.key.code)
        }
    }

    // ---- drawing ----

    private val keyPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }
    private val trailPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val rect = RectF()
    private val path = Path()

    override fun onDraw(canvas: Canvas) {
        val m = model ?: return
        canvas.drawColor(theme.background)
        val gap = 3 * density
        val radius = 8 * density
        val upper = shiftState != 0 || autoCaps
        val pressed = HashSet<PlacedKey>()
        for (p in pointers.values) {
            if (p.isLetter) m.keyAt(p.lastX, p.lastY)?.let { if (!p.slid) pressed.add(it) } else pressed.add(p.key)
        }
        for (k in m.keys) {
            val code = k.code
            val isFn = code == Codes.SHIFT || code == Codes.DELETE || code == Codes.SYMBOLS ||
                code == Codes.LETTERS || code == Codes.SYMBOLS2
            val isEnter = code == Codes.ENTER
            val shiftLit = code == Codes.SHIFT && shiftState != 0
            keyPaint.color = when {
                k in pressed -> theme.keyPressed
                isEnter || shiftLit -> theme.accent
                isFn -> theme.keyFunction
                else -> theme.key
            }
            rect.set(k.left + gap, k.top + gap, k.right - gap, k.bottom - gap)
            canvas.drawRoundRect(rect, radius, radius, keyPaint)

            val label: String
            var size = m.keyH * 0.40f
            when (code) {
                Codes.SHIFT -> { label = if (shiftState == 2) "⇪" else "⇧"; size = m.keyH * 0.42f }
                Codes.DELETE -> { label = "⌫"; size = m.keyH * 0.38f }
                Codes.ENTER -> { label = enterLabel; size = if (enterLabel.length > 1) m.keyH * 0.28f else m.keyH * 0.40f }
                Codes.SPACE -> label = ""
                Codes.SYMBOLS, Codes.LETTERS, Codes.SYMBOLS2 -> { label = k.spec.label; size = m.keyH * 0.28f }
                else -> label = if (k.spec.isLetter && upper) k.spec.label.uppercase() else k.spec.label
            }
            if (label.isEmpty()) continue
            textPaint.color = if (isEnter || shiftLit) theme.onAccent else theme.text
            textPaint.textSize = size
            textPaint.typeface = if (k.spec.isLetter) Typeface.DEFAULT else Typeface.DEFAULT_BOLD
            val ty = rect.centerY() - (textPaint.descent() + textPaint.ascent()) / 2
            canvas.drawText(label, rect.centerX(), ty, textPaint)
        }
        if (trails) drawTrails(canvas, m)
    }

    private fun drawTrails(canvas: Canvas, m: KeyboardModel) {
        trailPaint.strokeWidth = 5 * density
        session?.let { s ->
            if (s.swiped) for (p in s.strokes) drawTrail(canvas, p, 220)
        }
        if (fading.isNotEmpty()) {
            val age = SystemClock.uptimeMillis() - fadeStart
            if (age >= FADE_MS) {
                fading = emptyList()
            } else {
                val alpha = (220 * (1f - age.toFloat() / FADE_MS)).toInt()
                for (p in fading) drawTrail(canvas, p, alpha)
                postInvalidateOnAnimation()
            }
        }
    }

    private fun drawTrail(canvas: Canvas, p: Ptr, alpha: Int) {
        val n = p.xs.size
        if (n < 2) return
        path.reset()
        val from = maxOf(0, n - 200)
        path.moveTo(p.xs[from], p.ys[from])
        for (i in from + 1 until n) path.lineTo(p.xs[i], p.ys[i])
        trailPaint.color = if (p.side == 0) theme.trailLeft else theme.trailRight
        trailPaint.alpha = alpha
        canvas.drawPath(path, trailPaint)
    }

    companion object {
        /** Key widths a finger must slide before a touch counts as a swipe. */
        const val TAP_SLOP = 0.45f
        const val FADE_MS = 260L
    }
}
