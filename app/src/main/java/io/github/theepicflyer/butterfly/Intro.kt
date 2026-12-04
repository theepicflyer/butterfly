package io.github.theepicflyer.butterfly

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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import io.github.theepicflyer.butterfly.ime.Layouts
import io.github.theepicflyer.butterfly.ime.Page
import kotlinx.coroutines.launch

/** One page of the intro: a looping animation and one line under it. */
internal class IntroPage(val title: String, val body: String)

internal val INTRO_PAGES = listOf(
    IntroPage("Swipe with both thumbs", "Each thumb swipes the letters on its side."),
    IntroPage("Hold for symbols", "Slide to pick an accent or symbol."),
    IntroPage("Slide the space bar", "It moves the cursor."),
)

/** Length of one loop of a page's animation. */
internal const val INTRO_LOOP_MS = 3600

/** Off in screenshot tests: a looping animation never lets Robolectric's main looper go idle. */
internal var introLoops = true

/**
 * A short, swipeable intro in the style of Pixel's setup animations: a flat drawing of the split
 * keyboard, thumbs as soft circles, one line of text per page.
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

/** Frame [ms] of [page]'s animation. */
@Composable
internal fun IntroScene(page: Int, ms: Float, modifier: Modifier = Modifier) {
    val colors = MaterialTheme.colorScheme
    val measurer = rememberTextMeasurer()
    val keys = remember { Layouts.build(Page.LETTERS, split = true) }
    Canvas(
        modifier
            .fillMaxWidth()
            .aspectRatio(16f / 9f)
            .clip(MaterialTheme.shapes.extraLarge)
            .background(colors.primaryContainer),
    ) {
        // Two halves of five key widths with two between them, four rows, a text field above.
        val u = size.width * 0.92f / (2 * Layouts.SPLIT_UNITS + 2f)
        val kh = u * 0.9f
        val left = (size.width - u * (2 * Layouts.SPLIT_UNITS + 2f)) / 2
        val top = size.height - 4 * kh - u * 0.35f
        val gap = u * 0.06f
        val centers = HashMap<String, Offset>()
        val rects = HashMap<String, Pair<Offset, Size>>()
        for (k in keys) {
            val x = left + (if (k.half == 0) 0f else Layouts.SPLIT_UNITS + 2f) * u + k.x * u
            val y = top + k.y * kh
            val name = if (k.code == ' '.code) "space${k.half}" else k.label
            val tl = Offset(x + gap, y + gap)
            val sz = Size(k.w * u - 2 * gap, kh - 2 * gap)
            rects[name] = tl to sz
            centers[name] = Offset(x + k.w * u / 2, y + kh / 2)
            val fn = !k.isChar && k.code != ' '.code
            drawRoundRect(
                if (fn) colors.secondary.copy(alpha = 0.25f) else colors.surface,
                tl, sz, CornerRadius(u * 0.18f),
            )
            if (k.isLetter) {
                val label = measurer.measure(k.label, TextStyle(fontSize = (kh * 0.42f).toSp(), color = colors.onSurfaceVariant))
                drawText(label, topLeft = Offset(x + k.w * u / 2 - label.size.width / 2f, y + kh / 2 - label.size.height / 2f))
            }
        }

        val field = TextField(this, Offset(size.width / 2 - 3.5f * u, u * 0.35f), Size(7f * u, kh * 0.95f), colors.surface)
        val textStyle = TextStyle(fontSize = (kh * 0.5f).toSp(), color = colors.onSurface)
        val thumbR = u * 0.42f
        fun thumb(at: Offset, alpha: Float) {
            if (alpha <= 0f) return
            val r = thumbR * (0.75f + 0.25f * alpha)
            drawCircle(colors.primary.copy(alpha = 0.28f * alpha), r, at)
            drawCircle(colors.primary.copy(alpha = alpha), r, at, style = Stroke(u * 0.07f))
        }
        when (page) {
            0 -> {
                // "the": left thumb lands on T, right thumb taps H, left thumb slides to E.
                val t = centers.getValue("t")
                val e = centers.getValue("e")
                val slide = ease(seg(ms, 900f, 1500f))
                val pos = Offset(t.x + (e.x - t.x) * slide, t.y + (e.y - t.y) * slide - kh * 0.35f * 4 * slide * (1 - slide))
                val trail = if (ms < 900f) 0f else 1 - seg(ms, 1700f, 2100f)
                if (trail > 0f) {
                    val steps = 24
                    var prev = t
                    for (i in 1..steps) {
                        val s = slide * i / steps
                        val p = Offset(t.x + (e.x - t.x) * s, t.y + (e.y - t.y) * s - kh * 0.35f * 4 * s * (1 - s))
                        drawLine(colors.primary.copy(alpha = 0.6f * trail), prev, p, u * 0.14f, StrokeCap.Round)
                        prev = p
                    }
                }
                thumb(pos, seg(ms, 300f, 450f) * (1 - seg(ms, 1600f, 1750f)))
                thumb(centers.getValue("h"), seg(ms, 600f, 700f) * (1 - seg(ms, 850f, 1000f)))
                val shown = seg(ms, 1750f, 1950f) * (1 - seg(ms, 3200f, 3500f))
                field.draw(measurer, "the", textStyle.copy(color = colors.onSurface.copy(alpha = shown)), caret = if (shown > 0.5f) 3 else 0, caretColor = colors.primary)
            }
            1 -> {
                // Hold E, the popup opens, slide one cell right to é, lift: "café".
                val (eTl, eSz) = rects.getValue("e")
                val cell = eSz.width + 2 * gap
                val pick = ease(seg(ms, 1200f, 1500f))
                val e = centers.getValue("e")
                val popup = seg(ms, 900f, 1000f) * (1 - seg(ms, 1900f, 2000f))
                if (popup > 0f) {
                    val items = listOf("3", "é", "è", "ê", "ë")
                    val pTop = eTl.y - kh * 1.05f
                    drawRoundRect(
                        colors.surface.copy(alpha = popup),
                        Offset(eTl.x - gap, pTop), Size(cell * items.size, kh), CornerRadius(u * 0.22f),
                    )
                    val sel = if (pick > 0.5f) 1 else 0
                    for ((i, s) in items.withIndex()) {
                        val cx = eTl.x - gap + cell * (i + 0.5f)
                        if (i == sel) {
                            drawRoundRect(
                                colors.primary.copy(alpha = popup), Offset(cx - cell / 2 + gap, pTop + gap),
                                Size(cell - 2 * gap, kh - 2 * gap), CornerRadius(u * 0.18f),
                            )
                        }
                        val c = if (i == sel) colors.onPrimary else colors.onSurface
                        val l = measurer.measure(s, TextStyle(fontSize = (kh * 0.45f).toSp(), color = c.copy(alpha = popup)))
                        drawText(l, topLeft = Offset(cx - l.size.width / 2f, pTop + kh / 2 - l.size.height / 2f))
                    }
                }
                // The thumb slides up onto é.
                val pTop = eTl.y - kh * 1.05f
                val target = Offset(eTl.x - gap + cell * 1.5f, pTop + kh / 2)
                thumb(Offset(e.x + (target.x - e.x) * pick, e.y + (target.y - e.y) * pick), seg(ms, 300f, 450f) * (1 - seg(ms, 1900f, 2050f)))
                val typed = ms >= 1950f && ms < 3500f
                field.draw(measurer, if (typed) "café" else "caf", textStyle, caret = if (typed) 4 else 3, caretColor = colors.primary)
            }
            else -> {
                // Slide left on the space bar: the cursor walks back from the end to after "hello".
                val space = centers.getValue("space0")
                val slide = ease(seg(ms, 700f, 1800f))
                thumb(Offset(space.x + u - 2 * u * slide, space.y), seg(ms, 300f, 450f) * (1 - seg(ms, 2000f, 2150f)))
                val caret = 11 - (6 * slide).toInt()
                field.draw(measurer, "hello world", textStyle, caret, colors.primary)
            }
        }
    }
}

/** The text box at the top of an intro frame. */
private class TextField(val scope: DrawScope, val at: Offset, val box: Size, val fill: Color) {
    fun draw(measurer: TextMeasurer, text: String, style: TextStyle, caret: Int, caretColor: Color) = with(scope) {
        drawRoundRect(fill, at, box, CornerRadius(box.height / 2))
        val pad = box.height * 0.5f
        val layout = measurer.measure(text, style.copy(fontWeight = FontWeight.Medium))
        val y = at.y + (box.height - layout.size.height) / 2
        drawText(layout, topLeft = Offset(at.x + pad, y))
        val cx = at.x + pad + if (caret <= 0) 0f else layout.getHorizontalPosition(caret.coerceAtMost(text.length), true)
        val w = 1.5.dp.toPx()
        drawLine(caretColor, Offset(cx + w, y + layout.size.height * 0.15f), Offset(cx + w, y + layout.size.height * 0.85f), w)
    }
}

/** 0 before [a], 1 after [b], linear between. */
private fun seg(ms: Float, a: Float, b: Float) = ((ms - a) / (b - a)).coerceIn(0f, 1f)

private fun ease(x: Float) = FastOutSlowInEasing.transform(x)
