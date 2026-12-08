package io.github.theepicflyer.butterfly.lm

import io.github.theepicflyer.butterfly.decoder.DecoderAccuracyTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import kotlin.math.abs
import kotlin.math.exp

class LanguageModelTest {
    @Before
    fun model() = TestModel.assume()

    private fun ids(text: String) = TestModel.model.let { intArrayOf(it.bos) + it.bpe.encode(text) }

    /**
     * Largest difference in probability. The model computes in int8 and one token at a time
     * takes another kernel than several, so the cache changes probabilities by up to about 0.02.
     */
    private fun maxDiff(a: FloatArray, b: FloatArray): Float {
        assertEquals(a.size, b.size)
        return a.indices.maxOf { abs(exp(a[it]) - exp(b[it])) }
    }

    /** Extending, editing and shortening the text reuse what was read and give the same result. */
    @Test
    fun cacheGivesTheSameAsAFreshRun() {
        val m = TestModel.model
        val texts = listOf("See you at the", "See you at the station", "See you in", "See you", "See you in a bit")
        val fresh = texts.map { m.reset(); m.next(ids(it)).copyOf() }
        m.reset()
        var prev = intArrayOf()
        for ((i, t) in texts.withIndex()) {
            val cur = ids(t)
            val lp = m.next(cur)
            var common = 0
            while (common < minOf(prev.size, cur.size) && prev[common] == cur[common]) common++
            assertEquals(t, cur.size - minOf(common, cur.size - 1), m.lastRun)
            assertTrue("$t: ${maxDiff(fresh[i], lp)}", maxDiff(fresh[i], lp) < 0.05f)
            // The same top token, unless two are about tied ("See you in" a / the, tuned model).
            val top = fresh[i].indices.maxBy { fresh[i][it] }
            val cachedTop = lp.indices.maxBy { lp[it] }
            assertTrue(t, cachedTop == top || exp(fresh[i][top]) - exp(fresh[i][cachedTop]) < 0.05f)
            prev = cur
        }
        m.next(ids("See you in a bit"))
        assertEquals(0, m.lastRun)
    }

    @Test
    fun likelyNextWords() {
        val lex = DecoderAccuracyTest.lex
        fun top(text: String, n: Int = 5) = TestModel.top(lex, text, n).also { println("\"$text\" -> $it") }
        assertEquals("you", top("Thank").first())
        // Printed to compare models: the stock one gives "Talk to you" "about" before "later".
        for (t in listOf("Talk to you", "See you", "Let me", "How are")) top(t)
        assertEquals("birthday", top("Happy").first())
        assertTrue(top("I'm going to the").any { it in setOf("store", "gym", "beach", "park", "movies") })
        // At the start of the text, the words a message starts with, if the model was trained
        // on messages; the keyboard doesn't ask other models (see LanguageModel.startsText).
        val start = top("", 10)
        if (TestModel.model.startsText) assertTrue(start.toString(), start.any { it in setOf("I", "Hi", "Hey") })
        // Probabilities over the dictionary add up to about 1 (some mass is on words it lacks).
        val sum = TestModel.probabilities(lex, "We should meet").sum()
        assertTrue("sum $sum", sum in 0.5f..1.05f)
    }

    /** The cases from the issue: the context decides between words that swipe alike. */
    @Test
    fun contextSeparatesLookalikes() {
        val lex = DecoderAccuracyTest.lex
        fun prefers(text: String, word: String, other: String) {
            val p = TestModel.priors(lex, text)
            val a = p[lex.find(word)!!.index]
            val b = p[lex.find(other)!!.index]
            println("\"$text\": $word %.2f, $other %.2f".format(a, b))
            assertTrue("\"$text\": $word $a vs $other $b", a > b)
        }
        prefers("I'll ask", "Claude", "clause")
        prefers("Read this", "clause", "Claude")
        prefers("I got it", "from", "form")
        prefers("Please fill out the", "form", "from")
        prefers("I'm interested", "in", "on")
        prefers("On the other", "hand", "band")
        prefers("What time is the", "meeting", "melting")
    }

    @Test
    fun timing() {
        val m = TestModel.model
        val text = "Hey, are we still on for dinner tonight? I was thinking we could try the new place"
        m.reset()
        m.next(ids(text))
        val reps = 10
        var t = System.nanoTime()
        repeat(reps) { m.reset(); m.next(ids(text)) }
        val scratch = (System.nanoTime() - t) / 1e6 / reps
        t = System.nanoTime()
        repeat(reps) { m.next(ids("$text on")); m.next(ids(text)) }
        val step = (System.nanoTime() - t) / 1e6 / (2 * reps)
        println("${ids(text).size} tokens from scratch: %.1f ms; one token with the cache: %.1f ms (desktop, 4 threads)".format(scratch, step))
    }
}
