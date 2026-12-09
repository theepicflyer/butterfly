package io.github.theepicflyer.butterfly.decoder

import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/**
 * Re-decodes swipes recorded on a phone ("Record swipes" in settings) and reports accuracy:
 * ./gradlew :app:testDebugUnitTest --tests '*ReplayTest*' -Dreplay=/path/to/butterfly-swipes.jsonl -i
 * -Dreplay may also be a folder of recordings; relative paths start at app/, so
 * -Dreplay=src/test/recordings replays the checked-in ones (see [RecordedSwipesTest]).
 * Add -Dgrid='sigma=0.3;lm=1.2|sigma=0.4' to compare settings (same keys as DecoderAccuracyTest.tune).
 * Add -Dexplain='37:currency,chevy;90:chou' to print the cost breakdown of words for recorded
 * swipes (by line number from 0, or the "idx" field if the file has one).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ReplayTest {
    @Test
    fun replay() {
        val path = System.getProperty("replay")
        assumeTrue(path != null)
        val root = File(path!!)
        val files = if (root.isDirectory) root.listFiles { f -> f.name.endsWith(".jsonl") }.orEmpty().sortedBy { it.name } else listOf(root)
        val samples = ArrayList<Recordings.Sample>()
        var unknown = 0
        var noTarget = 0
        for (f in files) {
            val loaded = Recordings.load(f, DecoderAccuracyTest.lex)
            samples.addAll(loaded.samples)
            unknown += loaded.unknown
            noTarget += loaded.noTarget
        }
        println("replay: ${samples.size} swipes (skipped: $noTarget without a known intended word, $unknown not in the dictionary)")
        // What the phone showed, by the version and model that decoded it (newer recordings say).
        val groups = samples.groupBy { s ->
            val model = when {
                s.lm == null -> "no model"
                s.ctx -> "${s.lm}, with its scores"
                else -> "${s.lm}, scores not used"
            }
            "${s.app ?: "app unknown"}, ${if (s.split) "split" else "folded"}, ${if (s.app == null) "model unknown" else model}"
        }
        if (groups.size > 1 || samples.any { it.app != null }) {
            for ((k, g) in groups.entries.sortedBy { it.key }) {
                println("  on the phone, %s: %.1f%% of %d".format(k, 100.0 * g.count { it.shown.equals(it.target, ignoreCase = true) } / g.size, g.size))
            }
        }
        val explain = System.getProperty("explain") ?: ""
        if (explain.isNotBlank()) {
            val dec = GestureDecoder(DecoderAccuracyTest.lex)
            for (item in explain.split(';')) {
                val (line, words) = item.split(':')
                val s = samples.firstOrNull { it.line == line.toInt() } ?: continue
                val top = dec.decode(s.strokes, s.geo, 3)
                println("#$line ${s.target} -> $top")
                dec.explain(s.strokes, s.geo, words.split(',')).forEach { println("    $it") }
            }
            return
        }
        val grid = System.getProperty("grid") ?: ""
        for (cfg in grid.split('|')) {
            val dec = GestureDecoder(DecoderAccuracyTest.lex)
            if (cfg.isNotBlank()) for (kv in cfg.split(';')) {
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
            val score = Recordings.score(dec, samples)
            println("[${cfg.ifBlank { "current settings" }}] $score")
            score.misses.forEach { println("  miss: $it") }
        }
    }
}
