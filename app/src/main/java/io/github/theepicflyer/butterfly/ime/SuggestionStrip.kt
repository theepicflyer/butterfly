package io.github.theepicflyer.butterfly.ime

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.text.TextPaint
import android.view.MotionEvent
import android.view.View
import io.github.theepicflyer.butterfly.R
import kotlin.math.roundToInt

/**
 * Word suggestions above the keys. The best word sits in the middle slot, the rest alternate
 * outwards. In split layouts nothing goes over the empty middle (see [gap]): the best word sits
 * next to it on the left, the second next to it on the right. In password and incognito fields
 * an icon on the left says so, and while swipes are being recorded a red dot does (each with a
 * label when there are no suggestions). On the right, always, a button switches the letters
 * between one row and all rows ([compact]); with nothing to show, a gear next to it opens
 * settings. The space at each end is always kept free, so the slots never shift. With the
 * paste button takes the leftmost slot while something was just copied ([paste]). With the
 * letters in one row, the keyboard may put shift and delete in the bar, inside those ends
 * ([barZones]): the keyboard draws them, and the bar hands their touches over ([onBarTouch]).
 */
@SuppressLint("ViewConstructor")
class SuggestionStrip(context: Context, private val listener: Listener) : View(context) {

    interface Listener {
        fun onSuggestionPicked(word: String)
        fun onSuggestionLongPress(word: String)

        /** A word was flicked up off the bar: forget what was learned about it. */
        fun onSuggestionFlickedUp(word: String) {}
        fun onOpenSettings()

        /** The one-row / all-rows button was tapped. */
        fun onToggleCompact() {}

        /** The paste button was tapped, or flicked up off the bar. */
        fun onPaste() {}
        fun onPasteDismissed() {}
    }

    var theme = KeyboardTheme.from(context)
        set(value) { field = value; invalidate() }

    var privacy = Privacy.NONE
        set(value) { if (field != value) { field = value; layoutSlots(); invalidate() } }

    /** Swipes in this field are being recorded (the setting is on and the field isn't private). */
    var recording = false
        set(value) { if (field != value) { field = value; layoutSlots(); invalidate() } }

    /** The letters are in one row: the button on the right offers all rows (else one row). */
    var compact = false
        set(value) { if (field != value) { field = value; invalidate() } }

    /** In split layouts, the empty middle between the halves (x from, x to), which thumbs can't reach. */
    var gap: Pair<Float, Float>? = null
        set(value) { if (field != value) { field = value; layoutSlots(); invalidate() } }

    /** Keys the keyboard draws in the bar (x from, x to): no suggestions go there. */
    var barZones: List<Pair<Float, Float>> = emptyList()
        set(value) { if (field != value) { field = value; layoutSlots(); invalidate() } }

    /** A paste button in the leftmost slot; words fill the rest. */
    var paste = false
        set(value) { if (field != value) { field = value; layoutSlots(); invalidate() } }

    /** Something else covers [room]: the words and the settings button aren't drawn. */
    var covered = false
        set(value) { if (field != value) { field = value; invalidate() } }

    /** [room] or [gap] changed. */
    var onRoomChanged: (() -> Unit)? = null

    /** Gets every touch that starts on one of [barZones], until its last finger lifts. */
    var onBarTouch: ((MotionEvent) -> Unit)? = null
    private var passing = false

