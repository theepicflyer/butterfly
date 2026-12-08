package io.github.theepicflyer.butterfly.lm

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import java.io.Closeable
import java.io.File
import java.nio.FloatBuffer
import java.nio.LongBuffer
import java.util.Properties

/**
 * A small causal language model (ONNX, from `tools/lm/build_lm.py`) that gives the
 * log-probability of every next token. It keeps the keys and values of the tokens it has seen,
 * so text that extends the last request only runs the new tokens. Not thread-safe: use it from
 * one thread.
 */
class LanguageModel private constructor(
    private val env: OrtEnvironment,
    private val session: OrtSession,
    val bpe: Bpe,
    props: Properties,
) : Closeable {
    val name: String = props.getProperty("name", "model")
    private val layers = props.getProperty("layers").toInt()
    private val kvHeads = props.getProperty("kv_heads").toInt()
    private val headDim = props.getProperty("head_dim").toInt()
    val bos = props.getProperty("bos", "0").toInt()

    /**
     * Whether the model was trained to start messages. Without it the beginning of the text
     * means the beginning of a web page to the model ("Chapter", "Bob"), so the first word of a
     * field is left to word frequency.
     */
    val startsText = props.getProperty("starts_text", "false").toBoolean()

    /** Tokens whose keys and values are in [pastK]/[pastV]. */
    private var cached = IntArray(0)
    private var pastK = FloatArray(0)
    private var pastV = FloatArray(0)
    private var lastLogProbs: FloatArray? = null

    /** Tokens run by the last [next] call. */
    var lastRun = 0
        private set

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
        if (common < cached.size) truncate(common)
        val fresh = ids.copyOfRange(common, ids.size)
        lastRun = fresh.size
        val perPos = kvHeads * headDim
        OnnxTensor.createTensor(env, LongBuffer.wrap(LongArray(fresh.size) { fresh[it].toLong() }), longArrayOf(1, fresh.size.toLong())).use { input ->
            val shape = longArrayOf(layers.toLong(), kvHeads.toLong(), common.toLong(), headDim.toLong())
            OnnxTensor.createTensor(env, FloatBuffer.wrap(pastK), shape).use { pk ->
                OnnxTensor.createTensor(env, FloatBuffer.wrap(pastV), shape).use { pv ->
                    session.run(mapOf("input_ids" to input, "past_k" to pk, "past_v" to pv)).use { out ->
                        val lp = (out.get(0) as OnnxTensor).floatBuffer.let { b -> FloatArray(b.remaining()).also { b.get(it) } }
                        val k = (out.get(1) as OnnxTensor).floatBuffer
                        val v = (out.get(2) as OnnxTensor).floatBuffer
                        pastK = FloatArray(k.remaining()).also { k.get(it) }
                        pastV = FloatArray(v.remaining()).also { v.get(it) }
                        check(pastK.size == layers * perPos * ids.size)
                        cached = ids.copyOf()
                        lastLogProbs = lp
                        return lp
                    }
                }
            }
        }
    }

    /** Keeps the cache of the first [n] tokens only. */
    private fun truncate(n: Int) {
        val total = cached.size
        val rows = layers * kvHeads
        val k = FloatArray(rows * n * headDim)
        val v = FloatArray(rows * n * headDim)
        for (r in 0 until rows) {
            System.arraycopy(pastK, r * total * headDim, k, r * n * headDim, n * headDim)
            System.arraycopy(pastV, r * total * headDim, v, r * n * headDim, n * headDim)
        }
        pastK = k
        pastV = v
        cached = cached.copyOf(n)
        lastLogProbs = null
    }

    /** Forgets the text read so far (and with it the cache). */
    fun reset() {
        cached = IntArray(0)
        pastK = FloatArray(0)
        pastV = FloatArray(0)
        lastLogProbs = null
        bpe.clearCache()
    }

    override fun close() {
        session.close()
    }

    /** Ends profiling (see [load]) and returns the file it wrote. */
    fun endProfiling(): String = session.endProfiling()

    companion object {
        const val MODEL = "model.onnx"
        const val TOKENS = "tokens.txt"
        const val MERGES = "merges.txt"
        const val PROPS = "lm.properties"

        /**
         * Loads an unpacked model package (the files above) from [dir]. [profile]: a path prefix
         * for ONNX Runtime's per-node timings, written by [endProfiling].
         */
        fun load(dir: File, threads: Int = 2, profile: String? = null): LanguageModel {
            val props = Properties().apply { File(dir, PROPS).reader().use { load(it) } }
            val tokens = File(dir, TOKENS).readLines().let { if (it.lastOrNull() == "") it.dropLast(1) else it }
            val merges = File(dir, MERGES).readLines().filter { it.isNotEmpty() }
            val bpe = Bpe(tokens, merges)
            val env = OrtEnvironment.getEnvironment()
            val opts = OrtSession.SessionOptions().apply {
                setIntraOpNumThreads(threads)
                setInterOpNumThreads(1)
                setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
                if (profile != null) enableProfiling(profile)
            }
            val session = opts.use { env.createSession(File(dir, MODEL).path, it) }
            return LanguageModel(env, session, bpe, props)
        }
    }
}
