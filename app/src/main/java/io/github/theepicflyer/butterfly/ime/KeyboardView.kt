package io.github.theepicflyer.butterfly.ime

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.animation.PathInterpolator
import io.github.theepicflyer.butterfly.R
import io.github.theepicflyer.butterfly.decoder.KeyGeometry
import io.github.theepicflyer.butterfly.decoder.Stroke
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.roundToInt

/**
 * Draws the keys and tracks fingers.
 *
 * Letter touches are grouped into a "word session": it starts with the first finger down and
 * ends once every finger has been up for [graceMs]. If no finger slid, the touches were taps
 * and are reported live through [Listener.onTaps]. If any finger slid, the whole session is
 * one swiped word, reported through [Listener.onGesture] with every stroke (both thumbs).
 *
 * Holding a key still opens a row of extra characters (the hint in the key's corner first);
 * sliding picks one and lifting types it. Popups and key previews are drawn above the view's
 * top edge, over the suggestion strip, so the parent must not clip children.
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

        /** Long press on space or comma (comma waits [longPressMs]). */
        fun onKeyLongPress(code: Int)

        /** Space bar slid left/right by [steps] characters. */
        fun onCursorMove(steps: Int)

        /** A character picked from a long-press popup. */
        fun onText(text: String) {}

        /** Sliding left from delete: select this many words before the cursor (0 = none). */
        fun onDeleteSelect(words: Int) {}

        /** The finger sliding from delete lifted: delete what is selected. */
        fun onDeleteSelectEnd() {}
    }

    class Tap(val ch: Char, val ux: Float, val uy: Float, val downTime: Long)

    // ---- configuration ----
    var layoutMode = "auto"
    var halfFraction = 0.34f

    /** Space between each split half and the side of the screen. */
    var splitEdgeDp = 20f
    var keyHeightDp = 54f
    val haptics = Haptics(context)

    /** Where a moving swipe's feel goes ([SwipeFeel]); the motor, unless a test listens. */
    var feelOut: SwipeFeel.Out = object : SwipeFeel.Out {
        override fun key(speed: Float, t: Long) = haptics.swipeKey(speed, t)
        override fun corner(degrees: Float, t: Long) = haptics.swipeCorner(degrees, t)
        override fun turn(t: Long) = haptics.swipeTurn(t)
    }
    var trails = true
    var graceMs = 90L

    /** Hold time before a long-press popup opens. */
    var longPressMs = 350L

    /** Show a bubble with the character above a pressed key. */
    var keyPreview = true

    /** Show long-press characters in the corner of letter keys. */
    var symbolHints = true
        set(value) { if (field != value) { field = value; invalidate() } }

    var numberRow = false
        set(value) { if (field != value) { field = value; rebuild() } }

    /** Split letter rows step half a key per row; off, they line up. */
    var stagger = true
        set(value) { if (field != value) { field = value; rebuild() } }

    /** An apostrophe key after L on the split letters page. */
    var apostropheKey = false
        set(value) { if (field != value) { field = value; rebuild() } }

    /**
     * Draw the split halves' seam keys (Y H B on the left, T G V on the right,
     * [KeyGeometry.altX]). They type whether drawn or not.
     */
    var showSeamKeys = false
        set(value) { if (field != value) { field = value; rebuild() } }

    /** A dedicated emoji key on the letters page. Without it, comma shows that holding it opens emoji. */
    var emojiKey = false
        set(value) { if (field != value) { field = value; rebuild() } }

    /**
     * The letters page is one row of letters above the bottom row ([Layouts.ROW_FULL]). Switching
     * while the letters are on screen animates the keys into place ([startMorph]).
     */
    var compact = false
        set(value) {
            if (field != value) {
                val from = shownModel()
                field = value
                cancelSession()
                rebuild()
                morphFrom(from)
            }
        }

    /** Height of the one-row letter row, in regular rows. */
    var oneRowHeight = Layouts.ONE_ROW_HEIGHT
        set(value) { if (field != value) { field = value; rebuild() } }

    /**
     * One-row letters page: shift and delete sit in the suggestion bar above the keys, one at
     * each end, instead of next to ?123 and enter. The view draws them above its top; the bar
     * hands their touches over ([touchFromBar]) and keeps their room free ([barZones]).
     */
    var barKeys = false
        set(value) { if (field != value) { field = value; rebuild() } }

    /**
     * Every setting that shapes the keys or how they act, from [prefs]: the service's keyboard and
     * the settings screen's previews ([io.github.theepicflyer.butterfly.KeyboardPreview]) both
     * take them from here. Doesn't [rebuild].
     */
    fun applyPrefs(prefs: Prefs) {
        layoutMode = prefs.layoutMode
        halfFraction = prefs.splitWidth / 100f
        splitEdgeDp = prefs.splitEdge.toFloat()
        keyHeightDp = prefs.keyHeight.toFloat()
        haptics.strength = prefs.vibration
        haptics.swipeFeel = prefs.swipeFeel
        trails = prefs.trails
        graceMs = prefs.graceMs.toLong()
        longPressMs = prefs.longPressMs.toLong()
        keyPreview = prefs.keyPreview
        symbolHints = prefs.symbolHints
        numberRow = prefs.numberRow
        emojiKey = prefs.emojiKey
        stagger = prefs.splitStagger
        apostropheKey = prefs.apostropheKey
        showSeamKeys = prefs.showSeamKeys
        compact = prefs.oneRow
        oneRowHeight = prefs.oneRowHeight / 100f
        barKeys = prefs.oneRowBarKeys
    }

    /** Called after every layout pass (the bar follows the keys: [centerGap], [barZones]). */
    var onLayoutDone: (() -> Unit)? = null

    /** Shown on the space bar, e.g. "Incognito" in private fields. */
    var spaceLabel: String? = null
        set(value) { if (field != value) { field = value; invalidate() } }

    /** When false (password fields), sliding a finger never makes a swipe. */
    var gesturesEnabled = true

    /** The page shown. Setting it switches at once; [switchPage] animates. */
    var page = Page.LETTERS
        set(value) {
            if (field != value) {
                field = value
                morphAnim?.cancel()
                cancelSession()
                rebuild()
            }
        }

    /**
     * Shows [to], as when ?123 or ABC is tapped. With the letters in one row the keyboard
     * changes height on the way, so the keys move as when switching rows ([startMorph]).
     */
    fun switchPage(to: Page) {
        if (to == page) return
        val from = shownModel()
        page = to
        morphFrom(from)
    }

    /** 0 = off, 1 = one letter, 2 = caps lock. */
    var shiftState = 0
        set(value) { if (field != value) { field = value; invalidateAll() } } // shift may be in the bar
    var autoCaps = false
        set(value) { if (field != value) { field = value; invalidate() } }
    /** Drawable for the enter key: `key_enter`, or the field's action (`key_search`, `key_send`, ...). */
    var enterIcon = R.drawable.key_enter
        set(value) { if (field != value) { field = value; invalidate() } }

    var theme = KeyboardTheme.from(context)
        set(value) { field = value; invalidate() }

    private val density = resources.displayMetrics.density
    private var model: KeyboardModel? = null

    /** The layout on screen. The promo video (`PromoVideoTest`) draws its switches with [drawMorph]. */
    internal val placed: KeyboardModel? get() = model

    val geometry: KeyGeometry? get() = model?.takeIf { it.hasLetters }?.geometry
    val isSplit: Boolean get() = model?.split == true

    /** The letters are showing in one row. */
    val isOneRow: Boolean get() = model?.oneRow == true

    /**
     * Height of the letters page with all its rows, for [width]: the emoji panel uses it, so it
     * stays a usable size when the letters are in one row.
     */
    fun fullHeight(width: Int): Int =
        if (!compact && morphFrom == null) height else fullLetters(width).height.roundToInt()

    /**
     * How much shorter than the letters with all their rows the keys are now measured: the
     * one-row letters, a symbols page without the number row, or a switch on its way. The window
     * keeps that space above the keys, so switching rows or pages doesn't resize it.
     */
    fun spareHeight(): Int {
        if ((!compact && morphFrom == null) || measuredWidth == 0) return 0
        return (fullLetters(measuredWidth).height.roundToInt() - measuredHeight).coerceAtLeast(0)
    }

    private var fullCache: KeyboardModel? = null

    private fun fullLetters(width: Int): KeyboardModel =
        fullCache?.takeIf { it.width == width.toFloat() } ?: placeFor(width, Page.LETTERS, compact = false).also { fullCache = it }

    /** In split layouts, the empty middle between the halves (x from, x to); null otherwise. */
    val centerGap: Pair<Float, Float>?
        get() {
            val m = model?.takeIf { it.split } ?: return null
            val from = m.drawn.filter { it.spec.half == 0 }.maxOfOrNull { it.right } ?: return null
            val to = m.drawn.filter { it.spec.half == 1 }.minOfOrNull { it.left } ?: return null
            return from to to
        }

    /** Where the keys in the suggestion bar are (x from, x to), so the bar keeps that room free. */
    fun barZones(): List<Pair<Float, Float>> = model?.barKeys?.map { it.left to it.right } ?: emptyList()

    /** The placed key with this code, if shown (for tests). */
    fun keyFor(code: Int): PlacedKey? = model?.keys?.firstOrNull { it.code == code }

    /** The key with [code] on [half] (0 left, 1 right), e.g. one of the two split spaces. */
    fun keyFor(code: Int, half: Int): PlacedKey? =
        model?.keys?.firstOrNull { it.code == code && it.spec.half == half } ?: keyFor(code)

    /** The seam key for [code] ([KeyboardModel.seamKeys]), drawn or not. */
    fun seamKeyFor(code: Int): PlacedKey? = model?.seamKeys?.firstOrNull { it.code == code }

    fun rebuild() {
        model = null
        fullCache = null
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
        // Folding or unfolding mid-animation: just show the new layout.
        morphFrom?.let { if (it.width != width.toFloat() || it.split != split) morphAnim?.cancel() }
        model?.let { if (it.width == width.toFloat() && it.split == split && it.page == page && it.compact == compact) return it }
        val m = placeFor(width, page, compact)
        model = m
        return m
    }

    private fun placeFor(width: Int, page: Page, compact: Boolean) = KeyboardModel.place(
        page, splitFor(width), width.toFloat(),
        letterRowH = keyHeightDp * density,
        halfFraction = halfFraction,
        edgePad = (if (splitFor(width)) splitEdgeDp else 3f) * density,
        topPad = 4 * density,
        bottomPad = 4 * density,
        numberRow = numberRow,
        emojiKey = emojiKey,
        stagger = stagger,
        compact = compact,
        apostrophe = apostropheKey,
        oneRowHeight = oneRowHeight,
        oneRowEdge = if (splitFor(width)) Layouts.ONE_ROW_EDGE_DP * density else 0f,
        barKeys = barKeys,
        barH = SuggestionStrip.HEIGHT_DP * density,
        barInset = SuggestionStrip.iconWidth(SuggestionStrip.HEIGHT_DP * density),
        seamShown = showSeamKeys,
    )

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = MeasureSpec.getSize(widthMeasureSpec)
        val m = modelFor(width)
        val h = morphFrom?.let { it.height + (m.height - it.height) * morphT } ?: m.height
        setMeasuredDimension(width, h.roundToInt())
    }

    // ---- switching between one row and all rows ----

    /** While the letters switch between one row and all rows: the layout being left. */
    private var morphFrom: KeyboardModel? = null

    /** How far the switch is, eased: 0 shows [morphFrom], 1 the new layout. */
    private var morphT = 1f
    private var morphAnim: ValueAnimator? = null

    /** The keys are moving between one row and all rows, or between pages of different heights. */
    val isSwitching: Boolean get() = morphFrom != null

    /** The layout on screen, or null when the keyboard isn't showing (then nothing animates). */
    private fun shownModel(): KeyboardModel? =
        if (isAttachedToWindow && windowVisibility == VISIBLE && width > 0) model ?: placeFor(width, page, compact) else null

    /**
     * After a change of rows or page: animates from [from] (the layout that was on screen) to the
     * new one if the letters went into or out of one row, which changes the keyboard's height.
     * Other changes (between pages of the same size) are instant.
     */
    private fun morphFrom(from: KeyboardModel?) {
        val to = if (from != null) modelFor(width) else null
        if (from != null && to != null && from.oneRow != to.oneRow) startMorph(from) else morphAnim?.cancel()
    }

    /**
     * Animates from [from] to the current layout: the view's height and every key's place and
     * size move together; letters lose or gain their key caps on the way, and keys found on one
     * layout only fade. Both layouts keep their bottom rows at the bottom, and the bottom row is
     * the same on both, so it stays still.
     */
    private fun startMorph(from: KeyboardModel) {
        morphAnim?.cancel()
        morphFrom = from
        morphT = 0f
        morphAnim = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = MORPH_MS
            interpolator = PathInterpolator(0.2f, 0f, 0f, 1f)
            addUpdateListener {
                morphT = it.animatedValue as Float
                requestLayout()
                invalidate()
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    if (morphAnim === animation) endMorph()
                }
            })
            start()
        }
    }

    private fun endMorph() {
        morphAnim = null
        if (morphFrom == null) return
        morphFrom = null
        morphT = 1f
        requestLayout()
        invalidate()
    }

    /** A touch ended a switch early, and the view hasn't been laid out at its new height yet. */
    private var settling = false

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.onLayout(changed, left, top, right, bottom)
        if (morphFrom == null) settling = false
        onLayoutDone?.invoke()
    }

    override fun onDetachedFromWindow() {
        morphAnim?.cancel()
        super.onDetachedFromWindow()
    }

    // ---- touch tracking ----

    private inner class Ptr(val id: Int, val key: PlacedKey, val downTime: Long, val x0: Float, val y0: Float) {
        val xs = ArrayList<Float>()
        val ys = ArrayList<Float>()
        val ts = ArrayList<Long>()
        val isLetter = key.spec.isLetter
        val feel = if (isLetter) SwipeFeel(feelOut) else null
        var slid = false
        var done = false
        var cancelled = false
        var cursorMode = false
        var cursorAnchor = x0
        var longFired = false
        var deleteMode = false
        var deleteWords = 0
        var deleteFired = false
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

    /** An open long-press popup. Row 0 is nearest the key. */
    private class Popup(
        val ptr: Ptr,
        val items: List<String>,
        val left: Float,
        val bottom: Float,
        val cellW: Float,
        val cellH: Float,
        val perRow: Int,
        val x0: Float,
        val y0: Float,
    ) {
        var selected = 0
        var moved = false
        val rows: Int get() = (items.size + perRow - 1) / perRow
    }

    private var popup: Popup? = null

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        dispatch(event, null)
        return true
    }

    /**
     * Touches on the keys in the suggestion bar ([barKeys]), passed on by the bar: [dy] is the
     * bar's top minus this view's top. A cancel there drops only those fingers.
     */
    fun touchFromBar(event: MotionEvent, dy: Float) {
        if (event.actionMasked == MotionEvent.ACTION_CANCEL) {
            for (i in 0 until event.pointerCount) pointers.remove(event.getPointerId(i))
            invalidateAll()
            return
        }
        dispatch(event, dy)
    }

    /** Handles a touch on the view, or with [barDy] on the suggestion bar (see [touchFromBar]). */
    private fun dispatch(event: MotionEvent, barDy: Float?) {
        if (morphFrom != null) {
            // A finger landing while the keys move (a fifth of a second after a switch) ends the
            // move at once and goes to the new layout, so a quick ?123 then 5 isn't lost.
            val a = event.actionMasked
            if (a != MotionEvent.ACTION_DOWN && a != MotionEvent.ACTION_POINTER_DOWN) return
            morphAnim?.end()
            settling = true
        }
        // Until the next layout pass the view still has its height from mid-switch. Keys are
        // drawn from its bottom (which stays put on screen), so measure touches from there. The
        // bar's keys hang from the view's top, which is where the bar is.
        val dy = barDy ?: if (settling) ((model?.height?.roundToInt() ?: height) - height).toFloat() else 0f
        val e = if (dy == 0f) event else MotionEvent.obtain(event).apply { offsetLocation(0f, dy) }
        try {
            handleTouch(e)
        } finally {
            if (e !== event) e.recycle()
        }
        invalidateAll()
    }

    private fun handleTouch(e: MotionEvent) {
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
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP -> {
                val i = e.actionIndex
                up(e.getPointerId(i), e.getX(i), e.getY(i), e.eventTime)
            }
            MotionEvent.ACTION_CANCEL -> cancelSession()
        }
    }

    /** Redraws this view and the strip area above it, where popups and previews are drawn. */
    private fun invalidateAll() {
        invalidate()
        (parent as? View)?.invalidate()
    }

    private fun down(id: Int, x: Float, y: Float, t: Long) {
        val m = model ?: return
        val key = m.keyAt(x, y) ?: return
        if (popup != null) return // one finger at a time while choosing from a popup
        val p = Ptr(id, key, t, x, y)
        p.add(x, y, t)
        pointers[id] = p
        haptics.keyDown(t)
        p.feel?.move(x, y, t, m, live = false)
        if (p.isLetter) {
            handler.removeCallbacks(finalizeRunnable)
            val s = session ?: Session().also { session = it }
            s.strokes.add(p)
            if (key.spec.popup.isNotEmpty()) handler.postDelayed(LongPressPopup(p), longPressMs)
        } else {
            when (key.code) {
                // Delete waits for the release (or the hold to repeat), so sliding left and back
                // deletes nothing.
                Codes.DELETE -> handler.postDelayed(RepeatDelete(p), 400)
                Codes.SHIFT -> listener.onKey(Codes.SHIFT)
                Codes.SPACE -> handler.postDelayed(LongPress(p), 450)
                // On a number pad comma is only a comma: holding it doesn't open emoji.
                ','.code -> if (!m.page.isPad) handler.postDelayed(LongPress(p), longPressMs)
                else -> if (key.spec.popup.isNotEmpty()) handler.postDelayed(LongPressPopup(p), longPressMs)
            }
        }
    }

    private fun move(id: Int, x: Float, y: Float, t: Long) {
        val p = pointers[id] ?: return
        if (p.ts.isNotEmpty() && t < p.ts[p.ts.size - 1]) return
        p.add(x, y, t)
        val m = model ?: return
        popup?.let { if (it.ptr === p) { choose(it, x, y); return } }
        val d = hypot(x - p.x0, y - p.y0)
        if (p.isLetter) {
            // On one row only sliding along it counts; the decoder ignores up and down anyway.
            val slide = if (m.oneRow) abs(x - p.x0) else d
            if (!p.slid && gesturesEnabled && slide > m.keyW * TAP_SLOP) {
                p.slid = true
                session?.swiped = true
            }
            p.feel?.move(x, y, t, m, live = p.slid)
        } else if (p.key.code == Codes.SPACE) {
            if (!p.cursorMode && abs(x - p.x0) > SLIDE_START_DP * density) {
                p.cursorMode = true
                p.cursorAnchor = x
            }
            if (p.cursorMode) {
                val step = CURSOR_STEP_DP * density
                val n = ((x - p.cursorAnchor) / step).toInt()
                if (n != 0) {
                    haptics.repeat()
                    listener.onCursorMove(n)
                    p.cursorAnchor += n * step
                }
            }
        } else if (p.key.code == Codes.DELETE) {
            if (swipeFromDelete(p, m, x, y, t)) return
            val dx = x - p.x0
            if (!p.deleteMode && session == null && dx < -SLIDE_START_DP * density) p.deleteMode = true
            if (p.deleteMode) {
                val n = floor(-dx / (DELETE_STEP_DP * density)).toInt().coerceAtLeast(0)
                if (n != p.deleteWords) {
                    p.deleteWords = n
                    haptics.repeat()
                    listener.onDeleteSelect(n)
                }
            }
        } else if (d > m.keyW * 1.2f) {
            p.cancelled = true
        }
    }

    /**
     * A thumb that lands on delete and heads up into the letters was starting a word on the
     * letter beside it (M, L): from then on it is a swipe that began where it landed. Not once
     * delete has started repeating; a slide to delete words that was under way is undone.
     */
    private fun swipeFromDelete(p: Ptr, m: KeyboardModel, x: Float, y: Float, t: Long): Boolean {
        if (!gesturesEnabled || !m.hasLetters || p.deleteFired || p.cancelled) return false
        // Past the middle of the row above, on a letter.
        if (y > p.key.top - m.keyH * 0.5f || m.keyAt(x, y)?.spec?.isLetter != true) return false
        val letter = m.keys.filter { it.spec.isLetter && !it.spec.inBar }.minByOrNull { hypot(it.cx - p.x0, it.cy - p.y0) } ?: return false
        if (p.deleteMode) {
            if (p.deleteWords != 0) listener.onDeleteSelect(0)
            listener.onDeleteSelectEnd()
        }
        val q = Ptr(p.id, letter, p.downTime, p.x0, p.y0)
        for (i in p.xs.indices) q.add(p.xs[i], p.ys[i], p.ts[i])
        q.slid = true
        pointers[p.id] = q
        handler.removeCallbacks(finalizeRunnable)
        val s = session ?: Session().also { session = it }
        s.strokes.add(q)
        s.swiped = true
        q.feel?.move(p.x0, p.y0, p.downTime, m, live = false)
        q.feel?.move(x, y, t, m, live = true)
        invalidate()
        return true
    }

    private fun up(id: Int, x: Float, y: Float, t: Long) {
        val p = pointers.remove(id) ?: return
        if (p.ts.isEmpty() || t >= p.ts[p.ts.size - 1]) p.add(x, y, t)
        p.done = true
        popup?.let {
            if (it.ptr === p) {
                popup = null
                listener.onText(it.items[it.selected])
                return
            }
        }
        if (p.deleteMode) {
            listener.onDeleteSelectEnd()
            return
        }
        if (p.isLetter) {
            val s = session
            if (s != null && s.strokes.all { it.done }) {
                // Show taps once no thumb is down, so a thumb resting mid-swipe doesn't flash letters.
                if (!s.swiped) listener.onTaps(tapsOf(s), sessionDone = false)
                handler.postDelayed(finalizeRunnable, graceMs)
            }
        } else if (!p.cancelled && !p.longFired && !p.cursorMode) {
            when (p.key.code) {
                Codes.DELETE -> if (!p.deleteFired) fire(Codes.DELETE)
                Codes.SHIFT -> {}
                else -> fire(p.key.code)
            }
        }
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
        popup = null
        if (s != null && !s.swiped) listener.onTaps(tapsOf(s), sessionDone = true)
        invalidateAll()
    }

    private inner class RepeatDelete(val p: Ptr) : Runnable {
        override fun run() {
            if (pointers[p.id] !== p || p.cancelled || p.deleteMode) return
            haptics.repeat()
            p.deleteFired = true
            fire(Codes.DELETE)
            handler.postDelayed(this, 50)
        }
    }

    private inner class LongPress(val p: Ptr) : Runnable {
        override fun run() {
            if (pointers[p.id] !== p || p.cursorMode || p.cancelled) return
            p.longFired = true
            haptics.longPress()
            listener.onKeyLongPress(p.key.code)
        }
    }

    /** Opens the long-press popup for a finger held still on a key. */
    private inner class LongPressPopup(val p: Ptr) : Runnable {
        override fun run() {
            if (pointers[p.id] !== p || p.slid || p.cancelled || p.done || popup != null) return
            val m = model ?: return
            // With symbol hints off, a held letter offers only its accents (as in Gboard).
            val base = if (p.isLetter && !symbolHints) p.key.spec.popup.drop(1) else p.key.spec.popup
            if (base.isEmpty()) return
            if (p.isLetter) {
                // Not while the other thumb is down: a resting thumb is part of a swipe.
                val s = session ?: return
                if (pointers.size != 1 || s.swiped) return
                // Nor if another finger touched while this one was down (a two-thumb word).
                if (s.strokes.any { it !== p && it.ts.last() >= p.downTime }) return
                s.strokes.remove(p)
                handler.removeCallbacks(finalizeRunnable)
                finalizeSession() // earlier taps of this word, if any
            } else if (session != null) {
                return
            }
            val upper = shiftState != 0 || autoCaps // after earlier taps were applied
            val items = base.map { c ->
                if (upper && p.isLetter) c.uppercase().takeIf { it.length == c.length } ?: c else c
            }
            val k = p.key
            val cellW = minOf(m.keyW, 64 * density)
            val cellH = m.keyH * 0.85f
            val perRow = minOf(items.size, 8)
            val w = perRow * cellW
            // The preselected character over the key, if the popup fits that way. Letters with
            // symbol hints off dropped their first item, so their first is 0 either way.
            val first = if (base === p.key.spec.popup) p.key.spec.popupFirst.coerceIn(0, items.size - 1) else 0
            val left = (k.cx - cellW * (first % perRow + 0.5f))
                .coerceIn(2 * density, maxOf(2 * density, width - w - 2 * density))
            p.longFired = true
            popup = Popup(p, items, left, k.top + m.keyH * 0.15f, cellW, cellH, perRow, p.lastX, p.lastY)
                .also { it.selected = first }
            haptics.longPress()
            invalidateAll()
        }
    }

    private fun choose(pp: Popup, x: Float, y: Float) {
        val m = model ?: return
        if (!pp.moved && hypot(x - pp.x0, y - pp.y0) < m.keyW * 0.15f) return
        pp.moved = true
        val col = floor((x - pp.left) / pp.cellW).toInt().coerceIn(0, pp.perRow - 1)
        val row = floor((pp.bottom - y) / pp.cellH).toInt().coerceIn(0, pp.rows - 1)
        val i = minOf(row * pp.perRow + col, pp.items.size - 1)
        if (i != pp.selected) pp.selected = i
    }

    // ---- drawing ----

    private val keyPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }
    private val hintPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.RIGHT }
    private val bubblePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val trailPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val rect = RectF()
    private val path = Path()
    private val keyFont = KeyFont.get(context)
    private val smallFont = KeyFont.get(context, opsz = 16) // ?123, ABC
    private val spaceFont = KeyFont.get(context, 500, 14)
    private val hintFont = KeyFont.get(context, opsz = 12)
    private val bubbleFont = KeyFont.get(context, opsz = 28)
    private val icons = HashMap<Int, KeyIcon>()

    private fun icon(resId: Int) = icons.getOrPut(resId) { KeyIcon(context, resId) }

    override fun onDraw(canvas: Canvas) {
        val m = model ?: return
        // Only this view's own area: the parent doesn't clip children (for popups), so
        // drawColor would paint over the suggestion strip above.
        keyPaint.color = theme.background
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), keyPaint)
        val upper = shiftState != 0 || autoCaps
        val pressed = HashSet<PlacedKey>()
        for (p in pointers.values) {
            if (p.isLetter && !p.longFired) m.keyAt(p.lastX, p.lastY)?.let { if (!p.slid) pressed.add(it) } else pressed.add(p.key)
        }
        morphFrom?.let {
            drawMorph(canvas, it, m, morphT, upper)
            return
        }
        if (m.oneRow) drawRowBackdrop(canvas, m)
        for (k in m.drawn) {
            val strip = m.stripOf(k)
            if (strip != null) drawRowLetter(canvas, m, k, strip, k in pressed, upper) else drawKey(canvas, m, k, k in pressed, upper)
        }
        if (trails) drawTrails(canvas, m)
        drawPreviews(canvas, m, upper)
        popup?.let { drawPopup(canvas, it, m) }
    }

    private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG)

    /** A key with its cap: everything but one-row letters. */
    private fun drawKey(canvas: Canvas, m: KeyboardModel, k: PlacedKey, pressed: Boolean, upper: Boolean) {
        val gap = 3 * density
        val radius = 8 * density
        val code = k.code
        val isFn = code == Codes.SHIFT || code == Codes.DELETE || code == Codes.SYMBOLS ||
            code == Codes.LETTERS || code == Codes.SYMBOLS2 || code == Codes.EMOJI ||
            m.page.isPad && code !in '0'.code..'9'.code // the digits stand out
        val isEnter = code == Codes.ENTER
        val shiftLit = code == Codes.SHIFT && shiftState != 0
        keyPaint.color = when {
            pressed -> theme.keyPressed
            isEnter || shiftLit -> theme.accent
            isFn -> theme.keyFunction
            else -> theme.key
        }
        rect.set(k.left + gap, k.top + gap, k.right - gap, k.bottom - gap)
        canvas.drawRoundRect(rect, radius, radius, keyPaint)

        val fg = if (isEnter || shiftLit) theme.onAccent else theme.text
        val iconId = when (code) {
            Codes.EMOJI -> R.drawable.key_emoji
            Codes.SHIFT -> when (shiftState) {
                0 -> R.drawable.key_shift_off
                1 -> R.drawable.key_shift
                else -> R.drawable.key_shift_lock
            }
            Codes.DELETE -> R.drawable.key_backspace
            Codes.ENTER -> enterIcon
            else -> 0
        }
        if (iconId != 0) {
            // Narrow (one-row shift and delete beside ?123 and enter) or short (in the bar) keys
            // get a smaller icon.
            val size = minOf(m.keyH * if (code == Codes.SHIFT) 0.52f else 0.48f, rect.width() * 0.8f, rect.height() * 0.72f)
            icon(iconId).draw(canvas, rect.centerX(), rect.centerY(), size, fg)
            return
        }
        if (code == Codes.SPACE && m.page.isPad && spaceLabel == null) {
            // A pad's space is one key among many, so it is marked.
            val w = m.keyH * 0.16f
            val h = m.keyH * 0.07f
            linePaint.color = fg
            linePaint.strokeWidth = 2 * density
            val x = rect.centerX()
            val y = rect.centerY() + h
            canvas.drawLine(x - w, y, x + w, y, linePaint)
            canvas.drawLine(x - w, y + density, x - w, y - h, linePaint)
            canvas.drawLine(x + w, y + density, x + w, y - h, linePaint)
            return
        }
        val label: String
        when (code) {
            Codes.SPACE -> {
                label = spaceLabel ?: ""
                textPaint.textSize = m.keyH * 0.26f
                textPaint.typeface = spaceFont
            }
            Codes.SYMBOLS, Codes.LETTERS, Codes.SYMBOLS2 -> {
                label = k.spec.label
                textPaint.textSize = m.keyH * 0.28f
                textPaint.typeface = smallFont
            }
            else -> {
                label = if (k.spec.isLetter && upper) k.spec.label.uppercase() else k.spec.label
                textPaint.textSize = m.keyH * 0.40f
                textPaint.typeface = keyFont
            }
        }
        if (label.isNotEmpty()) {
            val room = rect.width() - 6 * density // ?123 beside shift on one row is narrow
            val w = textPaint.measureText(label)
            if (w > room && room > 0) textPaint.textSize *= room / w
            textPaint.color = if (code == Codes.SPACE) theme.textDim else fg
            val ty = rect.centerY() - (textPaint.descent() + textPaint.ascent()) / 2
            canvas.drawText(label, rect.centerX(), ty, textPaint)
        }
        val hint = k.spec.hint
        // The comma's emoji face always shows: it is the only way to emoji without the emoji key.
        if (hint == Layouts.EMOJI_HINT) {
            val s = m.keyH * 0.26f
            icon(R.drawable.key_emoji).draw(canvas, rect.right - 4 * density - s / 2, rect.top + 3 * density + s / 2, s, theme.textDim)
        } else if (hint != null && symbolHints) {
            hintPaint.color = theme.textDim
            hintPaint.textSize = m.keyH * 0.2f
            hintPaint.typeface = hintFont
            canvas.drawText(hint, rect.right - 5 * density, rect.top + hintPaint.textSize + 2 * density, hintPaint)
        }
    }

    /**
     * One frame of a switch, [t] of the way from [from] to [to]: between one row and all rows, or
     * between one-row letters and a symbols page. Keys found on both layouts ([morphCode]) are
     * drawn between their two places; a letter between a cap and the one-row strip loses or gains
     * its cap. Keys on one layout only fade out or in, held to the bottom like the rest.
     * Positions are interpolated from the top while the height is too, which keeps the bottom row
     * in place.
     */
    internal fun drawMorph(canvas: Canvas, from: KeyboardModel, to: KeyboardModel, t: Float, upper: Boolean) {
        fun mix(a: Float, b: Float) = a + (b - a) * t
        val h = from.height + (to.height - from.height) * t
        // Nothing over the suggestion bar, except keys that are in it on either layout.
        val top = minOf(0f, from.barKeys.minOfOrNull { it.top } ?: 0f, to.barKeys.minOfOrNull { it.top } ?: 0f)
        canvas.save()
        canvas.clipRect(0f, top, width.toFloat(), height.toFloat())
        drawMorphRules(canvas, from, to, 1 - t, h)
        drawMorphRules(canvas, to, from, t, h)
        val pending = to.drawn.toMutableList()
        val gone = ArrayList<PlacedKey>()
        val pairs = ArrayList<Pair<PlacedKey, PlacedKey>>()
        for (f in from.drawn) {
            val id = morphCode(from, f)
            val r = pending.firstOrNull { morphCode(to, it) == id && it.spec.half == f.spec.half }
            if (r == null) gone.add(f) else pairs.add(f to r).also { pending.remove(r) }
        }
        // Keys on the way out go under the ones that stay (?123 grows over the fading shift).
        drawFaded(canvas, from, gone, 1 - t, h, upper)
        for ((f, r) in pairs) {
            val fromStrip = from.stripOf(f)
            val toStrip = to.stripOf(r)
            when {
                toStrip != null && fromStrip == null -> drawMorphLetter(canvas, from, f, r, toStrip, t, upper)
                fromStrip != null && toStrip == null -> drawMorphLetter(canvas, to, r, f, fromStrip, 1 - t, upper)
                else -> {
                    // ?123 becomes ABC halfway.
                    val spec = if (t < 0.5f) f.spec else r.spec
                    val k = PlacedKey(spec, mix(f.left, r.left), mix(f.top, r.top), mix(f.right, r.right), mix(f.bottom, r.bottom))
                    drawKey(canvas, to, k, false, upper)
                }
            }
        }
        drawFaded(canvas, to, pending, t, h, upper)
        canvas.restore()
    }

    /** What a key is during a switch: its code, except that ?123 on the letters page and ABC are one key. */
    private fun morphCode(m: KeyboardModel, k: PlacedKey): Int =
        if (k.code == Codes.LETTERS || k.code == Codes.SYMBOLS && m.page == Page.LETTERS) PAGE_KEY else k.code

    /**
     * The rules around [m]'s one-row strip during a switch, [alpha] of the way to [m]. Switching
     * rows, the top one moves down from the top of the letter rows on [other] as they fade in;
     * switching pages, they fade with the letters.
     */
    private fun drawMorphRules(canvas: Canvas, m: KeyboardModel, other: KeyboardModel, alpha: Float, h: Float) {
        if (!m.oneRow) return
        fun mix(a: Float, b: Float) = a + (b - a) * alpha
        val gap = 3 * density
        linePaint.color = theme.divider
        linePaint.alpha = (linePaint.alpha * alpha).roundToInt()
        linePaint.strokeWidth = density
        val dy = h - m.height
        for (strip in m.strips) {
            val letters = other.keys.filter { it.spec.isLetter && it.spec.half == strip.spec.half }
            val top = if (letters.isEmpty()) strip.top + dy else mix(letters.minOf { it.top }, strip.top)
            val bottom = if (letters.isEmpty()) strip.bottom + dy else mix(letters.maxOf { it.bottom }, strip.bottom)
            canvas.drawLine(strip.left + gap, top + gap, strip.right - gap, top + gap, linePaint)
            canvas.drawLine(strip.left + gap, bottom - gap, strip.right - gap, bottom - gap, linePaint)
        }
    }

    /**
     * [keys] of [m] at [alpha] (one layer for all of them), held to the bottom of a view [h]
     * tall; keys in the suggestion bar stay where they are.
     */
    private fun drawFaded(canvas: Canvas, m: KeyboardModel, keys: List<PlacedKey>, alpha: Float, h: Float, upper: Boolean) {
        val a = (alpha * 255).roundToInt()
        if (keys.isEmpty() || a <= 0) return
        canvas.saveLayerAlpha(0f, minOf(0f, keys.minOf { it.top }), width.toFloat(), height.toFloat(), a)
        for (k in keys) {
            canvas.save()
            if (!k.spec.inBar) {
                canvas.clipRect(0f, 0f, width.toFloat(), height.toFloat())
                canvas.translate(0f, h - m.height)
            }
            val strip = m.stripOf(k)
            if (strip != null) drawRowLetter(canvas, m, k, strip, false, upper) else drawKey(canvas, m, k, false, upper)
            canvas.restore()
        }
        canvas.restore()
    }

    /**
     * A letter on its way between a key cap ([f], on [full]) and its place in the one-row strip
     * ([r]): the cap shrinks around the letter and fades, the letter moves and resizes, and the
     * corner hint fades with the cap. [p] is how far toward one row.
     */
    private fun drawMorphLetter(canvas: Canvas, full: KeyboardModel, f: PlacedKey, r: PlacedKey, strip: PlacedKey, p: Float, upper: Boolean) {
        fun mix(a: Float, b: Float) = a + (b - a) * p
        val gap = 3 * density
        val top = strip.top + gap
        val bottom = strip.bottom - gap
        val rowSize = minOf(full.keyH * 0.40f, (r.right - r.left) * if (upper) 0.75f else 0.85f)
        val rowCy = (top + bottom) / 2 + (Layouts.qwertyRow(r.spec.label[0]) - 1) * (bottom - top) * ROW_STAGGER
        val capH = rowSize * 0.6f
        val inset = 1.5f * density
        rect.set(
            mix(f.left + gap, r.left + inset), mix(f.top + gap, rowCy - capH),
            mix(f.right - gap, r.right - inset), mix(f.bottom - gap, rowCy + capH),
        )
        val fade = ((1 - p) * 255).roundToInt()
        keyPaint.color = theme.key
        keyPaint.alpha = keyPaint.alpha * fade / 255
        val radius = mix(8 * density, 6 * density)
        canvas.drawRoundRect(rect, radius, radius, keyPaint)
        val hint = f.spec.hint
        if (hint != null && symbolHints) {
            hintPaint.color = theme.textDim
            hintPaint.alpha = hintPaint.alpha * fade / 255
            hintPaint.textSize = full.keyH * 0.2f
            hintPaint.typeface = hintFont
            canvas.drawText(hint, rect.right - 5 * density, rect.top + hintPaint.textSize + 2 * density, hintPaint)
        }
        val label = if (upper) r.spec.label.uppercase() else r.spec.label
        textPaint.textSize = mix(full.keyH * 0.40f, rowSize)
        textPaint.typeface = keyFont
        textPaint.color = theme.text
        val cy = mix(f.cy, rowCy)
        canvas.drawText(label, mix(f.cx, r.cx), cy - (textPaint.descent() + textPaint.ascent()) / 2, textPaint)
    }

    /**
     * One-row letters sit on the keyboard's background, no key caps. Thin rules above and below
     * each half's strip set the row apart from the suggestions and the keys.
     */
    private fun drawRowBackdrop(canvas: Canvas, m: KeyboardModel) {
        val gap = 3 * density
        linePaint.color = theme.divider
        linePaint.strokeWidth = density
        for (strip in m.strips) {
            canvas.drawLine(strip.left + gap, strip.top + gap, strip.right - gap, strip.top + gap, linePaint)
            canvas.drawLine(strip.left + gap, strip.bottom - gap, strip.right - gap, strip.bottom - gap, linePaint)
        }
    }

    /** A one-row letter, drawn on the background; the pressed one gets a highlight. */
    private fun drawRowLetter(canvas: Canvas, m: KeyboardModel, k: PlacedKey, strip: PlacedKey, pressed: Boolean, upper: Boolean) {
        val gap = 3 * density
        val top = strip.top + gap
        val bottom = strip.bottom - gap
        if (pressed) {
            val inset = 1.5f * density
            keyPaint.color = theme.keyPressed
            rect.set(maxOf(k.left + inset, strip.left + gap), top, minOf(k.right - inset, strip.right - gap), bottom)
            canvas.drawRoundRect(rect, 6 * density, 6 * density, keyPaint)
        }
        val slotW = k.right - k.left
        val label = if (upper) k.spec.label.uppercase() else k.spec.label
        textPaint.textSize = minOf(m.keyH * 0.40f, slotW * if (upper) 0.75f else 0.85f)
        textPaint.typeface = keyFont
        textPaint.color = theme.text
        // Staggered a little by the letter's row on the full layout, so a group reads as a column.
        val lift = (Layouts.qwertyRow(k.spec.label[0]) - 1) * (bottom - top) * ROW_STAGGER
        canvas.drawText(label, k.cx, (top + bottom) / 2 + lift - (textPaint.descent() + textPaint.ascent()) / 2, textPaint)
    }

    /** A bubble with the character above each key being tapped. */
    private fun drawPreviews(canvas: Canvas, m: KeyboardModel, upper: Boolean) {
        if (!keyPreview || session?.swiped == true) return
        for (p in pointers.values) {
            if (p.slid || p.longFired || p.cancelled || !p.key.spec.isChar) continue
            val k = p.key
            val w = minOf(m.keyW * 1.15f, 72 * density)
            val bottom = k.top + m.keyH * 0.35f
            val top = bottom - m.keyH * 0.95f
            val left = (k.cx - w / 2).coerceIn(0f, width - w)
            bubble(canvas, left, top, left + w, bottom, theme.key)
            val label = if (p.isLetter && upper) k.spec.label.uppercase() else k.spec.label
            textPaint.color = theme.text
            textPaint.textSize = m.keyH * 0.5f
            textPaint.typeface = bubbleFont
            canvas.drawText(label, left + w / 2, (top + bottom) / 2 - (textPaint.descent() + textPaint.ascent()) / 2, textPaint)
        }
    }

    private fun drawPopup(canvas: Canvas, pp: Popup, m: KeyboardModel) {
        val top = pp.bottom - pp.rows * pp.cellH
        bubble(canvas, pp.left, top, pp.left + pp.perRow * pp.cellW, pp.bottom, theme.key)
        val pad = 3 * density
        for ((i, item) in pp.items.withIndex()) {
            val col = i % pp.perRow
            val row = i / pp.perRow
            val l = pp.left + col * pp.cellW
            val b = pp.bottom - row * pp.cellH
            if (i == pp.selected) {
                keyPaint.color = theme.accent
                rect.set(l + pad, b - pp.cellH + pad, l + pp.cellW - pad, b - pad)
                canvas.drawRoundRect(rect, 8 * density, 8 * density, keyPaint)
            }
            textPaint.color = if (i == pp.selected) theme.onAccent else theme.text
            textPaint.textSize = m.keyH * 0.38f
            textPaint.typeface = keyFont
            val cy = b - pp.cellH / 2
            canvas.drawText(item, l + pp.cellW / 2, cy - (textPaint.descent() + textPaint.ascent()) / 2, textPaint)
        }
    }

    private fun bubble(canvas: Canvas, l: Float, t: Float, r: Float, b: Float, color: Int) {
        bubblePaint.color = color
        bubblePaint.setShadowLayer(6 * density, 0f, 2 * density, 0x55000000)
        rect.set(l, t, r, b)
        canvas.drawRoundRect(rect, 12 * density, 12 * density, bubblePaint)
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
        /** Length of the switch between one row and all rows (and between one-row letters and symbols). */
        const val MORPH_MS = 220L

        /** [morphCode] of ?123 on the letters page and ABC. */
        private const val PAGE_KEY = Int.MIN_VALUE
        /** Key widths a finger must slide before a touch counts as a swipe. */
        const val TAP_SLOP = 0.45f
        const val FADE_MS = 260L
        /**
         * Slides on space and backspace are measured in dp, not key widths, so they feel
         * the same folded (keys ≈ 40 dp) and split (keys ≈ 54 dp).
         */
        const val SLIDE_START_DP = 24f
        const val CURSOR_STEP_DP = 16f
        const val DELETE_STEP_DP = 48f
        /** One-row letters: how far a top- or bottom-row letter is moved off the middle, in strip heights. */
        const val ROW_STAGGER = 0.2f
    }
}
