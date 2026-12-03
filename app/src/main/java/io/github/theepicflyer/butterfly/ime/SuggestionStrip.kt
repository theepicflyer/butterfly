package io.github.theepicflyer.butterfly.ime

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.text.TextPaint
import android.view.MotionEvent
import android.view.View
import kotlin.math.roundToInt

/**
 * Word suggestions above the keys. The best word sits in the middle slot, the rest alternate
 * outwards. With nothing to show, a gear on the right opens settings.
 */
@SuppressLint("ViewConstructor")
class SuggestionStrip(context: Context, private val listener: Listener) : View(context) {

    interface Listener {
        fun onSuggestionPicked(word: String)
        fun onSuggestionLongPress(word: String)
        fun onOpenSettings()
    }

    var theme = KeyboardTheme.from(context)
        set(value) { field = value; invalidate() }

    private val density = resources.displayMetrics.density
    private var words: List<String> = emptyList()
    private var slots: Array<String?> = emptyArray()
    private val paint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }
    private val divider = Paint()
    private val fill = Paint()
    private val handler = Handler(Looper.getMainLooper())
    private var pressedSlot = -1
    private var longFired = false

    /** [ranked] best first. */
    fun setSuggestions(ranked: List<String>) {
        words = ranked
        layoutSlots()
        invalidate()
    }

    private fun slotCount(): Int = if (width / density >= 600f) 5 else 3

    private fun layoutSlots() {
        val n = slotCount()
        val arr = arrayOfNulls<String>(n)
        val mid = n / 2
        // order of slots to fill: middle, left of middle, right of middle, ...
        val order = ArrayList<Int>()
        order.add(mid)
        for (d in 1..mid) {
            order.add(mid - d)
            order.add(mid + d)
        }
        for ((i, w) in words.take(n).withIndex()) arr[order[i]] = w
        slots = arr
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        layoutSlots()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec), (HEIGHT_DP * density).roundToInt())
    }

    override fun onDraw(canvas: Canvas) {
        canvas.drawColor(theme.background)
        val h = height.toFloat()
        if (words.isEmpty()) {
            paint.color = theme.textDim
            paint.textSize = h * 0.45f
            paint.typeface = Typeface.DEFAULT
            canvas.drawText("⚙", width - h * 0.6f, h / 2 - (paint.descent() + paint.ascent()) / 2, paint)
            return
        }
        val n = slots.size
        val slotW = width.toFloat() / n
        divider.color = theme.divider
        divider.strokeWidth = density
        for (i in 0 until n) {
            val w = slots[i] ?: continue
            val best = i == n / 2
            if (i == pressedSlot) {
                fill.color = theme.keyPressed
                canvas.drawRect(i * slotW, 0f, (i + 1) * slotW, h, fill)
            }
            paint.color = theme.text
            paint.textSize = h * 0.40f
            paint.typeface = if (best) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
            val text = TextUtils.ellipsize(w, paint, slotW - 12 * density, TextUtils.TruncateAt.END).toString()
            canvas.drawText(text, (i + 0.5f) * slotW, h / 2 - (paint.descent() + paint.ascent()) / 2, paint)
            if (i > 0) canvas.drawLine(i * slotW, h * 0.25f, i * slotW, h * 0.75f, divider)
        }
    }

    private val longPress = Runnable {
        val w = slots.getOrNull(pressedSlot)
        if (w != null) {
            longFired = true
            listener.onSuggestionLongPress(w)
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                longFired = false
                if (words.isEmpty()) {
                    pressedSlot = if (e.x > width - height * 1.4f) SETTINGS else -1
                } else {
                    pressedSlot = (e.x / (width.toFloat() / slots.size)).toInt().coerceIn(0, slots.size - 1)
                    handler.postDelayed(longPress, 500)
                }
                invalidate()
            }
            MotionEvent.ACTION_UP -> {
                handler.removeCallbacks(longPress)
                val slot = pressedSlot
                pressedSlot = -1
                if (!longFired) {
                    if (slot == SETTINGS) listener.onOpenSettings()
                    else slots.getOrNull(slot)?.let { listener.onSuggestionPicked(it) }
                }
                invalidate()
            }
            MotionEvent.ACTION_CANCEL -> {
                handler.removeCallbacks(longPress)
                pressedSlot = -1
                invalidate()
            }
        }
        return true
    }

    companion object {
        const val HEIGHT_DP = 44
        private const val SETTINGS = -2
    }
}
