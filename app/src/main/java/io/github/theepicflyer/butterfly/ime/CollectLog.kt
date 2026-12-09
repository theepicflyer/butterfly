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
 * Every swipe is one word of the phrase, in order, whatever it was decoded as: the label is
 * the word at [word], and each swipe moves [word] on. So does a tapped word (not saved: two
 * thumbs often tap short words like "of" or "the" without sliding). Deleting the word moves
 * it back.
 * The screen and the keyboard share a process, so this is plain state, used on the main thread.
 *
 * Same format as [SwipeLog] (without "time" and the outcome fields), plus "label", "phrase" and
 * "pos" (the label's index among the phrase's words, so tests can give the decoder the words
 * before it).
 */
object CollectLog {
    private const val TAG = "Butterfly"
    const val FILE = "collected.jsonl"
    private const val MAX_BYTES = 25L * 1024 * 1024

    private var current: String? = null
    private var active = false

    /** The phrase on screen while the collection screen is in front, else null. */
    val phrase: String? get() = if (active) current else null

    /** Index of the word of [phrase] the next swipe is meant to be. */
    var word = 0
        private set

    /** Told whenever [word] changes. */
    var onProgress: (() -> Unit)? = null

    /** The collection screen shows [phrase]; a different phrase starts at its first word. */
    fun show(phrase: String) {
        if (phrase != current) {
            current = phrase
            word = 0
        }
        active = true
    }

    /** Back to the first word of the phrase on screen. */
    fun restart() {
        word = 0
    }

    /** The collection screen is no longer in front. */
    fun hide() {
        active = false
    }

    fun words(phrase: String): List<String> = phrase.split(' ').filter { it.isNotBlank() }

    /** The word the next swipe is meant to be; null without a phrase or past its end. */
    val label: String? get() = phrase?.let { words(it).getOrNull(word) }

    /** A swipe was made for [label]: on to the next word. */
    fun advance() {
        word++
        onProgress?.invoke()
    }

    /** The last swiped word was deleted: it is to be swiped again. */
    fun back() {
        if (word > 0) {
            word--
            onProgress?.invoke()
        }
    }

    private val io = Executors.newSingleThreadExecutor()
    private var file: File? = null

    fun file(context: Context) = File(context.applicationContext.noBackupFilesDir, FILE)

    fun init(context: Context) {
        file = file(context)
    }

    /**
     * A swiped word meant to be [label], word [pos] of [phrase], was decoded as [candidates];
     * [lm] and [ctx] as in [SwipeLog.gesture].
     */
    fun gesture(
        strokes: List<Stroke>, geometry: KeyGeometry, split: Boolean, candidates: List<String>,
        phrase: String, label: String, pos: Int, lm: String?, ctx: Boolean,
    ) {
        if (candidates.isEmpty() || strokes.isEmpty()) return
        val line = SwipeLog.swipeJson(strokes, geometry, split, candidates, lm, ctx)
            .put("label", label)
            .put("phrase", phrase)
            .put("pos", pos)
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
