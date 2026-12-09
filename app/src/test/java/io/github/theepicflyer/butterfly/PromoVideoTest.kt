package io.github.theepicflyer.butterfly

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LightingColorFilter
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.os.Looper
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import androidx.test.core.app.ApplicationProvider
import io.github.theepicflyer.butterfly.decoder.KeyGeometry
import io.github.theepicflyer.butterfly.decoder.Stroke
import io.github.theepicflyer.butterfly.ime.Codes
import io.github.theepicflyer.butterfly.ime.Core
import io.github.theepicflyer.butterfly.ime.KeyFont
import io.github.theepicflyer.butterfly.ime.KeyboardModel
import io.github.theepicflyer.butterfly.ime.KeyboardView
import io.github.theepicflyer.butterfly.ime.Layouts
import io.github.theepicflyer.butterfly.ime.PlacedKey
import io.github.theepicflyer.butterfly.ime.Prefs
import io.github.theepicflyer.butterfly.ime.SuggestionStrip
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.time.Duration
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.roundToLong
import kotlin.math.sin

/**
 * Renders the frames of the promo video (`docs/promo.mp4`, `docs/promo.gif`) to
 * `build/screenshots/promo/`: a chat typed with one finger on the folded phone, the phone
 * unfolding, the full keyboard splitting for two thumbs, then the letters going into one row.
 * The keyboard and suggestion bar are the real views fed scripted touches (as in the settings
 * intro), and every swipe is decoded by the real decoder: the test fails if one reads as another
 * word. Only runs with -Dpromo=true; `tools/make_promo.sh` renders and encodes.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w790dp-h820dp-420dpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PromoVideoTest {
    @Test
    fun promo() {
        assumeTrue("renders only with -Dpromo=true", System.getProperty("promo") == "true")
        val context = ApplicationProvider.getApplicationContext<Context>()
        Core.load(context)
        val deadline = System.currentTimeMillis() + 30_000
        while (!Core.ready && System.currentTimeMillis() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(20)
        }
        val promo = Promo(context)
        val out = File("build/screenshots/promo").apply { deleteRecursively(); mkdirs() }
        promo.render(out)
        File(out, "decoded.txt").writeText(promo.log.joinToString("\n", postfix = "\n"))
        assertTrue(promo.problems.joinToString("\n"), promo.problems.isEmpty())
    }
}

private const val LEFT = 0
private const val RIGHT = 1
private const val FPS = 30
private const val FRAME = 1080
private const val FADE_IN = 400f
private const val FADE_OUT = 600f

private const val COVER_W = 1080
private const val INNER_W = 2076
private const val INNER_H = 2152

// The phone in frame pixels at zoom 1. Unfolded it is centered on the hinge; folded it is the
// right half, with the cover screen on the half that swings open.
private const val HINGE = 540f
private const val DEV_TOP = 68f
private const val DEV_BOTTOM = 1012f
private const val PANEL_W = 456f
private const val BEZEL = 16f
private const val DEV_R = 46f
private const val SCREEN_R = 30f
private const val SCREEN_H = DEV_BOTTOM - DEV_TOP - 2 * BEZEL
private const val INNER_SCALE = 2 * (PANEL_W - BEZEL) / INNER_W
private const val COVER_SCALE = (PANEL_W - 2 * BEZEL) / COVER_W

/** The cover screen's height that leaves the same bezel all round (the real one is 2364). */
private val COVER_H = (SCREEN_H / COVER_SCALE).roundToInt()
private const val THICK = 12f
private const val DEPTH = 3600f

/** Panel bitmaps for the unfolding are drawn this much finer than the frame. */
private const val RES = 1.6f

private const val UNFOLD_MS = 2000f
private const val SPLIT_MS = 650f

/** The keyboard's own switch takes 220 ms (`KeyboardView.MORPH_MS`); slower here so it can be seen. */
private const val ONE_ROW_MS = 500f

private enum class Phase { FOLDED, UNFOLD, FULL, TO_SPLIT, SPLIT, TO_ONE_ROW, ONE_ROW }

/**
 * A thumb (or finger): down at the first waypoint, up at [up]. Waypoints are (ms, key): a letter,
 * ' ' for space, '\n' for enter, '^' for the one-row button in the bar (drawn, not sent). A
 * repeated key is a rest.
 */
private class Thumb(val side: Int, val up: Float, val path: List<Pair<Float, Char>>) {
    val down: Float get() = path.first().first
    fun shifted(by: Float) = Thumb(side, up + by, path.map { (t, c) -> t + by to c })
}

private class Msg(val text: String, val mine: Boolean, val at: Float)

/** A thumb on screen, in keyboard coordinates (from the top of the suggestion bar). */
private class Finger(val side: Int, val x: Float, val y: Float, val r: Float)

/** The keyboard as drawn this frame: its height (bar included), how to draw it, and the thumbs on it. */
private class Keys(val height: Float, val draw: (Canvas) -> Unit, val fingers: List<Finger>)

private class Cam(val x: Float, val y: Float, val zoom: Float) {
    fun apply(c: Canvas) {
        c.translate(FRAME / 2f, FRAME / 2f)
        c.scale(zoom, zoom)
        c.translate(-x, -y)
    }

    fun mix(o: Cam, t: Float) = Cam(lerp(x, o.x, t), lerp(y, o.y, t), lerp(zoom, o.zoom, t))
}

/** Close on the folded phone's keyboard, its bottom just inside the frame. */
private val FOLDED_CAM = Cam(HINGE + PANEL_W / 2, DEV_BOTTOM - (FRAME / 2f - 34f) / 1.4f, 1.4f)
private val UNFOLDED_CAM = Cam(HINGE, 540f, 1f)

private class Promo(private val context: Context) {
    private val density = context.resources.displayMetrics.density

    /** The video time of the frame being made: callbacks from the keyboard happen "now". */
    private var now = 0f
    private val messages = ArrayList<Msg>()
    private var draft = ""
    private var draftAt = -1e9f
    val problems = ArrayList<String>()
    val log = ArrayList<String>()

