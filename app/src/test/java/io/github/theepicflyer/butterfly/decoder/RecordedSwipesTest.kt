package io.github.theepicflyer.butterfly.decoder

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

    companion object {
        /**
         * Just below the combined score, 78.8% of 156. `collected-2026-12-04.jsonl` (137 swipes,
         * 80 folded and 57 split, mostly two thumbs) scores 76.6%; `-2` (19 swipes) 94.7%.
         * Some labels in both were moved by hand to the word actually swiped. In the first, the
         * screen counted words in the field, and unfolding mid-phrase lost one. In the second, it
         * counted only swipes, so words tapped with two thumbs ("the", "is", "of") were missed.
         * Now swipes and tapped words both count.
         */
        const val MIN_TOP1 = 0.78
    }
}
