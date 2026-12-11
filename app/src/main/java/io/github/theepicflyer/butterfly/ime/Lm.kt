package io.github.theepicflyer.butterfly.ime

import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import io.github.theepicflyer.butterfly.BuildConfig
import io.github.theepicflyer.butterfly.lm.LanguageModel
import io.github.theepicflyer.butterfly.lm.WordScores
import java.io.File
import java.io.InputStream
import java.security.MessageDigest
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.zip.ZipInputStream

/**
 * The on-device language model: installing it from a downloaded file, loading it, and scoring
 * the text before the cursor in the background. Process-wide, like [Core]; the keyboard and the
 * settings screen share it.
 *
 * The app has no internet permission, so the model is downloaded in the browser ([KNOWN] holds
 * the link) and imported from the file; only files whose SHA-256 is listed in [KNOWN] are taken.
 */
object Lm {
    const val TAG = "Butterfly"
    private const val DIR = "lm"
    private const val INSTALLED = "installed.txt"

    /** Left in place of a package this version can't run, with its name, until a new one is installed. */
    private const val OUTDATED = "outdated.txt"

    /** A model package the app accepts. */
    class Model(val name: String, val label: String, val url: String, val sha256: String, val bytes: Long)

    /**
     * Known packages, newest first ("Download" opens the first one's link; the newest is set in
     * app/build.gradle.kts). Older ones of the same format may stay so an installed one keeps
     * working. lm-1 and lm-2 were ONNX packages for ONNX Runtime, which the app no longer has:
     * an installed one is deleted when loading (see [outdated]).
     */
    val KNOWN = listOf(
        Model(BuildConfig.LM_NAME, BuildConfig.LM_LABEL, BuildConfig.LM_URL, BuildConfig.LM_SHA256, BuildConfig.LM_BYTES),
    ).distinctBy { it.name }

    enum class State { MISSING, LOADING, READY, FAILED, INSTALLING }

    @Volatile
    var state = State.MISSING
        private set

    /** What went wrong, for the settings screen. */
    @Volatile
    var error: String? = null
        private set

    @Volatile
    var installed: Model? = null
        private set

    /**
     * A package this version can't run was installed (and deleted): the settings ask for the new
     * one until it is installed.
     */
    @Volatile
    var outdated = false
        private set

    /** Average time to score the text after one more word, in ms (0 until measured). */
    @Volatile
    var msPerWord = 0f
        private set

    /** See [LanguageModel.startsText]. */
    @Volatile
    var startsText = false
        private set

    /** Load time, in ms. */
    @Volatile
    var loadMs = 0L
        private set

    /**
     * Whether to log timings (counts and times, never text), for measuring on a phone:
     * `adb shell setprop log.tag.Butterfly DEBUG`.
     */
    val debug: Boolean
        get() = Log.isLoggable(TAG, Log.DEBUG)

    /** Called on the main thread when [state] or the numbers change. */
    val listeners = CopyOnWriteArrayList<() -> Unit>()

    /** Scores for one text. [probs]: P(word | text) per lexicon entry; [priors]: for the decoders. */
    class Result(val key: String, val probs: FloatArray, val priors: FloatArray)

    private val exec = Executors.newSingleThreadExecutor { r -> Thread(r, "butterfly-lm").apply { priority = Thread.NORM_PRIORITY - 1 } }
    private val main = Handler(Looper.getMainLooper())
    private var model: LanguageModel? = null
    private var scores: WordScores? = null

