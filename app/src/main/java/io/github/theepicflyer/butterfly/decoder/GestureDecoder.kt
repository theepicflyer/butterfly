package io.github.theepicflyer.butterfly.decoder

import kotlin.math.ceil
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Turns swipe paths from one finger or two thumbs into ranked words.
 *
 * Two-thumb model (inspired by KeyMonk): when a word is made of two or more strokes, each
 * stroke belongs to the thumb whose half of the keyboard it started on. A word's letters are
 * split by half ([KeyGeometry.SIDE]); the left thumb's strokes must trace the left-half
 * letters in order, and the right thumb's strokes the right-half letters. The moments each
 * thumb reaches its keys decide how the two halves interleave ("from" vs "form").
 *
 * With a single stroke the whole word is traced by one finger (ordinary swipe typing).
 *
 * Matching: each stroke is compared with the ideal path through its letters' key centers
 * using dynamic time warping (DTW) over arc-length resampled points. The spatial cost is
 * combined with the word's frequency, then the best few are re-ranked by timing.
 */
class GestureDecoder(private val lex: Lexicon) {

    class Params {
        /** Points each stroke and template is resampled to. */
        var samples = 32

        /** DTW band as a fraction of the path (limits how far the alignment may warp). */
        var band = 0.3f

        /** Typical deviation of a path from the ideal one, in key units. */
        var sigma = 0.35f

        /**
         * Evidence grows with how far the finger traveled: a stroke's squared average deviation
         * is multiplied by (1 + lengthWeight * path length in keys).
         */
        var lengthWeight = 0.5f

        /** Extra weight on how well the stroke's first and last points hit the first and last keys. */
        var endpointWeight = 1f

        /**
         * Weight on sharp turns in the path that the word has no key near. Catches retracing a
         * straight line, e.g. E -> R -> E in "there", which plain path distance barely notices.
         */
        var cornerWeight = 1.5f

        /** Weight of the word-frequency prior. */
        var lmWeight = 1.1f

        /** Start/end keys considered: nearest key plus those up to this much farther away. */
        var endpointMargin = 0.75f
        var endpointRadius = 1.5f

        /** Strokes that move less than this (key units) are taps. */
        var tapThreshold = 0.25f

        /** Out-of-order slack between thumbs before a penalty applies, and penalty per ms beyond it. */
        var timingTolMs = 30f
        var timingScaleMs = 120f
        var timingMax = 6f

        /** How many best spatial+prior candidates get the timing check. */
        var rerank = 40
    }

    val params = Params()

    class Result(val entry: Lexicon.Entry, val score: Float) {
        override fun toString() = "${entry.display}(${"%.2f".format(score)})"
    }

    /** A stroke prepared for matching. */
    private class Prep(
        val n: Int,
        val x: FloatArray,
        val y: FloatArray,
        val t: FloatArray,
        val length: Float,
        val isTap: Boolean,
        val startMask: Int,
        val endMask: Int,
        /** Lift time, relative to the first touch. */
        val endTime: Float,
        /** The de-jittered raw stroke and its cumulative arc length, for locating key hits. */
        val src: Stroke,
        val cum: FloatArray,
        val t0: Long,
        /** Sharp turns in the path: x0, y0, x1, y1, ... */
        val corners: FloatArray,
    )

    // ---- per-entry pruning tables (built lazily, extended when the lexicon grows) ----
    private var built = 0
    private var firstAll = ByteArray(0)
    private var lastAll = ByteArray(0)
    private val firstSide = arrayOf(ByteArray(0), ByteArray(0))
    private val lastSide = arrayOf(ByteArray(0), ByteArray(0))
    private val countSide = arrayOf(ByteArray(0), ByteArray(0))

