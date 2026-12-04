package io.github.theepicflyer.butterfly

import android.content.Context
import android.graphics.Canvas
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.theepicflyer.butterfly.decoder.KeyGeometry
import io.github.theepicflyer.butterfly.ime.KeyboardView
import io.github.theepicflyer.butterfly.ime.Prefs
import io.github.theepicflyer.butterfly.ime.SuggestionStrip
import kotlinx.coroutines.launch
import kotlin.math.roundToInt
import io.github.theepicflyer.butterfly.decoder.Stroke as SwipeStroke

/** One page of the intro: a scripted two-thumb word and one line under it. */
internal class IntroPage(val title: String, val body: String, val script: IntroScript)

/**
 * A word typed by two scripted thumbs. Each thumb is down from [Thumb.down] to [Thumb.up] (ms
 * into the loop) and is on [Thumb.path]'s letters at the given times, gliding between them.
 */
internal class IntroScript(val word: String, val alternatives: List<String>, val thumbs: List<Thumb>) {
    class Thumb(val side: Int, val down: Float, val up: Float, val path: List<Pair<Float, Char>>)

    /** When the word lands in the text box: just after both thumbs are up. */
    val wordAt: Float get() = thumbs.maxOf { it.up } + 120f
}

internal val INTRO_PAGES = listOf(
    IntroPage(
        "Swipe with both thumbs", "Each thumb takes its own side. Lift both to finish.",
        IntroScript(
            "the", listOf("they", "then", "thee"),
            listOf(
                IntroScript.Thumb(0, 300f, 1000f, listOf(300f to 't', 540f to 't', 900f to 'e')),
                IntroScript.Thumb(1, 430f, 560f, listOf(430f to 'h')),
            ),
        ),
    ),
    IntroPage(
        "Take turns", "Whichever thumb gets there first goes first.",
        IntroScript(
            "form", listOf("from", "firm", "forms"),
            listOf(
                IntroScript.Thumb(0, 300f, 1150f, listOf(300f to 'f', 520f to 'f', 800f to 'r')),
                IntroScript.Thumb(1, 420f, 1150f, listOf(420f to 'o', 700f to 'o', 1050f to 'm')),
            ),
        ),
    ),
    IntroPage(
        "Rest a thumb", "Hold a letter while the other thumb swipes.",
        IntroScript(
            "people", listOf("peoples", "purple", "pebble"),
            listOf(
                IntroScript.Thumb(1, 300f, 1250f, listOf(300f to 'p', 500f to 'p', 680f to 'o', 860f to 'p', 1080f to 'l')),
                IntroScript.Thumb(0, 420f, 1250f, listOf(420f to 'e')),
            ),
        ),
    ),
)

/** Length of one loop of a page's animation. */
internal const val INTRO_LOOP_MS = 3400

/** Off in screenshot tests: a looping animation never lets Robolectric's main looper go idle. */
internal var introLoops = true

/**
 * A swipeable intro to two-thumb swiping, in the style of Pixel's setup animations. Scripted
 * thumbs never hold a key alone for the long-press delay, or its popup opens.
 */
@Composable
internal fun Intro(doneLabel: String, onDone: () -> Unit, modifier: Modifier = Modifier) {
    val pager = rememberPagerState { INTRO_PAGES.size }
    val scope = rememberCoroutineScope()
    Column(modifier) {
        HorizontalPager(pager) { page ->
            Column {
                IntroAnimation(page, playing = pager.currentPage == page)
                Text(
                    INTRO_PAGES[page].title,
                    style = MaterialTheme.typography.titleLarge,
                    modifier = Modifier.padding(top = 16.dp),
                )
                Text(
                    INTRO_PAGES[page].body,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 2.dp),
                )
            }
        }
        Row(Modifier.fillMaxWidth().padding(top = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                repeat(INTRO_PAGES.size) { i ->
                    val on = i == pager.currentPage
                    Box(
                        Modifier
                            .size(if (on) 8.dp else 6.dp)
                            .clip(CircleShape)
                            .background(if (on) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant),
                    )
                }
            }
            Spacer(Modifier.weight(1f))
            val last = pager.currentPage == INTRO_PAGES.size - 1
            if (!last) TextButton(onClick = onDone) { Text("Skip") }
            Spacer(Modifier.width(4.dp))
            Button(onClick = { if (last) onDone() else scope.launch { pager.animateScrollToPage(pager.currentPage + 1) } }) {
                Text(if (last) doneLabel else "Next")
            }
        }
    }
}

