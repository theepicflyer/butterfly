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
        // Lowercase words ("I" aside) and single spaces: each word is a swipe's label as it stands.
        fun plain(w: String) = w.isNotEmpty() && w.all { it in 'a'..'z' || it == '\'' }
        for (p in phrases) {
            for (w in p.split(' ')) assertTrue(p, plain(w) || w == "I" || w.startsWith("I'") && plain(w.drop(1)))
        }
    }
}