    private val folded = Stage(COVER_W, split = false, compact = false, seed = 0)
    private val full = Stage(INNER_W, split = false, compact = false, seed = 1000)
    private val split = Stage(INNER_W, split = true, compact = false, seed = 2000)
    private val oneRow = Stage(INNER_W, split = true, compact = true, seed = 3000)
    private val stages = listOf(folded, full, split, oneRow)
    private val theme = split.kv.theme
    private val starts = FloatArray(Phase.entries.size + 1)
    private var cursor = 0f
    val length: Float

    init {
        script()
        length = cursor
        starts[Phase.entries.size] = length
    }

    // ---- the script ----

    private fun script() {
        messages.add(Msg("Morning!", false, -1e5f))
        messages.add(Msg("Hey! Waiting on a delivery", true, -1e5f))
        messages.add(Msg("Did the new phone come?", false, -1e5f))
        messages.add(Msg("Yes! Just set it up", true, -1e5f))
        messages.add(Msg("How's the keyboard?", false, -1e5f))

        starts[Phase.FOLDED.ordinal] = 0f
        cursor = 900f
        swipe(folded, "so", Thumb(RIGHT, 440f, listOf(0f to 's', 50f to 's', 400f to 'o')))
        swipe(folded, "good", Thumb(RIGHT, 640f, listOf(0f to 'g', 50f to 'g', 260f to 'o', 300f to 'o', 600f to 'd')))
        tap(folded, RIGHT, '\n')
        receive("Unfold it!", after = 800f)
        cursor += 1000f

        phase(Phase.UNFOLD, UNFOLD_MS)
        phase(Phase.FULL, 1000f)
        phase(Phase.TO_SPLIT, SPLIT_MS)
        phase(Phase.SPLIT, 450f)
        swipe(
            split, "swiping",
            Thumb(LEFT, 290f, listOf(0f to 's', 50f to 's', 250f to 'w')),
            Thumb(RIGHT, 760f, listOf(280f to 'i', 330f to 'i', 450f to 'p', 570f to 'i', 700f to 'n')),
            Thumb(LEFT, 800f, listOf(730f to 'g', 770f to 'g')),
        )
        swipe(
            split, "with",
            Thumb(LEFT, 330f, listOf(0f to 'w', 140f to 'w', 290f to 't')),
            Thumb(RIGHT, 470f, listOf(110f to 'i', 190f to 'i', 430f to 'h')),
        )
        swipe(
            split, "both",
            Thumb(RIGHT, 480f, listOf(0f to 'b', 50f to 'b', 220f to 'o', 290f to 'o', 440f to 'h')),
            Thumb(LEFT, 330f, listOf(250f to 't', 300f to 't')),
        )
        swipe(
            split, "thumbs",
            Thumb(LEFT, 160f, listOf(0f to 't', 120f to 't')),
            Thumb(RIGHT, 560f, listOf(100f to 'h', 150f to 'h', 270f to 'u', 410f to 'm', 520f to 'b')),
            Thumb(LEFT, 620f, listOf(540f to 's', 580f to 's')),
        )
        tap(split, RIGHT, '\n')
        receive("Whoa", after = 700f)
        cursor += 800f
        split.thumbs.add(Thumb(RIGHT, cursor + 110f, listOf(cursor to '^')))
        cursor += 110f

        phase(Phase.TO_ONE_ROW, ONE_ROW_MS)
        phase(Phase.ONE_ROW, 450f)
        swipe(
            oneRow, "even",
            Thumb(LEFT, 360f, listOf(0f to 'e', 50f to 'e', 170f to 'v', 300f to 'e', 330f to 'e')),
            Thumb(RIGHT, 420f, listOf(320f to 'n', 370f to 'n')),
        )
        swipe(oneRow, "in", Thumb(RIGHT, 270f, listOf(0f to 'i', 50f to 'i', 230f to 'n')))
        swipe(
            oneRow, "one",
            Thumb(RIGHT, 260f, listOf(0f to 'o', 50f to 'o', 220f to 'n')),
            Thumb(LEFT, 310f, listOf(240f to 'e', 280f to 'e')),
        )
        swipe(
            oneRow, "row",
            Thumb(LEFT, 330f, listOf(0f to 'r', 130f to 'r', 290f to 'w')),
            Thumb(RIGHT, 200f, listOf(100f to 'o', 160f to 'o')),
        )
        tap(oneRow, RIGHT, '\n')
        cursor += 1600f + FADE_OUT
    }

    private fun phase(p: Phase, ms: Float) {
        starts[p.ordinal] = cursor
        cursor += ms
    }

    /** One word: [thumbs] with times from now; the next step starts [pause] after it's decoded. */
    private fun swipe(stage: Stage, word: String, vararg thumbs: Thumb, pause: Float = 260f) {
        thumbs.forEach { stage.thumbs.add(it.shifted(cursor)) }
        stage.expected.add(word)
        cursor += thumbs.maxOf { it.up } + 90f + pause
    }

    private fun tap(stage: Stage, side: Int, key: Char) {
        stage.thumbs.add(Thumb(side, cursor + 90f, listOf(cursor to key)))
        cursor += 90f
    }

    private fun receive(text: String, after: Float) {
        cursor += after
        messages.add(Msg(text, false, cursor))
    }

    private fun phaseAt(ms: Float): Phase = Phase.entries.last { starts[it.ordinal] <= ms }

    private fun progress(ms: Float, p: Phase): Float =
        ((ms - starts[p.ordinal]) / (starts[p.ordinal + 1] - starts[p.ordinal])).coerceIn(0f, 1f)

    // ---- the keyboard's callbacks ----

