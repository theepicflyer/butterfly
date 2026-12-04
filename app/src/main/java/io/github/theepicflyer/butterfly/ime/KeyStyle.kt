package io.github.theepicflyer.butterfly.ime

import android.content.Context
import android.graphics.Canvas
import android.graphics.Typeface
import android.graphics.drawable.Drawable

/**
 * The key label font: Google Sans Flex with roundness fixed at 100 (`tools/build_font.py`).
 * Weight (400-700) and optical size (10-32) stay variable.
 */
object KeyFont {
    /** Every key label uses this weight, so symbols don't look heavier than letters. */
    const val WEIGHT = 530

    private const val PATH = "fonts/GoogleSansFlex-Rounded.ttf"
    private val cache = HashMap<Int, Typeface>()

    /** [opsz] is the optical size: roughly the text size in dp. */
    fun get(context: Context, weight: Int = WEIGHT, opsz: Int = 24): Typeface =
        cache.getOrPut(weight * 100 + opsz) {
            try {
                Typeface.Builder(context.assets, PATH)
                    .setFontVariationSettings("'wght' $weight, 'opsz' $opsz")
                    .setWeight(weight)
                    .build()
            } catch (e: RuntimeException) {
                null
            } ?: Typeface.DEFAULT
        }
}

/** A key icon (a vector drawable in `res/drawable/key_*.xml`), tinted when drawn. */
class KeyIcon(context: Context, resId: Int) {
    private val drawable: Drawable = context.getDrawable(resId)!!.mutate()

    /** Draws the icon in a [size] square centered on ([cx], [cy]). */
    fun draw(canvas: Canvas, cx: Float, cy: Float, size: Float, color: Int) {
        val h = size / 2
        drawable.setBounds((cx - h).toInt(), (cy - h).toInt(), (cx + h).toInt(), (cy + h).toInt())
        drawable.setTint(color)
        drawable.draw(canvas)
    }
}
