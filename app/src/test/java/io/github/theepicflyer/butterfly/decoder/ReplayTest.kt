package io.github.theepicflyer.butterfly.decoder

import org.json.JSONObject
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/**
 * Re-decodes swipes recorded on a phone ("Record swipes" in settings) and reports accuracy:
 * ./gradlew :app:testDebugUnitTest --tests '*ReplayTest*' -Dreplay=/path/to/butterfly-swipes.jsonl -i
 * Add -Dgrid='sigma=0.3;lm=1.2|sigma=0.4' to compare settings (same keys as DecoderAccuracyTest.tune).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ReplayTest {
    private class Sample(val strokes: List<Stroke>, val geo: KeyGeometry, val target: String, val split: Boolean, val shown: String)

    @Test
    fun replay() {
        val path = System.getProperty("replay")
        assumeTrue(path != null)
        val samples = ArrayList<Sample>()
        var unknown = 0
        var noTarget = 0
        File(path!!).forEachLine { line ->
            if (line.isBlank()) return@forEachLine
            val o = JSONObject(line)
            val target = when (o.getString("out")) {
                "kept", "picked" -> o.optString("word")
                else -> if (o.isNull("retyped")) "" else o.getString("retyped")
            }
            if (target.isEmpty()) {
                noTarget++
                return@forEachLine
            }
            if (DecoderAccuracyTest.lex.find(target) == null) {
                unknown++
                return@forEachLine
            }
            val keys = o.getJSONArray("keys")
            val cx = FloatArray(26) { keys.getJSONArray(it).getDouble(0).toFloat() }
            val cy = FloatArray(26) { keys.getJSONArray(it).getDouble(1).toFloat() }
            val ss = o.getJSONArray("strokes")
            val strokes = List(ss.length()) { i ->
                val s = ss.getJSONObject(i)
                val xs = s.getJSONArray("x")
                val ys = s.getJSONArray("y")
                val ts = s.getJSONArray("t")
                Stroke(
                    FloatArray(xs.length()) { xs.getDouble(it).toFloat() },
                    FloatArray(ys.length()) { ys.getDouble(it).toFloat() },
                    LongArray(ts.length()) { ts.getLong(it) },
                )
            }
            val shown = o.getJSONArray("cand").optString(0, "")
            samples.add(Sample(strokes, KeyGeometry(cx, cy), target, o.optBoolean("split"), shown))
        }
        println("replay: ${samples.size} swipes (skipped: $noTarget without a known intended word, $unknown not in the dictionary)")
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
                }
            }
            var top1 = 0
            var top3 = 0
            var shownOk = 0
            val misses = ArrayList<String>()
            for (s in samples) {
                val res = dec.decode(s.strokes, s.geo, 3).map { it.entry.display.lowercase() }
                val rank = res.indexOf(s.target.lowercase())
                if (rank == 0) top1++ else if (misses.size < 40) misses.add("${s.target} -> $res")
                if (rank in 0..2) top3++
                if (s.shown.lowercase() == s.target.lowercase()) shownOk++
            }
            val n = samples.size.coerceAtLeast(1)
            println(
                "[${cfg.ifBlank { "current settings" }}] top1=%.1f%% top3=%.1f%% (on the phone: %.1f%%)"
                    .format(100.0 * top1 / n, 100.0 * top3 / n, 100.0 * shownOk / n),
            )
            misses.forEach { println("  miss: $it") }
        }
    }
}
