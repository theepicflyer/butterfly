package io.github.theepicflyer.butterfly.ime

import android.content.Context
import android.os.Build
import android.os.PerformanceHintManager
import android.os.Process
import android.os.SystemClock
import android.util.Log
import io.github.theepicflyer.butterfly.lm.LanguageModel
import org.json.JSONArray
import java.io.File

/**
 * The model's speed on this phone under a few settings, logged before it loads when
 * `adb shell setprop log.tag.Butterfly VERBOSE`. Reads a fixed sentence, not the user's text.
 * Takes about half a minute; for tuning only.
 */
internal object LmBench {
    private const val TEXT = "Hey, are you free for dinner tonight? I was thinking we could try that new place " +
        "near the station, if you want to. Let me know what time works for you and I'll book a table."
    private const val STEPS = 12

    /** One setting: ONNX Runtime threads, nice, ms idle before each step (as between words), an ADPF hint session. */
    private class Setting(val threads: Int, val nice: Int, val gapMs: Long, val hint: Boolean = false) {
        override fun toString() = "threads $threads, nice $nice, gap $gapMs ms" + if (hint) ", hint session" else ""
    }

    fun run(context: Context, dir: File) {
        val old = Process.getThreadPriority(Process.myTid())
        val settings = listOf(
            Setting(2, 10, 0), Setting(2, 10, 400), Setting(2, 0, 400),
            Setting(1, 0, 0), Setting(1, 0, 400), Setting(1, 0, 400, hint = true), Setting(1, 10, 400, hint = true),
        )
        try {
            for (s in settings) bench(context, dir, s)
            profile(context, dir)
        } catch (e: Exception) {
            Log.w(Lm.TAG, "lm bench failed", e)
        } finally {
            Process.setThreadPriority(old)
        }
    }

    private fun bench(context: Context, dir: File, s: Setting) {
        // ONNX Runtime's worker threads start with the session and take this thread's priority.
        Process.setThreadPriority(s.nice)
        val m = LanguageModel.load(dir, s.threads)
        val hint = if (s.hint && Build.VERSION.SDK_INT >= 31) {
            context.getSystemService(PerformanceHintManager::class.java)?.createHintSession(intArrayOf(Process.myTid()), 8_000_000L)
        } else {
            null
        }
        try {
            val ids = intArrayOf(m.bos) + m.bpe.encode(TEXT)
            val start = ids.size - STEPS
            var t = SystemClock.elapsedRealtimeNanos()
            m.next(ids.copyOf(start))
            val cold = (SystemClock.elapsedRealtimeNanos() - t) / 1e6
            val steps = DoubleArray(STEPS)
            for (i in steps.indices) {
                if (s.gapMs > 0) Thread.sleep(s.gapMs)
                t = SystemClock.elapsedRealtimeNanos()
                m.next(ids.copyOf(start + i + 1))
                val ns = SystemClock.elapsedRealtimeNanos() - t
                if (Build.VERSION.SDK_INT >= 31) hint?.reportActualWorkDuration(ns)
                steps[i] = ns / 1e6
            }
            steps.sort()
            Log.v(Lm.TAG, "lm bench: %s: %d tokens %.0f ms, one more %.1f ms (median, min %.1f, max %.1f)".format(
                s, start, cold, steps[steps.size / 2], steps.first(), steps.last(),
            ))
        } finally {
            if (Build.VERSION.SDK_INT >= 31) hint?.close()
            m.close()
        }
    }

    /** Where a one-token step's time goes, by operator type, from ONNX Runtime's profiler. */
    private fun profile(context: Context, dir: File) {
        Process.setThreadPriority(0)
        val prefix = File(context.cacheDir, "lm-profile").path
        val m = LanguageModel.load(dir, 1, profile = prefix)
        val file: File
        try {
            val ids = intArrayOf(m.bos) + m.bpe.encode(TEXT)
            val start = ids.size - STEPS
            m.next(ids.copyOf(start))
            for (i in 0 until STEPS) m.next(ids.copyOf(start + i + 1))
            file = File(m.endProfiling())
        } finally {
            m.close()
        }
        try {
            val events = JSONArray(file.readText())
            // Runs in order; the first reads the whole prefix and is left out.
            val runs = ArrayList<LongArray>()
            for (i in 0 until events.length()) {
                val e = events.getJSONObject(i)
                if (e.optString("name") == "model_run") runs.add(longArrayOf(e.getLong("ts"), e.getLong("ts") + e.getLong("dur")))
            }
            runs.sortBy { it[0] }
            val steps = runs.drop(1)
            val byOp = HashMap<String, Long>()
            for (i in 0 until events.length()) {
                val e = events.getJSONObject(i)
                if (e.optString("cat") != "Node" || !e.optString("name").endsWith("_kernel_time")) continue
                val ts = e.getLong("ts")
                if (steps.none { ts >= it[0] && ts < it[1] }) continue
                val op = e.optJSONObject("args")?.optString("op_name") ?: "?"
                byOp.merge(op, e.getLong("dur"), Long::plus)
            }
            val runUs = steps.sumOf { it[1] - it[0] } / steps.size.toDouble()
            val nodeUs = byOp.values.sum() / steps.size.toDouble()
            val top = byOp.entries.sortedByDescending { it.value }.take(10)
                .joinToString(", ") { "%s %.2f".format(it.key, it.value / 1000.0 / steps.size) }
            Log.v(Lm.TAG, "lm profile: one more token %.1f ms, in kernels %.1f ms: %s".format(runUs / 1000, nodeUs / 1000, top))
        } finally {
            file.delete()
        }
    }
}