    private fun ensureTables() {
        val n = lex.size
        if (built == n) return
        if (firstAll.size < n) {
            val cap = max(n, firstAll.size * 2)
            firstAll = firstAll.copyOf(cap)
            lastAll = lastAll.copyOf(cap)
            for (s in 0..1) {
                firstSide[s] = firstSide[s].copyOf(cap)
                lastSide[s] = lastSide[s].copyOf(cap)
                countSide[s] = countSide[s].copyOf(cap)
            }
        }
        for (w in built until n) {
            val keys = lex[w].keys
            firstAll[w] = keys[0]
            lastAll[w] = keys[keys.size - 1]
            for (s in 0..1) {
                firstSide[s][w] = -1
                lastSide[s][w] = -1
                countSide[s][w] = 0
            }
            for (k in keys) {
                val s = KeyGeometry.SIDE[k.toInt()]
                if (countSide[s][w].toInt() == 0) firstSide[s][w] = k
                lastSide[s][w] = k
                countSide[s][w] = (countSide[s][w] + 1).toByte()
            }
        }
        built = n
    }

    // ---- scratch buffers ----
    private val maxS = 64
    private val dtwBuf = FloatArray(maxS * maxS)
    private val tx = FloatArray(maxS)
    private val ty = FloatArray(maxS)
    private val vx = FloatArray(Lexicon.MAX_LEN)
    private val vy = FloatArray(Lexicon.MAX_LEN)
    private val vSample = IntArray(Lexicon.MAX_LEN)
    private val letterVertex = IntArray(Lexicon.MAX_LEN)
    private val minI = IntArray(maxS)
    private val maxI = IntArray(maxS)
    private val seq = arrayOf(IntArray(Lexicon.MAX_LEN), IntArray(Lexicon.MAX_LEN))
    private val seqPos = arrayOf(IntArray(Lexicon.MAX_LEN), IntArray(Lexicon.MAX_LEN))
    private val seqLen = IntArray(2)
    private val maxStrokes = 8
    private val dpBest = FloatArray(maxStrokes * (Lexicon.MAX_LEN + 1))
    private val dpArg = IntArray(maxStrokes * (Lexicon.MAX_LEN + 1))
    private val letterTime = FloatArray(Lexicon.MAX_LEN)
    private val vertexTime = FloatArray(Lexicon.MAX_LEN)

    /**
     * Decodes the strokes of one word. Strokes are in key units with millisecond timestamps.
     * Returns up to [maxResults] candidates, best first.
     */
    fun decode(strokesIn: List<Stroke>, geo: KeyGeometry, maxResults: Int = 8): List<Result> {
        ensureTables()
        if (strokesIn.isEmpty()) return emptyList()
        val strokes = strokesIn.sortedBy { it.startTime }
        val t0 = strokes[0].startTime
        val preps = strokes.map { prepare(it, geo, t0) }
        val sided = strokes.size >= 2
        val chan = arrayOf(ArrayList<Prep>(), ArrayList<Prep>())
        if (sided) {
            for (p in preps) chan[KeyGeometry.SIDE[geo.nearestKey(p.x[0], p.y[0])]].add(p)
        } else {
            chan[0].add(preps[0])
        }
        if (chan[0].size > maxStrokes || chan[1].size > maxStrokes) return emptyList()
        val userLen = FloatArray(2) { c -> chan[c].sumOf { it.length.toDouble() }.toFloat() }

        val k = max(params.rerank, maxResults)
        val topIdx = IntArray(k)
        val topScore = FloatArray(k)
        var topN = 0
        var worstPos = 0

        for (w in 0 until lex.size) {
            val e = lex[w]
            if (e.blocked) continue
            if (sided) {
                var ok = true
                for (c in 0..1) {
                    val cnt = countSide[c][w].toInt()
                    val ch = chan[c]
                    if (ch.isEmpty()) {
                        if (cnt > 0) { ok = false; break }
                    } else {
                        if (cnt < ch.size ||
                            (ch[0].startMask and (1 shl firstSide[c][w].toInt())) == 0 ||
                            (ch[ch.size - 1].endMask and (1 shl lastSide[c][w].toInt())) == 0
                        ) { ok = false; break }
                    }
                }
                if (!ok) continue
            } else {
                val p = chan[0][0]
                if ((p.startMask and (1 shl firstAll[w].toInt())) == 0 ||
                    (p.endMask and (1 shl lastAll[w].toInt())) == 0
                ) continue
            }

            val spatial = spatialCost(e, sided, chan, userLen, geo)
            if (spatial >= INF) continue
            val score = -spatial + params.lmWeight * e.prior

            if (topN < k) {
                topIdx[topN] = w
                topScore[topN] = score
                topN++
                if (topN == k) worstPos = argMin(topScore, topN)
            } else if (score > topScore[worstPos]) {
                topIdx[worstPos] = w
                topScore[worstPos] = score
                worstPos = argMin(topScore, topN)
            }
        }

        val results = ArrayList<Result>(topN)
        val needTiming = sided && chan[0].isNotEmpty() && chan[1].isNotEmpty()
        for (i in 0 until topN) {
            val e = lex[topIdx[i]]
            var score = topScore[i]
            if (needTiming) score -= timingPenalty(e, chan, geo)
            results.add(Result(e, score))
        }
        results.sortByDescending { it.score }
        return if (results.size > maxResults) results.subList(0, maxResults).toList() else results
    }

