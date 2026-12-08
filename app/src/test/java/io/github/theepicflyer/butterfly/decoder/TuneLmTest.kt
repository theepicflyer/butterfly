package io.github.theepicflyer.butterfly.decoder

import io.github.theepicflyer.butterfly.lm.TestModel
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/**
 * Grid search over the model's weight λ ([io.github.theepicflyer.butterfly.lm.WordScores.LAMBDA])
 * and the decoder's prior weight, on the collection phrases (simulated, three layouts) and the
 * recorded swipes, each read with the phrase before it:
 * `./gradlew :app:testDebugUnitTest --tests '*TuneLmTest*' -Dtune=true`, numbers in the test
 * report's output. λ = 0 is without the model. Both sets are everyday words, so they favor strong
 * priors: check `DecoderAccuracyTest`'s uniform top-10k words before raising the prior weight.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class TuneLmTest {
    @Test
    fun tune() {
        assumeTrue(System.getProperty("tune") == "true")
        TestModel.assume()
        val lex = DecoderAccuracyTest.lex
        val scores = TestModel.scores(lex)
        class Case(val strokes: List<Stroke>, val geo: KeyGeometry, val target: Lexicon.Entry, val p: FloatArray?, val set: String)
        val cases = ArrayList<Case>()
        val phrases = File("src/main/assets/phrases_en.txt").readLines().filter { it.isNotBlank() }
        val pCache = HashMap<String, FloatArray?>()
        fun probs(before: String) = pCache.getOrPut(before) { if (before.isEmpty()) null else TestModel.probabilities(lex, before, true) }
        for ((set, geo, sided) in listOf(Triple("split2", DecoderAccuracyTest.splitGeo, true), Triple("full1", DecoderAccuracyTest.fullGeo, false), Triple("row1", DecoderAccuracyTest.rowFullGeo, false))) {
            val sim = GestureSimulator(geo, 77)
            for (p in phrases) {
                val words = p.split(' ').map { lex.find(it)!! }
                for ((i, e) in words.withIndex()) {
                    val before = words.take(i).mapIndexed { j, w -> if (j == 0) w.display.replaceFirstChar { it.uppercaseChar() } else w.display }.joinToString(" ")
                    cases.add(Case(if (sided) sim.twoThumbs(e.display) else sim.oneFinger(e.display), geo, e, probs(before), set))
                }
            }
        }
        for (f in Recordings.dir.listFiles { f -> f.name.endsWith(".jsonl") }.orEmpty()) {
            for (s in Recordings.load(f, lex).samples) {
                if (s.before == null) continue
                cases.add(Case(s.strokes, s.geo, lex.find(s.target)!!, probs(s.before), "rec"))
            }
        }
        val sets = cases.map { it.set }.distinct()
        for (lambda in listOf(0f, 0.5f, 0.7f, 0.8f, 0.9f, 0.95f)) {
            for (lm in listOf(0.8f, 1.1f, 1.4f)) {
                val dec = GestureDecoder(lex).apply { params.lmWeight = lm }
                val ok = HashMap<String, Int>()
                val n = HashMap<String, Int>()
                val prCache = HashMap<FloatArray, FloatArray>()
                for (c in cases) {
                    val ctx = c.p?.let { p -> prCache.getOrPut(p) { scores.priors(p, true, lambda) } }
                    val top = dec.decode(c.strokes, c.geo, 3, if (lambda == 0f) null else ctx).firstOrNull()?.entry
                    n.merge(c.set, 1, Int::plus)
                    if (top === c.target) ok.merge(c.set, 1, Int::plus)
                }
                println("lambda=$lambda lm=$lm  " + sets.joinToString("  ") { "$it %.1f".format(100.0 * (ok[it] ?: 0) / n[it]!!) })
            }
        }
    }
}