    private fun onSwipe(stage: Stage, strokes: List<Stroke>, geometry: KeyGeometry) {
        val words = Core.decoder.decode(strokes, geometry, 8).map { it.entry.display }.distinct()
        val want = stage.expected.removeFirstOrNull()
        log.add("$want: ${words.take(6)}")
        if (words.firstOrNull()?.lowercase() != want) problems.add("swiped \"$want\", decoded ${words.take(6)}")
        val word = words.firstOrNull() ?: return
        val first = draft.isEmpty()
        fun cased(w: String) = if (first) w.replaceFirstChar { it.uppercase() } else w
        draft = if (first) cased(word) else "$draft $word"
        draftAt = now
        stages.forEach { it.strip.setSuggestions(emptyList()) }
        stage.strip.setSuggestions(words.drop(1).take(4).map(::cased), boldBest = false)
    }

    private fun send() {
        if (draft.isEmpty()) return
        messages.add(Msg(draft, true, now))
        draft = ""
        draftAt = now
        stages.forEach { it.strip.setSuggestions(emptyList()) }
    }

    private fun upper() = draft.isEmpty()

    // ---- frames ----

    fun render(out: File) {
        val frames = (length / 1000f * FPS).toInt() + 1
        val bmp = Bitmap.createBitmap(FRAME, FRAME, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        var clock = 0L
        for (f in 0 until frames) {
            val ms = f * 1000f / FPS
            now = ms
            // The keyboard's own timers (word end, trail fade) run on the clock.
            val target = ms.roundToLong()
            if (target > clock) {
                shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(target - clock))
                clock = target
            }
            stages.forEach { it.advance(ms) }
            draw(c, ms)
            File(out, "%04d.png".format(f)).outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
    }

    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val text = Paint(Paint.ANTI_ALIAS_FLAG)
    private val bitmapPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0x2E1A1530
        maskFilter = BlurMaskFilter(36f, BlurMaskFilter.Blur.NORMAL)
    }
    private val backdrop = Paint().apply {
        shader = LinearGradient(0f, 0f, FRAME.toFloat(), FRAME.toFloat(), BG_TOP, BG_BOTTOM, Shader.TileMode.CLAMP)
    }

    private fun dp(v: Float) = v * density
    private fun font(weight: Int, sp: Float) = KeyFont.get(context, weight, sp.roundToInt().coerceIn(10, 32))

    private fun draw(c: Canvas, ms: Float) {
        backdrop.alpha = 255
        c.drawRect(0f, 0f, FRAME.toFloat(), FRAME.toFloat(), backdrop)
        c.save()
        when (phaseAt(ms)) {
            Phase.FOLDED -> {
                FOLDED_CAM.apply(c)
                shadow(c, HINGE, HINGE + PANEL_W)
                drawFolded(c, ms)
            }
            Phase.UNFOLD -> drawUnfolding(c, progress(ms, Phase.UNFOLD))
            else -> {
                UNFOLDED_CAM.apply(c)
                shadow(c, HINGE - PANEL_W, HINGE + PANEL_W)
                drawUnfolded(c, ms)
            }
        }
        c.restore()
        val fade = max(1f - ms / FADE_IN, (ms - (length - FADE_OUT)) / FADE_OUT).coerceIn(0f, 1f)
        if (fade > 0f) {
            backdrop.alpha = (fade * 255).roundToInt()
            c.drawRect(0f, 0f, FRAME.toFloat(), FRAME.toFloat(), backdrop)
        }
    }

    private fun shadow(c: Canvas, l: Float, r: Float) {
        c.drawRoundRect(l + 12f, DEV_TOP + 26f, r - 12f, DEV_BOTTOM + 24f, DEV_R, DEV_R, shadowPaint)
    }

    private fun body(c: Canvas, l: Float, r: Float) {
        fill.color = DEVICE
        c.drawRoundRect(l, DEV_TOP, r, DEV_BOTTOM, DEV_R, DEV_R, fill)
        line.color = RIM
        line.strokeWidth = 2f
        c.drawRoundRect(l + 1f, DEV_TOP + 1f, r - 1f, DEV_BOTTOM - 1f, DEV_R - 1f, DEV_R - 1f, line)
    }

    private fun screen(c: Canvas, left: Float, scale: Float, w: Int, h: Int, content: (Canvas) -> Unit) {
        c.save()
        val top = DEV_TOP + BEZEL
        c.clipPath(Path().apply { addRoundRect(RectF(left, top, left + w * scale, top + h * scale), SCREEN_R, SCREEN_R, Path.Direction.CW) })
        c.translate(left, top)
        c.scale(scale, scale)
        content(c)
        c.restore()
    }

    private fun drawFolded(c: Canvas, ms: Float) {
        body(c, HINGE, HINGE + PANEL_W)
        screen(c, HINGE + BEZEL, COVER_SCALE, COVER_W, COVER_H) {
            drawApp(it, COVER_W.toFloat(), COVER_H.toFloat(), ms, keysOf(folded, ms), inner = false)
        }
    }

    private fun drawUnfolded(c: Canvas, ms: Float) {
        body(c, HINGE - PANEL_W, HINGE + PANEL_W)
        screen(c, HINGE - PANEL_W + BEZEL, INNER_SCALE, INNER_W, INNER_H) {
            drawApp(it, INNER_W.toFloat(), INNER_H.toFloat(), ms, innerKeys(ms), inner = true)
        }
    }

    // ---- unfolding ----

    private class Panels(val cover: Bitmap, val left: Bitmap, val right: Bitmap)

    /** The folded phone's front, and the inner screen's two halves, as they are on either side of the unfolding. */
    private val panels by lazy {
        val before = starts[Phase.UNFOLD.ordinal] - 1f
        val after = starts[Phase.FULL.ordinal]
        Panels(
            panel(HINGE) { drawFolded(it, before) },
            panel(HINGE - PANEL_W) { drawUnfolded(it, after) },
            panel(HINGE) { drawUnfolded(it, after) },
        )
    }

