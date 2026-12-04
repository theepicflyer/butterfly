package io.github.theepicflyer.butterfly.ime

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.os.Handler
import android.os.Looper
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.widget.OverScroller
import io.github.theepicflyer.butterfly.R
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.max

/**
 * Emoji picker shown in place of the keys: category tabs on top, a scrolling grid, and a bottom
 * bar with ABC, space and delete. Recently used emoji come first.
 */
@SuppressLint("ViewConstructor")
class EmojiPanel(context: Context, private val listener: Listener, private val haptics: Haptics) : View(context) {

    interface Listener {
        fun onEmoji(text: String)

        /** [Codes.DELETE], [Codes.SPACE] or [Codes.LETTERS] (back to the keyboard). */
        fun onEmojiKey(code: Int)
    }

    var theme = KeyboardTheme.from(context)
        set(value) { field = value; invalidate() }

    /** Off in password and incognito fields: emoji typed there aren't added to recents. */
    var saveRecents = true

    private class Section(val name: String, val icon: String, val items: List<String>)

    private val density = resources.displayMetrics.density
    private val prefs = Prefs(context)
    private var sections: List<Section> = emptyList()
    private var sectionTops = FloatArray(0)
    private var contentH = 0f
    private var cols = 8
    private var cellW = 0f
    private val cellH = 48 * density
    private val tabH = 44 * density
    private val barH = 52 * density
    private val headerH = 30 * density

    private var offset = 0f
    private val scroller = OverScroller(context)
    private var velocity: VelocityTracker? = null
    private val slop = ViewConfiguration.get(context).scaledTouchSlop
    private val handler = Handler(Looper.getMainLooper())

