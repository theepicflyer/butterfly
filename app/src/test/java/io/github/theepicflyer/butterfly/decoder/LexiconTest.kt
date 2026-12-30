package io.github.theepicflyer.butterfly.decoder

import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File

class LexiconTest {

    private fun full() = Lexicon().apply { loadBase(File("src/main/assets/words_en.txt").reader()) }

    /** Words learned while typing give the same results as a lexicon that had them from the start. */
    @Test
    fun wordsAddedLaterAreIndexedLikeTheRest() {
        // The first and last of the dictionary, one with the letters of a word in it, and new ones.
        val new = listOf("aaa", "zzzzz", "th'e", "ruan", "ruanyang", "hawker", "qzx")
        val later = full()
        later.completions("a", 4)
        later.withLetterCount(4) // both indexes exist now
        val fromStart = full()
        for (w in new) {
            later.add(w, 7f, learned = true)
            fromStart.add(w, 7f, learned = true)
        }
        for (n in 0..Lexicon.MAX_LEN) {
            assertEquals("$n letters", fromStart.withLetterCount(n).toList(), later.withLetterCount(n).toList())
        }
        for (p in new.flatMap { w -> Lexicon.lettersOf(w)!!.let { l -> l.indices.map { l.take(it + 1) } } }) {
            assertEquals(p, fromStart.completions(p, 1000).map { it.display }, later.completions(p, 1000).map { it.display })
        }
    }
}
