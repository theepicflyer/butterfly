package io.github.theepicflyer.butterfly.ime

import android.content.Context
import android.os.SystemClock
import android.util.Log
import io.github.theepicflyer.butterfly.BuildConfig
import io.github.theepicflyer.butterfly.decoder.KeyGeometry
import io.github.theepicflyer.butterfly.decoder.Stroke
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.Executors

/**
 * Opt-in recording of swiped words, kept in the app's private storage (not backed up) for tuning
 * the decoder.
 *
 * One JSON object per line. Each holds the strokes (key units, ms from the first touch), the key
 * centers, the candidates offered, the app version ("app"), the language model loaded, if any
 * ("lm") and whether its scores were used for this word ("ctx"), and what happened next:
 *  - "kept": the top candidate stayed
 *  - "picked": another suggestion was tapped ("word" is the one picked)
 *  - "deleted": backspace removed the word; "retyped" is the next word written instead, if any
 *
 * Nothing else that is typed is recorded.
 */
object SwipeLog {
    private const val TAG = "Butterfly"
    const val FILE = "swipes.jsonl"
    private const val MAX_BYTES = 25L * 1024 * 1024

    /** A deleted swipe is linked to the next word only if it comes this soon. */
    private const val RETYPE_WINDOW_MS = 30_000L

    private class Rec(val json: JSONObject, val firstWord: String) {
        var outcome = "kept"
        var word: String? = firstWord
        var retyped: String? = null
        var deletedAt = 0L
        var replaces: List<Rec> = emptyList()
    }

    private val io = Executors.newSingleThreadExecutor()
    private var file: File? = null
    private var current: Rec? = null
    private val awaiting = ArrayList<Rec>()

    /** Kept out of device backups. */
    fun file(context: Context) = File(context.applicationContext.noBackupFilesDir, FILE)

    fun init(context: Context) {
        file = file(context)
    }

    /**
     * A swiped word was decoded and shown with [candidates] (the first is the one inserted). [lm]:
     * the loaded language model's name, if any; [ctx]: its scores were used.
     */
    fun gesture(strokes: List<Stroke>, geometry: KeyGeometry, split: Boolean, candidates: List<String>, lm: String?, ctx: Boolean) {
        if (candidates.isEmpty() || strokes.isEmpty()) return
        finishCurrent()
        val json = swipeJson(strokes, geometry, split, candidates, lm, ctx).put("time", System.currentTimeMillis())
        val rec = Rec(json, candidates[0])
        val now = SystemClock.uptimeMillis()
        rec.replaces = awaiting.filter { now - it.deletedAt < RETYPE_WINDOW_MS }
        awaiting.removeAll(rec.replaces.toSet())
        writeAwaiting()
        current = rec
    }

    /** Another suggestion was tapped for the current swiped word. */
    fun picked(word: String) {
        val c = current ?: return
        c.outcome = if (word == c.firstWord) "kept" else "picked"
        c.word = word
    }

    /** The current swiped word was deleted. */
    fun deleted() {
        val c = current ?: return
        current = null
        c.outcome = "deleted"
        c.word = null
        c.deletedAt = SystemClock.uptimeMillis()
        awaiting.addAll(c.replaces)
        c.replaces = emptyList()
        awaiting.add(c)
    }

    /** A word was typed letter by letter (or picked while typing) and committed. */
    fun typed(word: String) {
        finishCurrent()
        val now = SystemClock.uptimeMillis()
        for (a in awaiting) if (now - a.deletedAt < RETYPE_WINDOW_MS) a.retyped = word
        writeAwaiting()
    }

    /** Writes everything still held in memory (the keyboard was closed). */
    fun flush() {
        finishCurrent()
        write(awaiting.map { line(it) })
        awaiting.clear()
    }

    /** Drops what is held in memory without writing it (recording was turned off). */
    fun discard() {
        current = null
        awaiting.clear()
    }

    fun delete(context: Context) {
        discard()
        val f = file(context)
        io.execute { f.delete() }
    }

    /** Number of recorded swipes and the file size, read off the main thread. */
    fun stats(context: Context, done: (count: Int, bytes: Long) -> Unit) {
        val f = file(context)
        io.execute {
            val n = if (f.exists()) f.useLines { lines -> lines.count() } else 0
            done(n, if (f.exists()) f.length() else 0L)
        }
    }

    /** Runs [block] on the writer thread, after pending writes. */
    fun afterWrites(block: () -> Unit) = io.execute(block)

    private fun finishCurrent() {
        val c = current ?: return
        current = null
        val word = c.word
        val lines = ArrayList<String>()
        for (p in c.replaces) {
            p.retyped = word
            lines.add(line(p))
        }
        lines.add(line(c))
        write(lines)
    }

    private fun writeAwaiting() {
        val now = SystemClock.uptimeMillis()
        val done = awaiting.filter { it.retyped != null || now - it.deletedAt >= RETYPE_WINDOW_MS }
        if (done.isEmpty()) return
        awaiting.removeAll(done.toSet())
        write(done.map { line(it) })
    }

    private fun line(rec: Rec): String = rec.json
        .put("out", rec.outcome)
        .put("word", rec.word ?: JSONObject.NULL)
        .put("retyped", rec.retyped ?: JSONObject.NULL)
        .toString()

    private fun write(lines: List<String>) {
        val f = file ?: return
        if (lines.isEmpty()) return
        val text = lines.joinToString("\n", postfix = "\n")
        io.execute {
            try {
                if (f.length() < MAX_BYTES) f.appendText(text)
            } catch (e: Exception) {
                Log.w(TAG, "could not write swipe recording", e)
            }
        }
    }

    /**
     * One swiped word: layout, key centers, strokes (ms from the first touch), candidates shown,
     * and what decoded it (app version, language model, see [gesture]).
     */
    fun swipeJson(strokes: List<Stroke>, geometry: KeyGeometry, split: Boolean, candidates: List<String>, lm: String?, ctx: Boolean): JSONObject {
        val t0 = strokes.minOf { it.startTime }
        return JSONObject()
            .put("v", 1)
            .put("app", BuildConfig.VERSION_NAME)
            .apply { if (lm != null) put("lm", lm).put("ctx", ctx) }
            .put("split", split)
            .apply { if (geometry.rowY != null) put("oneRow", true) }
            .put("keys", JSONArray().apply {
                for (i in 0 until 26) put(JSONArray().put(r(geometry.cx[i])).put(r(geometry.cy[i])))
            })
            .put("strokes", JSONArray().apply {
                for (s in strokes) {
                    put(JSONObject()
                        .put("x", JSONArray().apply { s.xs.forEach { put(r(it)) } })
                        .put("y", JSONArray().apply { s.ys.forEach { put(r(it)) } })
                        .put("t", JSONArray().apply { s.ts.forEach { put(it - t0) } }))
                }
            })
            .put("cand", JSONArray(candidates))
    }

    private fun r(v: Float): Double = Math.round(v * 1000.0) / 1000.0
}
