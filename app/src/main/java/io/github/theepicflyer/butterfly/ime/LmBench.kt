package io.github.theepicflyer.butterfly.ime

import android.content.Context
import android.os.Build
import android.os.PerformanceHintManager
import android.os.Process
import android.os.SystemClock
import android.util.Log
import io.github.theepicflyer.butterfly.lm.LanguageModel
import io.github.theepicflyer.butterfly.lm.NativeLm
import java.io.File

/**
 * The model's speed on this phone under a few settings, logged before it loads when
 * `adb shell setprop log.tag.Butterfly VERBOSE`. Reads a fixed sentence, not the user's text.
 * Takes a few seconds; for tuning only.
 */
internal object LmBench {
    private const val TEXT = "Hey, are you free for dinner tonight? I was thinking we could try that new place " +
        "near the station, if you want to. Let me know what time works for you and I'll book a table."
    private const val STEPS = 12

    /** One setting: the matrix kernel, nice, ms idle before each step (as between words), an ADPF hint session. */
    private class Setting(val kernel: Int, val nice: Int, val gapMs: Long, val hint: Boolean = false) {
        override fun toString() = (if (kernel == NativeLm.KERNEL_PLAIN) "plain kernel" else "best kernel") +
            ", nice $nice, gap $gapMs ms" + if (hint) ", hint session" else ""
    }

    fun run(context: Context, dir: File) {
        val old = Process.getThreadPriority(Process.myTid())
        val settings = listOf(
            Setting(NativeLm.KERNEL_AUTO, 10, 0), Setting(NativeLm.KERNEL_AUTO, 10, 400), Setting(NativeLm.KERNEL_AUTO, 0, 400),
            Setting(NativeLm.KERNEL_AUTO, 0, 400, hint = true), Setting(NativeLm.KERNEL_PLAIN, 0, 0),
        )
        try {
            for (s in settings) bench(context, dir, s)
        } catch (e: Exception) {
            Log.w(Lm.TAG, "lm bench failed", e)
        } finally {
            Process.setThreadPriority(old)
        }
    }

    private fun bench(context: Context, dir: File, s: Setting) {
        Process.setThreadPriority(s.nice)
        val m = LanguageModel.load(dir)
        m.kernel = s.kernel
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
            Log.v(Lm.TAG, "lm bench: %s: %d tokens %.0f ms, one more %.2f ms (median, min %.2f, max %.2f)".format(
                s, start, cold, steps[steps.size / 2], steps.first(), steps.last(),
            ))
        } finally {
            if (Build.VERSION.SDK_INT >= 31) hint?.close()
            m.close()
        }
    }
}
