package io.github.theepicflyer.butterfly.decoder

import java.io.BufferedReader
import java.io.Reader

/**
 * Likely next words after a word: a fixed table of common pairs (`assets/bigrams_en.txt`,
 * built by `tools/build_bigrams.py`) plus the pairs the user has typed.
 */
class NextWords(private val lexicon: Lexicon) {
    private class Followers(val words: Array<Lexicon.Entry>, val p: FloatArray)

    private val base = HashMap<Lexicon.Entry, Followers>()

    /** Times the user typed each word right after another. */
    private val user = HashMap<Lexicon.Entry, HashMap<Lexicon.Entry, Int>>()
    private var userPairs = 0

    /** Loads "word<TAB>next:p next:p ..." lines (p in thousandths). Call after the dictionary. */
    fun loadBase(reader: Reader) {
        BufferedReader(reader).useLines { lines ->
            for (line in lines) {
                val tab = line.indexOf('\t')
                if (tab <= 0) continue
                val prev = lexicon.find(line.substring(0, tab)) ?: continue
                val words = ArrayList<Lexicon.Entry>()
                val p = ArrayList<Float>()
                for (item in line.substring(tab + 1).split(' ')) {
                    val colon = item.lastIndexOf(':')
                    if (colon <= 0) continue
                    val e = lexicon.find(item.substring(0, colon)) ?: continue
                    words.add(e)
                    p.add((item.substring(colon + 1).toIntOrNull() ?: 1) / 1000f)
                }
                if (words.isNotEmpty()) base[prev] = Followers(words.toTypedArray(), p.toFloatArray())
            }
        }
    }

    /**
     * Up to [limit] words likely to follow [prev], best first. A pair the user typed n times out
     * of N after [prev] adds n / (N + 2) to the table's probability: once is 1/3, which beats
     * all but the strongest pairs ("thank you" is 0.67). Blocked words are left out.
     */
    fun predict(prev: String, limit: Int): List<Lexicon.Entry> {
        val e = lexicon.find(prev) ?: return emptyList()
        val score = HashMap<Lexicon.Entry, Float>()
        val followers = base[e]
        if (followers != null) {
            for (i in followers.words.indices) score[followers.words[i]] = followers.p[i]
        }
        user[e]?.let { counts ->
            val total = counts.values.sum()
            for ((next, n) in counts) score[next] = (score[next] ?: 0f) + n.toFloat() / (total + 2)
        }
        return score.entries.asSequence()
            .filter { !it.key.blocked && it.key !== e }
            .sortedByDescending { it.value }
            .take(limit)
            .map { it.key }
            .toList()
    }

    /** Records that the user typed [next] right after [prev]. Both must be dictionary words. */
    fun learn(prev: String, next: String): Boolean {
        val a = lexicon.find(prev) ?: return false
        val b = lexicon.find(next) ?: return false
        if (a === b || a.blocked || b.blocked) return false
        val counts = user.getOrPut(a) { HashMap() }
        val n = counts[b]
        if (n == null && userPairs >= MAX_USER_PAIRS) return false
        if (n == null) userPairs++
        counts[b] = minOf((n ?: 0) + 1, 10_000)
        return true
    }

    /** Sets a learned pair's count, from the saved file. */
    fun restore(prev: String, next: String, count: Int) {
        val a = lexicon.find(prev) ?: return
        val b = lexicon.find(next) ?: return
        if (a === b || count <= 0) return
        val counts = user.getOrPut(a) { HashMap() }
        if (counts.put(b, count) == null) userPairs++
    }

    fun forgetLearned() {
        user.clear()
        userPairs = 0
    }

    /** Every learned pair as (prev, next, count), for saving. */
    fun learnedPairs(): List<Triple<String, String, Int>> =
        user.flatMap { (a, counts) -> counts.map { (b, n) -> Triple(a.display, b.display, n) } }

    companion object {
        /** New pairs stop being learned past this many (about 1 MB of memory). */
        const val MAX_USER_PAIRS = 50_000
    }
}
