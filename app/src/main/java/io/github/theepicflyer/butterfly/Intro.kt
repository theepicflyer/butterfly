package io.github.theepicflyer.butterfly

import android.content.Context
import android.graphics.Canvas
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import androidx.compose.animation.core.Easing
import androidx.compose.animation.core.FastOutLinearInEasing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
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
import kotlin.math.PI
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.math.sin
import io.github.theepicflyer.butterfly.decoder.Stroke as SwipeStroke

/**
 * One thumb touch: down on the first letter of [path], up at [up]. [path] is (ms, letter); the
 * thumb glides between letters and a repeated letter is a rest. ' ' is the space on its side.
 */
internal class Touch(val side: Int, val up: Float, val path: List<Pair<Float, Char>>) {
    val down: Float get() = path.first().first
}

/**
 * A step of the intro: some touches (ms from the step's start, which is [pause] after the last
 * step ended), then what the text box and the suggestion bar show once they're done.
 */
internal class IntroStep(
    val touches: List<Touch>,
    val text: String,
    val suggestions: List<String>,
    val bold: Boolean = false,
    val pause: Float = 300f,
)

/** The steps laid end to end. */
internal class IntroScript(steps: List<IntroStep>, lead: Float, hold: Float) {
    /** What the text box and bar show from [at] on. */
    class Shown(val at: Float, val text: String, val suggestions: List<String>, val bold: Boolean)

    val touches: List<Touch>
    val shown: List<Shown>
    val length: Float

    init {
        val touches = ArrayList<Touch>()
        val shown = ArrayList<Shown>()
        var end = lead
        for ((i, step) in steps.withIndex()) {
            val start = if (i == 0) end else end + step.pause
            for (t in step.touches) touches.add(Touch(t.side, start + t.up, t.path.map { (ms, c) -> start + ms to c }))
            end = start + step.touches.maxOf { it.up }
            // Just after the word's grace period, when the keyboard hands it over.
            shown.add(Shown(end + 110f, step.text, step.suggestions, step.bold))
        }
        this.touches = touches
        this.shown = shown
        length = end + hold
    }
}

private const val L = 0
private const val R = 1
private val LIKE = listOf(
    Touch(R, 470f, listOf(0f to 'l', 50f to 'l', 220f to 'i', 400f to 'k')),
    Touch(L, 540f, listOf(420f to 'e', 520f to 'e')),
)

/**
 * "Smooth like butter, fly like a butterfly", typed with two thumbs. Each word is one swipe made
 * of both thumbs' strokes; letters are visited in order across the two. A thumb never holds a key
 * alone for the long-press delay (350 ms), or its popup opens.
 */
internal val INTRO = IntroScript(
    listOf(
        IntroStep(
            listOf(
                Touch(L, 600f, listOf(0f to 's', 240f to 's', 520f to 't')),
                Touch(R, 800f, listOf(130f to 'm', 180f to 'm', 380f to 'o', 540f to 'o', 740f to 'h')),
            ),
            "Smooth ", listOf("Smoothly", "Smooths", "Soothe"),
        ),
        IntroStep(LIKE, "Smooth like ", listOf("likes", "lime", "lie")),
        IntroStep(
            listOf(
                Touch(R, 300f, listOf(0f to 'b', 50f to 'b', 230f to 'u')),
                Touch(L, 700f, listOf(260f to 't', 320f to 't', 480f to 'e', 640f to 'r')),
            ),
            "Smooth like butter ", listOf("better", "bitter", "butler"),
        ),
        // The comma takes the place of the space after "butter".
        IntroStep(listOf(Touch(L, 100f, listOf(0f to ','))), "Smooth like butter, ", emptyList(), pause = 220f),
        IntroStep(
            listOf(
                Touch(L, 230f, listOf(0f to 'f', 150f to 'f')),
                Touch(R, 420f, listOf(120f to 'l', 170f to 'l', 360f to 'y')),
            ),
            "Smooth like butter, fly ", listOf("fry", "flu", "flay"),
        ),
        IntroStep(LIKE, "Smooth like butter, fly like ", listOf("likes", "lime", "lie")),
        // A tapped word, then space.
        IntroStep(listOf(Touch(L, 110f, listOf(0f to 'a'))), "Smooth like butter, fly like a", listOf("a", "an", "as"), bold = true),
        IntroStep(listOf(Touch(R, 100f, listOf(0f to ' '))), "Smooth like butter, fly like a ", emptyList(), pause = 200f),
        IntroStep(
            listOf(
                Touch(R, 300f, listOf(0f to 'b', 50f to 'b', 230f to 'u')),
                Touch(L, 900f, listOf(260f to 't', 320f to 't', 480f to 'e', 640f to 'r', 820f to 'f')),
                Touch(R, 1140f, listOf(850f to 'l', 900f to 'l', 1080f to 'y')),
            ),
            "Smooth like butter, fly like a butterfly ", listOf("butterflies", "butterfly's", "butterfat"),
        ),
    ),
    lead = 500f, hold = 2200f,
)

