package io.github.theepicflyer.butterfly.decoder

import java.util.Random
import kotlin.math.max
import kotlin.math.sqrt

/**
 * Generates synthetic touch strokes for a word: noisy aim at each key, curved travel,
 * resting on keys while the other thumb works, and sloppy timing between thumbs.
 */
class GestureSimulator(private val geo: KeyGeometry, seed: Long) {
    private val rnd = Random(seed)

    /** Aim error at each key, in key units. */
    var posSd = 0.28
    var msPerLetter = 170.0

    /** Jitter of each letter's hit time; large values make the thumbs cross over. */
    var timeJitterMs = 30.0
    var curve = 0.25
    private val sampleMs = 8L
    var lastHitTimes: List<Long> = emptyList()

    fun twoThumbs(word: String): List<Stroke> = simulate(word, sided = true)
    fun oneFinger(word: String): List<Stroke> = simulate(word, sided = false)

    private fun simulate(word: String, sided: Boolean): List<Stroke> {
        val keys = word.lowercase().filter { it in 'a'..'z' }.map { it - 'a' }
        val n = keys.size
        val hit = DoubleArray(n)
        var t = 300.0
        for (i in 0 until n) {
            hit[i] = t + rnd.nextGaussian() * timeJitterMs
            t += msPerLetter * (0.7 + 0.6 * rnd.nextDouble())
        }
        lastHitTimes = hit.map { it.toLong() }
        val strokes = ArrayList<Stroke>()
        for (side in 0..1) {
            val idx = (0 until n).filter { if (sided) KeyGeometry.SIDE[keys[it]] == side else side == 0 }
            if (idx.isEmpty()) continue
            val xs = ArrayList<Float>()
            val ys = ArrayList<Float>()
            val ts = ArrayList<Long>()
            fun emit(x: Double, y: Double, time: Double) {
                xs.add(x.toFloat()); ys.add(y.toFloat()); ts.add(time.toLong())
            }
            var prevKey = keys[idx[0]]
            var px = geo.cx[prevKey] + rnd.nextGaussian() * posSd
            var py = geo.cy[prevKey] + rnd.nextGaussian() * posSd
            var now = hit[idx[0]] - rnd.nextDouble() * 30
            var prevHit = now
            emit(px, py, now)
            for (q in 1 until idx.size) {
                val key = keys[idx[q]]
                if (key == prevKey) {
                    // Typed again by resting on the key until its turn.
                    val until = max(hit[idx[q]], prevHit + 40)
                    while (now + sampleMs < until) {
                        now += sampleMs
                        emit(px + rnd.nextGaussian() * 0.01, py + rnd.nextGaussian() * 0.01, now)
                    }
                    prevHit = until
                    continue
                }
                val tx = geo.cx[key] + rnd.nextGaussian() * posSd
                val ty = geo.cy[key] + rnd.nextGaussian() * posSd
                val dist = sqrt((tx - px) * (tx - px) + (ty - py) * (ty - py))
                val arrive = max(hit[idx[q]], prevHit + 40)
                val travel = 40 + 55 * dist
                val depart = max(now + sampleMs, arrive - travel)
                // rest
                while (now + sampleMs < depart) {
                    now += sampleMs
                    emit(px + rnd.nextGaussian() * 0.01, py + rnd.nextGaussian() * 0.01, now)
                }
                // move along a quadratic curve
                // Bow the path sideways by a bounded amount.
                val bow = (curve * rnd.nextGaussian() * minOf(dist, 3.0)) / maxOf(dist, 1e-6)
                val mx = (px + tx) / 2 - (ty - py) * bow
                val my = (py + ty) / 2 + (tx - px) * bow
                val dur = arrive - now
                val steps = max(2, (dur / sampleMs).toInt())
                for (s in 1..steps) {
                    val lin = s.toDouble() / steps
                    val u = lin * lin * (3 - 2 * lin) // ease in/out
                    val a = (1 - u) * (1 - u)
                    val b = 2 * (1 - u) * u
                    val c = u * u
                    emit(a * px + b * mx + c * tx, a * py + b * my + c * ty, now + dur * lin)
                }
                now = arrive
                prevHit = arrive
                px = tx; py = ty; prevKey = key
            }
            val end = now + 30 + rnd.nextDouble() * 50
            while (now + sampleMs < end) {
                now += sampleMs
                emit(px, py, now)
            }
            strokes.add(Stroke(xs.toFloatArray(), ys.toFloatArray(), ts.toLongArray()))
        }
        return strokes
    }

    /** Tap positions for typing a word key by key. */
    fun taps(word: String, sd: Double): Pair<FloatArray, FloatArray> {
        val keys = word.lowercase().filter { it in 'a'..'z' }.map { it - 'a' }
        val xs = FloatArray(keys.size) { (geo.cx[keys[it]] + rnd.nextGaussian() * sd).toFloat() }
        val ys = FloatArray(keys.size) { (geo.cy[keys[it]] + rnd.nextGaussian() * sd).toFloat() }
        return xs to ys
    }
}
