package io.github.theepicflyer.butterfly.decoder

/**
 * Spelling correction for tap-typed words: finds words with the same number of letters whose
 * keys lie close to where the taps landed, weighted by word frequency.
 */
class TapCorrector(private val lex: Lexicon) {
    /** Typical tap error, in key units. */
    var sigma = 0.45f
    var lmWeight = 1.0f

    class Result(val entry: Lexicon.Entry, val score: Float, val spatialCost: Float)

    /** Score of [entry] for these taps (same formula as [correct]). */
    fun score(entry: Lexicon.Entry, xs: FloatArray, ys: FloatArray, geo: KeyGeometry): Float {
        if (entry.keys.size != xs.size) return Float.NEGATIVE_INFINITY
        var c = 0f
        for (i in xs.indices) {
            val d = geo.dist(entry.keys[i].toInt(), xs[i], ys[i])
            c += d * d
        }
        return -c / (2 * sigma * sigma) + lmWeight * entry.prior
    }

    fun correct(xs: FloatArray, ys: FloatArray, geo: KeyGeometry, limit: Int): List<Result> {
        val n = xs.size
        if (n == 0) return emptyList()
        val d2 = FloatArray(n * 26)
        for (i in 0 until n) for (k in 0 until 26) {
            val d = geo.dist(k, xs[i], ys[i])
            d2[i * 26 + k] = d * d
        }
        // Allow roughly one key of error per letter plus one bigger slip.
        val bound = 0.55f * n + 1.6f
        val inv = 1f / (2 * sigma * sigma)
        val best = ArrayList<Result>()
        var worst = Float.NEGATIVE_INFINITY
        for (w in lex.withLetterCount(n)) {
            val e = lex[w]
            if (e.blocked) continue
            var c = 0f
            val keys = e.keys
            var i = 0
            while (i < n) {
                c += d2[i * 26 + keys[i]]
                if (c > bound) break
                i++
            }
            if (c > bound) continue
            val score = -c * inv + lmWeight * e.prior
            if (best.size >= limit && score <= worst) continue
            best.add(Result(e, score, c))
            if (best.size > limit) {
                best.sortByDescending { it.score }
                best.removeAt(best.size - 1)
                worst = best[best.size - 1].score
            }
        }
        best.sortByDescending { it.score }
        return best
    }
}
