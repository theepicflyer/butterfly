package io.github.theepicflyer.butterfly.decoder

import java.io.BufferedReader
import java.io.Reader
import kotlin.math.ln

/**
 * Word list with unigram frequencies plus the user's own words.
 *
 * Entries are never removed (indices stay stable for the decoders); hiding a word sets
 * [Entry.blocked] instead.
 */
class Lexicon {
    /** [index]: position in the lexicon (entries are never removed, so it stays put). */
    class Entry(display: String, val letters: String, val basePrior: Float, val learned: Boolean, val index: Int) {
        /** The form shown and committed, e.g. "don't", "iPhone" or "Ruan". */
        var display: String = display

        /** The form in the dictionary file (or as first learned), before the user's capitals. */
        var baseDisplay: String = display

        /** Hidden from gesture results and corrections (offensive or removed by the user). */
        var blocked = false
        var userBlocked = false

        /** How many times the user has committed this word. */
        var userCount = 0

        /** Key index (0..25) of every letter. */
        val keys: ByteArray = ByteArray(letters.length) { (letters[it] - 'a').toByte() }

        /** The letters in it, one bit each: a quick check for words that can't be alike ([Respeller]). */
        val mask: Int = keys.fold(0) { m, k -> m or (1 shl k.toInt()) }

        /** Extra prior for words the user types often. */
        val userBoost: Float
            get() = if (userCount > 0) USER_BOOST * ln(1f + userCount) else 0f

        /** Log-probability-like prior in nats; higher is more likely. */
        val prior: Float
            get() = basePrior + userBoost
    }

    private val list = ArrayList<Entry>(90_000)
    private val byKey = HashMap<String, Entry>(140_000)
    private var sortedByLetters: IntArray? = null
    private var byLength: Array<IntArray>? = null

    val size: Int get() = list.size
    operator fun get(i: Int): Entry = list[i]

    /**
     * Prior of entry [i]: from [context] (priors for the words that fit the text before the
     * cursor, from the language model, indexed like the lexicon) when it has one for [i], else
     * the word's own frequency; plus the user's boost either way.
     */
    fun prior(i: Int, context: FloatArray?): Float {
        val e = list[i]
        return if (context != null && i < context.size) context[i] + e.userBoost else e.prior
    }

    /** Case-insensitive lookup by display form. */
    fun find(word: String): Entry? = byKey[word.lowercase()]

    /** Loads "word<TAB>zipf*100" lines. The word is in its usual case ("the", "Claude", "iPhone"). */
    fun loadBase(reader: Reader) {
        BufferedReader(reader).useLines { lines ->
            for (line in lines) {
                val tab = line.indexOf('\t')
                if (tab <= 0) continue
                val word = line.substring(0, tab)
                val zipf = line.substring(tab + 1).trim().toIntOrNull() ?: continue
                add(word, zipf / 100f * LN10, learned = false)
            }
        }
    }

    /** Adds a word, or returns the existing entry. Returns null if it has no a-z letters or other symbols. */
    fun add(word: String, prior: Float, learned: Boolean): Entry? {
        byKey[word.lowercase()]?.let { return it }
        val letters = lettersOf(word) ?: return null
        val e = Entry(word, letters, prior, learned, list.size)
        list.add(e)
        byKey[word.lowercase()] = e
        // Put the word in the indexes rather than rebuilding them: a rebuild is a sort of the whole
        // dictionary on the main thread, at the key press after each newly learned word.
        sortedByLetters = sortedByLetters?.let { inserted(it, firstAfter(it, letters), e.index) }
        byLength?.let { it[letters.length] = inserted(it[letters.length], it[letters.length].size, e.index) }
        return e
    }

    /** The position in [sorted] after every entry whose letters are [letters] or come before them. */
    private fun firstAfter(sorted: IntArray, letters: String): Int {
        var lo = 0
        var hi = sorted.size
        while (lo < hi) {
            val mid = (lo + hi) ushr 1
            if (list[sorted[mid]].letters <= letters) lo = mid + 1 else hi = mid
        }
        return lo
    }

    private fun inserted(a: IntArray, at: Int, value: Int): IntArray {
        val b = a.copyOf(a.size + 1)
        a.copyInto(b, at + 1, at)
        b[at] = value
        return b
    }

    /** Entries whose letters start with [prefix], most likely first ([context]: see [prior]). */
    fun completions(prefix: String, limit: Int, exclude: Set<String> = emptySet(), context: FloatArray? = null): List<Entry> {
        if (prefix.isEmpty()) return emptyList()
        val sorted = sortedIndex()
        var lo = 0
        var hi = sorted.size
        while (lo < hi) {
            val mid = (lo + hi) ushr 1
            if (list[sorted[mid]].letters < prefix) lo = mid + 1 else hi = mid
        }
        val best = ArrayList<Entry>()
        var i = lo
        while (i < sorted.size) {
            val e = list[sorted[i]]
            if (!e.letters.startsWith(prefix)) break
            if (!e.blocked && e.display !in exclude) {
                best.add(e)
                if (best.size > limit * 4) {
                    best.sortByDescending { prior(it.index, context) }
                    while (best.size > limit) best.removeAt(best.size - 1)
                }
            }
            i++
        }
        best.sortByDescending { prior(it.index, context) }
        return if (best.size > limit) best.subList(0, limit).toList() else best
    }

    /** Indices of entries with exactly [n] letters. */
    fun withLetterCount(n: Int): IntArray {
        var idx = byLength
        if (idx == null) {
            val buckets = Array(MAX_LEN + 1) { ArrayList<Int>() }
            for (i in list.indices) {
                val l = list[i].letters.length
                if (l <= MAX_LEN) buckets[l].add(i)
            }
            idx = Array(MAX_LEN + 1) { buckets[it].toIntArray() }
            byLength = idx
        }
        return if (n in 0..MAX_LEN) idx[n] else IntArray(0)
    }

    private fun sortedIndex(): IntArray {
        sortedByLetters?.let { return it }
        val s = list.indices.sortedWith(compareBy({ list[it].letters }, { it })).toIntArray()
        sortedByLetters = s
        return s
    }

    companion object {
        const val LN10 = 2.302585f
        const val MAX_LEN = 24

        /** Extra prior (nats) per ln(1 + times used). */
        const val USER_BOOST = 0.9f

        /** Lowercase a-z letters of a word (apostrophes dropped), or null if it has other characters. */
        fun lettersOf(word: String): String? {
            val sb = StringBuilder(word.length)
            for (ch in word) {
                val c = ch.lowercaseChar()
                when {
                    c in 'a'..'z' -> sb.append(c)
                    c == '\'' || c == '’' -> {}
                    else -> return null
                }
            }
            return if (sb.isEmpty() || sb.length > MAX_LEN) null else sb.toString()
        }
    }
}
