package io.github.theepicflyer.butterfly.ime

import android.os.Process
import android.os.SystemClock
import android.util.Log
import io.github.theepicflyer.butterfly.lm.LanguageModel
import java.io.File

/**
 * The model's speed on this phone with a few thread counts and priorities, logged before it
 * loads when `adb shell setprop log.tag.Butterfly VERBOSE`. Reads a fixed sentence, not the
 * user's text. Takes several seconds; for tuning only.
 */
internal object LmBench {
    private const val TEXT = "Hey, are you free for dinner tonight? I was thinking we could try that new place " +
        "near the station, if you want to. Let me know what time works for you and I'll book a table."

    fun run(dir: File) {
        val old = Process.getThreadPriority(Process.myTid())
        try {
            for ((threads, nice) in listOf(1 to 10, 1 to 0, 2 to 10, 2 to 0, 3 to 0, 4 to 0)) {
                // ONNX Runtime's worker threads start with the session and take this thread's priority.
                Process.setThreadPriority(nice)
                val m = LanguageModel.load(dir, threads)
                try {
                    val ids = intArrayOf(m.bos) + m.bpe.encode(TEXT)
                    val start = ids.size - 20
                    var t = SystemClock.elapsedRealtimeNanos()
                    m.next(ids.copyOf(start))
                    val cold = (SystemClock.elapsedRealtimeNanos() - t) / 1e6
                    val steps = DoubleArray(20)
                    for (i in steps.indices) {
                        t = SystemClock.elapsedRealtimeNanos()
                        m.next(ids.copyOf(start + i + 1))
                        steps[i] = (SystemClock.elapsedRealtimeNanos() - t) / 1e6
                    }
                    steps.sort()
                    Log.v(Lm.TAG, "lm bench: threads %d, nice %d: %d tokens %.0f ms, one more %.1f ms (median, min %.1f, max %.1f)".format(
                        threads, nice, start, cold, steps[steps.size / 2], steps.first(), steps.last(),
                    ))
                } finally {
                    m.close()
                }
            }
        } catch (e: Exception) {
            Log.w(Lm.TAG, "lm bench failed", e)
        } finally {
            Process.setThreadPriority(old)
        }
    }
}