    private fun panel(left: Float, draw: (Canvas) -> Unit): Bitmap {
        val b = Bitmap.createBitmap((PANEL_W * RES).roundToInt(), ((DEV_BOTTOM - DEV_TOP) * RES).roundToInt(), Bitmap.Config.ARGB_8888)
        val c = Canvas(b)
        c.scale(RES, RES)
        c.translate(-left, -DEV_TOP)
        c.clipRect(left, DEV_TOP, left + PANEL_W, DEV_BOTTOM)
        draw(c)
        return b
    }

    /**
     * The front half swings open about the hinge like a book cover: the cover screen turns away,
     * then the left half of the inner screen turns in, while the camera pulls back. The corners at
     * the hinge go from round (folded) to square (open).
     */
    private fun drawUnfolding(c: Canvas, p: Float) {
        val e = STANDARD(p)
        val cam = FOLDED_CAM.mix(UNFOLDED_CAM, e)
        cam.apply(c)
        val theta = PI.toFloat() * e
        val cs = cos(theta)
        val sn = sin(theta)
        val hingeR = DEV_R * (1f - e)
        shadow(c, HINGE + min(0f, PANEL_W * cs), HINGE + PANEL_W)

        // A point on the front half: [d] from the hinge, [h] up from its inner face.
        fun pt(d: Float, h: Float, y: Float): Pair<Float, Float> {
            val x = HINGE + d * cs - h * sn
            val z = d * sn + h * cs
            val k = DEPTH / (DEPTH - z)
            return cam.x + (x - cam.x) * k to cam.y + (y - cam.y) * k
        }
        fun outline(h: Float, r: Float) = roundRect(PANEL_W, r).map { (d, y) -> pt(d, h, y) }
        // Whether the face through ([d], [h]) with normal ([nx], [nz]) faces the camera.
        fun facing(nx: Float, nz: Float, d: Float, h: Float): Boolean {
            val x = HINGE + d * cs - h * sn
            val z = d * sn + h * cs
            return nx * (cam.x - x) + nz * (DEPTH - z) > 0f
        }

        val w = PANEL_W
        val back = path(roundRect(w, hingeR).map { (d, y) -> HINGE + d to y })
        val backQuad = floatArrayOf(HINGE, DEV_TOP, HINGE + w, DEV_TOP, HINGE + w, DEV_BOTTOM, HINGE, DEV_BOTTOM)
        val coverUp = facing(-sn, cs, w / 2, THICK)
        val innerUp = !coverUp && facing(sn, -cs, w / 2, 0f)
        val face = if (coverUp) outline(THICK, DEV_R) else outline(0f, hingeR)
        // Once open past halfway the halves meet edge to edge, and whatever is under the two
        // antialiased edges shows through as a line: put the back half's own pixels there.
        if (innerUp) {
            c.save()
            c.translate(-1f, 0f)
            c.clipPath(back)
            drawQuad(c, panels.right, backQuad, 1f)
            c.restore()
        }
        c.save()
        c.clipPath(back)
        drawQuad(c, panels.right, backQuad, 1f)
        c.restore()

        // The front half is a convex slab: its sides are the hull of its two faces' outlines,
        // less the face drawn on top (so no side color sits under that face's edge).
        fill.color = EDGE
        c.drawPath(path(hull(outline(0f, hingeR) + outline(THICK, DEV_R))).apply { op(path(face), Path.Op.DIFFERENCE) }, fill)
        val light = 0.35f + 0.65f * abs(cs)
        if (coverUp) {
            val q = listOf(pt(0f, THICK, DEV_TOP), pt(w, THICK, DEV_TOP), pt(w, THICK, DEV_BOTTOM), pt(0f, THICK, DEV_BOTTOM))
            drawQuad(c, panels.cover, q.flatMap { listOf(it.first, it.second) }.toFloatArray(), light)
        } else if (innerUp) {
            val q = listOf(pt(w, 0f, DEV_TOP), pt(0f, 0f, DEV_TOP), pt(0f, 0f, DEV_BOTTOM), pt(w, 0f, DEV_BOTTOM))
            c.save()
            c.clipPath(path(face))
            drawQuad(c, panels.left, q.flatMap { listOf(it.first, it.second) }.toFloatArray(), light)
            c.restore()
        }
    }

    /** A panel's outline as (distance from the hinge, y): corners of [hingeR] at the hinge, [DEV_R] at the outer edge. */
    private fun roundRect(w: Float, hingeR: Float): List<Pair<Float, Float>> {
        val out = ArrayList<Pair<Float, Float>>()
        fun corner(cx: Float, cy: Float, r: Float, from: Float) {
            for (i in 0..8) {
                val a = from + PI.toFloat() / 2 * i / 8
                out += cx + r * cos(a) to cy + r * sin(a)
            }
        }
        val pi = PI.toFloat()
        corner(hingeR, DEV_TOP + hingeR, hingeR, pi)
        corner(w - DEV_R, DEV_TOP + DEV_R, DEV_R, 1.5f * pi)
        corner(w - DEV_R, DEV_BOTTOM - DEV_R, DEV_R, 0f)
        corner(hingeR, DEV_BOTTOM - hingeR, hingeR, 0.5f * pi)
        return out
    }

    private fun path(points: List<Pair<Float, Float>>) = Path().apply {
        points.forEachIndexed { i, (x, y) -> if (i == 0) moveTo(x, y) else lineTo(x, y) }
        close()
    }

    /** [bmp] mapped onto the quad [q] (top left, top right, bottom right, bottom left), at [light]. */
    private fun drawQuad(c: Canvas, bmp: Bitmap, q: FloatArray, light: Float) {
        val w = bmp.width.toFloat()
        val h = bmp.height.toFloat()
        val m = Matrix()
        m.setPolyToPoly(floatArrayOf(0f, 0f, w, 0f, w, h, 0f, h), 0, q, 0, 4)
        val g = (light.coerceIn(0f, 1f) * 255).roundToInt()
        bitmapPaint.colorFilter = if (g < 255) LightingColorFilter(Color.rgb(g, g, g), 0) else null
        c.save()
        c.concat(m)
        c.drawBitmap(bmp, 0f, 0f, bitmapPaint)
        c.restore()
    }

