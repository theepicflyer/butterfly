package io.github.theepicflyer.butterfly

import io.github.theepicflyer.butterfly.decoder.DecoderAccuracyTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** The phrases on the collection screen: every word must be one the decoder can produce. */
class CollectPhrasesTest {
    private val phrases = File("src/main/assets/${CollectActivity.PHRASES}").readLines().filter { it.isNotBlank() }

    @Test
    fun everyWordIsInTheDictionary() {
        val missing = phrases.flatMap { it.split(' ') }.filter { DecoderAccuracyTest.lex.find(it) == null }.distinct()
        assertTrue("not in the dictionary: $missing", missing.isEmpty())
    }

    @Test
    fun phrasesArePlainWords() {
        assertTrue(phrases.size >= 100)
        assertEquals(phrases.size, phrases.distinct().size)
        for (p in phrases) {
            // Writing the phrase exactly must count as done, so it can't hold anything normalize drops.
            assertEquals(p, CollectActivity.normalize(p).replace(Regex("\\bi\\b"), "I").replace(Regex("\\bi'"), "I'"))
        }
    }

    @Test
    fun normalizeIgnoresCaseAndSpacing() {
        assertEquals("i'm going to bed", CollectActivity.normalize("  I’m going  to bed "))
        assertEquals(3, CollectActivity.typedWords("I'm going to "))
    }
}