@Composable
private fun IntroAnimation(page: Int, playing: Boolean) {
    val ms = if (playing && introLoops) {
        val loop = rememberInfiniteTransition(label = "intro")
        loop.animateFloat(
            0f, INTRO_LOOP_MS.toFloat(),
            infiniteRepeatable(tween(INTRO_LOOP_MS, easing = LinearEasing)),
            label = "intro-time",
        ).value
    } else {
        0f
    }
    IntroScene(page, ms)
}

/**
 * Frame [ms] of [page]: a text box above the real suggestion bar and split keyboard, drawn
 * scaled down from the unfolded screen, with scripted thumbs touching it. The keyboard gets
 * real touch events, so trails, previews and colors are the keyboard's own. Frames must come
 * in time order; going back starts the loop over.
 */
@Composable
internal fun IntroScene(page: Int, ms: Float, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val stage = remember(page) { IntroStage(context, INTRO_PAGES[page].script) }
    SideEffect { stage.advance(ms) }
    val colors = MaterialTheme.colorScheme
    val measurer = rememberTextMeasurer()
    val script = INTRO_PAGES[page].script
    Column(modifier) {
        // The app's text box.
        Canvas(Modifier.fillMaxWidth().height(44.dp)) {
            val t = ms
            val corner = CornerRadius(12.dp.toPx())
            drawRoundRect(colors.surface, size = size, cornerRadius = corner)
            drawRoundRect(colors.outlineVariant, size = size, cornerRadius = corner, style = Stroke(1.dp.toPx()))
            val shown = if (t >= script.wordAt) 1f - seg(t, INTRO_LOOP_MS - 500f, INTRO_LOOP_MS - 200f) else 0f
            val text = measurer.measure(script.word + " ", TextStyle(fontSize = 16.sp, color = colors.onSurface.copy(alpha = shown)))
            val x = 14.dp.toPx()
            val y = (size.height - text.size.height) / 2
            drawText(text, topLeft = Offset(x, y))
            val cx = x + if (shown > 0.5f) text.size.width.toFloat() else 0f
            drawLine(colors.primary, Offset(cx, y + 3.dp.toPx()), Offset(cx, y + text.size.height - 3.dp.toPx()), 2.dp.toPx())
        }
        Spacer(Modifier.height(10.dp))
        Canvas(
            Modifier
                .fillMaxWidth()
                .aspectRatio(stage.width.toFloat() / stage.height)
                .clip(RoundedCornerShape(16.dp)),
        ) {
            val t = ms
            val s = size.width / stage.width
            drawIntoCanvas { c ->
                val n = c.nativeCanvas
                n.save()
                n.scale(s, s)
                stage.draw(n)
                n.restore()
            }
            // The thumbs, in their trail colors, a little bigger than a key.
            for ((side, at) in stage.fingers(t)) {
                val color = Color(if (side == 0) stage.kv.theme.trailLeft else stage.kv.theme.trailRight)
                val center = Offset(at.first * s, at.second * s)
                val r = stage.keyW * s * 0.55f
                drawCircle(color.copy(alpha = 0.22f), r, center)
                drawCircle(color.copy(alpha = 0.85f), r, center, style = Stroke(2.dp.toPx()))
            }
        }
    }
}

/** The real suggestion bar and keyboard at unfolded size, offscreen, fed scripted touches. */
private class IntroStage(context: Context, val script: IntroScript) {
    private val density = context.resources.displayMetrics.density
    private val prefs = Prefs(context)

    val kv = KeyboardView(context, object : KeyboardView.Listener {
        override fun onTaps(taps: List<KeyboardView.Tap>, sessionDone: Boolean) {}
        override fun onGesture(strokes: List<SwipeStroke>, geometry: KeyGeometry) {}
        override fun onKey(code: Int) {}
        override fun onKeyLongPress(code: Int) {}
        override fun onCursorMove(steps: Int) {}
    }).apply {
        layoutMode = "split"
        halfFraction = prefs.splitWidth / 100f
        splitEdgeDp = prefs.splitEdge.toFloat()
        keyHeightDp = prefs.keyHeight.toFloat()
        stagger = prefs.splitStagger
        apostropheKey = prefs.apostropheKey
        emojiKey = prefs.emojiKey
        haptics.strength = 0
        haptics.swipeFeel = false
    }
    val strip = SuggestionStrip(context, object : SuggestionStrip.Listener {
        override fun onSuggestionPicked(word: String) {}
        override fun onSuggestionLongPress(word: String) {}
        override fun onOpenSettings() {}
    })

    /** The unfolded Pixel Fold's width. */
    val width = (UNFOLDED_DP * density).roundToInt()
    val height: Int
    val keyW: Float