    // ---- the keyboard on each screen ----

    private fun keysOf(stage: Stage, ms: Float) =
        Keys(stage.height.toFloat(), { stage.draw(it, upper()) }, stage.fingers(ms))

    private fun innerKeys(ms: Float): Keys = when (phaseAt(ms)) {
        Phase.FOLDED, Phase.UNFOLD, Phase.FULL -> keysOf(full, ms)
        Phase.TO_SPLIT -> {
            val t = EMPHASIZED(progress(ms, Phase.TO_SPLIT))
            Keys(split.height.toFloat(), { drawToSplit(it, t) }, emptyList())
        }
        Phase.SPLIT -> keysOf(split, ms)
        Phase.TO_ONE_ROW -> {
            val t = EMPHASIZED(progress(ms, Phase.TO_ONE_ROW))
            val kvH = lerp(split.kv.height.toFloat(), oneRow.kv.height.toFloat(), t)
            Keys(oneRow.strip.height + kvH, { drawToOneRow(it, t, kvH) }, emptyList())
        }
        Phase.ONE_ROW -> keysOf(oneRow, ms)
    }

    /** The full layout's keys, each where its split twin will go from; both spaces start as the one. */
    private val fullToSplit by lazy {
        val f = full.model
        val keys = split.model.keys.map { k ->
            val o = f.keys.firstOrNull { it.code == k.code } ?: k
            PlacedKey(k.spec, o.left, o.top, o.right, o.bottom)
        }
        KeyboardModel(keys, f.keyW, f.keyH, f.width, f.height, split = false, page = f.page)
    }

    /** Not something the keyboard animates (split mode is a setting): the video's own switch, in the keyboard's style. */
    private fun drawToSplit(c: Canvas, t: Float) {
        full.strip.draw(c)
        val sh = split.strip.height.toFloat()
        c.saveLayerAlpha(0f, 0f, INNER_W.toFloat(), sh, (t * 255).roundToInt())
        split.strip.draw(c)
        c.restore()
        c.save()
        c.translate(0f, sh)
        fill.color = theme.background
        c.drawRect(0f, 0f, INNER_W.toFloat(), split.kv.height.toFloat(), fill)
        split.kv.drawMorph(c, fullToSplit, split.model, t, upper())
        c.restore()
    }

    /** The keyboard's own switch to one row, as `KeyboardView.startMorph` draws it. */
    private fun drawToOneRow(c: Canvas, t: Float, kvH: Float) {
        oneRow.strip.draw(c)
        c.save()
        c.translate(0f, oneRow.strip.height.toFloat())
        fill.color = theme.background
        c.drawRect(0f, 0f, INNER_W.toFloat(), kvH, fill)
        split.kv.drawMorph(c, split.model, oneRow.model, t, upper())
        c.restore()
    }

    // ---- the chat app ----

    private fun drawApp(c: Canvas, w: Float, h: Float, ms: Float, keys: Keys, inner: Boolean) {
        fill.color = APP_BG
        c.drawRect(0f, 0f, w, h, fill)
        val nav = dp(20f)
        val kbTop = h - nav - keys.height
        val fieldBottom = kbTop - dp(10f)
        val fieldTop = fieldBottom - dp(52f)
        drawMessages(c, w, dp(92f), fieldTop - dp(10f), ms)
        drawField(c, w, fieldTop, fieldBottom, ms)
        drawBars(c, w, inner)
        c.save()
        c.translate(0f, kbTop)
        keys.draw(c)
        c.restore()
        fill.color = theme.background
        c.drawRect(0f, kbTop + keys.height, w, h, fill)
        fill.color = 0x73202024
        c.drawRoundRect(w / 2 - dp(20f), h - dp(12f), w / 2 + dp(20f), h - dp(8f), dp(2f), dp(2f), fill)
        if (inner) {
            // The faint crease over the hinge.
            val crease = Paint().apply {
                shader = LinearGradient(w / 2 - dp(16f), 0f, w / 2 + dp(16f), 0f, intArrayOf(0, 0x07000000, 0), null, Shader.TileMode.CLAMP)
            }
            c.drawRect(w / 2 - dp(16f), 0f, w / 2 + dp(16f), h, crease)
        }
        fill.color = Color.BLACK
        c.drawCircle(if (inner) w - dp(30f) else w / 2, dp(14f), dp(6.5f), fill)
        line.strokeWidth = dp(2.2f)
        for (f in keys.fingers) {
            val color = if (f.side == LEFT) theme.trailLeft else theme.trailRight
            fill.color = color
            fill.alpha = 56
            c.drawCircle(f.x, kbTop + f.y, f.r, fill)
            line.color = color
            line.alpha = 217
            c.drawCircle(f.x, kbTop + f.y, f.r, line)
        }
    }