    private val emojiPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }
    private val headerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = KeyFont.get(context, 650, 13) }
    private val backspaceIcon = KeyIcon(context, R.drawable.key_backspace)
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rect = RectF()

    /** Refreshes recents and scrolls to the top. Called each time the panel is shown. */
    fun open() {
        val recent = recents()
        sections = buildList {
            if (recent.isNotEmpty()) add(Section("Recent", "🕘", recent))
            for ((name, icon, items) in EmojiData.get(context)) add(Section(name, icon, items))
        }
        scroller.forceFinished(true)
        offset = 0f
        relayout()
        invalidate()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) = relayout()

    private fun relayout() {
        if (width == 0) return
        cols = max(6, (width / (52 * density)).toInt())
        cellW = width.toFloat() / cols
        sectionTops = FloatArray(sections.size)
        var y = 0f
        for ((i, s) in sections.withIndex()) {
            sectionTops[i] = y
            y += headerH + ceil(s.items.size / cols.toFloat()) * cellH
        }
        contentH = y + 8 * density
        offset = offset.coerceIn(0f, maxOffset())
    }

    private fun gridH() = height - tabH - barH
    private fun maxOffset() = max(0f, contentH - gridH())

    private fun currentSection(): Int {
        var cur = 0
        for (i in sectionTops.indices) if (sectionTops[i] <= offset + 1) cur = i
        return cur
    }

    // ---- recents ----

    private fun recents(): List<String> =
        prefs.sp.getString(Prefs.RECENT_EMOJI, "")!!.split(' ').filter { it.isNotEmpty() }

    private fun addRecent(e: String) {
        if (!saveRecents) return
        val list = (listOf(e) + recents().filter { it != e }).take(32)
        prefs.sp.edit().putString(Prefs.RECENT_EMOJI, list.joinToString(" ")).apply()
    }

    // ---- drawing ----

    override fun onDraw(canvas: Canvas) {
        fill.color = theme.background
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), fill) // not drawColor: the parent doesn't clip
        drawTabs(canvas)
        canvas.save()
        canvas.clipRect(0f, tabH, width.toFloat(), height - barH)
        drawGrid(canvas)
        canvas.restore()
        drawBar(canvas)
    }

    private fun drawTabs(canvas: Canvas) {
        if (sections.isEmpty()) return
        val w = width.toFloat() / sections.size
        val cur = currentSection()
        emojiPaint.textSize = tabH * 0.45f
        for ((i, s) in sections.withIndex()) {
            val cx = (i + 0.5f) * w
            emojiPaint.alpha = if (i == cur) 255 else 140
            canvas.drawText(s.icon, cx, tabH / 2 - (emojiPaint.descent() + emojiPaint.ascent()) / 2, emojiPaint)
            if (i == cur) {
                fill.color = theme.accent
                rect.set(cx - 12 * density, tabH - 3 * density, cx + 12 * density, tabH)
                canvas.drawRoundRect(rect, 2 * density, 2 * density, fill)
            }
        }
        emojiPaint.alpha = 255
    }

    private fun drawGrid(canvas: Canvas) {
        val top = tabH - offset
        emojiPaint.textSize = cellH * 0.6f
        headerPaint.color = theme.textDim
        headerPaint.textSize = 13 * density
        for ((si, s) in sections.withIndex()) {
            val sy = top + sectionTops[si]
            val rows = ceil(s.items.size / cols.toFloat()).toInt()
            if (sy + headerH + rows * cellH < tabH || sy > height - barH) continue
            canvas.drawText(s.name, 12 * density, sy + headerH * 0.7f, headerPaint)
            for ((i, e) in s.items.withIndex()) {
                val row = i / cols
                val y = sy + headerH + row * cellH
                if (y + cellH < tabH || y > height - barH) continue
                val x = (i % cols) * cellW
                if (pressed?.let { it.first == si && it.second == i } == true) {
                    fill.color = theme.keyPressed
                    rect.set(x + 2 * density, y + 2 * density, x + cellW - 2 * density, y + cellH - 2 * density)
                    canvas.drawRoundRect(rect, 10 * density, 10 * density, fill)
                }
                canvas.drawText(e, x + cellW / 2, y + cellH / 2 - (emojiPaint.descent() + emojiPaint.ascent()) / 2, emojiPaint)
            }
        }
    }

    private fun barKeys(): List<Triple<Int, Float, Float>> {
        val unit = width / 10f
        return listOf(
            Triple(Codes.LETTERS, 0f, unit * 1.5f),
            Triple(Codes.SPACE, unit * 1.5f, unit * 8.5f),
            Triple(Codes.DELETE, unit * 8.5f, width.toFloat()),
        )
    }

    private fun drawBar(canvas: Canvas) {
        val gap = 3 * density
        val t = height - barH + 4 * density
        val b = height - 4 * density
        for ((code, l, r) in barKeys()) {
            fill.color = when {
                code == barPressed -> theme.keyPressed
                code == Codes.SPACE -> theme.key
                else -> theme.keyFunction
            }
            rect.set(l + gap, t, r - gap, b)
            canvas.drawRoundRect(rect, 8 * density, 8 * density, fill)
            when (code) {
                Codes.LETTERS -> {
                    textPaint.color = theme.text
                    textPaint.textSize = barH * 0.3f
                    textPaint.typeface = KeyFont.get(context, opsz = 16)
                    canvas.drawText("ABC", rect.centerX(), rect.centerY() - (textPaint.descent() + textPaint.ascent()) / 2, textPaint)
                }
                Codes.DELETE -> backspaceIcon.draw(canvas, rect.centerX(), rect.centerY(), rect.height() * 0.5f, theme.text)
            }
        }
    }

    // ---- touch ----

    private enum class Area { TABS, GRID, BAR }

    private var area = Area.GRID
    private var downY = 0f
    private var lastY = 0f
    private var dragging = false
    private var pressed: Pair<Int, Int>? = null
    private var barPressed = 0

    private val repeatDelete = object : Runnable {
        override fun run() {
            haptics.repeat()
            listener.onEmojiKey(Codes.DELETE)
            handler.postDelayed(this, 50)
        }
    }

    private fun emojiAt(x: Float, y: Float): Pair<Int, Int>? {
        val cy = y - tabH + offset
        for ((si, s) in sections.withIndex()) {
            val rel = cy - sectionTops[si] - headerH
            val rows = ceil(s.items.size / cols.toFloat()).toInt()
            if (rel < 0 || rel >= rows * cellH) continue
            val i = (rel / cellH).toInt() * cols + (x / cellW).toInt().coerceIn(0, cols - 1)
            return if (i < s.items.size) si to i else null
        }
        return null
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                area = when {
                    e.y < tabH -> Area.TABS
                    e.y > height - barH -> Area.BAR
                    else -> Area.GRID
                }
                downY = e.y
                lastY = e.y
                dragging = false
                scroller.forceFinished(true)
                velocity?.recycle()
                velocity = VelocityTracker.obtain().also { it.addMovement(e) }
                when (area) {
                    Area.GRID -> pressed = emojiAt(e.x, e.y)?.also { haptics.keyDown() }
                    Area.BAR -> {
                        barPressed = barKeys().firstOrNull { e.x >= it.second && e.x < it.third }?.first ?: 0
                        if (barPressed != 0) haptics.keyDown()
                        if (barPressed == Codes.DELETE) {
                            listener.onEmojiKey(Codes.DELETE)
                            handler.postDelayed(repeatDelete, 400)
                        }
                    }
                    Area.TABS -> {}
                }
            }
            MotionEvent.ACTION_MOVE -> {
                velocity?.addMovement(e)
                if (area == Area.GRID) {
                    if (!dragging && abs(e.y - downY) > slop) {
                        dragging = true
                        pressed = null
                    }
                    if (dragging) offset = (offset - (e.y - lastY)).coerceIn(0f, maxOffset())
                }
                lastY = e.y
            }
            MotionEvent.ACTION_UP -> {
                handler.removeCallbacks(repeatDelete)
                when (area) {
                    Area.GRID -> {
                        if (dragging) {
                            velocity?.computeCurrentVelocity(1000)
                            val vy = velocity?.yVelocity ?: 0f
                            scroller.fling(0, offset.toInt(), 0, (-vy).toInt(), 0, 0, 0, maxOffset().toInt())
                            postInvalidateOnAnimation()
                        } else {
                            pressed?.let { (si, i) ->
                                val emoji = sections[si].items[i]
                                listener.onEmoji(emoji)
                                addRecent(emoji)
                            }
                        }
                    }
                    Area.TABS -> {
                        if (sections.isNotEmpty()) {
                            val i = (e.x / (width.toFloat() / sections.size)).toInt().coerceIn(0, sections.size - 1)
                            haptics.keyDown()
                            offset = sectionTops[i].coerceIn(0f, maxOffset())
                        }
                    }
                    Area.BAR -> if (barPressed == Codes.LETTERS || barPressed == Codes.SPACE) listener.onEmojiKey(barPressed)
                }
                pressed = null
                barPressed = 0
                velocity?.recycle()
                velocity = null
            }
            MotionEvent.ACTION_CANCEL -> {
                handler.removeCallbacks(repeatDelete)
                pressed = null
                barPressed = 0
            }
        }
        invalidate()
        return true
    }

    override fun computeScroll() {
        if (scroller.computeScrollOffset()) {
            offset = scroller.currY.toFloat().coerceIn(0f, maxOffset())
            postInvalidateOnAnimation()
        }
    }
}

/** Emoji categories from assets/emoji.txt, without those the phone's font can't draw. */
object EmojiData {
    private var cached: List<Triple<String, String, List<String>>>? = null

    fun get(context: Context): List<Triple<String, String, List<String>>> {
        cached?.let { return it }
        val paint = Paint()
        val out = context.assets.open("emoji.txt").bufferedReader().readLines().mapNotNull { line ->
            val parts = line.split('\t')
            if (parts.size < 3) return@mapNotNull null
            val items = parts[2].split(' ').filter { it.isNotEmpty() && paint.hasGlyph(it) }
            if (items.isEmpty()) null else Triple(parts[0], parts[1], items)
        }
        cached = out
        return out
    }
}
