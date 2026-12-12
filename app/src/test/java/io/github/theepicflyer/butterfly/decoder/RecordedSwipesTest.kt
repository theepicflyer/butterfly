package io.github.theepicflyer.butterfly.decoder

import io.github.theepicflyer.butterfly.lm.TestModel
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Re-decodes the real swipes checked into `src/test/recordings/` and fails if top-1 accuracy
 * drops below [MIN_TOP1]. Real thumbs do things the simulator doesn't (crossing the middle,
 * drifting after the last letter, sloppy timing), so this is the main guard on the decoder.
 *
 * Adding a recording: save it from the collection screen (Settings → Collect test swipes), where
 * every swipe already has its "label" (the word it was meant to be), put it in that folder, and
 * reset [MIN_TOP1] to just below the new combined score. Only check in collected recordings: the
 * everyday recording from the settings screen holds what the person actually wrote.
 *
 * Skipped while the folder is empty.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class RecordedSwipesTest {
    @Test
    fun recordedSwipes() {
        val lex = DecoderAccuracyTest.lex
        val files = Recordings.dir.listFiles { f -> f.name.endsWith(".jsonl") }.orEmpty().sortedBy { it.name }
        assumeTrue("no recordings in ${Recordings.dir}", files.isNotEmpty())
        val dec = GestureDecoder(lex)
        var n = 0
        var top1 = 0
        for (f in files) {
            val loaded = Recordings.load(f, lex)
            val score = Recordings.score(dec, loaded.samples)
            println("${f.name}: $score (skipped ${loaded.noTarget} unlabeled, ${loaded.unknown} not in the dictionary)")
            score.misses.forEach { println("  miss: $it") }
            n += score.n
            top1 += score.top1
        }
        val acc = top1.toDouble() / n
        println("all recordings: top1=%.1f%% of %d".format(acc * 100, n))
        assertTrue("recorded swipes top-1 %.1f%% < %.0f%%".format(acc * 100, MIN_TOP1 * 100), acc >= MIN_TOP1)
    }

    /**
     * The same swipes, each read with the phrase before it through the language model, as the
     * keyboard does once the model is installed. Skipped without the model.
     */
    @Test
    fun recordedSwipesWithContext() {
        TestModel.assume()
        val lex = DecoderAccuracyTest.lex
        val files = Recordings.dir.listFiles { f -> f.name.endsWith(".jsonl") }.orEmpty().sortedBy { it.name }
        assumeTrue(files.isNotEmpty())
        val dec = GestureDecoder(lex)
        var n = 0
        var plain = 0
        var withLm = 0
        for (f in files) {
            val samples = Recordings.load(f, lex).samples.filter { it.before != null }
            val without = Recordings.score(dec, samples)
            val with = Recordings.score(dec, samples) { s -> TestModel.context(lex, s.before!!) }
            println("${f.name}: without the model $without")
            println("${f.name}: with the model    $with")
            with.misses.forEach { println("  miss: $it") }
            n += with.n
            plain += without.top1
            withLm += with.top1
        }
        println("all recordings: top1 %.1f%% without the model, %.1f%% with it, of %d".format(100.0 * plain / n, 100.0 * withLm / n, n))
        assertTrue("with the model %d < without %d".format(withLm, plain), withLm >= plain)
        assertTrue("with the model top-1 %.1f%% < %.0f%%".format(100.0 * withLm / n, MIN_TOP1_LM * 100), withLm.toDouble() / n >= MIN_TOP1_LM)
    }

    /**
     * The swipes in the order they were made, each read with what [TouchOffsets] learned from the
     * ones before it (from those whose word was in the top three, as one the person would keep or
     * pick), as the keyboard does. With the language model when it is there.
     */
    @Test
    fun learningWhereThumbsLand() {
        val lex = DecoderAccuracyTest.lex
        val files = Recordings.dir.listFiles { f -> f.name.endsWith(".jsonl") }.orEmpty().sortedBy { it.name }
        assumeTrue(files.isNotEmpty())
        val dec = GestureDecoder(lex)
        val offsets = TouchOffsets()
        val lm = TestModel.dir != null
        var n = 0
        var plain = 0
        var learned = 0
        for (f in files) {
            for (split in listOf(false, true)) {
                var fn = 0
                var fp = 0
                var fl = 0
                for (s in Recordings.load(f, lex).samples.filter { it.split == split }) {
                    val ctx = if (lm && s.before != null) TestModel.context(lex, s.before) else null
                    val target = s.target.lowercase()
                    val before = dec.decode(s.strokes, s.geo, 3, ctx).map { it.entry.display.lowercase() }
                    val after = dec.decode(s.strokes, offsets.apply(s.geo), 3, ctx).map { it.entry.display.lowercase() }
                    fn++
                    if (before.firstOrNull() == target) fp++
                    if (after.firstOrNull() == target) fl++
                    if (target in after) offsets.learn(s.strokes, s.geo, s.target)
                }
                if (fn == 0) continue
                println("%s %s: top1 %.1f%% -> %.1f%% learning where thumbs land, of %d".format(
                    f.name, if (split) "split" else "folded", 100.0 * fp / fn, 100.0 * fl / fn, fn))
                n += fn
                plain += fp
                learned += fl
            }
        }
        println("all recordings (%s the model): top1 %.1f%% -> %.1f%% of %d".format(if (lm) "with" else "without", 100.0 * plain / n, 100.0 * learned / n, n))
        assertTrue("learning gains %d of %d".format(learned - plain, n), learned - plain >= n * MIN_LEARNED_GAIN)
    }

    companion object {
        /**
         * Just below the combined score, 76.3% of 556 (75.4% before `endpointMargin` went from 0.75
         * to 0.9). `collected-2026-12-04.jsonl` (137 swipes, 80 folded and 57 split, mostly two
         * thumbs) scores 78.1%; `-2` (19 swipes) 94.7%; `collected-2026-12-11.jsonl` (408, 242
         * folded and 166 split, 0.15.0 with lm-2) 74.8%.
         * Some labels in all three were moved by hand to the word actually swiped. In the first,
         * the screen counted words in the field, and unfolding mid-phrase lost one. In the second,
         * it counted only swipes, so words tapped with two thumbs ("the", "is", "of") were missed.
         * Now swipes and tapped words both count, but in the third 29 labels in seven phrases had
         * still slipped by a word or two (the phone's candidates were the neighboring words, in
         * runs): 21 were moved, with the original in `was`, and 8 that couldn't be placed have no
         * label (skipped).
         */
        const val MIN_TOP1 = 0.76

        /**
         * With the language model (see [recordedSwipesWithContext]): just below 84.5% of 556
         * with butterfly-lm-3 (44M, distilled from lm-2, 8-bit, through the app's runtime). With
         * the 0.75 `endpointMargin` it scored 82.9%, and lm-2 83.1%.
         */
        const val MIN_TOP1_LM = 0.84

        /**
         * [learningWhereThumbsLand] gains at least this share of the swipes. With butterfly-lm-3:
         * 84.5% -> 89.4% of 556, most of it on the split swipes of 2026-12-11 (77% -> 89%), made
         * with the row stagger off and the right thumb landing where staggered keys would be.
         * With the 0.75 `endpointMargin`: 82.9% -> 87.8%.
         */
        const val MIN_LEARNED_GAIN = 0.03
    }
}
