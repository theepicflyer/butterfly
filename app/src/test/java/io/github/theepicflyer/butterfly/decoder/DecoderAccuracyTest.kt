package io.github.theepicflyer.butterfly.decoder

import io.github.theepicflyer.butterfly.ime.KeyboardModel
import io.github.theepicflyer.butterfly.ime.Page
import io.github.theepicflyer.butterfly.lm.TestModel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.util.Random
import kotlin.math.exp

/**
 * Measures decoding accuracy on simulated gestures. Run with
 * `./gradlew :app:testDebugUnitTest --tests '*DecoderAccuracyTest*' -i` to see the numbers.
 */
class DecoderAccuracyTest {
    companion object {
        val lex: Lexicon by lazy {
            Lexicon().apply { loadBase(File("src/main/assets/words_en.txt").reader()) }
        }

        // Pixel 10 Pro Fold: inner screen ~2076 px wide, cover screen ~1080 px wide, ~2.6 px/dp.
        val splitGeo: KeyGeometry =
            KeyboardModel.place(Page.LETTERS, true, 2076f, 146f, 0.34f, 31f, 0f, 0f).geometry
        val fullGeo: KeyGeometry =
            KeyboardModel.place(Page.LETTERS, false, 1080f, 140f, 0.34f, 31f, 0f, 0f).geometry

        /** The one-row layout ([Layouts.ROW_FULL]), unfolded (split) and folded. */
        val rowSplitGeo: KeyGeometry =
            KeyboardModel.place(Page.LETTERS, true, 2076f, 146f, 0.34f, 21f, 0f, 0f, compact = true).geometry
        val rowFullGeo: KeyGeometry =
            KeyboardModel.place(Page.LETTERS, false, 1080f, 140f, 0.34f, 8f, 0f, 0f, compact = true).geometry

        /** Words drawn in proportion to how often they are used. */
        fun frequencyWeighted(count: Int, seed: Long, top: Int = 20_000): List<String> {
            val n = minOf(top, lex.size)
            val cum = DoubleArray(n)
            var s = 0.0
            for (i in 0 until n) {
                s += exp(lex[i].prior.toDouble() - lex[0].prior)
                cum[i] = s
            }
            val rnd = Random(seed)
            return List(count) {
                val r = rnd.nextDouble() * s
                var lo = 0
                var hi = n - 1
                while (lo < hi) {
                    val mid = (lo + hi) / 2
                    if (cum[mid] < r) lo = mid + 1 else hi = mid
                }
                lex[lo].display
            }
        }

        fun uniform(count: Int, seed: Long, top: Int = 10_000): List<String> {
            val rnd = Random(seed)
            return List(count) { lex[rnd.nextInt(minOf(top, lex.size))].display }
        }
    }

    class Stats(val top1: Double, val top3: Double, val msPerWord: Double, val failures: List<String>) {
        override fun toString() =
            "top1=%.1f%% top3=%.1f%% %.2f ms/word".format(top1 * 100, top3 * 100, msPerWord)
    }

    private fun evaluate(
        dec: GestureDecoder,
        geo: KeyGeometry,
        words: List<String>,
        sided: Boolean,
        seed: Long,
        configure: (GestureSimulator) -> Unit = {},
    ): Stats {
        val sim = GestureSimulator(geo, seed).also(configure)
        var top1 = 0
        var top3 = 0
        var nanos = 0L
        val failures = ArrayList<String>()
        for (w in words) {
            val strokes = if (sided) sim.twoThumbs(w) else sim.oneFinger(w)
            val t = System.nanoTime()
            val res = dec.decode(strokes, geo, 3)
            nanos += System.nanoTime() - t
            val rank = res.indexOfFirst { it.entry.display == w }
            if (rank == 0) top1++ else if (failures.size < 25) failures.add("$w -> ${res.take(3)}")
            if (rank in 0..2) top3++
        }
        return Stats(top1.toDouble() / words.size, top3.toDouble() / words.size, nanos / 1e6 / words.size, failures)
    }

    @Test
    fun twoThumbsOnSplitLayout() {
        val dec = GestureDecoder(lex)
        dec.decode(GestureSimulator(splitGeo, 0).twoThumbs("warmup"), splitGeo) // build tables
        val freq = evaluate(dec, splitGeo, frequencyWeighted(600, 1), sided = true, seed = 2)
        val unif = evaluate(dec, splitGeo, uniform(600, 3), sided = true, seed = 4)
        println("two thumbs, split, frequency-weighted: $freq")
        println("two thumbs, split, uniform top-10k:    $unif")
        unif.failures.take(12).forEach { println("  miss: $it") }
        assertTrue("frequency-weighted top-1 $freq", freq.top1 >= 0.90)
        assertTrue("uniform top-3 $unif", unif.top3 >= 0.92)
    }