    private fun spatialCost(
        e: Lexicon.Entry,
        sided: Boolean,
        chan: Array<ArrayList<Prep>>,
        userLen: FloatArray,
        geo: KeyGeometry,
    ): Float {
        fillSequences(e, sided)
        var spatial = 0f
        for (c in 0..1) {
            if (chan[c].isEmpty()) continue
            if (seqLen[c] == 0) return INF
            if (chan[c].size == 1 && !lengthPlausible(seq[c], seqLen[c], geo, chan[c][0], userLen[c])) return INF
            spatial += channelCost(chan[c], seq[c], seqLen[c], geo, track = false)
            if (spatial >= INF) return INF
        }
        return spatial
    }

    /** Debug aid: spatial cost, prior and timing penalty of specific words for these strokes. */
    fun explain(strokesIn: List<Stroke>, geo: KeyGeometry, words: List<String>): List<String> {
        ensureTables()
        val strokes = strokesIn.sortedBy { it.startTime }
        val t0 = strokes[0].startTime
        val preps = strokes.map { prepare(it, geo, t0) }
        val sided = strokes.size >= 2
        val chan = arrayOf(ArrayList<Prep>(), ArrayList<Prep>())
        if (sided) for (p in preps) chan[KeyGeometry.SIDE[geo.nearestKey(p.x[0], p.y[0])]].add(p)
        else chan[0].add(preps[0])
        val userLen = FloatArray(2) { c -> chan[c].sumOf { it.length.toDouble() }.toFloat() }
        return words.map { w ->
            val e = lex.find(w) ?: return@map "$w: not in lexicon"
            val sp = spatialCost(e, sided, chan, userLen, geo)
            val tp = if (sided && chan[0].isNotEmpty() && chan[1].isNotEmpty() && sp < INF) timingPenalty(e, chan, geo) else 0f
            "$w: spatial=%.2f prior=%.2f timing=%.2f userLen=%s".format(sp, e.prior, tp, userLen.joinToString()) +
                if (tp > 0f) " times=" + lastLetterTimes.joinToString { it.toInt().toString() } else ""
        }
    }

    private fun argMin(a: FloatArray, n: Int): Int {
        var b = 0
        for (i in 1 until n) if (a[i] < a[b]) b = i
        return b
    }

    private fun fillSequences(e: Lexicon.Entry, sided: Boolean) {
        seqLen[0] = 0
        seqLen[1] = 0
        val keys = e.keys
        for (i in keys.indices) {
            val key = keys[i].toInt()
            val c = if (sided) KeyGeometry.SIDE[key] else 0
            seq[c][seqLen[c]] = key
            seqPos[c][seqLen[c]] = i
            seqLen[c]++
        }
    }

