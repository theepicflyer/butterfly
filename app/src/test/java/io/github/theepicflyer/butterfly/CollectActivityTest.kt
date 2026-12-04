package io.github.theepicflyer.butterfly

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.os.VibrationEffect.Composition.PRIMITIVE_CLICK
import android.os.VibrationEffect.Composition.PRIMITIVE_TICK
import android.os.VibratorManager
import android.view.View
import io.github.theepicflyer.butterfly.ime.CollectLog
import io.github.theepicflyer.butterfly.ime.Prefs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.time.Duration

/** The collection screen: one swipe per word, then on to the next phrase. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h915dp-420dpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class CollectActivityTest {
    @Test
    fun aFinishedPhraseBuzzesAndMovesOn() {
        val controller = Robolectric.buildActivity(CollectActivity::class.java)
        val activity = controller.get()
        val vibrator = activity.getSystemService(VibratorManager::class.java).defaultVibrator
        shadowOf(vibrator).setSupportedPrimitives(listOf(PRIMITIVE_CLICK, PRIMITIVE_TICK))
        controller.setup()
        val looper = shadowOf(Looper.getMainLooper())
        looper.idle()
        val prefs = activity.getSharedPreferences(Prefs.NAME, Context.MODE_PRIVATE)
        val pos = prefs.getInt(Prefs.COLLECT_POS, 0)
        val first = CollectLog.phrase!!
        assertEquals(0, CollectLog.word)

        // What the keyboard does for each swipe, whatever word it was read as.
        repeat(CollectLog.words(first).size) { CollectLog.advance() }
        looper.idleFor(Duration.ofMillis(CollectActivity.FINISHED_MS / 2))
        assertEquals(first, CollectLog.phrase) // shown finished for a moment
        shoot(activity, "collect-done")
        looper.idleFor(Duration.ofMillis(CollectActivity.FINISHED_MS))
        assertNotEquals(first, CollectLog.phrase)
        assertEquals(0, CollectLog.word)
        assertEquals(pos + 1, prefs.getInt(Prefs.COLLECT_POS, 0))
        // Three rising taps.
        val played = shadowOf(vibrator).primitiveSegmentsInPrimitiveEffects!!
        assertEquals(listOf(PRIMITIVE_TICK, PRIMITIVE_TICK, PRIMITIVE_CLICK), played.map { it.id })
        assertEquals(played.map { it.scale }, played.map { it.scale }.sorted())
        controller.pause()
        assertEquals(null, CollectLog.phrase)
    }

    private fun shoot(activity: CollectActivity, name: String) {
        val root = activity.window.decorView
        val w = root.width.takeIf { it > 0 } ?: 1079
        val h = root.height.takeIf { it > 0 } ?: 2400
        root.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
        root.layout(0, 0, w, h)
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        root.draw(Canvas(bmp))
        val out = File("build/screenshots").apply { mkdirs() }
        File(out, "$name.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
}
