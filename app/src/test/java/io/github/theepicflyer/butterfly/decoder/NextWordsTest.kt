package io.github.theepicflyer.butterfly.decoder

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.StringReader

class NextWordsTest {
    private fun words(vararg w: String) = Lexicon().apply {
        loadBase(StringReader(w.joinToString("") { "$it\t500\n" }))
    }

    private val table = """
        thank	you:668 the:35 goodness:8
        its	own:38 a:8 not:5
    """.trimIndent()

    @Test
    fun predictsFromTheTableBestFirst() {
        val lex = words("thank", "you", "the", "goodness", "its", "it's", "own", "a", "not")
        val next = NextWords(lex).apply { loadBase(StringReader(table)) }
        assertEquals(listOf("you", "the", "goodness"), next.predict("Thank", 5).map { it.display })
        assertEquals(listOf("you", "the"), next.predict("thank", 2).map { it.display })
        assertTrue(next.predict("goodness", 5).isEmpty())
        assertTrue(next.predict("unknown", 5).isEmpty())
    }

    @Test
    fun typedPairsComeFirstAndBlockedWordsNever() {
        val lex = words("thank", "you", "the", "goodness", "heavens")
        val next = NextWords(lex).apply { loadBase(StringReader(table)) }
        // Typed once, a pair beats all but the strongest pairs in the table.
        assertTrue(next.learn("thank", "heavens"))
        assertEquals(listOf("you", "heavens", "the", "goodness"), next.predict("thank", 5).map { it.display })
        assertFalse(next.learn("thank", "nonword"))
        lex.find("heavens")!!.blocked = true
        assertEquals(listOf("you", "the", "goodness"), next.predict("thank", 5).map { it.display })

        val saved = next.learnedPairs()
        assertEquals(listOf(Triple("thank", "heavens", 1)), saved)
        next.forgetLearned()
        assertTrue(next.learnedPairs().isEmpty())
        for ((a, b, n) in saved) next.restore(a, b, n)
        assertEquals(saved, next.learnedPairs())
    }

    @Test
    fun bundledTable() {
        val lex = Lexicon().apply { loadBase(File("src/main/assets/words_en.txt").reader()) }
        val next = NextWords(lex).apply { loadBase(File("src/main/assets/bigrams_en.txt").reader()) }
        assertEquals("you", next.predict("thank", 3).first().display)
        assertEquals("know", next.predict("don't", 3).first().display)
        assertEquals("to", next.predict("going", 3).first().display)
        // The source has no apostrophes; "it's" and "its" were counted together, so neither
        // "it's" nor "I'll" (counted with "ill") gets the other's next words.
        assertTrue(next.predict("it's", 3).isEmpty())
    }
}
