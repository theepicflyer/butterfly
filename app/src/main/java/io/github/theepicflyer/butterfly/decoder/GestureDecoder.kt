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
 * Two-thumb model (inspired by KeyMonk): when a word is made of two or more strokes, every
 * letter is typed by one of the strokes, each stroke traces its letters in word order, and
 * the moments the strokes reach their letters interleave in word order ("from" vs "form").
 * A stroke normally types the letters on the half it started on ([KeyGeometry.SIDE]), but a
 * thumb may cross the middle to type a letter on the other half if its path passes that key
 * (at a small cost per crossed letter). Each word's letters are assigned to strokes by a
 * search over these choices, and the cheapest assignment counts.
 *
 * With a single stroke the whole word is traced by one finger (ordinary swipe typing).
 *
 * Split, the letters next to the gap have a second key on the other half ([KeyGeometry.altX]).
 * Each stroke uses whichever of a letter's two keys its path comes nearer to ([Prep.kx]); a
 * second key on the stroke's own half is not a crossing, but like one it must be on the path.
 *
 * On the one-row layout ([KeyGeometry.rowY]) every letter is on one row, so strokes are
 * moved onto it first and only their left-right movement counts.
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
        var cornerWeight = 1f

        /** Weight of the word-frequency prior. */
        var lmWeight = 1.1f

        /**
         * Start/end keys considered: nearest key plus those up to this much farther away. A thumb
         * often starts or ends past the edge of the key it means, nearer the next one.
         */
        var endpointMargin = 0.9f
        var endpointRadius = 1.5f

        /** Strokes that move less than this (key units) are taps. */
        var tapThreshold = 0.25f

        /** Out-of-order slack between thumbs before a penalty applies, and penalty per ms beyond it. */
        var timingTolMs = 30f
        var timingScaleMs = 120f
        var timingMax = 6f

        /** How many best spatial+prior candidates get the timing check. */
        var rerank = 40

        /**
         * A stroke may type a letter on the other half only if its path comes this close to the
         * key (key units).
         */
        var crossRadius = 1.0f

        /** Cost per letter typed by a stroke that started on the other half. */
        var crossWeight = 1f

        /** Cost per letter typed on its second key ([KeyGeometry.altX]). */
        var seamWeight = 0.5f

        /** A stroke uses a letter's second key if its path comes this much (keys) nearer to it than to the first. */
        var altMargin = 0.5f

        /**
         * Letter assignments where a stroke reaches a letter this much (ms) after the stroke
         * typing the next letter are not considered at all.
         */
        var orderSlackMs = 400f

        /**
         * Cost of reading a stroke as ending at its last rest (the thumb rested on its last
         * letter, then drifted toward the next one before lifting): a fixed part, plus a part
         * per key of path dropped.
         */
        var driftFixed = 5f
        var driftWeight = 1f

        /**
         * Skip words that can't make the list: the same results, faster. Off only to check that
         * ([DecoderAccuracyTest.pruningChangesNothing]).
         */
        var prune = true
    }

    val params = Params()

    /**
     * While scoring a word in the first pass of [decode]: the spatial cost at or above which it
     * can't make the list (its prior less the list's worst score), or INF. Lower bounds on the
     * cost are checked against it to stop early ([chunkCost], [assignCost]).
     */
    private var budget = INF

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
    ) {
        /** Which half the stroke started on (0 = left). Set for multi-stroke words. */
        var home = 0

        /** Keys the path passes within [Params.crossRadius] of, plus the start and end keys. */
        var nearMask = 0

        /** First and last time (ms) the path is that close to each key. */
        val nearFirst = FloatArray(26)
        val nearLast = FloatArray(26)

        /** The stroke cut at one of its last rests, for each rest it moved on from. */
        var drifts: List<Drift> = emptyList()

        /** End keys of the stroke or any of its drift cuts. */
        var anyEndMask = endMask

        /**
         * Where this stroke would type each letter: its key, or its second key on the other half
         * ([KeyGeometry.altX]) when the path comes nearer to that one ([altMask]). [kSide] is the
         * half of the key used.
         */
        val kx = FloatArray(26)
        val ky = FloatArray(26)
        val kSide = IntArray(26)
        var altMask = 0
    }

    /** A stroke cut at a rest ([prep]), the cost of the cut, and the dropped tail's start and direction. */
    private class Drift(val prep: Prep, val cost: Float, val x: Float, val y: Float, val dx: Float, val dy: Float)

    // ---- per-entry pruning tables (built lazily, extended when the lexicon grows) ----
    private var built = 0
    private var firstAll = ByteArray(0)
    private var lastAll = ByteArray(0)
    private var letterMask = IntArray(0)

    private fun ensureTables() {
        val n = lex.size
        if (built == n) return
        if (firstAll.size < n) {
            val cap = max(n, firstAll.size * 2)
            firstAll = firstAll.copyOf(cap)
            lastAll = lastAll.copyOf(cap)
            letterMask = letterMask.copyOf(cap)
        }
        for (w in built until n) {
            val keys = lex[w].keys
            firstAll[w] = keys[0]
            lastAll[w] = keys[keys.size - 1]
            var mask = 0
            for (k in keys) mask = mask or (1 shl k.toInt())
            letterMask[w] = mask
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
    private val maxStrokes = 8
    private val letterTime = FloatArray(Lexicon.MAX_LEN)
    private val vertexTime = FloatArray(Lexicon.MAX_LEN)

    /**
     * Decodes the strokes of one word. Strokes are in key units with millisecond timestamps.
     * Returns up to [maxResults] candidates, best first. [context]: priors for the words that
     * fit the text before it (see [Lexicon.prior]); the first pass uses them too, so a word
     * that is rare overall but likely here still reaches the re-ranking.
     */
    fun decode(strokesIn: List<Stroke>, geo: KeyGeometry, maxResults: Int = 8, context: FloatArray? = null): List<Result> {
        ensureTables()
        if (strokesIn.isEmpty() || strokesIn.size > maxStrokes) return emptyList()
        val preps = prepareAll(strokesIn, geo)
        val multi = preps.size >= 2
        val pr = if (multi) Pruning(preps) else null

        // One stroke has no timing re-rank, so only the results themselves need keeping: the
        // shorter list makes the budget tighter.
        val k = if (multi || !params.prune) max(params.rerank, maxResults) else maxResults
        val topIdx = IntArray(k)
        val topScore = FloatArray(k)
        var topN = 0
        var worstPos = 0

        for (w in 0 until lex.size) {
            val e = lex[w]
            if (e.blocked) continue
            val spatial: Float
            if (pr != null) {
                if (!pr.admits(w, e)) continue
                budget = if (topN == k && params.prune) params.lmWeight * lex.prior(w, context) - topScore[worstPos] else INF
                spatial = assignCost(e, preps, geo, withTiming = false)
                budget = INF
            } else {
                val p = preps[0]
                if ((p.startMask and (1 shl firstAll[w].toInt())) == 0 ||
                    (p.endMask and (1 shl lastAll[w].toInt())) == 0
                ) continue
                budget = if (topN == k && params.prune) params.lmWeight * lex.prior(w, context) - topScore[worstPos] else INF
                spatial = singleCost(e, p, geo)
                budget = INF
            }
            if (spatial >= INF) continue
            val score = -spatial + params.lmWeight * lex.prior(w, context)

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
        for (i in 0 until topN) {
            val e = lex[topIdx[i]]
            var score = topScore[i]
            if (multi) {
                val cost = assignCost(e, preps, geo, withTiming = true)
                if (cost >= INF) continue
                score = -cost + params.lmWeight * lex.prior(topIdx[i], context)
            }
            results.add(Result(e, score))
        }
        // Ties happen on one row, where different letters share a column: always the same order.
        results.sortWith(compareByDescending<Result> { it.score }.thenBy { it.entry.letters })
        return if (results.size > maxResults) results.subList(0, maxResults).toList() else results
    }

    private fun prepareAll(strokesIn: List<Stroke>, geo: KeyGeometry): List<Prep> {
        val strokes = strokesIn.map { geo.onRow(it) }.sortedBy { it.startTime }
        val t0 = strokes[0].startTime
        val preps = strokes.map { prepare(it, geo, t0) }
        if (preps.size >= 2) {
            for ((i, p) in preps.withIndex()) {
                prepareNear(p, geo)
                val raw = strokes[i]
                val total = raw.pathLength()
                p.drifts = driftCuts(raw).map { cut ->
                    val kept = Stroke(raw.xs.copyOf(cut + 1), raw.ys.copyOf(cut + 1), raw.ts.copyOf(cut + 1))
                    val d = prepare(kept, geo, t0)
                    p.anyEndMask = p.anyEndMask or d.endMask
                    Drift(
                        d, params.driftFixed + params.driftWeight * (total - kept.pathLength()),
                        raw.xs[cut], raw.ys[cut], raw.xs[raw.size - 1] - raw.xs[cut], raw.ys[raw.size - 1] - raw.ys[cut],
                    )
                }
            }
        }
        return preps
    }

    /** Quick per-word checks for multi-stroke words, before the assignment search. */
    private inner class Pruning(private val preps: List<Prep>) {
        private var startUnion = 0
        private var endUnion = 0
        private var allowed = 0

        init {
            for (p in preps) {
                startUnion = startUnion or p.startMask
                endUnion = endUnion or p.anyEndMask
                allowed = allowed or p.nearMask or (if (p.home == 0) LEFT_MASK else RIGHT_MASK)
            }
        }

        fun admits(w: Int, e: Lexicon.Entry): Boolean {
            if (e.keys.size < preps.size) return false
            if ((startUnion and (1 shl firstAll[w].toInt())) == 0) return false
            if ((endUnion and (1 shl lastAll[w].toInt())) == 0) return false
            val mask = letterMask[w]
            if ((mask and allowed.inv()) != 0) return false
            for (p in preps) {
                if ((p.startMask and mask) == 0 || (p.anyEndMask and mask) == 0) return false
            }
            return true
        }
    }

    /** Spatial cost of a single-stroke word. */
    private fun singleCost(e: Lexicon.Entry, p: Prep, geo: KeyGeometry): Float {
        val n = e.keys.size
        for (i in 0 until n) aSeq[i] = e.keys[i].toInt()
        if (!lengthPlausible(aSeq, n, geo, p)) return INF
        var alts = 0
        for (i in 0 until n) if ((p.altMask and (1 shl aSeq[i])) != 0) alts++
        val extra = params.seamWeight * alts
        val saved = budget
        budget -= extra
        val c = chunkCost(p, aSeq, 0, n, geo, track = false)
        budget = saved
        return if (c >= INF) INF else c + extra
    }

    /** Debug aid: spatial cost, prior and timing penalty of specific words for these strokes. */
    fun explain(strokesIn: List<Stroke>, geo: KeyGeometry, words: List<String>): List<String> {
        ensureTables()
        val preps = prepareAll(strokesIn, geo)
        return words.map { w ->
            val e = lex.find(w) ?: return@map "$w: not in lexicon"
            if (preps.size == 1) return@map "$w: spatial=%.2f prior=%.2f".format(singleCost(e, preps[0], geo), e.prior)
            val sp = assignCost(e, preps, geo, withTiming = false)
            val all = assignCost(e, preps, geo, withTiming = true)
            val strokesOf = if (all < INF) e.letters.indices.joinToString("") { bestAssign[it].toString() } else "-"
            "$w: spatial=%.2f prior=%.2f with timing=%.2f strokes=%s times=%s".format(
                sp, e.prior, all, strokesOf, lastLetterTimes.joinToString { it.toInt().toString() },
            )
        }
    }

    private fun argMin(a: FloatArray, n: Int): Int {
        var b = 0
        for (i in 1 until n) if (a[i] < a[b]) b = i
        return b
    }

    /** Rejects templates whose length is wildly different from what the finger traveled. */
    private fun lengthPlausible(s: IntArray, n: Int, geo: KeyGeometry, p: Prep): Boolean {
        var len = 0f
        var prev = s[0]
        for (i in 1 until n) {
            val k = s[i]
            if (k != prev) {
                val dx = p.kx[k] - p.kx[prev]
                val dy = p.ky[k] - p.ky[prev]
                len += sqrt(dx * dx + dy * dy)
                prev = k
            }
        }
        if (p.isTap) return len == 0f
        return len <= 1.7f * p.length + 2.0f && len >= 0.45f * p.length - 1.5f
    }

    // ---- assigning a word's letters to strokes ----
    private var aN = 0
    private var aM = 0
    private val aKeys = IntArray(Lexicon.MAX_LEN)
    private val aStroke = IntArray(Lexicon.MAX_LEN)
    private val bestAssign = IntArray(Lexicon.MAX_LEN)
    private val sCount = IntArray(maxStrokes)
    private val sLastKey = IntArray(maxStrokes)
    private val sLb = FloatArray(maxStrokes)
    private val aSeq = IntArray(Lexicon.MAX_LEN)
    private val aPos = IntArray(Lexicon.MAX_LEN)
    private var aPreps: List<Prep> = emptyList()
    private var aGeo: KeyGeometry? = null
    private var aTiming = false
    private var aLeaves = 0
    private var aBest = INF
    private val memoKey = IntArray(MAX_ASSIGN * maxStrokes)
    private val memoVal = FloatArray(MAX_ASSIGN * maxStrokes)
    private var memoN = 0

    /** Letter arrival times of the best assignment found by the last timing search (debugging). */
    var lastLetterTimes: FloatArray = FloatArray(0)
        private set

    /**
     * Cheapest way for the strokes to type [e]: spatial cost of every stroke, plus the cost of
     * crossed letters and, with [withTiming], the penalty for letters reached out of order.
     */
    private fun assignCost(e: Lexicon.Entry, preps: List<Prep>, geo: KeyGeometry, withTiming: Boolean): Float {
        aN = e.keys.size
        aM = preps.size
        for (i in 0 until aN) aKeys[i] = e.keys[i].toInt()
        for (s in 0 until aM) sCount[s] = 0
        aPreps = preps
        aGeo = geo
        aTiming = withTiming
        aLeaves = 0
        // Assignments costing the budget or more can't put the word on the list: cut them early.
        val limit = if (withTiming) INF else budget
        aBest = limit
        memoN = 0
        if (withTiming) lastLetterTimes = FloatArray(aN)
        search(0, Float.NEGATIVE_INFINITY, 0f)
        return if (aBest >= limit) INF else aBest
    }

    /**
     * Depth-first over letters: tries each stroke that could type letter [k]. [tau] is a lower
     * bound on when the previous letters were typed; [extra] is the cost of the letters so far
     * typed across the middle or on second keys. Strokes on the letter's own half come first, so
     * the uncrossed assignment is always tried.
     */
    private fun search(k: Int, tau: Float, extra: Float) {
        if (aLeaves >= MAX_ASSIGN) return
        if (k == aN) {
            evaluate(extra)
            return
        }
        val key = aKeys[k]
        val bit = 1 shl key
        val slack = params.orderSlackMs
        for (pass in 0..1) {
            for (s in 0 until aM) {
                val p = aPreps[s]
                val crossed = p.home != p.kSide[key]
                if (crossed != (pass == 1)) continue
                val near = (p.nearMask and bit) != 0
                if ((crossed || (p.altMask and bit) != 0) && !near) continue
                val lb: Float
                if (sCount[s] == 0) {
                    if ((p.startMask and bit) == 0) continue
                    lb = p.t[0]
                    if (lb < tau - slack) continue
                } else if (sLastKey[s] == key) {
                    // Same key again: typed by resting on it.
                    if (p.endTime < tau - slack) continue
                    lb = sLb[s]
                } else {
                    if (p.isTap) continue
                    val prev = sLb[s]
                    if (near) {
                        if (p.nearLast[key] < max(prev, tau - slack)) continue
                        lb = max(prev, p.nearFirst[key])
                    } else {
                        if (p.endTime < tau - slack) continue
                        lb = prev
                    }
                }
                val c0 = sCount[s]
                val k0 = sLastKey[s]
                val l0 = sLb[s]
                aStroke[k] = s
                sCount[s] = c0 + 1
                sLastKey[s] = key
                sLb[s] = lb
                val add = (if (crossed) params.crossWeight else 0f) + (if ((p.altMask and bit) != 0) params.seamWeight else 0f)
                search(k + 1, max(tau, lb), extra + add)
                sCount[s] = c0
                sLastKey[s] = k0
                sLb[s] = l0
            }
        }
    }

    private fun evaluate(extra: Float) {
        for (s in 0 until aM) {
            if (sCount[s] == 0) return
            if ((aPreps[s].anyEndMask and (1 shl sLastKey[s])) == 0) return
        }
        aLeaves++
        val geo = aGeo!!
        var cost = extra
        for (s in 0 until aM) {
            if (cost >= aBest) return
            var mask = 0
            var len = 0
            for (i in 0 until aN) if (aStroke[i] == s) {
                mask = mask or (1 shl i)
                aSeq[len] = aKeys[i]
                aPos[len] = i
                len++
            }
            val memo = (mask shl 3) or s
            var c = -1f
            for (j in 0 until memoN) if (memoKey[j] == memo) { c = memoVal[j]; break }
            if (c < 0f || aTiming) {
                val p = aPreps[s]
                val last = 1 shl aSeq[len - 1]
                c = INF
                if ((p.endMask and last) != 0) c = strokeCost(p, len, geo, 0f, c)
                for (d in p.drifts) {
                    if ((d.prep.endMask and last) != 0 && driftsToNext(d, aPos[len - 1], geo)) {
                        c = strokeCost(d.prep, len, geo, d.cost, c)
                    }
                }
                if (memoN < memoKey.size) {
                    memoKey[memoN] = memo
                    memoVal[memoN] = c
                    memoN++
                }
            }
            cost += c
        }
        if (cost >= aBest) return
        if (aTiming) {
            for (i in 0 until aN - 1) {
                if (aStroke[i] == aStroke[i + 1]) continue
                val late = timesBuf[i] - timesBuf[i + 1] - params.timingTolMs
                if (late > 0) cost += params.timingMax * (1f - exp(-late / params.timingScaleMs))
            }
            if (cost >= aBest) return
            for (i in 0 until aN) lastLetterTimes[i] = timesBuf[i]
        }
        aBest = cost
        for (i in 0 until aN) bestAssign[i] = aStroke[i]
    }

    private val timesBuf = FloatArray(Lexicon.MAX_LEN)

    /**
     * Cost of [p] tracing the [len] letters in aSeq, plus [extra]; returns the smaller of that
     * and [best]. When timing, a cheaper result also records its letters' times.
     */
    private fun strokeCost(p: Prep, len: Int, geo: KeyGeometry, extra: Float, best: Float): Float {
        if (!lengthPlausible(aSeq, len, geo, p)) return best
        val c = chunkCost(p, aSeq, 0, len, geo, aTiming) + extra
        if (c >= best) return best
        if (aTiming) for (q in 0 until len) timesBuf[aPos[q]] = letterTime[q]
        return c
    }

    /**
     * A stroke may drift after its last letter (word position [last]) only toward the word's
     * next letter, which another stroke types (it can't be this one: [last] is its last).
     */
    private fun driftsToNext(d: Drift, last: Int, geo: KeyGeometry): Boolean {
        if (last + 1 >= aN) return false
        val key = aKeys[last + 1]
        val next = aPreps[aStroke[last + 1]]
        val kx = next.kx[key] - d.x
        val ky = next.ky[key] - d.y
        val dot = kx * d.dx + ky * d.dy
        val norms = sqrt((kx * kx + ky * ky) * (d.dx * d.dx + d.dy * d.dy))
        return norms > 1e-6f && dot >= DRIFT_COS * norms
    }

    /**
     * Where a stroke may stop being part of the word: rests (the finger stays within
     * [DWELL_RADIUS] for [DWELL_MS]) followed by at least [DRIFT_MIN] keys of path. Returns
     * the index of the last point of each such rest, at most [MAX_DRIFTS], latest last.
     */
    private fun driftCuts(s: Stroke): List<Int> {
        val n = s.size
        if (n < 3) return emptyList()
        val tail = FloatArray(n)
        for (i in n - 2 downTo 0) {
            val dx = s.xs[i + 1] - s.xs[i]
            val dy = s.ys[i + 1] - s.ys[i]
            tail[i] = tail[i + 1] + sqrt(dx * dx + dy * dy)
        }
        val r2 = DWELL_RADIUS * DWELL_RADIUS
        val cuts = ArrayList<Int>()
        var i = 0
        while (i < n && tail[i] >= DRIFT_MIN) {
            var j = i
            while (j + 1 < n) {
                val dx = s.xs[j + 1] - s.xs[i]
                val dy = s.ys[j + 1] - s.ys[i]
                if (dx * dx + dy * dy > r2) break
                j++
            }
            if (s.ts[j] - s.ts[i] >= DWELL_MS && tail[j] >= DRIFT_MIN) {
                cuts.add(j)
                i = j + 1
            } else {
                i++
            }
        }
        return if (cuts.size > MAX_DRIFTS) cuts.subList(cuts.size - MAX_DRIFTS, cuts.size) else cuts
    }

    /** Fills a multi-stroke prep's half and the keys its path passes. */
    private fun prepareNear(p: Prep, geo: KeyGeometry) {
        p.home = geo.sideAt(p.x[0], p.y[0])
        p.nearFirst.fill(Float.POSITIVE_INFINITY)
        p.nearLast.fill(Float.NEGATIVE_INFINITY)
        val r = params.crossRadius
        var mask = 0
        for (i in 0 until p.n) {
            for (key in 0 until 26) {
                val dx = p.kx[key] - p.x[i]
                val dy = p.ky[key] - p.y[i]
                if (dx * dx + dy * dy > r * r) continue
                mask = mask or (1 shl key)
                p.nearFirst[key] = min(p.nearFirst[key], p.t[i])
                p.nearLast[key] = max(p.nearLast[key], p.t[i])
            }
        }
        for (key in 0 until 26) {
            val bit = 1 shl key
            if ((p.startMask and bit) != 0) {
                p.nearFirst[key] = min(p.nearFirst[key], p.t[0])
                p.nearLast[key] = max(p.nearLast[key], p.t[0])
            }
            if ((p.endMask and bit) != 0) {
                p.nearFirst[key] = min(p.nearFirst[key], p.t[p.n - 1])
                p.nearLast[key] = max(p.nearLast[key], p.t[p.n - 1])
            }
        }
        p.nearMask = mask or p.startMask or p.endMask
    }

    /** Spatial cost of one stroke tracing letters s[from until to]. */
    private fun chunkCost(p: Prep, s: IntArray, from: Int, to: Int, geo: KeyGeometry, track: Boolean): Float {
        // Collapse repeated keys into vertices.
        var nv = 0
        var prev = -1
        for (i in from until to) {
            val key = s[i]
            if (key != prev) {
                vx[nv] = p.kx[key]
                vy[nv] = p.ky[key]
                nv++
                prev = key
            }
            letterVertex[i] = nv - 1
        }
        if (p.isTap && nv > 1) return INF

        val m = buildTemplate(nv)
        // The cost is at least the endpoint term plus the DTW term (every term is >= 0): with a
        // budget, the DTW stops as soon as its partial cost shows the total can't come in under it.
        // A word's strokes share the budget, so one stroke over it rules the word out too.
        var limit = INF
        if (budget < INF) {
            var e2 = 0f
            if (params.endpointWeight > 0f) {
                val sx = p.x[0] - vx[0]
                val sy = p.y[0] - vy[0]
                e2 = sx * sx + sy * sy
                if (!p.isTap) {
                    val ex = p.x[p.n - 1] - vx[nv - 1]
                    val ey = p.y[p.n - 1] - vy[nv - 1]
                    e2 += ex * ex + ey * ey
                }
            }
            val left = budget - params.endpointWeight * e2 / (params.sigma * params.sigma)
            if (left <= 0f) return INF
            limit = params.sigma * (p.n + m) * sqrt(left / (1f + params.lengthWeight * p.length))
        }
        val c = dtw(p, m, track, limit)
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
     * template sample. INF as soon as every path's cost so far reaches [limit] (unnormalized).
     */
    private fun dtw(p: Prep, m: Int, track: Boolean, limit: Float = INF): Float {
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
            if (limit < INF) {
                // Every path crosses this row, and its cost only grows from here.
                var rowMin = INF
                for (j in 0 until m) rowMin = min(rowMin, d[row + j])
                if (rowMin >= limit) return INF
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
        ).also { chooseKeys(it, geo) }
    }

    /** Fills [Prep.kx]: for a letter with two keys, the one the path comes nearer to ([Params.altMargin]). */
    private fun chooseKeys(p: Prep, geo: KeyGeometry) {
        for (k in 0 until 26) {
            p.kx[k] = geo.cx[k]
            p.ky[k] = geo.cy[k]
            p.kSide[k] = KeyGeometry.SIDE[k]
            if (!geo.hasAlt(k)) continue
            var own = Float.MAX_VALUE
            var alt = Float.MAX_VALUE
            for (i in 0 until p.n) {
                val dx = geo.cx[k] - p.x[i]
                val dy = geo.cy[k] - p.y[i]
                own = min(own, dx * dx + dy * dy)
                val ax = geo.altX[k] - p.x[i]
                val ay = geo.altY[k] - p.y[i]
                alt = min(alt, ax * ax + ay * ay)
            }
            // A finger crossing the gap passes over the second key on its way to the first: only
            // a path that keeps clearly nearer to the second key types there.
            if (sqrt(alt) + params.altMargin < sqrt(own)) {
                p.kx[k] = geo.altX[k]
                p.ky[k] = geo.altY[k]
                p.kSide[k] = geo.altSide(k)
                p.altMask = p.altMask or (1 shl k)
            }
        }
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

        /** A rest: the finger stays within this radius (keys) for this long (ms). */
        const val DWELL_RADIUS = 0.15f
        const val DWELL_MS = 60L

        /** Path after the last rest (keys) needed to read it as a drift. */
        const val DRIFT_MIN = 0.4f

        /** A drift must head within about 45 degrees of the next letter. */
        const val DRIFT_COS = 0.7f

        /** Rests per stroke tried as drift cuts. */
        const val MAX_DRIFTS = 1

        /** Most letter-to-stroke assignments scored per word. */
        const val MAX_ASSIGN = 48

        private val LEFT_MASK: Int = (0 until 26).filter { KeyGeometry.SIDE[it] == 0 }.fold(0) { m, k -> m or (1 shl k) }
        private val RIGHT_MASK: Int = LEFT_MASK.inv() and ((1 shl 26) - 1)
    }
}
