package io.github.theepicflyer.butterfly.decoder

/**
 * Spelling correction for tap-typed words: finds words with the same number of letters whose
 * keys lie close to where the taps landed, weighted by word frequency.
 */
class TapCorrector(private val lex: Lexicon) {
    /** Typical tap error, in key units. */
    var sigma = 0.45f

    /**
     * Typical tap error on the one-row layout ([KeyGeometry.rowY]). Tighter: there a tapped word
     * that is a real word can still be replaced, and with 0.45 a precise "nut" became "but"
     * (B is 3 letters from N). On simulated taps 0.3 also scored best.
     */
    var rowSigma = 0.3f
    var lmWeight = 1.0f

    class Result(val entry: Lexicon.Entry, val score: Float, val spatialCost: Float)

    /** Score of [entry] for these taps (same formula as [correct]). */
    fun score(entry: Lexicon.Entry, xs: FloatArray, ysIn: FloatArray, geo: KeyGeometry, context: FloatArray? = null): Float {
        if (entry.keys.size != xs.size) return Float.NEGATIVE_INFINITY
        val ys = geo.onRow(ysIn)
        var c = 0f
        for (i in xs.indices) {
            val d = geo.dist(entry.keys[i].toInt(), xs[i], ys[i])
            c += d * d
        }
        val s = sigmaFor(geo)
        return -c / (2 * s * s) + lmWeight * lex.prior(entry.index, context)
    }

    /** How well the taps fit [letters] themselves (0 is dead center on every key), in nats. */
    fun tapScore(letters: String, xs: FloatArray, ysIn: FloatArray, geo: KeyGeometry): Float {
        val ys = geo.onRow(ysIn)
        var c = 0f
        for (i in xs.indices) {
            val d = geo.dist(letters[i] - 'a', xs[i], ys[i])
            c += d * d
        }
        val s = sigmaFor(geo)
        return -c / (2 * s * s)
    }

    private fun sigmaFor(geo: KeyGeometry) = if (geo.rowY != null) rowSigma else sigma

    /** The best words for these taps; [context]: see [Lexicon.prior]. */
    fun correct(xs: FloatArray, ysIn: FloatArray, geo: KeyGeometry, limit: Int, context: FloatArray? = null): List<Result> {
        val n = xs.size
        if (n == 0) return emptyList()
        val ys = geo.onRow(ysIn) // on the one-row layout only left-right counts
        val d2 = FloatArray(n * 26)
        for (i in 0 until n) for (k in 0 until 26) {
            val d = geo.dist(k, xs[i], ys[i])
            d2[i * 26 + k] = d * d
        }
        // Allow roughly one key of error per letter plus one bigger slip.
        val bound = 0.55f * n + 1.6f
        val s = sigmaFor(geo)
        val inv = 1f / (2 * s * s)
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
            val score = -c * inv + lmWeight * lex.prior(w, context)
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
