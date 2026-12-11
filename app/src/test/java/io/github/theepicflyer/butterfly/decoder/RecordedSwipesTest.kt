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

    companion object {
        /**
         * Just below the combined score, 75.4% of 556. `collected-2026-12-04.jsonl` (137 swipes,
         * 80 folded and 57 split, mostly two thumbs) scores 76.6%; `-2` (19 swipes) 94.7%;
         * `collected-2026-12-11.jsonl` (408, 242 folded and 166 split, 0.15.0 with lm-2) 74.0%.
         * Some labels in all three were moved by hand to the word actually swiped. In the first,
         * the screen counted words in the field, and unfolding mid-phrase lost one. In the second,
         * it counted only swipes, so words tapped with two thumbs ("the", "is", "of") were missed.
         * Now swipes and tapped words both count, but in the third 29 labels in seven phrases had
         * still slipped by a word or two (the phone's candidates were the neighboring words, in
         * runs): 21 were moved, with the original in `was`, and 8 that couldn't be placed have no
         * label (skipped).
         */
        const val MIN_TOP1 = 0.75

        /**
         * With the language model (see [recordedSwipesWithContext]): just below 82.9% of 556
         * with butterfly-lm-3 (44M, distilled from lm-2, 8-bit, through the app's runtime; lm-2
         * scored 83.1%).
         */
        const val MIN_TOP1_LM = 0.82
    }
}