    /** Recent results, most recent last (main thread only). */
    private val results = object : LinkedHashMap<String, Result>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Result>?) = size > 8
    }
    private class Request(val key: String, val text: String, val spaced: Boolean, val words: Int)

    /** The newest request not yet run (guarded by this). */
    private var wanted: Request? = null
    private var running = false

    /** Key of the request being run. */
    @Volatile
    private var runningKey: String? = null
    private val waiters = HashMap<String, MutableList<(Result) -> Unit>>()

    /** Nothing is being scored or waiting to be (results may still be on their way to the main thread). */
    val idle: Boolean
        get() = synchronized(this) { !running && wanted == null }

    fun dir(context: Context) = File(context.applicationContext.noBackupFilesDir, DIR)

    /** Key of a text the next word follows; [spaced]: a space comes between. */
    fun key(text: String, spaced: Boolean) = (if (spaced) "1" else "0") + text

    /** The result for [key], if it was computed. Main thread. */
    fun cached(key: String): Result? = results[key]

    /**
     * Scores [text] (the next word follows it, after a space if [spaced]) in the background,
     * unless that's already done; [onReady] runs on the main thread. Requests that are overtaken
     * by newer ones before they start are dropped. Main thread.
     */
    fun request(text: String, spaced: Boolean, onReady: (Result) -> Unit) {
        if (state != State.READY) return
        val key = key(text, spaced)
        results[key]?.let { onReady(it); return }
        // Older requests are overtaken: only this one and the one running will report back.
        waiters.keys.retainAll(setOf(key, runningKey))
        waiters.getOrPut(key) { ArrayList() }.add(onReady)
        synchronized(this) {
            wanted = Request(key, text, spaced, Core.lexicon.size)
            if (running) return
            running = true
        }
        exec.execute(::drain)
    }

    private fun drain() {
        while (true) {
            val r = synchronized(this) {
                val w = wanted
                wanted = null
                if (w == null) running = false
                runningKey = w?.key
                w
            } ?: return
            val m = model ?: continue
            val s = scores ?: continue
            try {
                val t = SystemClock.elapsedRealtimeNanos()
                val ids = intArrayOf(m.bos) + m.bpe.encode(r.text)
                val lp = m.next(ids)
                val run = m.lastRun
                val tModel = SystemClock.elapsedRealtimeNanos()
                val probs = s.probabilities(lp, r.spaced, r.words)
                val priors = s.priors(probs, r.spaced)
                val tEnd = SystemClock.elapsedRealtimeNanos()
                val ms = (tEnd - t) / 1_000_000
                if (debug) {
                    Log.d(TAG, "lm: %d tokens, ran %d, model %.1f ms, words %.1f ms".format(
                        ids.size, run, (tModel - t) / 1e6, (tEnd - tModel) / 1e6,
                    ))
                }
                val result = Result(r.key, probs, priors)
                main.post {
                    results[r.key] = result
                    if (run in 1..4) msPerWord = if (msPerWord == 0f) ms.toFloat() else 0.8f * msPerWord + 0.2f * ms
                    waiters.remove(r.key)?.forEach { it(result) }
                    notifyListeners()
                }
            } catch (e: Exception) {
                Log.w(TAG, "language model failed", e)
            }
        }
    }

    /** Forgets everything read from the field: results, and the model's cache. Main thread. */
    fun clearCache() {
        results.clear()
        waiters.clear()
        synchronized(this) { wanted = null }
        exec.execute { model?.reset() }
    }

    /** Loads the installed model, if any, in the background. Call once the dictionary is loaded. */
    fun load(context: Context) {
        val dir = dir(context)
        exec.execute {
            val name = File(dir, INSTALLED).takeIf { it.exists() }?.readText()?.trim()
            val known = KNOWN.firstOrNull { it.name == name }
            if (known == null) {
                if (name != null) {
                    // A package for an older runtime: it can't load, and it takes 160 MB.
                    Log.i(TAG, "deleting language model $name: not supported by this version")
                    dir.deleteRecursively()
                    dir.mkdirs()
                    File(dir, OUTDATED).writeText(name)
                }
                outdated = File(dir, OUTDATED).exists()
                post(State.MISSING, null, null)
                return@execute
            }
            outdated = false
            post(State.LOADING, null, known)
            if (Log.isLoggable(TAG, Log.VERBOSE)) LmBench.run(context, dir)
            try {
                val t = SystemClock.elapsedRealtime()
                model?.close()
                val m = LanguageModel.load(dir)
                val tModel = SystemClock.elapsedRealtime()
                val s = WordScores(Core.lexicon, m.bpe)
                val tWords = SystemClock.elapsedRealtime()
                m.next(intArrayOf(m.bos)) // warm up
                model = m
                scores = s
                startsText = m.startsText
                val now = SystemClock.elapsedRealtime()
                loadMs = now - t
                Log.i(TAG, "language model ${known.label} loaded in $loadMs ms " +
                    "(model ${tModel - t}, words ${tWords - tModel}, first run ${now - tWords})")
                post(State.READY, null, known)
            } catch (e: Throwable) {
                Log.w(TAG, "could not load the language model", e)
                model = null
                scores = null
                post(State.FAILED, describe(e), known)
            }
        }
    }

    /**
     * Installs a model package from [uri] (a file the user picked) and loads it. [onDone] gets
     * null on success or a short reason, on the main thread.
     */
    fun import(context: Context, uri: Uri, onDone: (String?) -> Unit) {
        val app = context.applicationContext
        post(State.INSTALLING, null, installed)
        exec.execute {
            val err = try {
                app.contentResolver.openInputStream(uri)?.use { install(app, it) } ?: "Could not open the file"
            } catch (e: Exception) {
                Log.w(TAG, "model import failed", e)
                e.message ?: "Could not read the file"
            }
            main.post { onDone(err) }
            load(app)
        }
    }

    /** Copies [input] aside, checks it is a known package and unpacks it. Returns an error or null. */
    fun install(context: Context, input: InputStream): String? {
        val dir = dir(context)
        val parent = dir.parentFile!!
        val tmp = File(parent, "lm-import.zip")
        val digest = MessageDigest.getInstance("SHA-256")
        tmp.outputStream().use { out ->
            val buf = ByteArray(1 shl 16)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                digest.update(buf, 0, n)
                out.write(buf, 0, n)
            }
        }
        val sha = digest.digest().joinToString("") { "%02x".format(it) }
        val known = KNOWN.firstOrNull { it.sha256 == sha }
        if (known == null) {
            tmp.delete()
            return "Not a Butterfly model file"
        }
        val staging = File(parent, "lm-staging")
        staging.deleteRecursively()
        staging.mkdirs()
        ZipInputStream(tmp.inputStream().buffered()).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                val name = entry.name
                if (entry.isDirectory || name.contains('/') || name.contains("..")) continue
                File(staging, name).outputStream().use { zip.copyTo(it) }
            }
        }
        tmp.delete()
        for (f in listOf(LanguageModel.MODEL, LanguageModel.TOKENS, LanguageModel.MERGES, LanguageModel.PROPS)) {
            if (!File(staging, f).exists()) {
                staging.deleteRecursively()
                return "The file is incomplete"
            }
        }
        File(staging, INSTALLED).writeText(known.name)
        synchronized(this) {
            model?.close()
            model = null
            scores = null
        }
        dir.deleteRecursively()
        if (!staging.renameTo(dir)) return "Could not install the model"
        return null
    }

    /** Deletes the installed model. */
    fun remove(context: Context) {
        val dir = dir(context)
        exec.execute {
            model?.close()
            model = null
            scores = null
            dir.deleteRecursively()
            post(State.MISSING, null, null)
        }
        main.post { results.clear() }
    }

    /** The innermost cause's message: class names are shrunk in release builds, so they say nothing. */
    private fun describe(e: Throwable): String {
        var c = e
        while (c.cause != null && c.cause !== c) c = c.cause!!
        return c.message ?: e.message ?: "unknown error"
    }

    private fun post(s: State, err: String?, m: Model?) {
        main.post {
            state = s
            error = err
            installed = m
            if (s != State.READY) results.clear()
            notifyListeners()
        }
    }

    private fun notifyListeners() {
        for (l in listeners) l()
    }
}
