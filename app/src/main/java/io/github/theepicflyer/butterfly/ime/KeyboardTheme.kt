package io.github.theepicflyer.butterfly.ime

import android.content.Context
import android.content.res.Configuration
import android.os.Build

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
) {
    companion object {
        fun from(context: Context): KeyboardTheme {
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
                )
            }
        }
    }
}
