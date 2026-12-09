package io.github.theepicflyer.butterfly.decoder

import org.json.JSONObject
import java.io.File

/**
 * Swipe recordings exported from the settings screen ("Save recording…"), one JSON object per
 * swiped word. Parsing needs Robolectric (org.json is a stub in plain unit tests).
 *
 * The intended word is the "label" field when a file has one: checked by hand, null when the
 * swipe is too unclear to count. Without it, it is guessed from the outcome: the word if it
 * was kept or picked, else the word written after deleting it ("retyped"), which is often
 * just the next word and not a retry.
 */
object Recordings {
    /** Recordings checked into the repo, used by [RecordedSwipesTest]. */
    val dir = File("src/test/recordings")

    class Sample(
        /** Line number in the file (from 0), or the record's "idx" field if it has one. */
        val line: Int,
        val strokes: List<Stroke>,
        val geo: KeyGeometry,
        val target: String,
        val split: Boolean,
        /** The top candidate the phone showed. */
        val shown: String,
        /**
         * The phrase's words before this one, as the keyboard would have typed them ("The
         * store"); null when the record has no phrase or the word isn't found in it.
         */
        val before: String? = null,
        /** The app version that recorded it ("app"), if the file says. */
        val app: String? = null,
        /** The language model loaded then ("lm"), and whether its scores decoded this word ("ctx"). */
        val lm: String? = null,
        val ctx: Boolean = false,
    )

    class Loaded(val samples: List<Sample>, val noTarget: Int, val unknown: Int)

    fun load(file: File, lex: Lexicon): Loaded {
        val samples = ArrayList<Sample>()
        var noTarget = 0
        var unknown = 0
        var lineNo = -1
        var lastPhrase = ""
        var lastPos = -1
        file.forEachLine { line ->
            lineNo++
            if (line.isBlank()) return@forEachLine
            val o = JSONObject(line)
            val target = when {
                o.has("label") -> if (o.isNull("label")) "" else o.getString("label")
                o.getString("out") == "kept" || o.getString("out") == "picked" -> o.optString("word")
                o.isNull("retyped") -> ""
                else -> o.getString("retyped")
            }
            if (target.isEmpty()) {
                noTarget++
                return@forEachLine
            }
            if (lex.find(target) == null) {
                unknown++
                return@forEachLine
            }
            val keys = o.getJSONArray("keys")
            val cx = FloatArray(26) { keys.getJSONArray(it).getDouble(0).toFloat() }
            val cy = FloatArray(26) { keys.getJSONArray(it).getDouble(1).toFloat() }
            val ss = o.getJSONArray("strokes")
            val strokes = List(ss.length()) { i ->
                val s = ss.getJSONObject(i)
                val xs = s.getJSONArray("x")
                val ys = s.getJSONArray("y")
                val ts = s.getJSONArray("t")
                Stroke(
                    FloatArray(xs.length()) { xs.getDouble(it).toFloat() },
                    FloatArray(ys.length()) { ys.getDouble(it).toFloat() },
                    LongArray(ts.length()) { ts.getLong(it) },
                )
            }
            val shown = o.getJSONArray("cand").optString(0, "")
            // Where the word is in its phrase: "pos" in newer files; else the next match after
            // the last labeled word, as phrases are swiped in order.
            val phrase = o.optString("phrase", "")
            var before: String? = null
            if (phrase.isNotEmpty()) {
                val words = phrase.split(' ')
                val from = if (phrase == lastPhrase) lastPos + 1 else 0
                val pos = o.optInt("pos", -1).takeIf { it in words.indices && words[it].equals(target, ignoreCase = true) }
                    ?: (from until words.size).firstOrNull { words[it].equals(target, ignoreCase = true) }
                    ?: words.indexOfFirst { it.equals(target, ignoreCase = true) }.takeIf { it >= 0 }
                if (pos != null) {
                    before = words.take(pos).mapIndexed { i, w ->
                        val d = lex.find(w)?.display ?: w
                        if (i == 0) d.replaceFirstChar { it.uppercaseChar() } else d
                    }.joinToString(" ")
                    lastPos = pos
                }
                lastPhrase = phrase
            }
            samples.add(Sample(
                o.optInt("idx", lineNo), strokes, KeyGeometry(cx, cy), target, o.optBoolean("split"), shown, before,
                app = o.optString("app").ifEmpty { null }, lm = o.optString("lm").ifEmpty { null }, ctx = o.optBoolean("ctx"),
            ))
        }
        return Loaded(samples, noTarget, unknown)
    }

    class Score(val n: Int, val top1: Int, val top3: Int, val shownOk: Int, val misses: List<String>) {
        override fun toString() =
            "top1=%.1f%% top3=%.1f%% of %d (on the phone: %.1f%%)".format(
                100.0 * top1 / n.coerceAtLeast(1), 100.0 * top3 / n.coerceAtLeast(1), n, 100.0 * shownOk / n.coerceAtLeast(1),
            )
    }

    /** [context]: priors from the language model for a sample, or null to decode without. */
    fun score(dec: GestureDecoder, samples: List<Sample>, maxMisses: Int = 80, context: (Sample) -> FloatArray? = { null }): Score {
        var top1 = 0
        var top3 = 0
        var shownOk = 0
        val misses = ArrayList<String>()
        for (s in samples) {
            val res = dec.decode(s.strokes, s.geo, 3, context(s)).map { it.entry.display.lowercase() }
            val rank = res.indexOf(s.target.lowercase())
            if (rank == 0) top1++ else if (misses.size < maxMisses) misses.add("#${s.line} ${s.target} -> $res")
            if (rank in 0..2) top3++
            if (s.shown.lowercase() == s.target.lowercase()) shownOk++
        }
        return Score(samples.size, top1, top3, shownOk, misses)
    }
}