    private fun drawBars(c: Canvas, w: Float, inner: Boolean) {
        fill.color = APP_BG
        c.drawRect(0f, 0f, w, dp(92f), fill)
        text.color = INK
        text.textAlign = Paint.Align.LEFT
        text.typeface = font(500, 14f)
        text.textSize = dp(14f)
        c.drawText("9:41", dp(22f), dp(19f), text)
        fill.color = INK
        val right = if (inner) w - dp(56f) else w - dp(20f)
        c.drawRoundRect(right - dp(22f), dp(9f), right - dp(3f), dp(19f), dp(2.5f), dp(2.5f), fill)
        c.drawRect(right - dp(3f), dp(12f), right - dp(1f), dp(16f), fill)
        for (i in 0 until 4) {
            val x = right - dp(48f) + i * dp(4.5f)
            c.drawRoundRect(x, dp(19f) - dp(3f + 2.2f * i), x + dp(3f), dp(19f), dp(1f), dp(1f), fill)
        }
        val cy = dp(60f)
        line.color = INK
        line.strokeWidth = dp(2.4f)
        c.drawPath(Path().apply { moveTo(dp(26f), cy - dp(8f)); lineTo(dp(18f), cy); lineTo(dp(26f), cy + dp(8f)) }, line)
        val ax = dp(62f)
        fill.shader = LinearGradient(ax - dp(20f), cy - dp(20f), ax + dp(20f), cy + dp(20f), 0xFF5EEAD4.toInt(), 0xFFC4A1FF.toInt(), Shader.TileMode.CLAMP)
        c.drawCircle(ax, cy, dp(20f), fill)
        fill.shader = null
        text.typeface = font(650, 18f)
        text.textSize = dp(18f)
        text.color = Color.WHITE
        text.textAlign = Paint.Align.CENTER
        c.drawText("S", ax, cy - (text.descent() + text.ascent()) / 2, text)
        text.textAlign = Paint.Align.LEFT
        text.color = INK
        text.typeface = font(600, 20f)
        text.textSize = dp(20f)
        c.drawText("Sam", ax + dp(32f), cy - (text.descent() + text.ascent()) / 2, text)
    }

    private fun drawMessages(c: Canvas, w: Float, top: Float, bottom: Float, ms: Float) {
        val shown = messages.filter { it.at <= ms }.sortedBy { it.at }
        text.typeface = font(450, 16f)
        text.textSize = dp(16f)
        text.textAlign = Paint.Align.LEFT
        val maxW = min(w * 0.72f, dp(330f))
        val padX = dp(14f)
        val padY = dp(9f)
        val lineH = dp(22f)
        c.save()
        c.clipRect(0f, top, w, bottom)
        var y = bottom
        for (i in shown.indices.reversed()) {
            val m = shown[i]
            val lines = wrap(m.text, maxW - 2 * padX)
            val bw = lines.maxOf { text.measureText(it) } + 2 * padX
            val bh = lines.size * lineH + 2 * padY
            val e = STANDARD(((ms - m.at) / 300f).coerceIn(0f, 1f))
            val gap = if (i > 0 && shown[i - 1].mine != m.mine) dp(14f) else dp(5f)
            val x = if (m.mine) w - dp(16f) - bw else dp(16f)
            val bt = y - bh + (1f - e) * dp(14f)
            fill.color = if (m.mine) theme.accent else BUBBLE_IN
            fill.alpha = (e * 255).roundToInt()
            c.drawRoundRect(x, bt, x + bw, bt + bh, dp(19f), dp(19f), fill)
            text.color = if (m.mine) theme.onAccent else INK
            text.alpha = (e * 255).roundToInt()
            for ((j, s) in lines.withIndex()) {
                val base = bt + padY + j * lineH + lineH / 2 - (text.descent() + text.ascent()) / 2
                c.drawText(s, x + padX, base, text)
            }
            y -= (bh + gap) * e
            if (y < top) break
        }
        text.alpha = 255
        c.restore()
    }

    private fun drawField(c: Canvas, w: Float, top: Float, bottom: Float, ms: Float) {
        val l = dp(12f)
        val r = w - dp(12f)
        val mid = (top + bottom) / 2
        fill.color = FIELD
        c.drawRoundRect(l, top, r, bottom, (bottom - top) / 2, (bottom - top) / 2, fill)
        text.typeface = font(450, 17f)
        text.textSize = dp(17f)
        text.textAlign = Paint.Align.LEFT
        val x0 = l + dp(20f)
        val room = r - dp(20f) - x0
        val base = mid - (text.descent() + text.ascent()) / 2
        val caretX: Float
        if (draft.isEmpty()) {
            text.color = INK_DIM
            c.drawText("Message", x0 + dp(3f), base, text)
            caretX = x0
        } else {
            val tw = text.measureText(draft)
            val x = x0 - max(0f, tw - room)
            c.save()
            c.clipRect(x0, top, r - dp(12f), bottom)
            text.color = INK
            c.drawText(draft, x, base, text)
            c.restore()
            caretX = x + tw + dp(1.5f)
        }
        if (ms - draftAt < 500f || ((ms / 530f).toInt() % 2 == 0)) {
            fill.color = theme.accent
            c.drawRect(caretX, mid - dp(11f), caretX + dp(2f), mid + dp(11f), fill)
        }
    }

    private fun wrap(s: String, maxW: Float): List<String> {
        val out = ArrayList<String>()
        var cur = ""
        for (word in s.split(' ')) {
            val next = if (cur.isEmpty()) word else "$cur $word"
            if (cur.isNotEmpty() && text.measureText(next) > maxW) {
                out.add(cur)
                cur = word
            } else {
                cur = next
            }
        }
        out.add(cur)
        return out
    }

    // ---- a keyboard at one size and layout, offscreen, with its scripted thumbs ----

    private inner class Stage(val width: Int, split: Boolean, compact: Boolean, private val seed: Int) {
        val thumbs = ArrayList<Thumb>()
        val expected = ArrayDeque<String>()
        val kv: KeyboardView
        val strip: SuggestionStrip

        init {
            val prefs = Prefs(context)
            val stage = this
            kv = KeyboardView(context, object : KeyboardView.Listener {
                override fun onTaps(taps: List<KeyboardView.Tap>, sessionDone: Boolean) {}
                override fun onGesture(strokes: List<Stroke>, geometry: KeyGeometry) = onSwipe(stage, strokes, geometry)
                override fun onKey(code: Int) { if (code == Codes.ENTER) send() }
                override fun onKeyLongPress(code: Int) {}
                override fun onCursorMove(steps: Int) {}
            }).apply {
                layoutMode = if (split) "split" else "full"
                halfFraction = prefs.splitWidth / 100f
                splitEdgeDp = prefs.splitEdge.toFloat()
                keyHeightDp = prefs.keyHeight.toFloat()
                stagger = prefs.splitStagger
                oneRowHeight = prefs.oneRowHeight / 100f
                this.compact = compact
                enterIcon = R.drawable.key_send
                haptics.strength = 0
                haptics.swipeFeel = false
            }
            strip = SuggestionStrip(context, object : SuggestionStrip.Listener {
                override fun onSuggestionPicked(word: String) {}
                override fun onSuggestionLongPress(word: String) {}
                override fun onOpenSettings() {}
            }).apply { this.compact = compact }
            val exactly = View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY)
            val any = View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
            kv.measure(exactly, any)
            kv.layout(0, 0, width, kv.measuredHeight)
            strip.measure(exactly, any)
            strip.layout(0, 0, width, strip.measuredHeight)
            strip.gap = kv.centerGap
        }