    /** Rejects templates whose length is wildly different from what the finger traveled. */
    private fun lengthPlausible(s: IntArray, n: Int, geo: KeyGeometry, p: Prep, userLen: Float): Boolean {
        var len = 0f
        var prev = s[0]
        for (i in 1 until n) {
            val k = s[i]
            if (k != prev) {
                val dx = geo.cx[k] - geo.cx[prev]
                val dy = geo.cy[k] - geo.cy[prev]
                len += sqrt(dx * dx + dy * dy)
                prev = k
            }
        }
        if (p.isTap) return len == 0f
        return len <= 1.7f * userLen + 2.0f && len >= 0.45f * userLen - 1.5f
    }

    /**
     * Best way to split a channel's letters across its strokes (in time order), each stroke
     * taking at least one letter. Returns the summed spatial cost; with [track], also records
     * each letter's arrival time in [letterTime] (indexed by sequence position).
     */
    private fun channelCost(strokes: List<Prep>, s: IntArray, n: Int, geo: KeyGeometry, track: Boolean): Float {
        val m = strokes.size
        if (m == 1) return chunkCost(strokes[0], s, 0, n, geo, track)
        val w = Lexicon.MAX_LEN + 1
        // dpBest[st * w + e]: best cost covering letters [0, e) with strokes 0..st
        for (st in 0 until m) for (e in 0..n) dpBest[st * w + e] = INF
        for (e in 1..n - (m - 1)) dpBest[e] = chunkCost(strokes[0], s, 0, e, geo, false)
        for (st in 1 until m) {
            for (e in st + 1..n - (m - 1 - st)) {
                var best = INF
                var arg = -1
                for (b in st until e) {
                    val prev = dpBest[(st - 1) * w + b]
                    if (prev >= INF) continue
                    val c = chunkCost(strokes[st], s, b, e, geo, false)
                    if (prev + c < best) {
                        best = prev + c
                        arg = b
                    }
                }
                dpBest[st * w + e] = best
                dpArg[st * w + e] = arg
            }
        }
        val total = dpBest[(m - 1) * w + n]
        if (track && total < INF) {
            var e = n
            for (st in m - 1 downTo 0) {
                val b = if (st == 0) 0 else dpArg[st * w + e]
                chunkCost(strokes[st], s, b, e, geo, true)
                e = b
            }
        }
        return total
    }

    /** Spatial cost of one stroke tracing letters s[from until to]. */
    private fun chunkCost(p: Prep, s: IntArray, from: Int, to: Int, geo: KeyGeometry, track: Boolean): Float {
        // Collapse repeated keys into vertices.
        var nv = 0
        var prev = -1
        for (i in from until to) {
            val key = s[i]
            if (key != prev) {
                vx[nv] = geo.cx[key]
                vy[nv] = geo.cy[key]
                nv++
                prev = key
            }
            letterVertex[i] = nv - 1
        }
        if (p.isTap && nv > 1) return INF

        val m = buildTemplate(nv)
        val c = dtw(p, m, track)
        if (track) {
            for (v in 0 until nv) vertexTime[v] = hitTime(p, v)
            for (i in from until to) {
                val v = letterVertex[i]
                letterTime[i] = if (i > from && letterVertex[i - 1] == v) {
                    // A repeated key typed by resting on it: it counts until the thumb moves on.
                    if (v + 1 < nv) vertexTime[v + 1] - 1f else p.endTime
                } else {
                    vertexTime[v]
                }
            }
        }
        if (c >= INF) return INF
        var cornerTerm = 0f
        if (params.cornerWeight > 0f) {
            val cs = p.corners
            var i = 0
            while (i < cs.size) {
                var best = Float.MAX_VALUE
                for (v in 0 until nv) {
                    val dx = cs[i] - vx[v]
                    val dy = cs[i + 1] - vy[v]
                    best = min(best, dx * dx + dy * dy)
                }
                cornerTerm += best
                i += 2
            }
            cornerTerm *= params.cornerWeight / (params.sigma * params.sigma)
        }
        val z = c / params.sigma
        var term = z * z * (1f + params.lengthWeight * p.length)
        if (params.endpointWeight > 0f) {
            val sx = p.x[0] - vx[0]
            val sy = p.y[0] - vy[0]
            var e2 = sx * sx + sy * sy
            if (!p.isTap) {
                val ex = p.x[p.n - 1] - vx[nv - 1]
                val ey = p.y[p.n - 1] - vy[nv - 1]
                e2 += ex * ex + ey * ey
            }
            term += params.endpointWeight * e2 / (params.sigma * params.sigma)
        }
        return term + cornerTerm
    }