/** Off in screenshot tests: a looping animation never lets Robolectric's main looper go idle. */
internal var introLoops = true

/** The intro to two-thumb swiping, in the style of Pixel's setup animations. */
@Composable
internal fun Intro(doneLabel: String, onDone: () -> Unit, modifier: Modifier = Modifier) {
    Column(modifier) {
        IntroAnimation()
        Text(
            "Swipe with both thumbs",
            style = MaterialTheme.typography.titleLarge,
            modifier = Modifier.padding(top = 16.dp),
        )
        Text(
            "Each thumb swipes its own half. Lift both to end a word.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 2.dp),
        )
        Row(Modifier.fillMaxWidth().padding(top = 12.dp)) {
            Spacer(Modifier.weight(1f))
            Button(onClick = onDone) { Text(doneLabel) }
        }
    }
}

@Composable
private fun IntroAnimation() {
    val length = INTRO.length.roundToInt()
    val ms = if (introLoops) {
        val loop = rememberInfiniteTransition(label = "intro")
        loop.animateFloat(
            0f, length.toFloat(),
            infiniteRepeatable(tween(length, easing = LinearEasing)),
            label = "intro-time",
        ).value
    } else {
        0f
    }
    IntroScene(ms)
}

/**
 * Frame [ms] of the intro: a text box above the real suggestion bar and split keyboard, drawn
 * scaled down from the unfolded screen, with scripted thumbs touching it. The keyboard gets real
 * touch events, so trails, previews and colors are the keyboard's own. Frames must come in time
 * order; going back starts the loop over.
 */