        val model: KeyboardModel get() = kv.placed!!
        val height: Int get() = strip.height + kv.height

        fun draw(c: Canvas, upper: Boolean) {
            kv.autoCaps = upper
            strip.draw(c)
            c.save()
            c.translate(0f, strip.height.toFloat())
            kv.draw(c)
            c.restore()
        }

        /** Each thumb's waypoints in keyboard-view pixels: (ms, x, y). */
        private val paths: List<List<Triple<Float, Float, Float>>> by lazy { thumbs.mapIndexed { i, t -> aims(i, t) } }

        /**
         * Where a thumb aims for each key: off center like a real thumb, a little toward its own
         * corner. While resting it creeps a little, less than a tap's slop.
         */
        private fun aims(i: Int, t: Thumb): List<Triple<Float, Float, Float>> {
            val m = model
            val out = ArrayList<Triple<Float, Float, Float>>()
            val outward = if (t.side == LEFT) -0.06f else 0.06f
            for ((j, wp) in t.path.withIndex()) {
                val (ms, c) = wp
                val s = seed + i * 64 + j * 4
                if (j > 0 && c == t.path[j - 1].second) {
                    val (_, px, py) = out.last()
                    out.add(Triple(ms, px + noise(s) * 0.07f * m.keyW, py + noise(s + 1) * 0.06f * m.keyH))
                    continue
                }
                if (c == '^') {
                    out.add(Triple(ms, width - SuggestionStrip.iconWidth(strip.height.toFloat()) / 2, -strip.height / 2f))
                    continue
                }
                val code = when (c) {
                    '\n' -> Codes.ENTER
                    ' ' -> Codes.SPACE
                    else -> c.code
                }
                val k = kv.keyFor(code, t.side) ?: error("no key '$c'")
                val tap = !c.isLetter()
                // One-row letters are narrower than a key: aim closer, within the letter's own width.
                val kw = if (c.isLetter()) k.right - k.left else m.keyW
                val spread = if (m.oneRow) 0.1f else 0.22f
                // One-row letters sit above or below the row's middle by their usual row.
                val lift = if (m.oneRow && c.isLetter()) (Layouts.qwertyRow(c) - 1) * (k.bottom - k.top) * KeyboardView.ROW_STAGGER else 0f
                out.add(
                    Triple(
                        ms,
                        k.cx + (if (tap) noise(s) * 0.1f else outward + noise(s) * spread) * kw,
                        k.cy + lift + (if (tap) noise(s + 1) * 0.1f else 0.08f + noise(s + 1) * 0.2f) * m.keyH,
                    ),
                )
            }
            return out
        }

        /**
         * Where each thumb that is down at [ms] is, by index. Strokes curve through the aim
         * points (Catmull-Rom), bow away from the thumb's base at the bottom corner, and speed up
         * from a rest and slow into one.
         */
        private fun positions(ms: Float): Map<Int, Pair<Float, Float>> {
            val out = HashMap<Int, Pair<Float, Float>>()
            for ((i, t) in thumbs.withIndex()) {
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
                if (t.path[j].second == t.path[j + 1].second) {
                    out[i] = lerp(a.second, b.second, u) to lerp(a.third, b.third, u)
                    continue
                }
                fun moving(k: Int) = k >= 0 && k + 1 < p.size && t.path[k].second != t.path[k + 1].second
                val fromRest = !moving(j - 1)
                val toRest = !moving(j + 1)
                val easing = when {
                    fromRest && toRest -> STANDARD
                    fromRest -> ACCELERATE
                    toRest -> DECELERATE
                    else -> { x: Float -> x }
                }
                val e = easing(u)
                val p0 = if (fromRest) a else p[j - 1]
                val p3 = if (toRest) b else p[j + 2]
                var x = catmullRom(p0.second, a.second, b.second, p3.second, e)
                var y = catmullRom(p0.third, a.third, b.third, p3.third, e)
                val dx = b.second - a.second
                val dy = b.third - a.third
                val len = hypot(dx, dy)
                if (len > 0f) {
                    var nx = -dy / len
                    var ny = dx / len
                    val baseX = if (t.side == LEFT) 0f else width.toFloat()
                    if (nx * ((a.second + b.second) / 2 - baseX) + ny * ((a.third + b.third) / 2 - kv.height) < 0) {
                        nx = -nx
                        ny = -ny
                    }
                    val sn = sin(PI.toFloat() * e)
                    val bow = (0.07f + 0.05f * noise(seed + i * 64 + j * 4 + 2)) * len * sn * sn
                    x += nx * bow
                    y += ny * bow
                }
                out[i] = x to y
            }
            return out
        }

        /** The thumbs down at [ms], in keyboard coordinates (from the top of the bar). */
        fun fingers(ms: Float): List<Finger> = positions(ms).map { (i, p) ->
            Finger(thumbs[i].side, p.first, p.second + strip.height, model.keyW * 0.55f)
        }

        private val down = LinkedHashMap<Int, Pair<Float, Float>>()
        private var gestureStart = 0L
        private var last = -1f

        /** Sends the touches between the last frame and [ms], every 8 ms, so trails are smooth. */
        fun advance(ms: Float) {
            val now = SystemClock.uptimeMillis()
            var t = if (last < 0f) ms else minOf(last + 8f, ms)
            while (true) {
                touch(t, now - (ms - t).toLong())
                if (t >= ms) break
                t = minOf(t + 8f, ms)
            }
            last = ms
        }