    @Test
    fun oneFingerOnFullLayout() {
        val dec = GestureDecoder(lex)
        dec.decode(GestureSimulator(fullGeo, 0).oneFinger("warmup"), fullGeo)
        val freq = evaluate(dec, fullGeo, frequencyWeighted(600, 5), sided = false, seed = 6)
        val unif = evaluate(dec, fullGeo, uniform(600, 7), sided = false, seed = 8)
        println("one finger, full, frequency-weighted: $freq")
        println("one finger, full, uniform top-10k:    $unif")
        unif.failures.take(12).forEach { println("  miss: $it") }
        assertTrue("frequency-weighted top-1 $freq", freq.top1 >= 0.83)
        assertTrue("uniform top-3 $unif", unif.top3 >= 0.89)
    }

    /**
     * [GestureDecoder.Params.prune] only skips words that can't make the list: the eight results
     * the keyboard asks for are the same with it off, on every layout, one finger and two thumbs.
     */
    @Test
    fun pruningChangesNothing() {
        val on = GestureDecoder(lex)
        val off = GestureDecoder(lex).apply { params.prune = false }
        for ((geo, seed) in listOf(splitGeo to 41L, fullGeo to 42L, rowSplitGeo to 43L, rowFullGeo to 44L)) {
            val sim = GestureSimulator(geo, seed).apply { posSd = 0.25 }
            for ((i, w) in (uniform(60, seed) + frequencyWeighted(60, seed)).withIndex()) {
                val strokes = if (i % 2 == 0) sim.twoThumbs(w) else sim.oneFinger(w)
                val a = on.decode(strokes, geo, 8)
                val b = off.decode(strokes, geo, 8)
                assertEquals("$w", b.map { it.entry.display }, a.map { it.entry.display })
                for (j in a.indices) assertEquals("$w", b[j].score, a[j].score, 1e-4f)
            }
        }
    }

    @Test
    fun twoThumbsOnFullLayout() {
        val dec = GestureDecoder(lex)
        val freq = evaluate(dec, fullGeo, frequencyWeighted(400, 9), sided = true, seed = 10)
        println("two thumbs, full, frequency-weighted: $freq")
        assertTrue("frequency-weighted top-1 $freq", freq.top1 >= 0.87)
    }

    /**
     * The words of the collection phrases, each decoded with and without the phrase before it
     * through the language model, as the keyboard does once the model is installed. Skipped
     * without the model.
     */
    @Test
    fun withContext() {
        TestModel.assume()
        val phrases = File("src/main/assets/phrases_en.txt").readLines().filter { it.isNotBlank() }
        val dec = GestureDecoder(lex)
        val cases = listOf(
            Triple("two thumbs, split", splitGeo, true),
            Triple("one finger, full", fullGeo, false),
            Triple("two thumbs, one row, split", rowSplitGeo, true),
            Triple("one finger, one row, full", rowFullGeo, false),
        )
        for ((name, geo, sided) in cases) {
            val sim = GestureSimulator(geo, 31)
            var n = 0
            var plain = 0
            var withLm = 0
            val fixed = ArrayList<String>()
            val broken = ArrayList<String>()
            for (p in phrases) {
                val words = p.split(' ').map { lex.find(it)!! }
                for ((i, e) in words.withIndex()) {
                    val before = words.take(i).mapIndexed { j, w -> if (j == 0) w.display.replaceFirstChar { it.uppercaseChar() } else w.display }
                    val strokes = if (sided) sim.twoThumbs(e.display) else sim.oneFinger(e.display)
                    val a = dec.decode(strokes, geo, 3).firstOrNull()?.entry
                    val b = dec.decode(strokes, geo, 3, TestModel.context(lex, before.joinToString(" "))).firstOrNull()?.entry
                    n++
                    if (a === e) plain++
                    if (b === e) withLm++
                    if (a !== e && b === e) fixed.add("${before.takeLast(3).joinToString(" ")} [${e.display}] (was ${a?.display})")
                    if (a === e && b !== e) broken.add("${before.takeLast(3).joinToString(" ")} [${e.display}] (now ${b?.display})")
                }
            }
            println("$name: top-1 %.1f%% without the model, %.1f%% with it, of %d words".format(100.0 * plain / n, 100.0 * withLm / n, n))
            println("  fixed: ${fixed.take(8)}")
            println("  broken: ${broken.take(8)}")
            assertTrue("$name: $withLm < $plain", withLm >= plain)
        }
    }

