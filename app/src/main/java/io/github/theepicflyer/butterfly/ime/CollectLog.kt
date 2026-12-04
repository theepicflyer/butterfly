package io.github.theepicflyer.butterfly.ime

import android.content.Context
import android.util.Log
import io.github.theepicflyer.butterfly.decoder.KeyGeometry
import io.github.theepicflyer.butterfly.decoder.Stroke
import org.json.JSONObject
import java.io.File
import java.util.concurrent.Executors

/**
 * Swipes made while copying the phrases on the collection screen (`CollectActivity`), each
 * saved with the word it was meant to be ("label"). The phrases are ready-made
 * (`assets/phrases_en.txt`), so the file holds nothing personal and can be checked in as a
 * decoder test (`app/src/test/recordings/`).
 *
 * Same format as [SwipeLog] (without "time" and the outcome fields), plus "label" and "phrase".
 */
object CollectLog {
    private const val TAG = "Butterfly"
    const val FILE = "collected.jsonl"
    private const val MAX_BYTES = 25L * 1024 * 1024

    /**
     * The phrase on screen while the collection screen is in front, else null. Read by the
     * keyboard, which runs in the same process; set on the main thread.
     */
    var phrase: String? = null

    private val io = Executors.newSingleThreadExecutor()
    private var file: File? = null

    fun file(context: Context) = File(context.applicationContext.noBackupFilesDir, FILE)

    fun init(context: Context) {
        file = file(context)
    }

    /**
     * The word of [phrase] the next swipe is meant to be, given the text before the cursor:
     * one past the words already written. Null past the end of the phrase.
     */
    fun expectedWord(phrase: String, before: CharSequence?): String? {
        val done = before?.split(' ', '\n')?.count { it.isNotBlank() } ?: 0
        return phrase.split(' ').filter { it.isNotBlank() }.getOrNull(done)
    }

    /** A swiped word meant to be [label] (null if past the end of the phrase) was decoded as [candidates]. */
    fun gesture(strokes: List<Stroke>, geometry: KeyGeometry, split: Boolean, candidates: List<String>, phrase: String, label: String?) {
        if (candidates.isEmpty() || strokes.isEmpty()) return
        val line = SwipeLog.swipeJson(strokes, geometry, split, candidates)
            .put("label", label ?: JSONObject.NULL)
            .put("phrase", phrase)
            .toString()
        val f = file ?: return
        io.execute {
            try {
                if (f.length() < MAX_BYTES) f.appendText(line + "\n")
            } catch (e: Exception) {
                Log.w(TAG, "could not write collected swipe", e)
            }
        }
    }

    fun delete(context: Context) {
        val f = file(context)
        io.execute { f.delete() }
    }

    /** Number of collected swipes and the file size, read off the main thread. */
    fun stats(context: Context, done: (count: Int, bytes: Long) -> Unit) {
        val f = file(context)
        io.execute {
            val n = if (f.exists()) f.useLines { lines -> lines.count() } else 0
            done(n, if (f.exists()) f.length() else 0L)
        }
    }

    /** Runs [block] on the writer thread, after pending writes. */
    fun afterWrites(block: () -> Unit) = io.execute(block)
}
