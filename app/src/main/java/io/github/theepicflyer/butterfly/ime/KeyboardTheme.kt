package io.github.theepicflyer.butterfly.ime

import android.content.Context
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.os.Build

/** Fields where nothing should be remembered: the keyboard looks different there. */
enum class Privacy(val label: String) {
    NONE(""),

    /** The app asked for no personalized learning (e.g. a browser's incognito tab). */
    INCOGNITO("Incognito"),
    PASSWORD("Password"),
}

/** Keyboard colors, following the system light/dark mode and Material You accent colors. */
class KeyboardTheme(
    val background: Int,
    val key: Int,
    val keyFunction: Int,
    val keyPressed: Int,
    val text: Int,
    val textDim: Int,
    val accent: Int,
    val onAccent: Int,
    val trailLeft: Int,
    val trailRight: Int,
    val divider: Int,
    /** The dot that shows swipes are being recorded. */
    val recordDot: Int,
    /** Light background: the system draws its buttons below the keys in dark ink. */
    val isLight: Boolean,
) {
    companion object {
        fun from(context: Context, privacy: Privacy = Privacy.NONE): KeyboardTheme {
            if (privacy != Privacy.NONE) return PRIVATE
            val dark = (context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
                Configuration.UI_MODE_NIGHT_YES
            val dynamic = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
            fun c(id: Int, fallback: Int): Int =
                if (dynamic) context.getColor(id) else fallback
            return if (dark) {
                KeyboardTheme(
                    background = c(android.R.color.system_neutral1_900, 0xFF1B1B1F.toInt()),
                    key = c(android.R.color.system_neutral1_800, 0xFF303034.toInt()),
                    keyFunction = c(android.R.color.system_neutral2_700, 0xFF46464F.toInt()),
                    keyPressed = c(android.R.color.system_neutral2_600, 0xFF5D5E67.toInt()),
                    text = c(android.R.color.system_neutral1_50, 0xFFE4E1E6.toInt()),
                    textDim = c(android.R.color.system_neutral2_300, 0xFFC6C5D0.toInt()),
                    accent = c(android.R.color.system_accent1_200, 0xFFB9C3FF.toInt()),
                    onAccent = c(android.R.color.system_accent1_800, 0xFF162B78.toInt()),
                    trailLeft = c(android.R.color.system_accent1_300, 0xFF7FD8CF.toInt()),
                    trailRight = c(android.R.color.system_accent3_300, 0xFFD3A6F5.toInt()),
                    divider = c(android.R.color.system_neutral2_700, 0xFF46464F.toInt()),
                    recordDot = 0xFFFF6E66.toInt(),
                    isLight = false,
                )
            } else {
                KeyboardTheme(
                    background = c(android.R.color.system_neutral1_100, 0xFFE4E1E6.toInt()),
                    key = c(android.R.color.system_neutral1_10, 0xFFFFFBFF.toInt()),
                    keyFunction = c(android.R.color.system_neutral2_200, 0xFFC6C5D0.toInt()),
                    keyPressed = c(android.R.color.system_neutral2_300, 0xFFAAAAB4.toInt()),
                    text = c(android.R.color.system_neutral1_900, 0xFF1B1B1F.toInt()),
                    textDim = c(android.R.color.system_neutral2_600, 0xFF5D5E67.toInt()),
                    accent = c(android.R.color.system_accent1_600, 0xFF4355B9.toInt()),
                    onAccent = c(android.R.color.system_accent1_0, 0xFFFFFFFF.toInt()),
                    trailLeft = c(android.R.color.system_accent1_500, 0xFF00897B.toInt()),
                    trailRight = c(android.R.color.system_accent3_500, 0xFF8E24AA.toInt()),
                    divider = c(android.R.color.system_neutral2_300, 0xFFAAAAB4.toInt()),
                    recordDot = 0xFFD93025.toInt(),
                    isLight = true,
                )
            }
        }

        /**
         * Password and incognito fields: plain dark grays with no wallpaper tint and a fixed
         * blue accent, in light and dark mode alike, so they never look like the usual keyboard.
         */
        private val PRIVATE = KeyboardTheme(
            background = 0xFF111214.toInt(),
            key = 0xFF2E3033.toInt(),
            keyFunction = 0xFF404347.toInt(),
            keyPressed = 0xFF5A5E63.toInt(),
            text = 0xFFE8EAED.toInt(),
            textDim = 0xFF9AA0A6.toInt(),
            accent = 0xFF8AB4F8.toInt(),
            onAccent = 0xFF0B1E3D.toInt(),
            trailLeft = 0xFF8AB4F8.toInt(),
            trailRight = 0xFFC58AF9.toInt(),
            divider = 0xFF3C4043.toInt(),
            recordDot = 0xFFFF6E66.toInt(),
            isLight = false,
        )
    }
}

/** Small icons for [Privacy]: a lock for passwords, a hat and glasses for incognito. */
object PrivacyIcon {
    private val path = Path()
    private val oval = RectF()

    /** Draws the icon for [privacy] in a [size] square centered on ([cx], [cy]). */
    fun draw(canvas: Canvas, privacy: Privacy, cx: Float, cy: Float, size: Float, color: Int, paint: Paint) {
        val s = size
        paint.color = color
        paint.strokeCap = Paint.Cap.ROUND
        when (privacy) {
            Privacy.NONE -> {}
            Privacy.PASSWORD -> {
                // Shackle, then body.
                paint.style = Paint.Style.STROKE
                paint.strokeWidth = s * 0.09f
                path.reset()
                path.moveTo(cx - 0.19f * s, cy - 0.02f * s)
                path.lineTo(cx - 0.19f * s, cy - 0.2f * s)
                oval.set(cx - 0.19f * s, cy - 0.42f * s, cx + 0.19f * s, cy + 0.0f * s)
                path.arcTo(oval, 180f, 180f)
                path.lineTo(cx + 0.19f * s, cy - 0.02f * s)
                canvas.drawPath(path, paint)
                paint.style = Paint.Style.FILL
                oval.set(cx - 0.32f * s, cy - 0.06f * s, cx + 0.32f * s, cy + 0.42f * s)
                canvas.drawRoundRect(oval, 0.08f * s, 0.08f * s, paint)
            }
            Privacy.INCOGNITO -> {
                paint.style = Paint.Style.FILL
                // Hat crown and brim.
                path.reset()
                path.moveTo(cx - 0.3f * s, cy - 0.06f * s)
                path.lineTo(cx - 0.2f * s, cy - 0.4f * s)
                path.lineTo(cx + 0.2f * s, cy - 0.4f * s)
                path.lineTo(cx + 0.3f * s, cy - 0.06f * s)
                path.close()
                canvas.drawPath(path, paint)
                oval.set(cx - 0.48f * s, cy - 0.1f * s, cx + 0.48f * s, cy + 0.0f * s)
                canvas.drawRoundRect(oval, 0.05f * s, 0.05f * s, paint)
                // Glasses.
                paint.style = Paint.Style.STROKE
                paint.strokeWidth = s * 0.08f
                val r = 0.14f * s
                val gy = cy + 0.26f * s
                canvas.drawCircle(cx - 0.22f * s, gy, r, paint)
                canvas.drawCircle(cx + 0.22f * s, gy, r, paint)
                canvas.drawLine(cx - 0.08f * s, gy - 0.02f * s, cx + 0.08f * s, gy - 0.02f * s, paint)
            }
        }
        paint.style = Paint.Style.FILL
    }
}
