package io.github.theepicflyer.butterfly

import android.content.Context
import android.graphics.Canvas
import android.view.View
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import io.github.theepicflyer.butterfly.decoder.KeyGeometry
import io.github.theepicflyer.butterfly.ime.KeyboardView
import io.github.theepicflyer.butterfly.ime.Prefs
import io.github.theepicflyer.butterfly.ime.SuggestionStrip
import io.github.theepicflyer.butterfly.decoder.Stroke as SwipeStroke
import kotlin.math.roundToInt

/**
 * The keyboard as the settings make it, drawn small: the real [SuggestionStrip] and
 * [KeyboardView], offscreen at the unfolded screen's width ([split]) or the folded one's, with
 * one row of letters or all of them ([oneRow]). Laid out again whenever [tick] changes, so a
 * slider moves the keys as it slides. Not touchable: "Try it" is for typing.
 */
@Composable
internal fun KeyboardPreview(split: Boolean, oneRow: Boolean, tick: Int, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val stage = remember(split, oneRow) { PreviewStage(context, split, oneRow) }
    val (w, h) = remember(stage, tick) { stage.update() }
    Canvas(
        modifier
            .fillMaxWidth()
            .aspectRatio(w.toFloat() / h)
            .clip(RoundedCornerShape(12.dp)),
    ) {
        @Suppress("UNUSED_EXPRESSION") tick // redraw with the new layout
        val s = size.width / w
        drawIntoCanvas { c ->
            val n = c.nativeCanvas
            n.save()
            n.scale(s, s)
            stage.draw(n)
            n.restore()
        }
    }
}

private class PreviewStage(context: Context, private val split: Boolean, private val oneRow: Boolean) {
    private val prefs = Prefs(context)
    private val width = ((if (split) UNFOLDED_DP else FOLDED_DP) * context.resources.displayMetrics.density).roundToInt()

    private val kv = KeyboardView(context, object : KeyboardView.Listener {
        override fun onTaps(taps: List<KeyboardView.Tap>, sessionDone: Boolean) {}
        override fun onGesture(strokes: List<SwipeStroke>, geometry: KeyGeometry) {}
        override fun onKey(code: Int) {}
        override fun onKeyLongPress(code: Int) {}
        override fun onCursorMove(steps: Int) {}
    }).apply { haptics.strength = 0 }
    private val strip = SuggestionStrip(context, object : SuggestionStrip.Listener {
        override fun onSuggestionPicked(word: String) {}
        override fun onSuggestionLongPress(word: String) {}
        override fun onOpenSettings() {}
    })

    /** Takes the settings as they are now and lays the keys out again: the size drawn. */
    fun update(): Pair<Int, Int> {
        kv.applyPrefs(prefs)
        kv.layoutMode = if (split) "split" else "full"
        kv.compact = oneRow
        kv.haptics.strength = 0
        kv.rebuild()
        strip.compact = oneRow
        val exactly = View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY)
        val any = View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
        kv.measure(exactly, any)
        kv.layout(0, 0, width, kv.measuredHeight)
        strip.measure(exactly, any)
        strip.layout(0, 0, width, strip.measuredHeight)
        strip.gap = kv.centerGap
        strip.barZones = kv.barZones()
        return width to strip.measuredHeight + kv.measuredHeight
    }

    fun draw(canvas: Canvas) {
        strip.draw(canvas)
        canvas.save()
        canvas.translate(0f, strip.height.toFloat())
        kv.draw(canvas)
        canvas.restore()
    }

    companion object {
        /** The Pixel Fold's screens, unfolded and folded. */
        const val UNFOLDED_DP = 790f
        const val FOLDED_DP = 411f
    }
}