    /** "from" and "form" use the same keys per thumb; only the order the thumbs land differs. */
    @Test
    fun timingSeparatesFromAndForm() {
        val dec = GestureDecoder(lex)
        for ((word, other) in listOf("from" to "form", "form" to "from")) {
            var wins = 0
            var lost = 0
            for (seed in 0 until 40L) {
                val sim = GestureSimulator(splitGeo, seed).apply { timeJitterMs = 15.0 }
                val res = dec.decode(sim.twoThumbs(word), splitGeo, 3)
                if (res.firstOrNull()?.entry?.display == word) wins++
                if (res.none { it.entry.display == other || it.entry.display == word }) lost++
            }
            println("$word decoded correctly $wins/40, neither in top 3: $lost")
            assertTrue("$word: $wins/40", wins >= 32)
            // One miss allowed: with the staggered split, seed 24's F and R points both land on
            // the F/R border, so the left stroke barely moves and reads as a tap on R ("room").
            assertTrue("$word: neither in top 3 for $lost/40", lost <= 1)
        }
    }

    @Test
    fun tapCorrection() {
        val tc = TapCorrector(lex)
        val sim = GestureSimulator(fullGeo, 11)
        var ok = 0
        val words = frequencyWeighted(400, 12).filter { it.length >= 3 && "'" !in it }
        for (w in words) {
            val (xs, ys) = sim.taps(w, 0.35)
            if (tc.correct(xs, ys, fullGeo, 3).firstOrNull()?.entry?.display == w) ok++
        }
        val acc = ok.toDouble() / words.size
        println("tap correction top-1: %.1f%%".format(acc * 100))
        assertTrue(acc >= 0.95)
    }

    @Test
    fun singleTapAndApostrophes() {
        val dec = GestureDecoder(lex)
        val sim = GestureSimulator(splitGeo, 13).apply { posSd = 0.1 }
        val res = dec.decode(sim.twoThumbs("dont"), splitGeo, 3).map { it.entry.display }
        assertEquals("don't", res.first())
    }

    /**
     * The one-row layout: only left-right position counts, so it reads less than the others.
     * Simulated aim is as sloppy as on the other layouts (0.28 key widths), so these numbers
     * are a floor; aiming at small letters is likely more careful.
     */
    @Test
    fun oneRowLayouts() {
        val dec = GestureDecoder(lex)
        val cases = listOf(
            Triple("two thumbs, one row, split", rowSplitGeo, true),
            Triple("one finger, one row, full", rowFullGeo, false),
            Triple("two thumbs, one row, full", rowFullGeo, true),
        )
        val floors = listOf(0.72, 0.58, 0.70)
        for ((i, c) in cases.withIndex()) {
            val (name, geo, sided) = c
            val freq = evaluate(dec, geo, frequencyWeighted(400, 41), sided, seed = 42)
            val unif = evaluate(dec, geo, uniform(400, 43), sided, seed = 44)
            println("$name, frequency-weighted: $freq")
            println("$name, uniform top-10k:    $unif")
            assertTrue("$name: frequency-weighted top-1 $freq", freq.top1 >= floors[i])
        }
    }

    /** Swipes on the one-row layout ignore up-down movement: the same path anywhere on the row is the same word. */
    @Test
    fun oneRowIgnoresHeight() {
        val dec = GestureDecoder(lex)
        val strokes = GestureSimulator(rowFullGeo, 5).apply { posSd = 0.1 }.oneFinger("hello")
        val shifted = strokes.map { s -> Stroke(s.xs, FloatArray(s.size) { s.ys[it] + 0.3f * (it % 3 - 1) }, s.ts) }
        val a = dec.decode(strokes, rowFullGeo, 3).map { it.entry.display }
        val b = dec.decode(shifted, rowFullGeo, 3).map { it.entry.display }
        assertEquals("hello", a.first())
        assertEquals(a, b)
    }

    @Test
    fun oneRowTapCorrection() {
        val tc = TapCorrector(lex)
        val sim = GestureSimulator(rowFullGeo, 11)
        var ok = 0
        val words = frequencyWeighted(400, 12).filter { it.length >= 3 && "'" !in it }
        for (w in words) {
            val (xs, ys) = sim.taps(w, 0.2)
            if (tc.correct(xs, ys, rowFullGeo, 3).firstOrNull()?.entry?.display == w) ok++
        }
        val acc = ok.toDouble() / words.size
        println("one-row tap correction top-1: %.1f%%".format(acc * 100))
        assertTrue(acc >= 0.92)
    }

