package io.github.theepicflyer.butterfly.decoder

import kotlin.math.abs

/**
 * Other spellings for a word already in the text, where the taps that made it are long gone
 * (the user put the cursor in it). Words a couple of edits away (a letter added, dropped,
 * swapped for another or with its neighbor), cheaper for the usual slips: a neighboring key, a
 * doubled letter too many or too few. Ranked by edits and word frequency.
 */
class Respeller(private val lex: Lexicon) {

    /** [cost]: edits, weighted (see the constants). */
    class Result(val entry: Lexicon.Entry, val cost: Float, val score: Float)

    /**
     * Words close to [word] (as written, apostrophes and case included), best first. The word
     * itself is left out, but not another form of its letters ("dont" gives "don't").
     * [context]: see [Lexicon.prior]. [maxEdits] and [editNats]: see [EDIT_NATS]; [TypoFixer] is
     * stricter than the suggestions for a word in the text.
     */
    fun suggest(
        word: String, limit: Int, context: FloatArray? = null,
        maxEdits: Float = 2f, editNats: Float = EDIT_NATS,
    ): List<Result> {
        val a = Lexicon.lettersOf(word) ?: return emptyList()
        val n = a.length
        if (n < 3) return emptyList() // short words are a key or two from dozens of others
        val maxCost = if (n <= 4) minOf(1f, maxEdits) else maxEdits
        val maxLenDiff = (maxCost / DOUBLE_EXTRA).toInt()
        val prev2 = FloatArray(Lexicon.MAX_LEN + 1)
        val prev = FloatArray(Lexicon.MAX_LEN + 1)
        val cur = FloatArray(Lexicon.MAX_LEN + 1)
        val best = ArrayList<Result>()
        // Only a replaced, added or left out letter changes which letters there are, by two at most.
        val mask = a.fold(0) { m, c -> m or (1 shl (c - 'a')) }
        val maxOther = 2 * (maxCost / NEAR_KEY).toInt()
        for (m in maxOf(1, n - maxLenDiff)..minOf(Lexicon.MAX_LEN, n + maxLenDiff)) {
            for (w in lex.withLetterCount(m)) {
                val e = lex[w]
                if (e.blocked || Integer.bitCount(e.mask xor mask) > maxOther) continue
                val b = e.letters
                val cost = if (b == a) {
                    if (e.display.equals(word, ignoreCase = true)) continue
                    FORM
                } else {
                    distance(a, b, maxCost, prev2, prev, cur)
                }
                if (cost > maxCost) continue
                best.add(Result(e, cost, lex.prior(w, context) - editNats * cost))
            }
        }
        best.sortByDescending { it.score }
        return if (best.size > limit) best.subList(0, limit).toList() else best
    }

    /**
     * Weighted edit distance from typed letters [a] to a word's letters [b] (optimal string
     * alignment), or more than [max] as soon as it can't be within it. Rows are reused.
     */
    private fun distance(a: String, b: String, max: Float, prev2: FloatArray, prev: FloatArray, cur: FloatArray): Float {
        val n = a.length
        val m = b.length
        if (abs(n - m) * DOUBLE_EXTRA > max) return Float.MAX_VALUE
        // prev: row i - 1, prev2: row i - 2; column j is b's first j letters.
        prev[0] = 0f
        for (j in 1..m) prev[j] = prev[j - 1] + missing(b, j - 1)
        var prevMin = 0f
        for (i in 1..n) {
            cur[0] = prev[0] + extra(a, i - 1)
            var rowMin = cur[0]
            for (j in 1..m) {
                val ca = a[i - 1]
                val cb = b[j - 1]
                var d = prev[j - 1] + if (ca == cb) 0f else if (NEAR[(ca - 'a') * 26 + (cb - 'a')]) NEAR_KEY else 1f
                d = minOf(d, prev[j] + extra(a, i - 1), cur[j - 1] + missing(b, j - 1))
                if (i > 1 && j > 1 && ca == b[j - 2] && a[i - 2] == cb && ca != cb) d = minOf(d, prev2[j - 2] + SWAP)
                cur[j] = d
                if (d < rowMin) rowMin = d
            }
            // Later rows build on this one, or on the one before it by a swap.
            if (rowMin > max && prevMin + SWAP > max) return Float.MAX_VALUE
            prevMin = rowMin
            System.arraycopy(prev, 0, prev2, 0, m + 1)
            System.arraycopy(cur, 0, prev, 0, m + 1)
        }
        return prev[m]
    }

    /** Typed letter [i] of [a] is one too many: cheaper when it repeats its neighbor ("alll"). */
    private fun extra(a: String, i: Int): Float =
        if ((i > 0 && a[i - 1] == a[i]) || (i + 1 < a.length && a[i + 1] == a[i])) DOUBLE_EXTRA else 1f

    /** Letter [j] of the word was left out: cheaper when it is half of a double ("ocasion"). */
    private fun missing(b: String, j: Int): Float =
        if ((j > 0 && b[j - 1] == b[j]) || (j + 1 < b.length && b[j + 1] == b[j])) DOUBLE_MISSING else 1f

    companion object {
        /** A key next to the right one. */
        const val NEAR_KEY = 0.7f

        /** A doubled letter typed three times, or a single one twice. */
        const val DOUBLE_EXTRA = 0.6f

        /** One letter of a double left out. */
        const val DOUBLE_MISSING = 0.8f

        /** Two letters the other way round. */
        const val SWAP = 0.8f

        /** The same letters written another way: apostrophes, capitals ("dont" -> "don't"). */
        const val FORM = 0.3f

        /** Prior (nats) one edit costs: a word must be this much more common per edit to rank higher. */
        const val EDIT_NATS = 5f

        /** Letter keys next to each other on QWERTY, a 26×26 table. */
        private val NEAR = BooleanArray(26 * 26).also { near ->
            val rows = listOf("qwertyuiop" to 0f, "asdfghjkl" to 0.25f, "zxcvbnm" to 0.75f)
            val x = FloatArray(26)
            val y = IntArray(26)
            for ((r, row) in rows.withIndex()) for ((c, ch) in row.first.withIndex()) {
                x[ch - 'a'] = c + row.second
                y[ch - 'a'] = r
            }
            for (p in 0 until 26) for (q in 0 until 26) {
                if (p != q && abs(y[p] - y[q]) <= 1 && abs(x[p] - x[q]) <= 1f) near[p * 26 + q] = true
            }
        }
    }
}