    /** Resamples the polyline vx/vy[0 until nv] into tx/ty; returns the sample count. */
    private fun buildTemplate(nv: Int): Int {
        if (nv == 1) {
            tx[0] = vx[0]
            ty[0] = vy[0]
            vSample[0] = 0
            return 1
        }
        val m = params.samples
        var total = 0f
        for (i in 1 until nv) {
            val dx = vx[i] - vx[i - 1]
            val dy = vy[i] - vy[i - 1]
            total += sqrt(dx * dx + dy * dy)
        }
        var seg = 0
        var segStart = 0f
        var segLen = segLength(0)
        var cum = 0f
        vSample[0] = 0
        for (i in 1 until nv) {
            val dx = vx[i] - vx[i - 1]
            val dy = vy[i] - vy[i - 1]
            cum += sqrt(dx * dx + dy * dy)
            vSample[i] = (cum / total * (m - 1)).roundToInt()
        }
        for (j in 0 until m) {
            val target = total * j / (m - 1)
            while (seg < nv - 2 && segStart + segLen < target) {
                segStart += segLen
                seg++
                segLen = segLength(seg)
            }
            val f = if (segLen > 1e-6f) ((target - segStart) / segLen).coerceIn(0f, 1f) else 0f
            tx[j] = vx[seg] + (vx[seg + 1] - vx[seg]) * f
            ty[j] = vy[seg] + (vy[seg + 1] - vy[seg]) * f
        }
        return m
    }

    private fun segLength(i: Int): Float {
        val dx = vx[i + 1] - vx[i]
        val dy = vy[i + 1] - vy[i]
        return sqrt(dx * dx + dy * dy)
    }

    /**
     * Symmetric DTW between the stroke and the template in tx/ty, normalized to an average
     * distance. With [track], fills [minI] with the earliest stroke sample aligned to each
     * template sample.
     */
    private fun dtw(p: Prep, m: Int, track: Boolean): Float {
        val n = p.n
        val ux = p.x
        val uy = p.y
        val d = dtwBuf
        val bandW = params.band * (m - 1)
        for (i in 0 until n) {
            val lo: Int
            val hi: Int
            if (n == 1 || m == 1) {
                lo = 0
                hi = m - 1
            } else {
                val center = i.toFloat() * (m - 1) / (n - 1)
                lo = max(0, floor(center - bandW).toInt())
                hi = min(m - 1, ceil(center + bandW).toInt())
            }
            val row = i * m
            for (j in 0 until m) {
                if (j < lo || j > hi) {
                    d[row + j] = INF
                    continue
                }
                val dx = ux[i] - tx[j]
                val dy = uy[i] - ty[j]
                val dist = sqrt(dx * dx + dy * dy)
                if (i == 0 && j == 0) {
                    d[0] = 2f * dist
                    continue
                }
                var best = INF
                if (i > 0) best = d[row - m + j] + dist
                if (j > 0) best = min(best, d[row + j - 1] + dist)
                if (i > 0 && j > 0) best = min(best, d[row - m + j - 1] + 2f * dist)
                d[row + j] = best
            }
        }
        val total = d[(n - 1) * m + m - 1]
        if (total >= INF) return INF
        if (track) {
            for (j in 0 until m) {
                minI[j] = Int.MAX_VALUE
                maxI[j] = -1
            }
            var i = n - 1
            var j = m - 1
            while (true) {
                if (i < minI[j]) minI[j] = i
                if (i > maxI[j]) maxI[j] = i
                if (i == 0 && j == 0) break
                if (i == 0) { j--; continue }
                if (j == 0) { i--; continue }
                val diag = d[(i - 1) * m + j - 1]
                val up = d[(i - 1) * m + j]
                val left = d[i * m + j - 1]
                if (diag <= up && diag <= left) { i--; j-- } else if (up <= left) i-- else j--
            }
        }
        return total / (n + m)
    }

