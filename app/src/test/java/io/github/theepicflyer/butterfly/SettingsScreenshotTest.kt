package io.github.theepicflyer.butterfly

import android.app.Activity
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.ComposeView
import androidx.test.core.app.ApplicationProvider
import io.github.theepicflyer.butterfly.ime.Prefs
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

    /** After the intro was finished or skipped: it moves to "How to swipe" at the bottom. */
    @Test
    fun afterIntro() {
        Prefs(ApplicationProvider.getApplicationContext()).sp.edit().putBoolean(Prefs.INTRO_SEEN, true).commit()
        shoot("after-intro")
    }

    /** Frames of each intro page, for a look at the animation. */
    @Test
    @Config(qualifiers = "w411dp-h915dp-420dpi")
    fun introFrames() {
        val activity = Robolectric.buildActivity(androidx.activity.ComponentActivity::class.java).setup().get()
        var page by mutableFloatStateOf(0f)
        var ms by mutableFloatStateOf(0f)
        val view = ComposeView(activity).apply {
            setContent { ButterflyTheme { IntroScene(page.toInt(), ms) } }
        }
        activity.setContentView(view, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        for (p in INTRO_PAGES.indices) {
            val out = File("build/screenshots/intro-$p").apply { deleteRecursively(); mkdirs() }
            page = p.toFloat()
            var frame = 0
            var t = 0f
            while (t < INTRO_LOOP_MS) {
                ms = t
                // The keyboard's own timers (word end, trail fade) run on the clock.
                shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(33))
                val bmp = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
                view.draw(Canvas(bmp))
                File(out, "%03d.png".format(frame++)).outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
                t += 1000f / 30
            }
        }
    }

    private fun shoot(name: String, cls: Class<out Activity> = SettingsActivity::class.java) {
        introLoops = false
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
