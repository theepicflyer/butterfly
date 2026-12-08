package io.github.theepicflyer.butterfly.lm

import java.util.regex.Pattern

/**
 * Byte-level BPE, as in SmolLM2's `tokenizer.json`: ASCII digits are split off one by one, the rest
 * is cut by the GPT-2 pattern, each piece's UTF-8 bytes become one symbol each, and pairs are
 * merged by rank. [tokens] is the vocabulary in id order and [merges] the merge list in rank
 * order ("a b"), both in the byte-to-character form GPT-2 uses ("Ġ" is a space).
 */
class Bpe(tokens: List<String>, merges: List<String>) {
    val vocab: Array<String> = tokens.toTypedArray()
    private val ids = HashMap<String, Int>(tokens.size * 2)

    /**
     * Merges, an open-addressing table from a pair of ids to its rank (high half) and the id it
     * becomes (low half). Boxed Long keys in a HashMap made mapping the dictionary at load time
     * slow on the phone and churned hundreds of MB of garbage.
     */
    private val mergeKeys: LongArray
    private val mergeVals: LongArray
    private val mergeMask: Int

    /** Symbol id of each byte. */
    private val byteIds: IntArray
    private val cache = object : LinkedHashMap<String, IntArray>(512, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, IntArray>?) = size > 4096
    }

    init {
        for ((i, t) in tokens.withIndex()) ids.putIfAbsent(t, i)
        byteIds = IntArray(256) { ids[BYTE_TO_CHAR[it].toString()] ?: 0 }
        var cap = 16
        while (cap < merges.size * 2) cap *= 2
        mergeKeys = LongArray(cap) { EMPTY }
        mergeVals = LongArray(cap)
        mergeMask = cap - 1
        for ((r, m) in merges.withIndex()) {
            val sp = m.indexOf(' ')
            if (sp <= 0) continue
            val a = ids[m.substring(0, sp)] ?: continue
            val b = ids[m.substring(sp + 1)] ?: continue
            val c = ids[m.substring(0, sp) + m.substring(sp + 1)] ?: continue
            val key = pair(a, b)
            var i = slot(key)
            while (mergeKeys[i] != EMPTY && mergeKeys[i] != key) i = (i + 1) and mergeMask
            if (mergeKeys[i] == key) continue // the first (lowest) rank wins
            mergeKeys[i] = key
            mergeVals[i] = (r.toLong() shl 32) or c.toLong()
        }
    }

    private fun slot(key: Long): Int = ((key * -0x61c8864680b583ebL) ushr 40).toInt() and mergeMask

    /** Rank (high half) and result (low half) of merging [a] and [b], or -1. */
    private fun merge(a: Int, b: Int): Long {
        val key = pair(a, b)
        var i = slot(key)
        while (true) {
            val k = mergeKeys[i]
            if (k == key) return mergeVals[i]
            if (k == EMPTY) return -1
            i = (i + 1) and mergeMask
        }
    }

    val size: Int get() = vocab.size

    /** Forgets the pieces of text encoded so far. */
    fun clearCache() = cache.clear()

    fun id(token: String): Int? = ids[token]

    /** Token ids of [text], without special tokens. */
    fun encode(text: String): IntArray {
        val out = ArrayList<Int>(text.length / 3 + 4)
        var start = 0
        // Digits(individual_digits) first: each ASCII digit is its own piece.
        for (i in text.indices) {
            if (text[i] in '0'..'9') {
                if (i > start) encodeRun(text.substring(start, i), out)
                encodePiece(text.substring(i, i + 1), out)
                start = i + 1
            }
        }
        if (start < text.length) encodeRun(text.substring(start), out)
        return out.toIntArray()
    }

    /** The text of token [id] ("Ġclaude" -> " claude"). */
    fun decode(id: Int): String {
        val t = vocab[id]
        val bytes = ByteArray(t.length)
        for ((i, c) in t.withIndex()) bytes[i] = (CHAR_TO_BYTE[c.code] ?: return t).toByte()
        return String(bytes, Charsets.UTF_8)
    }

    private fun encodeRun(run: String, out: ArrayList<Int>, fast: Boolean = true) {
        // A word, with or without one space before it, is one piece (" ?\p{L}+"). Most of what
        // the keyboard encodes is that, and Android's regex is slow.
        if (fast && isWord(run)) {
            encodePiece(run, out)
            return
        }
        val m = PATTERN.matcher(run)
        while (m.find()) encodePiece(m.group(), out)
    }

    /** [encode] without the shortcut for words, for tests. */
    internal fun encodeByPattern(text: String): IntArray {
        val out = ArrayList<Int>()
        encodeRun(text, out, fast = false)
        return out.toIntArray()
    }

    private fun encodePiece(piece: String, out: ArrayList<Int>) {
        cache[piece]?.let { cached ->
            for (t in cached) out.add(t)
            return
        }
        val bytes = piece.toByteArray(Charsets.UTF_8)
        val syms = IntArray(bytes.size) { byteIds[bytes[it].toInt() and 0xff] }
        var n = syms.size
        while (n > 1) {
            var best = Long.MAX_VALUE
            var a = 0
            var b = 0
            for (i in 0 until n - 1) {
                val m = merge(syms[i], syms[i + 1])
                if (m >= 0 && m < best) {
                    best = m
                    a = syms[i]
                    b = syms[i + 1]
                }
            }
            if (best == Long.MAX_VALUE) break
            val c = best.toInt()
            // Merged in place: j never passes i.
            var j = 0
            var i = 0
            while (i < n) {
                if (i < n - 1 && syms[i] == a && syms[i + 1] == b) {
                    syms[j++] = c
                    i += 2
                } else {
                    syms[j++] = syms[i++]
                }
            }
            n = j
        }
        val res = syms.copyOf(n)
        cache[piece] = res
        for (t in res) out.add(t)
    }

    companion object {
        /**
         * Unicode White_Space, which is what \s means in the Rust regex crate. Spelled out because
         * Android's Pattern rejects UNICODE_CHARACTER_CLASS ("Unsupported flags") and the JVM's \s
         * is ASCII without it; \p{L} and \p{N} are Unicode in both.
         */
        private const val WS = "\t\n\u000B\u000C\r \u0085\u00A0\u1680\u2000-\u200A\u2028\u2029\u202F\u205F\u3000"

        /** GPT-2's pre-tokenizer pattern. No flags: Android supports only a few. */
        internal val PATTERN: Pattern = Pattern.compile(
            "'s|'t|'re|'ve|'m|'ll|'d| ?\\p{L}+| ?\\p{N}+| ?[^$WS\\p{L}\\p{N}]+|[$WS]+(?![^$WS])|[$WS]+",
        )

        private fun pair(a: Int, b: Int): Long = (a.toLong() shl 32) or (b.toLong() and 0xffffffffL)

        /** No pair is this: ids aren't negative. */
        private const val EMPTY = -1L

        /** Letters only, after at most one leading space: what " ?\p{L}+" matches whole. */
        private fun isWord(s: String): Boolean {
            var i = if (s.startsWith(' ')) 1 else 0
            if (i >= s.length) return false
            while (i < s.length) {
                val cp = s.codePointAt(i)
                if (!Character.isLetter(cp)) return false
                i += Character.charCount(cp)
            }
            return true
        }

        /** GPT-2's bytes_to_unicode: printable bytes stand for themselves, the rest move to 256+. */
        private val BYTE_TO_CHAR = CharArray(256)
        private val CHAR_TO_BYTE = HashMap<Int, Int>(512)

        init {
            val printable = (('!'.code..'~'.code) + ('¡'.code..'¬'.code) + ('®'.code..'ÿ'.code)).toSet()
            var extra = 0
            for (b in 0 until 256) {
                val c = if (b in printable) b else 256 + extra++
                BYTE_TO_CHAR[b] = c.toChar()
                CHAR_TO_BYTE[c] = b
            }
        }
    }
}
