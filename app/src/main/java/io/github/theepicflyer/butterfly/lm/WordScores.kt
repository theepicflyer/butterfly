package io.github.theepicflyer.butterfly.lm

import io.github.theepicflyer.butterfly.decoder.Lexicon
import kotlin.math.exp
import kotlin.math.ln

/**
 * Turns the language model's next-token log-probabilities into a probability for every word in
 * the [Lexicon], and from that a prior on the same scale as [Lexicon.Entry.basePrior] (ln of
 * uses per billion words), so the decoders' weights still fit.
 *
 * A word's probability is that of the tokens that spell it with nothing after them: " claude"
 * and " Claude" both count for "Claude". Most words are one token. A word that takes several
 * gets the probability of its first token, shared with the other words that start with it in
 * proportion to their frequency ("chatgpt" starts with " chat", which is mostly "chat").
 * Probabilities are divided by the mass of all tokens that start a word, so punctuation and
 * line breaks the model also expects don't lower every word alike.
 */
class WordScores(private val lex: Lexicon, private val bpe: Bpe) {
    /** Per mode (0: after a space, 1: at the start of the text or a line), per entry. */
    private val single = arrayOf(Csr(), Csr())
    private val firstTok = arrayOf(IntArray(0), IntArray(0))
    private val share = arrayOf(FloatArray(0), FloatArray(0))

    /** Whether the model says anything about the entry (a few rare words have no usable spelling). */
    private val known = arrayOf(BooleanArray(0), BooleanArray(0))
    private var mapped = 0

    /** Tokens that start a word, per mode, for normalizing. */
    private val starters: Array<IntArray>

    /** Every token an entry's score reads, per mode (the starters and a few more, like " '"). */
    private val used = arrayOf(IntArray(0), IntArray(0))

    /** exp of the log-probabilities of [used], filled per call (one exp per token, not per spelling). */
    private val ex = DoubleArray(bpe.size)

    init {
        val spaced = ArrayList<Int>()
        val bare = ArrayList<Int>()
        for (id in 0 until bpe.size) {
            val t = bpe.decode(id)
            if (t.length >= 2 && t[0] == ' ' && t[1].isLetter()) spaced.add(id)
            if (t.isNotEmpty() && t[0].isLetter()) bare.add(id)
        }
        starters = arrayOf(spaced.toIntArray(), bare.toIntArray())
        sync(lex.size)
    }

    /**
     * Maps entries up to [n] that were added to the lexicon since the last call (learned
     * words). [n] is read where the lexicon changes (the main thread).
     */
    @Synchronized
    fun sync(n: Int) {
        if (mapped >= n) return
        for (mode in 0..1) {
            val ft = firstTok[mode].copyOf(n)
            for (i in mapped until n) {
                val e = lex[i]
                val ids = LinkedHashSet<Int>()
                var first = -1
                for (v in variants(e.display)) {
                    val toks = bpe.encode(if (mode == 0) " $v" else v)
                    if (toks.size == 1) {
                        ids.add(toks[0])
                    } else if (first < 0 && toks.isNotEmpty() && !bpe.decode(toks[0]).isBlank()) {
                        // A lone space token (" icing" is " " + "icing") mostly starts numbers,
                        // which have their own space token; it says nothing about the word.
                        first = toks[0]
                    }
                }
                single[mode].add(ids.toIntArray())
                // A word spelled by one token never also takes a share of a longer spelling.
                ft[i] = if (ids.isEmpty()) first else -1
            }
            firstTok[mode] = ft
            // Shares: a multi-token word's part of its first token, by unigram frequency, among
            // the multi-token words starting with it and the word that token is by itself.
            val total = HashMap<Int, Double>()
            for (i in 0 until n) {
                val u = exp(lex[i].basePrior.toDouble())
                if (ft[i] >= 0) total.merge(ft[i], u, Double::plus)
                single[mode].forEach(i) { t -> total.merge(t, u, Double::plus) }
            }
            share[mode] = FloatArray(n) { i -> if (ft[i] >= 0) (exp(lex[i].basePrior.toDouble()) / total[ft[i]]!!).toFloat() else 0f }
            val k = known[mode].copyOf(n)
            for (i in mapped until n) k[i] = ft[i] >= 0 || single[mode].count(i) > 0
            known[mode] = k
            val u = BooleanArray(bpe.size)
            for (t in starters[mode]) u[t] = true
            for (i in 0 until n) {
                if (ft[i] >= 0) u[ft[i]] = true
                single[mode].forEach(i) { t -> u[t] = true }
            }
            used[mode] = u.indices.filter { u[it] }.toIntArray()
        }
        mapped = n
    }

    /**
     * P(word | context) for the first [n] entries (indexed like the lexicon), given the model's
     * next-token [logProbs]. [spaced]: the word follows a space (else it starts the text).
     */
    @Synchronized
    fun probabilities(logProbs: FloatArray, spaced: Boolean, n: Int = lex.size): FloatArray {
        sync(n)
        val mode = if (spaced) 0 else 1
        val ex = ex
        for (t in used[mode]) ex[t] = exp(logProbs[t].toDouble())
        var z = 0.0
        for (t in starters[mode]) z += ex[t]
        val inv = if (z > 0) 1.0 / z else 0.0
        val out = FloatArray(mapped)
        val s = single[mode]
        val ft = firstTok[mode]
        val sh = share[mode]
        for (i in 0 until mapped) {
            var p = 0.0
            s.forEach(i) { t -> p += ex[t] }
            if (ft[i] >= 0) p += ex[ft[i]] * sh[i]
            out[i] = (p * inv).toFloat()
        }
        return out
    }

    /**
     * Priors (ln of uses per billion, like [Lexicon.Entry.basePrior]) from word probabilities
     * [p] after the same text ([spaced] as given to [probabilities]): ln(λ·p + (1 − λ)·unigram).
     * The unigram part keeps every word reachable when the model is sure of something else.
     * Words the model can't score keep their own frequency.
     */
    @Synchronized
    fun priors(p: FloatArray, spaced: Boolean, lambda: Float = LAMBDA): FloatArray {
        val k = known[if (spaced) 0 else 1]
        val n = minOf(p.size, k.size)
        return FloatArray(n) { i ->
            val base = lex[i].basePrior
            if (k[i]) ln(lambda * p[i] * 1e9 + (1 - lambda) * exp(base.toDouble())).toFloat() else base
        }
    }

    companion object {
        /** Weight of the model against word frequency in [priors]: λ. */
        const val LAMBDA = 0.8f

        private fun variants(display: String): Set<String> {
            val lower = display.lowercase()
            val cap = lower.replaceFirstChar { it.uppercaseChar() }
            return linkedSetOf(display, lower, if (display.drop(1).any { it.isUpperCase() }) display else cap)
        }
    }

    /** Lists of ints per entry, stored flat. */
    private class Csr {
        var start = IntArray(1)
        var data = IntArray(64)
        var n = 0

        fun add(items: IntArray) {
            if (n + 1 >= start.size) start = start.copyOf(start.size * 2)
            val end = start[n]
            if (end + items.size > data.size) data = data.copyOf(maxOf(data.size * 2, end + items.size))
            System.arraycopy(items, 0, data, end, items.size)
            n++
            start[n] = end + items.size
        }

        fun count(i: Int) = start[i + 1] - start[i]

        inline fun forEach(i: Int, f: (Int) -> Unit) {
            for (j in start[i] until start[i + 1]) f(data[j])
        }
    }
}
