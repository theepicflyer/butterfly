package io.github.theepicflyer.butterfly.decoder

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.StringReader

class RespellerTest {
    /** Words with zipf × 100, as in words_en.txt. */
    private fun words(vararg w: Pair<String, Int>) = Lexicon().apply {
        loadBase(StringReader(w.joinToString("") { "${it.first}\t${it.second}\n" }))
    }

    private val lex = words(
        "especially" to 520, "specially" to 380, "especial" to 250,
        "receive" to 500, "relieve" to 400, "believe" to 550,
        "their" to 650, "thief" to 380, "there" to 680,
        "occasion" to 450, "hello" to 500, "help" to 580,
        "don't" to 600, "done" to 560, "the" to 773, "tea" to 450,
    )

    private fun suggest(w: String) = Respeller(lex).suggest(w, 5).map { it.entry.display }

    @Test
    fun usualSlipsComeOutFirst() {
        assertEquals("especially", suggest("especiallly").first()) // a doubled letter typed three times
        assertEquals("receive", suggest("recieve").first()) // two letters swapped
        assertEquals("their", suggest("thier").first())
        assertEquals("occasion", suggest("ocasion").first()) // half of a double left out
        assertEquals("hello", suggest("helko").first()) // a neighboring key
        assertEquals("don't", suggest("dont").first()) // the same letters, written another way
        assertEquals("the", suggest("teh").first())
    }

    @Test
    fun theWordItselfIsLeftOut() {
        assertFalse("hello" in suggest("hello"))
        assertFalse("Hello" in suggest("Hello"))
        assertTrue("help" in suggest("hello"))
    }

    @Test
    fun farOffShortAndBlockedWordsAreNot() {
        assertTrue(suggest("xyzzyq").isEmpty())
        assertTrue(suggest("te").isEmpty()) // under 3 letters: dozens of words are one key off
        assertFalse("help" in suggest("heplqz")) // more than 2 edits
        lex.find("especially")!!.blocked = true
        assertFalse("especially" in suggest("especiallly"))
        lex.find("especially")!!.blocked = false
    }

    @Test
    fun fourLetterWordsGetOneEditAtMost() {
        // "hepl" -> "help" is one swap; "hlep" is a swap too, but "hxxp" is two replacements.
        assertEquals("help", suggest("hepl").first())
        assertTrue(suggest("hxxp").isEmpty())
    }
}
