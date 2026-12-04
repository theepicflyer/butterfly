package io.github.theepicflyer.butterfly

import android.app.Activity
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.view.View
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** Renders the settings screen (light and dark) and the collection screen to build/screenshots. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h3200dp-420dpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SettingsScreenshotTest {
    @Test
    fun light() = shoot("light")

    @Test
    @Config(qualifiers = "w411dp-h3200dp-night-420dpi")
    fun dark() = shoot("dark")

    @Test
    @Config(qualifiers = "w411dp-h915dp-420dpi")
    fun collect() = shoot("collect", CollectActivity::class.java)

    private fun shoot(name: String, cls: Class<out Activity> = SettingsActivity::class.java) {
        val activity = Robolectric.buildActivity(cls).setup().get()
        repeat(5) { shadowOf(Looper.getMainLooper()).idle() }
        val root = activity.window.decorView
        val w = root.width.takeIf { it > 0 } ?: 1079
        val h = root.height.takeIf { it > 0 } ?: 8400
        root.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
        root.layout(0, 0, w, h)
        shadowOf(Looper.getMainLooper()).idle()
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        root.draw(Canvas(bmp))
        val out = File("build/screenshots").apply { mkdirs() }
        File(out, if (cls == SettingsActivity::class.java) "settings-$name.png" else "$name.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
}