        private fun touch(ms: Float, time: Long) {
            val want = positions(ms).filterKeys { i -> thumbs[i].path.first().second != '^' }
            for (id in down.keys.toList()) if (id !in want) release(id, time)
            if (want.keys.any { it in down && want[it] != down[it] }) {
                for ((id, p) in want) if (id in down) down[id] = p
                send(MotionEvent.ACTION_MOVE, time)
            }
            for ((id, p) in want) if (id !in down) press(id, p, time)
        }

        private fun press(id: Int, p: Pair<Float, Float>, time: Long) {
            if (down.isEmpty()) gestureStart = time
            down[id] = p
            val idx = down.keys.sorted().indexOf(id)
            send(if (down.size == 1) MotionEvent.ACTION_DOWN else MotionEvent.ACTION_POINTER_DOWN or (idx shl MotionEvent.ACTION_POINTER_INDEX_SHIFT), time)
        }

        private fun release(id: Int, time: Long) {
            val idx = down.keys.sorted().indexOf(id)
            send(if (down.size == 1) MotionEvent.ACTION_UP else MotionEvent.ACTION_POINTER_UP or (idx shl MotionEvent.ACTION_POINTER_INDEX_SHIFT), time)
            down.remove(id)
        }

        private fun send(action: Int, time: Long) {
            val ids = down.keys.sorted()
            val props = Array(ids.size) {
                MotionEvent.PointerProperties().apply {
                    id = ids[it] % 32
                    toolType = MotionEvent.TOOL_TYPE_FINGER
                }
            }
            val coords = Array(ids.size) {
                MotionEvent.PointerCoords().apply {
                    x = down.getValue(ids[it]).first
                    y = down.getValue(ids[it]).second
                    pressure = 1f
                    size = 1f
                }
            }
            val e = MotionEvent.obtain(gestureStart, time, action, ids.size, props, coords, 0, 0, 1f, 1f, 0, 0, 0, 0)
            kv.onTouchEvent(e)
            e.recycle()
        }
    }

    companion object {
        val APP_BG = 0xFFF9F9FF.toInt()
        val INK = 0xFF1A1C21.toInt()
        val INK_DIM = 0xFF74777F.toInt()
        val BUBBLE_IN = 0xFFE3E3ED.toInt()
        val FIELD = 0xFFECEDF4.toInt()
        val DEVICE = 0xFF1D1E21.toInt()
        val RIM = 0xFF4A4B50.toInt()
        val EDGE = 0xFF34353A.toInt()
        val BG_TOP = 0xFFE0F5F0.toInt()
        val BG_BOTTOM = 0xFFEDE5FB.toInt()
    }
}

private fun lerp(a: Float, b: Float, t: Float) = a + (b - a) * t

/** A CSS-style cubic Bézier easing curve. */
private fun bezier(x1: Float, y1: Float, x2: Float, y2: Float): (Float) -> Float = { x ->
    if (x <= 0f) {
        0f
    } else if (x >= 1f) {
        1f
    } else {
        var t = x
        repeat(10) {
            val mt = 1 - t
            val bx = 3 * mt * mt * t * x1 + 3 * mt * t * t * x2 + t * t * t
            val dx = 3 * mt * mt * x1 + 6 * mt * t * (x2 - x1) + 3 * t * t * (1 - x2)
            if (abs(dx) > 1e-6f) t = (t - (bx - x) / dx).coerceIn(0f, 1f)
        }
        val mt = 1 - t
        3 * mt * mt * t * y1 + 3 * mt * t * t * y2 + t * t * t
    }
}

/** The keyboard's own switch curve (`PathInterpolator(0.2, 0, 0, 1)`). */
private val EMPHASIZED = bezier(0.2f, 0f, 0f, 1f)
private val STANDARD = bezier(0.4f, 0f, 0.2f, 1f)
private val ACCELERATE = bezier(0.4f, 0f, 1f, 1f)
private val DECELERATE = bezier(0f, 0f, 0.2f, 1f)

private fun catmullRom(p0: Float, p1: Float, p2: Float, p3: Float, t: Float): Float {
    val t2 = t * t
    val t3 = t2 * t
    return 0.5f * (2 * p1 + (p2 - p0) * t + (2 * p0 - 5 * p1 + 4 * p2 - p3) * t2 + (3 * p1 - p0 - 3 * p2 + p3) * t3)
}

/** A fixed pseudo-random number in -1..1 for [seed], so every render is the same. */
private fun noise(seed: Int): Float {
    var x = seed * -0x61c88647 + 0x3c6ef372
    x = x xor (x ushr 15)
    x *= -0x7a143589
    x = x xor (x ushr 13)
    x *= -0x3d4d51cb
    x = x xor (x ushr 16)
    return (x and 0xFFFF) / 32767.5f - 1f
}

/** Convex hull (Andrew's monotone chain). */
private fun hull(points: List<Pair<Float, Float>>): List<Pair<Float, Float>> {
    val ps = points.sortedWith(compareBy({ it.first }, { it.second }))
    fun cross(o: Pair<Float, Float>, a: Pair<Float, Float>, b: Pair<Float, Float>) =
        (a.first - o.first) * (b.second - o.second) - (a.second - o.second) * (b.first - o.first)
    val lower = ArrayList<Pair<Float, Float>>()
    for (p in ps) {
        while (lower.size >= 2 && cross(lower[lower.size - 2], lower.last(), p) <= 0f) lower.removeAt(lower.size - 1)
        lower += p
    }
    val upper = ArrayList<Pair<Float, Float>>()
    for (p in ps.asReversed()) {
        while (upper.size >= 2 && cross(upper[upper.size - 2], upper.last(), p) <= 0f) upper.removeAt(upper.size - 1)
        upper += p
    }
    return lower.dropLast(1) + upper.dropLast(1)
}
