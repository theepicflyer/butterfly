package io.github.theepicflyer.butterfly.lm

import io.github.theepicflyer.butterfly.decoder.Lexicon
import java.io.File
import java.util.IdentityHashMap
import org.junit.Assume.assumeTrue

/**
 * The language model package for tests, unpacked by Gradle into the directory in the `lm.dir`
 * system property. Without it (offline, the download failed) tests that need it are skipped.
 */
object TestModel {
    val dir: File? = System.getProperty("lm.dir")?.let(::File)?.takeIf { File(it, LanguageModel.MODEL).exists() }

    val model: LanguageModel by lazy { LanguageModel.load(dir!!, threads = 4) }

    val bpe: Bpe by lazy {
        val d = dir!!
        Bpe(File(d, LanguageModel.TOKENS).readLines().let { if (it.lastOrNull() == "") it.dropLast(1) else it }, File(d, LanguageModel.MERGES).readLines().filter { it.isNotEmpty() })
    }

    fun assume() = assumeTrue("language model not unpacked (lm.dir)", dir != null)

    private val scores = IdentityHashMap<Lexicon, WordScores>()

    fun scores(lex: Lexicon): WordScores = synchronized(scores) { scores.getOrPut(lex) { WordScores(lex, model.bpe) } }

    /** P(word | [text]) for every entry of [lex], as the keyboard computes it. */
    @Synchronized
    fun probabilities(lex: Lexicon, text: String, spaced: Boolean = text.isNotEmpty()): FloatArray {
        val lp = model.next(intArrayOf(model.bos) + model.bpe.encode(text))
        return scores(lex).probabilities(lp, spaced)
    }

    /** Priors for the decoders after [text] (see [WordScores.priors]). */
    fun priors(lex: Lexicon, text: String, spaced: Boolean = text.isNotEmpty()): FloatArray =
        scores(lex).priors(probabilities(lex, text, spaced), spaced)

    /**
     * What the keyboard gives the decoders after [text] (a space between): the priors, or null
     * at the start of the text when the model wasn't trained to start messages.
     */
    fun context(lex: Lexicon, text: String): FloatArray? =
        if (text.isEmpty() && !model.startsText) null else priors(lex, text, spaced = text.isNotEmpty())

    /** The [n] likeliest words after [text], in the dictionary's case. */
    fun top(lex: Lexicon, text: String, n: Int, spaced: Boolean = text.isNotEmpty()): List<String> {
        val p = probabilities(lex, text, spaced)
        return p.indices.sortedByDescending { p[it] }.take(n).map { lex[it].display }
    }
}
