package io.github.theepicflyer.butterfly.lm

import org.junit.Assert.assertArrayEquals
import org.junit.Before
import org.junit.Test
import java.io.File

/** Bpe's merge table and its shortcut for words, against plain BPE on every dictionary word. */
class BpeWordsTest {
    @Before
    fun model() = TestModel.assume()

    @Test
    fun dictionaryWordsMatchPlainBpe() {
        val d = TestModel.dir!!
        val tokens = File(d, LanguageModel.TOKENS).readLines().let { if (it.lastOrNull() == "") it.dropLast(1) else it }
        val merges = File(d, LanguageModel.MERGES).readLines().filter { it.isNotEmpty() }
        val bpe = Bpe(tokens, merges)
        val plain = PlainBpe(tokens, merges)
        val words = File("src/main/assets/words_en.txt").readLines().map { it.substringBefore('\t') }
        for (w in words) {
            // The spellings WordScores encodes.
            for (v in setOf(w, w.lowercase(), w.lowercase().replaceFirstChar { it.uppercaseChar() })) {
                for (t in listOf(v, " $v")) {
                    val ids = bpe.encode(t)
                    assertArrayEquals(t, plain.encode(t), ids)
                    assertArrayEquals(t, bpe.encodeByPattern(t), ids)
                }
            }
        }
    }

    /** Byte-level BPE the plain way (HashMaps, a new array per merge), as Bpe first did it. */
    private class PlainBpe(tokens: List<String>, merges: List<String>) {
        private val ids = HashMap<String, Int>()
        private val ranks = HashMap<Pair<Int, Int>, Int>()

        init {
            for ((i, t) in tokens.withIndex()) ids.putIfAbsent(t, i)
            for ((r, m) in merges.withIndex()) {
                val (a, b) = m.split(' ', limit = 2)
                val ia = ids[a] ?: continue
                val ib = ids[b] ?: continue
                if (ids[a + b] == null) continue
                ranks.putIfAbsent(ia to ib, r)
            }
        }

        private val byteChar = CharArray(256).also { out ->
            val printable = (('!'.code..'~'.code) + ('¡'.code..'¬'.code) + ('®'.code..'ÿ'.code)).toSet()
            var extra = 0
            for (b in 0 until 256) out[b] = (if (b in printable) b else 256 + extra++).toChar()
        }

        fun encode(text: String): IntArray {
            val out = ArrayList<Int>()
            var start = 0
            for (i in text.indices) {
                if (text[i] in '0'..'9') {
                    if (i > start) run(text.substring(start, i), out)
                    piece(text.substring(i, i + 1), out)
                    start = i + 1
                }
            }
            if (start < text.length) run(text.substring(start), out)
            return out.toIntArray()
        }

        private fun run(s: String, out: MutableList<Int>) {
            val m = Bpe.PATTERN.matcher(s)
            while (m.find()) piece(m.group(), out)
        }

        private fun piece(p: String, out: MutableList<Int>) {
            var syms = p.toByteArray(Charsets.UTF_8).map { byteChar[it.toInt() and 0xff].toString() }
            while (syms.size > 1) {
                val best = syms.zipWithNext().minByOrNull { (a, b) -> ranks[ids[a]!! to ids[b]!!] ?: Int.MAX_VALUE }!!
                if (ranks[ids[best.first]!! to ids[best.second]!!] == null) break
                val next = ArrayList<String>()
                var i = 0
                while (i < syms.size) {
                    if (i < syms.size - 1 && syms[i] == best.first && syms[i + 1] == best.second) {
                        next.add(best.first + best.second)
                        i += 2
                    } else {
                        next.add(syms[i++])
                    }
                }
                syms = next
            }
            for (s in syms) out.add(ids[s]!!)
        }
    }
}