    init {
        val exactly = View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY)
        val any = View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
        kv.measure(exactly, any)
        kv.layout(0, 0, width, kv.measuredHeight)
        strip.measure(exactly, any)
        strip.layout(0, 0, width, strip.measuredHeight)
        strip.gap = kv.centerGap
        height = strip.measuredHeight + kv.measuredHeight
        keyW = kv.keyFor('q'.code)!!.let { it.right - it.left }
    }

    fun draw(canvas: Canvas) {
        strip.draw(canvas)
        canvas.save()
        canvas.translate(0f, strip.height.toFloat())
        kv.draw(canvas)
        canvas.restore()
    }

    private fun center(c: Char) = kv.keyFor(c.code)!!.let { it.cx to it.cy }

    /** Where each thumb that is down at [ms] is, in keyboard pixels, by thumb index. */
    private fun positions(ms: Float): Map<Int, Pair<Float, Float>> {
        val out = HashMap<Int, Pair<Float, Float>>()
        for ((i, th) in script.thumbs.withIndex()) {
            if (ms < th.down || ms >= th.up) continue
            val path = th.path
            var at = center(path.last().second)
            for (j in 0 until path.size - 1) {
                val (t0, c0) = path[j]
                val (t1, c1) = path[j + 1]
                if (ms < t1) {
                    val f = FastOutSlowInEasing.transform(((ms - t0) / (t1 - t0)).coerceIn(0f, 1f))
                    val a = center(c0)
                    val b = center(c1)
                    at = (a.first + (b.first - a.first) * f) to (a.second + (b.second - a.second) * f)
                    break
                }
            }
            out[i] = at
        }
        return out
    }

    /** The thumbs down at [ms] as (side, position) in bar-and-keyboard pixels. */
    fun fingers(ms: Float): List<Pair<Int, Pair<Float, Float>>> =
        positions(ms).map { (i, p) -> script.thumbs[i].side to (p.first to p.second + strip.height) }

    private val down = LinkedHashMap<Int, Pair<Float, Float>>()
    private var gestureStart = 0L
    private var last = -1f
    private var wordShown = false

    /** Sends the touches that happened between the last frame and [ms]. */
    fun advance(ms: Float) {
        if (ms < last) restart()
        last = ms
        val now = SystemClock.uptimeMillis()
        val want = positions(ms)
        for (id in down.keys.toList()) if (id !in want) release(id, now)
        if (want.keys.any { it in down && want[it] != down[it] }) {
            for ((id, p) in want) if (id in down) down[id] = p
            send(MotionEvent.ACTION_MOVE, now)
        }
        for ((id, p) in want) if (id !in down) press(id, p, now)
        if (!wordShown && ms >= script.wordAt) {
            wordShown = true
            strip.setSuggestions(script.alternatives, boldBest = false)
        }
    }

    private fun restart() {
        if (down.isNotEmpty()) {
            send(MotionEvent.ACTION_CANCEL, SystemClock.uptimeMillis())
            down.clear()
        }
        wordShown = false
        strip.setSuggestions(emptyList())
    }

    private fun press(id: Int, p: Pair<Float, Float>, t: Long) {
        if (down.isEmpty()) gestureStart = t
        down[id] = p
        val idx = down.keys.sorted().indexOf(id)
        send(if (down.size == 1) MotionEvent.ACTION_DOWN else MotionEvent.ACTION_POINTER_DOWN or (idx shl MotionEvent.ACTION_POINTER_INDEX_SHIFT), t)
    }

    private fun release(id: Int, t: Long) {
        val idx = down.keys.sorted().indexOf(id)
        send(if (down.size == 1) MotionEvent.ACTION_UP else MotionEvent.ACTION_POINTER_UP or (idx shl MotionEvent.ACTION_POINTER_INDEX_SHIFT), t)
        down.remove(id)
    }

    private fun send(action: Int, t: Long) {
        val ids = down.keys.sorted()
        val props = Array(ids.size) { MotionEvent.PointerProperties().apply { id = ids[it]; toolType = MotionEvent.TOOL_TYPE_FINGER } }
        val coords = Array(ids.size) {
            MotionEvent.PointerCoords().apply {
                x = down.getValue(ids[it]).first
                y = down.getValue(ids[it]).second
                pressure = 1f
                size = 1f
            }
        }
        val e = MotionEvent.obtain(gestureStart, t, action, ids.size, props, coords, 0, 0, 1f, 1f, 0, 0, 0, 0)
        kv.onTouchEvent(e)
        e.recycle()
    }

    companion object {
        const val UNFOLDED_DP = 790f
    }
}

/** 0 before [a], 1 after [b], linear between. */
private fun seg(ms: Float, a: Float, b: Float) = ((ms - a) / (b - a)).coerceIn(0f, 1f)