@Composable
internal fun IntroScene(ms: Float, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val stage = remember { IntroStage(context, INTRO) }
    SideEffect { stage.advance(ms) }
    val colors = MaterialTheme.colorScheme
    val measurer = rememberTextMeasurer()
    Column(modifier) {
        // The app's text box. A long line scrolls to keep the caret in view.
        Canvas(Modifier.fillMaxWidth().height(44.dp)) {
            val corner = CornerRadius(12.dp.toPx())
            drawRoundRect(colors.surface, size = size, cornerRadius = corner)
            drawRoundRect(colors.outlineVariant, size = size, cornerRadius = corner, style = Stroke(1.dp.toPx()))
            val alpha = 1f - seg(ms, INTRO.length - 500f, INTRO.length - 150f)
            val shown = INTRO.shown.lastOrNull { it.at <= ms }?.text ?: ""
            val text = measurer.measure(shown, TextStyle(fontSize = 15.sp, color = colors.onSurface.copy(alpha = alpha)))
            val pad = 14.dp.toPx()
            val x = pad - maxOf(0f, text.size.width - (size.width - 2 * pad))
            val y = (size.height - text.size.height) / 2
            clipRect(left = pad / 2, right = size.width - pad / 2) {
                drawText(text, topLeft = Offset(x, y))
            }
            val cx = x + text.size.width + 1.5.dp.toPx()
            drawLine(colors.primary, Offset(cx, y + 3.dp.toPx()), Offset(cx, y + text.size.height - 3.dp.toPx()), 2.dp.toPx())
        }
        Spacer(Modifier.height(10.dp))
        Canvas(
            Modifier
                .fillMaxWidth()
                .aspectRatio(stage.width.toFloat() / stage.height)
                .clip(RoundedCornerShape(16.dp)),
        ) {
            val s = size.width / stage.width
            drawIntoCanvas { c ->
                val n = c.nativeCanvas
                n.save()
                n.scale(s, s)
                stage.draw(n)
                n.restore()
            }
            // The thumbs, in their trail colors, a little bigger than a key.
            for ((side, at) in stage.fingers(ms)) {
                val color = Color(if (side == L) stage.kv.theme.trailLeft else stage.kv.theme.trailRight)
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
    private val keyH: Float

    /** Each touch's waypoints in keyboard pixels: (ms, x, y). */
    private val paths: List<List<Triple<Float, Float, Float>>>

    init {
        val exactly = View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY)
        val any = View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
        kv.measure(exactly, any)
        kv.layout(0, 0, width, kv.measuredHeight)
        strip.measure(exactly, any)
        strip.layout(0, 0, width, strip.measuredHeight)
        strip.gap = kv.centerGap
        height = strip.measuredHeight + kv.measuredHeight
        val q = kv.keyFor('q'.code)!!
        keyW = q.right - q.left
        keyH = q.bottom - q.top
        paths = script.touches.mapIndexed { i, t -> aims(i, t) }
    }

    fun draw(canvas: Canvas) {
        strip.draw(canvas)
        canvas.save()
        canvas.translate(0f, strip.height.toFloat())
        kv.draw(canvas)
        canvas.restore()
    }

    /**
     * Where a thumb aims for each letter: off the key's center like a real thumb, a little
     * toward its own corner. While resting it creeps a little, less than a tap's slop.
     */
    private fun aims(i: Int, t: Touch): List<Triple<Float, Float, Float>> {
        val out = ArrayList<Triple<Float, Float, Float>>()
        val outward = if (t.side == L) -0.06f else 0.06f
        for ((j, wp) in t.path.withIndex()) {
            val (ms, c) = wp
            val seed = i * 64 + j * 4
            if (j > 0 && c == t.path[j - 1].second) {
                val (_, px, py) = out.last()
                out.add(Triple(ms, px + noise(seed) * 0.07f * keyW, py + noise(seed + 1) * 0.06f * keyH))
            } else {
                val k = kv.keyFor(c.code, t.side)!!
                out.add(
                    Triple(
                        ms,
                        k.cx + (outward + noise(seed) * 0.22f) * keyW,
                        k.cy + (0.08f + noise(seed + 1) * 0.2f) * keyH,
                    ),
                )
            }
        }
        return out
    }

    /**
     * Where each thumb that is down at [ms] is, in keyboard pixels, by touch. Strokes curve
     * through the aim points (Catmull-Rom, so corners are rounded), bow away from the thumb's
     * base at the bottom corner, and speed up from a rest and slow into one.
     */
    private fun positions(ms: Float): Map<Int, Pair<Float, Float>> {
        val out = HashMap<Int, Pair<Float, Float>>()
        for ((i, t) in script.touches.withIndex()) {
            if (ms < t.down || ms >= t.up) continue
            val p = paths[i]
            val j = p.indexOfLast { it.first <= ms }.coerceAtLeast(0)
            if (j == p.size - 1) {
                out[i] = p[j].second to p[j].third
                continue
            }
            val a = p[j]
            val b = p[j + 1]
            val u = ((ms - a.first) / (b.first - a.first)).coerceIn(0f, 1f)
            val rest = t.path[j].second == t.path[j + 1].second
            if (rest) {
                out[i] = lerp(a.second, b.second, u) to lerp(a.third, b.third, u)
                continue
            }
            fun moving(k: Int) = k >= 0 && k + 1 < p.size && t.path[k].second != t.path[k + 1].second
            val fromRest = !moving(j - 1)
            val toRest = !moving(j + 1)
            val easing: Easing = when {
                fromRest && toRest -> FastOutSlowInEasing
                fromRest -> FastOutLinearInEasing
                toRest -> LinearOutSlowInEasing
                else -> LinearEasing
            }
            val e = easing.transform(u)
            val p0 = if (fromRest) a else p[j - 1]
            val p3 = if (toRest) b else p[j + 2]
            var x = catmullRom(p0.second, a.second, b.second, p3.second, e)
            var y = catmullRom(p0.third, a.third, b.third, p3.third, e)
            // Bow away from the thumb's base (the bottom outer corner).
            val dx = b.second - a.second
            val dy = b.third - a.third
            val len = hypot(dx, dy)
            if (len > 0f) {
                var nx = -dy / len
                var ny = dx / len
                val baseX = if (t.side == L) 0f else width.toFloat()
                if (nx * ((a.second + b.second) / 2 - baseX) + ny * ((a.third + b.third) / 2 - kv.height) < 0) {
                    nx = -nx
                    ny = -ny
                }
                val sn = sin(PI.toFloat() * e)
                val bow = (0.07f + 0.05f * noise(i * 64 + j * 4 + 2)) * len * sn * sn
                x += nx * bow
                y += ny * bow
            }
            out[i] = x to y
        }
        return out
    }

    /** The thumbs down at [ms] as (side, position) in bar-and-keyboard pixels. */
    fun fingers(ms: Float): List<Pair<Int, Pair<Float, Float>>> =
        positions(ms).map { (i, p) -> script.touches[i].side to (p.first to p.second + strip.height) }

    private val down = LinkedHashMap<Int, Pair<Float, Float>>()
    private var gestureStart = 0L
    private var last = -1f
    private var shownCount = 0

    /**
     * Sends the touches that happened between the last frame and [ms], every [STEP_MS], so the
     * trail is as smooth as on the phone whatever the frame rate.
     */
    fun advance(ms: Float) {
        if (ms < last) restart()
        val now = SystemClock.uptimeMillis()
        var t = if (last < 0f) ms else minOf(last + STEP_MS, ms)
        while (true) {
            touch(t, now - (ms - t).toLong())
            if (t >= ms) break
            t = minOf(t + STEP_MS, ms)
        }
        last = ms
        while (shownCount < script.shown.size && ms >= script.shown[shownCount].at) {
            val s = script.shown[shownCount++]
            strip.setSuggestions(s.suggestions, boldBest = s.bold)
        }
        // Capitals until the first word is in, as at the start of a field.
        kv.autoCaps = shownCount == 0
    }

    private fun touch(ms: Float, now: Long) {
        val want = positions(ms)
        for (id in down.keys.toList()) if (id !in want) release(id, now)
        if (want.keys.any { it in down && want[it] != down[it] }) {
            for ((id, p) in want) if (id in down) down[id] = p
            send(MotionEvent.ACTION_MOVE, now)
        }
        for ((id, p) in want) if (id !in down) press(id, p, now)
    }

    private fun restart() {
        if (down.isNotEmpty()) {
            send(MotionEvent.ACTION_CANCEL, SystemClock.uptimeMillis())
            down.clear()
        }
        last = -1f
        shownCount = 0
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
        const val STEP_MS = 8f
    }
}

/** 0 before [a], 1 after [b], linear between. */
private fun seg(ms: Float, a: Float, b: Float) = ((ms - a) / (b - a)).coerceIn(0f, 1f)

private fun lerp(a: Float, b: Float, t: Float) = a + (b - a) * t

/** The point at [t] between [p1] and [p2] on a Catmull-Rom curve. */
private fun catmullRom(p0: Float, p1: Float, p2: Float, p3: Float, t: Float): Float {
    val t2 = t * t
    val t3 = t2 * t
    return 0.5f * (2 * p1 + (p2 - p0) * t + (2 * p0 - 5 * p1 + 4 * p2 - p3) * t2 + (3 * p1 - p0 - 3 * p2 + p3) * t3)
}

/** A fixed pseudo-random number in -1..1 for [seed], so every loop is the same. */
private fun noise(seed: Int): Float {
    var x = seed * -0x61c88647 + 0x3c6ef372
    x = x xor (x ushr 15)
    x *= -0x7a143589
    x = x xor (x ushr 13)
    x *= -0x3d4d51cb
    x = x xor (x ushr 16)
    return (x and 0xFFFF) / 32767.5f - 1f
}