    /** Last letter times computed by [timingPenalty] (debugging). */
    var lastLetterTimes: FloatArray = FloatArray(0)
        private set

    /** Penalty for the thumbs reaching the word's letters out of order. */
    private fun timingPenalty(e: Lexicon.Entry, chan: Array<ArrayList<Prep>>, geo: KeyGeometry): Float {
        fillSequences(e, sided = true)
        val times = FloatArray(e.keys.size)
        lastLetterTimes = times
        for (c in 0..1) {
            if (seqLen[c] == 0) continue
            val cost = channelCost(chan[c], seq[c], seqLen[c], geo, track = true)
            if (cost >= INF) return 0f
            for (q in 0 until seqLen[c]) times[seqPos[c][q]] = letterTime[q]
        }
        var pen = 0f
        val keys = e.keys
        for (i in 0 until keys.size - 1) {
            if (KeyGeometry.SIDE[keys[i].toInt()] == KeyGeometry.SIDE[keys[i + 1].toInt()]) continue
            val late = times[i] - times[i + 1] - params.timingTolMs
            if (late > 0) pen += params.timingMax * (1f - exp(-late / params.timingScaleMs))
        }
        return pen
    }

    private fun prepare(raw: Stroke, geo: KeyGeometry, t0: Long): Prep {
        val s = dropJitter(raw)
        val isTap = s.size < 2 || s.maxDisplacement() < params.tapThreshold
        val n: Int
        val x: FloatArray
        val y: FloatArray
        val t: FloatArray
        var length = 0f
        val cum = FloatArray(s.size)
        for (i in 1 until s.size) {
            val dx = s.xs[i] - s.xs[i - 1]
            val dy = s.ys[i] - s.ys[i - 1]
            cum[i] = cum[i - 1] + sqrt(dx * dx + dy * dy)
        }
        if (isTap) {
            n = 1
            x = floatArrayOf(s.xs[0])
            y = floatArrayOf(s.ys[0])
            t = floatArrayOf((s.ts[0] - t0).toFloat())
        } else {
            n = params.samples
            x = FloatArray(n)
            y = FloatArray(n)
            t = FloatArray(n)
            length = resample(s, cum, n, t0, x, y, t)
        }
        val m = params.endpointMargin
        val r = params.endpointRadius
        return Prep(
            n, x, y, t, length, isTap,
            geo.candidateMask(x[0], y[0], m, r),
            geo.candidateMask(x[n - 1], y[n - 1], m, r),
            (raw.endTime - t0).toFloat(),
            s, cum, t0,
            if (isTap) FloatArray(0) else findCorners(x, y, n, length),
        )
    }

    /** Points where the path turns by more than ~100 degrees, measured over half a key each way. */
    private fun findCorners(x: FloatArray, y: FloatArray, n: Int, length: Float): FloatArray {
        if (length < 1f) return FloatArray(0)
        val spacing = length / (n - 1)
        val k = (0.5f / spacing).roundToInt().coerceIn(1, 4)
        val cos = FloatArray(n) { 1f }
        for (i in k until n - k) {
            val ax = x[i] - x[i - k]
            val ay = y[i] - y[i - k]
            val bx = x[i + k] - x[i]
            val by = y[i + k] - y[i]
            val la = sqrt(ax * ax + ay * ay)
            val lb = sqrt(bx * bx + by * by)
            if (la < 1e-4f || lb < 1e-4f) continue
            cos[i] = (ax * bx + ay * by) / (la * lb)
        }
        val out = ArrayList<Float>()
        for (i in k until n - k) {
            if (cos[i] < CORNER_COS && cos[i] <= cos[i - 1] && cos[i] < cos[i + 1]) {
                out.add(x[i])
                out.add(y[i])
            }
        }
        return out.toFloatArray()
    }