    /**
     * Grid search helper: ./gradlew :app:testDebugUnitTest --tests '*DecoderAccuracyTest.tune' -Dtune=true -i
     * (add -Drow=true for the one-row layouts).
     */
    @Test
    fun tune() {
        assumeTrue(System.getProperty("tune") == "true")
        val words = uniform(300, 21) + frequencyWeighted(200, 22)
        val grid = System.getProperty("grid", "sigma=0.35;lw=0.5;lm=1.0;ew=0;band=0.4")
        for (cfg in grid.split('|')) {
            val dec = GestureDecoder(lex)
            for (kv in cfg.split(';')) {
                val (k, v) = kv.split('=')
                val f = v.toFloat()
                when (k) {
                    "sigma" -> dec.params.sigma = f
                    "lw" -> dec.params.lengthWeight = f
                    "lm" -> dec.params.lmWeight = f
                    "ew" -> dec.params.endpointWeight = f
                    "band" -> dec.params.band = f
                    "samples" -> dec.params.samples = f.toInt()
                    "margin" -> dec.params.endpointMargin = f
                    "cw" -> dec.params.cornerWeight = f
                    "tol" -> dec.params.timingTolMs = f
                    "tmax" -> dec.params.timingMax = f
                    "tscale" -> dec.params.timingScaleMs = f
                    "cr" -> dec.params.crossRadius = f
                    "xw" -> dec.params.crossWeight = f
                    "slack" -> dec.params.orderSlackMs = f
                    "dw" -> dec.params.driftWeight = f
                    "df" -> dec.params.driftFixed = f
                }
            }
            // -Drow=true: the one-row layouts instead.
            val row = System.getProperty("row") == "true"
            val s2 = evaluate(dec, if (row) rowSplitGeo else splitGeo, words, true, 23)
            val s1 = evaluate(dec, if (row) rowFullGeo else fullGeo, words, false, 24)
            println("$cfg  two-thumb: $s2   one-finger: $s1")
        }
    }
}

class MissBreakdownTest {
    @Test
    fun breakdown() {
        assumeTrue(System.getProperty("tune") == "true")
        val lex = DecoderAccuracyTest.lex
        for ((name, geo, sided) in listOf(Triple("one-finger full", DecoderAccuracyTest.fullGeo, false), Triple("two-thumb split", DecoderAccuracyTest.splitGeo, true))) {
            val dec = GestureDecoder(lex)
            dec.params.endpointWeight = 1f
            val sim = GestureSimulator(geo, 31)
            var pruned = 0; var outscored = 0; var ok = 0
            val ex = ArrayList<String>()
            for (w in DecoderAccuracyTest.uniform(300, 30)) {
                val st = if (sided) sim.twoThumbs(w) else sim.oneFinger(w)
                val res = dec.decode(st, geo, 3)
                if (res.firstOrNull()?.entry?.display == w) { ok++; continue }
                val info = dec.explain(st, geo, listOf(w) + res.take(2).map { it.entry.display })
                if (info[0].contains("spatial=1000000") || info[0].contains("E30") || info[0].contains("spatial=Infinity") || info[0].contains("spatial=100000")) { pruned++ } else outscored++
                if (ex.size < 14) ex.add("$w -> ${res.take(3)}\n      " + info.joinToString("\n      "))
            }
            println("$name ok=$ok pruned=$pruned outscored=$outscored")
            ex.forEach { println("  $it") }
        }
    }
}

class TimingDebugTest {
    @Test
    fun timing() {
        assumeTrue(System.getProperty("tune") == "true")
        val geo = DecoderAccuracyTest.splitGeo
        val dec = GestureDecoder(DecoderAccuracyTest.lex)
        for (w in listOf("continue", "potato", "moreover", "bernie", "from", "form")) for (seed in 1L..2L) {
            val sim = GestureSimulator(geo, seed)
            val st = sim.twoThumbs(w)
            val t0 = st.minOf { it.startTime }
            println("$w seed=$seed true=${sim.lastHitTimes.map { it - t0 }} strokes=${st.map { "[${it.startTime - t0}..${it.endTime - t0}]" }}")
            dec.explain(st, geo, listOf(w)).forEach { println("   $it") }
        }
    }
}

class RetraceTest {
    /** Words whose thumb path doubles back along a straight line. */
    @Test
    fun retracedWords() {
        val dec = GestureDecoder(DecoderAccuracyTest.lex)
        val geo = DecoderAccuracyTest.splitGeo
        val words = listOf("there", "here", "were", "where", "these", "the", "he", "we")
        var ok = 0
        var total = 0
        for (w in words) for (seed in 1L..10L) {
            val sim = GestureSimulator(geo, seed).apply { posSd = 0.15 }
            val top = dec.decode(sim.twoThumbs(w), geo, 3).firstOrNull()?.entry?.display
            total++
            if (top == w) ok++ else println("retrace miss: $w -> $top")
        }
        println("retrace words: $ok/$total")
        assertTrue("$ok/$total", ok >= total * 0.8)
    }
}
