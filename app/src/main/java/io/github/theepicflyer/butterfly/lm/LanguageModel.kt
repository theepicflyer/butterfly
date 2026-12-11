package io.github.theepicflyer.butterfly.lm

import java.io.Closeable
import java.io.File
import java.util.Properties

/**
 * A small causal language model (`model.bin`, from `tools/lm/build_lm.py`, run by the C runtime
 * in `app/src/main/cpp`) that gives the log-probability of every next token. It keeps the keys
 * and values of the tokens it has seen, so text that extends the last request only runs the new
 * tokens. Not thread-safe: use it from one thread.
 */
class LanguageModel private constructor(
    private var handle: Long,
    val bpe: Bpe,
    props: Properties,
) : Closeable {
    val name: String = props.getProperty("name", "model")
    val bos = props.getProperty("bos", "0").toInt()
    private val vocab = NativeLm.vocab(handle)

    /**
     * Whether the model was trained to start messages. Without it the beginning of the text
     * means the beginning of a web page to the model ("Chapter", "Bob"), so the first word of a
     * field is left to word frequency.
     */
    val startsText = props.getProperty("starts_text", "false").toBoolean()

    /** Tokens whose keys and values the runtime has kept, in order. */
    private var cached = IntArray(0)
    private var lastLogProbs: FloatArray? = null

    /** Tokens run by the last [next] call. */
    var lastRun = 0
        private set

    /** The matrix kernel in use: the ARM dot product, or plain C (older CPUs, desktop tests). */
    var kernel: Int
        get() = NativeLm.kernel(live())
        set(k) {
            NativeLm.setKernel(live(), k)
        }

    private fun live(): Long = handle.also { check(it != 0L) { "language model closed" } }

    /**
     * Log-probabilities of the token after [ids] (which should start with [bos]). The longest
     * prefix shared with the previous call is reused; at least one token always runs, unless
     * [ids] is exactly the previous call's.
     */
    fun next(ids: IntArray): FloatArray {
        require(ids.isNotEmpty())
        var common = 0
        val max = minOf(ids.size, cached.size)
        while (common < max && ids[common] == cached[common]) common++
        if (common == ids.size && common == cached.size) {
            lastRun = 0
            lastLogProbs?.let { return it }
        }
        if (common == ids.size) common-- // the last token must run to get what follows it
        val fresh = ids.copyOfRange(common, ids.size)
        lastRun = fresh.size
        val out = FloatArray(vocab)
        try {
            NativeLm.run(live(), fresh, fresh.size, common, out)
        } catch (e: RuntimeException) {
            reset()
            throw e
        }
        cached = ids.copyOf()
        lastLogProbs = out
        return out
    }

    /** Forgets the text read so far (the runtime then overwrites its cache from the start). */
    fun reset() {
        cached = IntArray(0)
        lastLogProbs = null
        bpe.clearCache()
    }

    override fun close() {
        if (handle != 0L) NativeLm.close(handle)
        handle = 0L
    }

    companion object {
        const val MODEL = "model.bin"
        const val TOKENS = "tokens.txt"
        const val MERGES = "merges.txt"
        const val PROPS = "lm.properties"

        /** Loads an unpacked model package (the files above) from [dir]. */
        fun load(dir: File): LanguageModel {
            val props = Properties().apply { File(dir, PROPS).reader().use { load(it) } }
            val tokens = File(dir, TOKENS).readLines().let { if (it.lastOrNull() == "") it.dropLast(1) else it }
            val merges = File(dir, MERGES).readLines().filter { it.isNotEmpty() }
            val bpe = Bpe(tokens, merges)
            val handle = NativeLm.open(File(dir, MODEL).path)
            if (NativeLm.vocab(handle) != tokens.size) {
                NativeLm.close(handle)
                throw IllegalStateException("model and tokenizer don't match")
            }
            return LanguageModel(handle, bpe, props)
        }
    }
}