    private val density = resources.displayMetrics.density
    private var words: List<String> = emptyList()
    // Slot i spans slotL[i]..slotR[i] and shows slots[i]; bestSlot is drawn bold.
    private var slots: Array<String?> = emptyArray()
    private var slotL = FloatArray(0)
    private var slotR = FloatArray(0)
    private var bestSlot = -1
    private var boldBest = true
    private val paint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }
    private val divider = Paint()
    private val fill = Paint()
    private val iconPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val labelPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.LEFT
        typeface = KeyFont.get(context, 500, 14)
    }
    private val wordFont = KeyFont.get(context, 500, 18)
    private val bestFont = KeyFont.get(context, 650, 18)
    private val pasteIcon = KeyIcon(context, R.drawable.key_paste)
    private val settingsIcon = KeyIcon(context, R.drawable.key_settings)
    private val oneRowIcon = KeyIcon(context, R.drawable.key_one_row)
    private val allRowsIcon = KeyIcon(context, R.drawable.key_all_rows)
    private val handler = Handler(Looper.getMainLooper())
    private var pressedSlot = -1
    private var longFired = false
    private var downX = 0f
    private var downY = 0f
    private var moved = false

    /** The pressed word has been dragged up far enough that letting go flicks it away. */
    private var flicking = false

    /** [ranked] best first. With [boldBest], the best one is bold: it's what a space would keep. */
    fun setSuggestions(ranked: List<String>, boldBest: Boolean = true) {
        words = ranked
        this.boldBest = boldBest
        layoutSlots()
        invalidate()
    }

    private fun slotCount(): Int = if (width / density >= 600f) 5 else 3

    /** What the icon on the left shows, if anything. */
    private val indicator: String?
        get() = when {
            privacy != Privacy.NONE -> privacy.label
            recording -> "Recording swipes"
            else -> null
        }

    /**
     * Width kept free on the left for the privacy icon or recording dot, and on the right for the
     * one-row button. Always reserved, so suggestions don't move when the icon comes and goes.
     */
    private fun iconW(): Float = iconWidth(height.toFloat())

    /** Left and right ends of the room for suggestions: inside the icons and [barZones]. */
    private fun slotsLeft(): Float = maxOf(iconW(), barZones.filter { it.first < width / 2f }.maxOfOrNull { it.second } ?: 0f)
    private fun slotsRight(): Float = minOf(width - iconW(), barZones.filter { it.first >= width / 2f }.minOfOrNull { it.first } ?: width.toFloat())

    private fun layoutSlots() {
        val left = slotsLeft()
        val right = slotsRight()
        val g = gap
        val bounds = ArrayList<Pair<Float, Float>>()
        var order: List<Int> // slot indices, best word first
        if (g != null && g.first > left && g.second < right) {
            // Over each half: two slots if there is room, else one.
            val perSide = if (minOf(g.first - left, right - g.second) / density >= 180f) 2 else 1
            for ((a, b) in listOf(left to g.first, g.second to right)) {
                val w = (b - a) / perSide
                for (i in 0 until perSide) bounds.add(a + i * w to a + (i + 1) * w)
            }
            order = if (perSide == 2) listOf(1, 2, 0, 3) else listOf(0, 1)
        } else {
            val n = slotCount()
            val w = (right - left) / n
            for (i in 0 until n) bounds.add(left + i * w to left + (i + 1) * w)
            // middle, left of middle, right of middle, ...
            val mid = n / 2
            order = buildList {
                add(mid)
                for (d in 1..mid) { add(mid - d); add(mid + d) }
            }
        }
        if (paste) order = order - 0
        slotL = FloatArray(bounds.size) { bounds[it].first }
        slotR = FloatArray(bounds.size) { bounds[it].second }
        val arr = arrayOfNulls<String>(bounds.size)
        for ((i, w) in words.take(order.size).withIndex()) arr[order[i]] = w
        slots = arr
        bestSlot = order[0]
        onRoomChanged?.invoke()
    }

    /** Where words can go (x from, x to), right of the paste button if there is one. */
    internal fun room(): Pair<Float, Float> = (if (paste && slotR.isNotEmpty()) slotR[0] else slotsLeft()) to slotsRight()

    internal val hasWords: Boolean get() = words.isNotEmpty()

    private fun slotAt(x: Float): Int {
        for (i in slots.indices) if (x >= slotL[i] && x < slotR[i]) return i
        return -1
    }

    /** For tests: the word in the best slot (the middle one, or next to the split's gap). */
    internal fun bestShown(): String? = slots.getOrNull(bestSlot)

    /** For tests: the words shown, each with its slot's x range. */
    internal fun shownSlots(): List<Triple<String, Float, Float>> =
        slots.indices.mapNotNull { i -> slots[i]?.let { Triple(it, slotL[i], slotR[i]) } }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        layoutSlots()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec), (HEIGHT_DP * density).roundToInt())
    }

    override fun onDraw(canvas: Canvas) {
        fill.color = theme.background
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), fill) // not drawColor: the parent doesn't clip
        val h = height.toFloat()
        val left = iconW()
        if (pressedSlot == TOGGLE) {
            fill.color = theme.keyPressed
            canvas.drawCircle(width - left / 2, h / 2, minOf(left, h) * 0.48f, fill)
        }
        (if (compact) allRowsIcon else oneRowIcon).draw(canvas, width - left / 2, h / 2, h * 0.5f, theme.textDim)
        if (privacy != Privacy.NONE) {
            PrivacyIcon.draw(canvas, privacy, left / 2, h / 2, h * 0.5f, theme.textDim, iconPaint)
        } else if (recording) {
            iconPaint.style = Paint.Style.FILL
            iconPaint.color = theme.recordDot
            canvas.drawCircle(left / 2, h / 2, h * 0.14f, iconPaint)
        }
        if (paste) drawPaste(canvas, h)
        if (covered) return
        if (words.isEmpty()) {
            indicator?.let {
                labelPaint.color = theme.textDim
                labelPaint.textSize = h * 0.34f
                val x = if (paste) slotR[0] + 8 * density else slotsLeft() + if (slotsLeft() > left) 8 * density else 0f
                canvas.drawText(it, x, h / 2 - (labelPaint.descent() + labelPaint.ascent()) / 2, labelPaint)
            }
            settingsIcon.draw(canvas, slotsRight() - h * 0.5f, h / 2, h * 0.5f, theme.textDim)
            return
        }
        divider.color = theme.divider
        divider.strokeWidth = density
        for (i in slots.indices) {
            val w = slots[i] ?: continue
            val best = boldBest && i == bestSlot
            val x = slotL[i]
            val slotW = slotR[i] - slotL[i]
            if (i == pressedSlot) {
                fill.color = theme.keyPressed
                canvas.drawRect(x, 0f, x + slotW, h, fill)
            }
            val armed = flicking && i == pressedSlot
            paint.color = if (armed) theme.textDim else theme.text
            paint.isStrikeThruText = armed
            paint.textSize = h * 0.40f
            paint.typeface = if (best) bestFont else wordFont
            val text = TextUtils.ellipsize(w, paint, slotW - 12 * density, TextUtils.TruncateAt.END).toString()
            canvas.drawText(text, x + slotW / 2, h / 2 - (paint.descent() + paint.ascent()) / 2, paint)
            if (i > 0 && slotR[i - 1] == x && !(paste && i == 1)) canvas.drawLine(x, h * 0.25f, x, h * 0.75f, divider)
        }
    }

    /** The paste button: a pill with an icon, so it doesn't read as a word. */
    private fun drawPaste(canvas: Canvas, h: Float) {
        val label = "Paste"
        val icon = h * 0.42f
        val armed = flicking && pressedSlot == PASTE
        labelPaint.textSize = h * 0.36f
        labelPaint.color = if (armed) theme.textDim else theme.text
        labelPaint.isStrikeThruText = armed
        val textW = labelPaint.measureText(label)
        val w = minOf(icon + textW + h * 0.75f, slotR[0] - slotL[0] - 8 * density)
        val x = (slotL[0] + slotR[0] - w) / 2
        fill.color = if (pressedSlot == PASTE) theme.keyPressed else theme.key
        canvas.drawRoundRect(x, h * 0.14f, x + w, h * 0.86f, h * 0.36f, h * 0.36f, fill)
        val start = x + (w - icon - h * 0.12f - textW) / 2
        pasteIcon.draw(canvas, start + icon / 2, h / 2, icon, labelPaint.color)
        canvas.drawText(label, start + icon + h * 0.12f, h / 2 - (labelPaint.descent() + labelPaint.ascent()) / 2, labelPaint)
        labelPaint.isStrikeThruText = false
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
        if (e.actionMasked == MotionEvent.ACTION_DOWN) passing = barZones.any { e.x >= it.first && e.x < it.second } && onBarTouch != null
        if (passing) {
            onBarTouch?.invoke(e)
            if (e.actionMasked == MotionEvent.ACTION_UP || e.actionMasked == MotionEvent.ACTION_CANCEL) passing = false
            return true
        }
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                longFired = false
                downX = e.x
                downY = e.y
                moved = false
                flicking = false
                if (e.x >= width - iconW()) {
                    pressedSlot = TOGGLE
                } else if (paste && slotAt(e.x) == 0) {
                    pressedSlot = PASTE
                } else if (words.isEmpty()) {
                    pressedSlot = if (e.x > slotsRight() - height && e.x < slotsRight()) SETTINGS else -1
                } else {
                    pressedSlot = slotAt(e.x) // -1 over the icon or the gap
                    if (pressedSlot >= 0) handler.postDelayed(longPress, 500)
                }
                invalidate()
            }
            MotionEvent.ACTION_MOVE -> {
                if ((pressedSlot >= 0 || pressedSlot == PASTE) && !longFired) {
                    val slop = 8 * density
                    if (!moved && (Math.abs(e.x - downX) > slop || Math.abs(e.y - downY) > slop)) {
                        moved = true
                        handler.removeCallbacks(longPress)
                    }
                    val armed = downY - e.y > height * FLICK_HEIGHTS
                    if (armed != flicking) {
                        flicking = armed
                        invalidate()
                    }
                }
            }
            MotionEvent.ACTION_UP -> {
                handler.removeCallbacks(longPress)
                val slot = pressedSlot
                pressedSlot = -1
                if (flicking) {
                    flicking = false
                    if (slot == PASTE) listener.onPasteDismissed()
                    slots.getOrNull(slot)?.let { listener.onSuggestionFlickedUp(it) }
                } else if (!longFired) {
                    when (slot) {
                        SETTINGS -> listener.onOpenSettings()
                        TOGGLE -> listener.onToggleCompact()
                        PASTE -> listener.onPaste()
                        else -> slots.getOrNull(slot)?.let { listener.onSuggestionPicked(it) }
                    }
                }
                invalidate()
            }
            MotionEvent.ACTION_CANCEL -> {
                handler.removeCallbacks(longPress)
                pressedSlot = -1
                flicking = false
                invalidate()
            }
        }
        return true
    }

    companion object {
        const val HEIGHT_DP = 44

        /** Room kept at each end of a bar [height] px tall for its icons. */
        fun iconWidth(height: Float): Float = height * 0.9f
        /** How far up, in bar heights, a word is dragged to flick it away. */
        const val FLICK_HEIGHTS = 1.2f
        private const val SETTINGS = -2
        private const val TOGGLE = -3
        private const val PASTE = -4
    }
}
