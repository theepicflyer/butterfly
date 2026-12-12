package io.github.theepicflyer.butterfly.decoder

import kotlin.math.hypot
import kotlin.math.roundToInt

/**
 * Where this person's thumbs land on each letter key, learned from swiped words they kept, one
 * table per layout. Decoding moves the key centers by it ([apply]): a thumb that habitually
 * lands right of H still reads as H.
 *
 * What is learned: the start and end of each stroke against the first and last letter that
 * stroke swiped. A key's offset is the mean of its samples, pulled toward its half's mean (the
 * thumb's overall habit) while it has few; the half's mean is pulled toward no offset the same
 * way. Counts are capped, so old samples fade and a new grip or layout setting takes over.
 *
 * A layout is told apart by its key centers relative to Q: split or not, row stagger, the
 * apostrophe key, one row. The number row moves every letter alike, so it shares a table.
 */
class TouchOffsets {
    private class Acc {
        var sx = 0f
        var sy = 0f
        var n = 0f

        fun add(dx: Float, dy: Float, cap: Float) {
            if (n + 1f > cap) {
                val keep = (cap - 1f) / n
                sx *= keep
                sy *= keep
                n *= keep
            }
            sx += dx
            sy += dy
            n += 1f
        }
    }

    private class Table {
        val key = Array(26) { Acc() }
        val half = Array(2) { Acc() }
    }

    private val tables = HashMap<String, Table>()

    /** Set when something was learned since the last [save]. */
    var dirty = false
        private set

    /** [geo] with each key center moved to where this person lands on it; [geo] itself if nothing is known. */
    fun apply(geo: KeyGeometry): KeyGeometry {
        val t = tables[layoutKey(geo)] ?: return geo
        val oneRow = geo.rowY != null
        val split = isSplit(geo)
        val cx = FloatArray(26)
        val cy = FloatArray(26)
        for (k in 0 until 26) {
            val h = t.half[halfOf(geo, k, split)]
            val hx = h.sx / (h.n + PER_HALF)
            val hy = h.sy / (h.n + PER_HALF)
            val a = t.key[k]
            cx[k] = geo.cx[k] + ((a.sx + PER_KEY * hx) / (a.n + PER_KEY)).coerceIn(-MAX_SHIFT, MAX_SHIFT)
            cy[k] = if (oneRow) geo.cy[k] else geo.cy[k] + ((a.sy + PER_KEY * hy) / (a.n + PER_KEY)).coerceIn(-MAX_SHIFT, MAX_SHIFT)
        }
        return KeyGeometry(cx, cy)
    }

    /**
     * Learns from a swiped [word] the person kept: [strokes] and [geo] as the keyboard gave them
     * to the decoder (before [apply]). Two-thumb words are learned on the split layout only, where
     * each thumb's letters are the ones on its half; on the full layout only one-finger words are.
     */
    fun learn(strokes: List<Stroke>, geo: KeyGeometry, word: String) {
        val letters = (Lexicon.lettersOf(word) ?: return).map { it - 'a' }
        if (letters.isEmpty() || strokes.isEmpty()) return
        val t = tables.getOrPut(layoutKey(geo)) { Table() }
        val split = isSplit(geo)
        if (split) {
            val mid = mid(geo)
            for (h in 0..1) {
                val ls = letters.filter { (geo.cx[it] > mid) == (h == 1) }
                val ss = strokes.filter { (it.xs[0] > mid) == (h == 1) }
                if (ls.isEmpty() || ss.size != 1) continue
                learnStroke(t, geo, ss[0], ls, h)
            }
        } else if (strokes.size == 1) {
            learnStroke(t, geo, strokes[0], letters, 0)
        }
    }

    private fun learnStroke(t: Table, geo: KeyGeometry, s: Stroke, letters: List<Int>, half: Int) {
        sample(t, geo, letters.first(), half, s.xs[0], s.ys[0])
        if (letters.size > 1) sample(t, geo, letters.last(), half, s.xs[s.size - 1], s.ys[s.size - 1])
    }

    private fun sample(t: Table, geo: KeyGeometry, k: Int, half: Int, x: Float, y: Float) {
        val dx = x - geo.cx[k]
        val dy = if (geo.rowY != null) 0f else y - geo.cy[k]
        // Farther off than this, the letter was likely typed by the other thumb or not meant.
        if (hypot(dx, dy) > OUTLIER) return
        t.key[k].add(dx, dy, KEY_CAP)
        t.half[half].add(dx, dy, HALF_CAP)
        dirty = true
    }

    /** Forgets everything; nothing is left to save. */
    fun clear() {
        tables.clear()
        dirty = false
    }

    /** One line per table and key: layout, then "h0", "h1" or the letter, then sx, sy, n. */
    fun save(): String {
        dirty = false
        val sb = StringBuilder()
        for ((layout, t) in tables) {
            fun line(name: String, a: Acc) {
                if (a.n > 0f) sb.append(layout).append('\t').append(name).append('\t')
                    .append(a.sx).append('\t').append(a.sy).append('\t').append(a.n).append('\n')
            }
            for (h in 0..1) line("h$h", t.half[h])
            for (k in 0 until 26) line(('a' + k).toString(), t.key[k])
        }
        return sb.toString()
    }

    fun restore(text: String) {
        tables.clear()
        for (line in text.lineSequence()) {
            val p = line.split('\t')
            if (p.size != 5) continue
            val sx = p[2].toFloatOrNull() ?: continue
            val sy = p[3].toFloatOrNull() ?: continue
            val n = p[4].toFloatOrNull() ?: continue
            val t = tables.getOrPut(p[0]) { Table() }
            val a = when {
                p[1] == "h0" -> t.half[0]
                p[1] == "h1" -> t.half[1]
                p[1].length == 1 && p[1][0] in 'a'..'z' -> t.key[p[1][0] - 'a']
                else -> continue
            }
            a.sx = sx
            a.sy = sy
            a.n = n
        }
        dirty = false
    }

    companion object {
        /** Samples a key needs before its own mean counts as much as its half's. */
        const val PER_KEY = 3f

        /** Samples a half needs before its mean counts as much as no offset. */
        const val PER_HALF = 5f

        /** Most samples remembered per key and per half: older ones fade. */
        const val KEY_CAP = 40f
        const val HALF_CAP = 200f

        /** Largest move of a key center, in keys. */
        const val MAX_SHIFT = 1f

        /** Samples farther than this from their key (in keys) are skipped. */
        const val OUTLIER = 1.5f

        private const val Q = 'q' - 'a'
        private const val T = 't' - 'a'
        private const val Y = 'y' - 'a'

        /** The letters in two halves with a gap between T and Y. */
        fun isSplit(geo: KeyGeometry) = geo.cx[Y] - geo.cx[T] > 1.5f

        private fun mid(geo: KeyGeometry) = (geo.cx[T] + geo.cx[Y]) / 2

        private fun halfOf(geo: KeyGeometry, k: Int, split: Boolean) = if (split && geo.cx[k] > mid(geo)) 1 else 0

        /** Key centers relative to Q in twentieths of a key. */
        fun layoutKey(geo: KeyGeometry): String = buildString {
            for (k in 0 until 26) {
                if (k > 0) append(',')
                append(((geo.cx[k] - geo.cx[Q]) * 20).roundToInt()).append(':').append(((geo.cy[k] - geo.cy[Q]) * 20).roundToInt())
            }
        }
    }
}
