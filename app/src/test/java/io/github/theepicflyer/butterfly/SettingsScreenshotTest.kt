package io.github.theepicflyer.butterfly

import android.app.Activity
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.ComposeView
import androidx.test.core.app.ApplicationProvider
import io.github.theepicflyer.butterfly.ime.Prefs
import org.junit.Assert.assertFalse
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

    /** Frames of the intro, for a look at the animation. */
    @Test
    @Config(qualifiers = "w411dp-h915dp-420dpi")
    fun introFrames() {
        val activity = Robolectric.buildActivity(androidx.activity.ComponentActivity::class.java).setup().get()
        var ms by mutableFloatStateOf(0f)
        val view = ComposeView(activity).apply {
            setContent { ButterflyTheme { IntroScene(ms) } }
        }
        activity.setContentView(view, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        val out = File("build/screenshots/intro").apply { deleteRecursively(); mkdirs() }
        var frame = 0
        var t = 0f
        while (t < INTRO.length) {
            ms = t
            // The keyboard's own timers (word end, trail fade) run on the clock.
            shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(33))
            val bmp = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
            view.draw(Canvas(bmp))
            File(out, "%03d.png".format(frame++)).outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
            t += 1000f / 30
        }
    }

    /** The previews follow a setting changed while the screen is open (as the keyboard over "Try it" does). */
    @Test
    fun previewFollowsSettings() {
        val prefs = Prefs(ApplicationProvider.getApplicationContext())
        introLoops = false
        val activity = Robolectric.buildActivity(SettingsActivity::class.java).setup().get()
        val before = render(activity)
        prefs.sp.edit().putInt(Prefs.SPLIT_WIDTH, 45).commit()
        val after = render(activity)
        assertFalse("the split preview didn't change with its width", before.sameAs(after))
    }

    /** Frames of the split preview as its width slides and its rows unstagger. */
    @Test
    @Config(qualifiers = "w411dp-h915dp-420dpi")
    fun previewFrames() {
        val prefs = Prefs(ApplicationProvider.getApplicationContext())
        val activity = Robolectric.buildActivity(androidx.activity.ComponentActivity::class.java).setup().get()
        var tick by mutableIntStateOf(0)
        val view = ComposeView(activity).apply {
            setContent { ButterflyTheme { KeyboardPreview(split = true, oneRow = false, tick = tick) } }
        }
        activity.setContentView(view, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        val out = File("build/screenshots/settings-split-preview").apply { deleteRecursively(); mkdirs() }
        File(out, "fps.txt").writeText("15")
        val steps = (34 downTo 25).map { it to true } + (26..45).map { it to true } + (45 downTo 34).map { it to (it > 40) }
        steps.forEachIndexed { i, (width, stagger) ->
            prefs.sp.edit().putInt(Prefs.SPLIT_WIDTH, width).putBoolean(Prefs.SPLIT_STAGGER, stagger).commit()
            tick++
            shadowOf(Looper.getMainLooper()).idle()
            val bmp = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
            view.draw(Canvas(bmp))
            File(out, "%03d.png".format(i)).outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
    }

    private fun render(activity: Activity): Bitmap {
        repeat(5) { shadowOf(Looper.getMainLooper()).idle() }
        val root = activity.window.decorView
        val w = root.width.takeIf { it > 0 } ?: 1079
        val h = root.height.takeIf { it > 0 } ?: 8400
        root.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
        root.layout(0, 0, w, h)
        shadowOf(Looper.getMainLooper()).idle()
        return Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).also { root.draw(Canvas(it)) }
    }

    private fun shoot(name: String, cls: Class<out Activity> = SettingsActivity::class.java) {
        introLoops = false
        val bmp = render(Robolectric.buildActivity(cls).setup().get())
        val out = File("build/screenshots").apply { mkdirs() }
        File(out, if (cls == SettingsActivity::class.java) "settings-$name.png" else "$name.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
}
