package io.github.theepicflyer.butterfly.decoder

/**
 * What autocorrection puts in place of a tapped word the dictionary doesn't have. Two kinds of
 * slip are weighed together: taps that landed on a neighboring key ([TapCorrector], same number
 * of letters), and letters swapped, left out, or added ([Respeller]). A fix has to beat the
 * chance that the word is right as it is, a name or a word the dictionary lacks ([unknownPrior]).
 */
class TypoFixer(private val lex: Lexicon, private val corrector: TapCorrector, private val respeller: Respeller) {
    /** [score]: above 0, the word is a better guess than the letters as typed. */
    class Fix(val entry: Lexicon.Entry, val score: Float)

    /**
     * The best words for the [letters] (a-z) tapped at [xs], [ys], best first, also those not good
     * enough to replace them ([Fix.score] below 0). [context]: see [Lexicon.prior].
     */
    fun fixes(letters: String, xs: FloatArray, ys: FloatArray, geo: KeyGeometry, limit: Int, context: FloatArray? = null): List<Fix> {
        val unknown = unknownPrior(letters.length, geo)
        val typed = corrector.tapScore(letters, xs, ys, geo) + unknown
        val best = HashMap<Int, Fix>()
        fun offer(e: Lexicon.Entry, score: Float) {
            val was = best[e.index]
            if (was == null || score > was.score) best[e.index] = Fix(e, score)
        }
        for (r in corrector.correct(xs, ys, geo, limit, context)) {
            if (r.spatialCost <= 0.5f * letters.length + 0.6f) offer(r.entry, r.score - typed)
        }
        for (r in respeller.suggest(letters, limit, context, maxEdits(letters.length), EDIT_NATS)) {
            offer(r.entry, r.score - unknown)
        }
        val ranked = best.values.sortedByDescending { it.score }.take(limit)
        return if (drawnOut(letters)) ranked.map { Fix(it.entry, minOf(it.score, 0f)) } else ranked
    }

    /**
     * How likely it is, in nats, that a word of this many [letters] the dictionary doesn't have is
     * meant as typed. High for short ones: nearly any three letters are one slip from a common
     * word, so only the most common ("teh": "the") may replace them. Lower for long words on one
     * row, where taps are less sure.
     */
    fun unknownPrior(letters: Int, geo: KeyGeometry): Float = when {
        letters <= 3 -> 8f
        letters == 4 -> 6f
        letters == 5 -> 4.5f
        letters == 6 -> 3.5f
        geo.rowY == null -> 2f
        else -> 0f
    }

    /** "sooo", "yess": a word with its last letter repeated on purpose, not a slip ("untill" is one). */
    private fun drawnOut(letters: String): Boolean {
        val repeats = letters.length - letters.trimEnd(letters.last()).length
        if (repeats < 2) return false
        return repeats > 2 || letters.length <= 4 && lex.find(letters.dropLast(1))?.blocked == false
    }

    /** One slip; two in a long word. In a short one, two slips are close to anything. */
    private fun maxEdits(letters: Int) = if (letters >= 7) 2f else 1f

    companion object {
        /** Prior (nats) one swapped, missing or extra letter costs. */
        const val EDIT_NATS = 6f
    }
}