    /**
     * When the finger reached template vertex [v] (in vx/vy). The first vertex is reached at
     * touch-down. Otherwise, among the stroke points in the stretch DTW aligned to the vertex,
     * take the earliest one about as close to the key as the path ever gets there, so that
     * resting on a key counts from arrival.
     */
    private fun hitTime(p: Prep, v: Int): Float {
        if (p.n == 1 || v == 0) return p.t[0]
        val jv = vSample[v]
        if (maxI[jv] < 0) return p.t[0]
        val lo = max(0, minI[jv] - 1)
        val hi = min(p.n - 1, maxI[jv] + 1)
        val total = p.length
        val sLo = total * lo / (p.n - 1) - 1e-4f
        val sHi = total * hi / (p.n - 1) + 1e-4f
        val src = p.src
        var first = -1
        var last = -1
        var bestD = Float.MAX_VALUE
        for (i in 0 until src.size) {
            val c = p.cum[i]
            if (c < sLo) continue
            if (c > sHi) break
            if (first < 0) first = i
            last = i
            val dx = src.xs[i] - vx[v]
            val dy = src.ys[i] - vy[v]
            bestD = min(bestD, sqrt(dx * dx + dy * dy))
        }
        if (first < 0) return p.t[minI[jv]]
        val near = bestD + HIT_SLACK
        for (i in first..last) {
            val dx = src.xs[i] - vx[v]
            val dy = src.ys[i] - vy[v]
            if (sqrt(dx * dx + dy * dy) <= near) return (src.ts[i] - p.t0).toFloat()
        }
        return p.t[minI[jv]]
    }

    /**
     * Drops points within a small radius of the last kept one, so a resting finger's jitter
     * does not add path length. Kept points keep their arrival time.
     */
    private fun dropJitter(s: Stroke): Stroke {
        if (s.size < 3) return s
        val r2 = JITTER_RADIUS * JITTER_RADIUS
        val xs = FloatArray(s.size)
        val ys = FloatArray(s.size)
        val ts = LongArray(s.size)
        xs[0] = s.xs[0]; ys[0] = s.ys[0]; ts[0] = s.ts[0]
        var n = 1
        for (i in 1 until s.size) {
            val dx = s.xs[i] - xs[n - 1]
            val dy = s.ys[i] - ys[n - 1]
            if (dx * dx + dy * dy >= r2) {
                xs[n] = s.xs[i]; ys[n] = s.ys[i]; ts[n] = s.ts[i]
                n++
            }
        }
        if (n == s.size) return s
        return Stroke(xs.copyOf(n), ys.copyOf(n), ts.copyOf(n))
    }

    /**
     * Resamples by arc length. Each sample's time is when the finger first reached that
     * point along its path, so resting on a key counts from arrival.
     */
    private fun resample(s: Stroke, cum: FloatArray, n: Int, t0: Long, ox: FloatArray, oy: FloatArray, ot: FloatArray): Float {
        val cnt = s.size
        val total = cum[cnt - 1]
        var j = 0
        for (k in 0 until n) {
            val target = total * k / (n - 1)
            while (j < cnt - 2 && cum[j + 1] < target) j++
            val seg = cum[j + 1] - cum[j]
            val f = if (seg > 1e-6f) ((target - cum[j]) / seg).coerceIn(0f, 1f) else 0f
            ox[k] = s.xs[j] + (s.xs[j + 1] - s.xs[j]) * f
            oy[k] = s.ys[j] + (s.ys[j + 1] - s.ys[j]) * f
            ot[k] = (s.ts[j] - t0) + (s.ts[j + 1] - s.ts[j]) * f
        }
        return total
    }

    companion object {
        const val INF = 1e30f
        const val JITTER_RADIUS = 0.08f

        /** Key units: how much farther than the closest approach still counts as having reached a key. */
        const val HIT_SLACK = 0.3f

        /** cos(100 degrees): sharper turns count as corners. */
        const val CORNER_COS = -0.17f
    }
}
