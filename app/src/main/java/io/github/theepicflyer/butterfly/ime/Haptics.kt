package io.github.theepicflyer.butterfly.ime

import android.content.Context
import android.os.Build
import android.os.VibrationAttributes
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager

/**
 * Key feedback through the vibration motor directly, with a user-chosen strength.
 * Uses crisp haptic "primitives" where the phone supports them (Pixels do), and the
 * standard click effects otherwise. Respects the system's touch-feedback switch.
 */
class Haptics(context: Context) {
    private val vibrator: Vibrator? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        context.getSystemService(VibratorManager::class.java)?.defaultVibrator
    } else {
        @Suppress("DEPRECATION")
        context.getSystemService(Vibrator::class.java)
    }?.takeIf { it.hasVibrator() }

    private val primitives = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R &&
        vibrator?.areAllPrimitivesSupported(
            VibrationEffect.Composition.PRIMITIVE_CLICK,
            VibrationEffect.Composition.PRIMITIVE_TICK,
        ) == true

    /** 0 = off, 1 = light, 2 = medium, 3 = strong. */
    var strength = 2

    private val level: Float get() = when (strength) {
        1 -> 0.35f
        2 -> 0.65f
        else -> 1f
    }

    /** A finger lands on a key. */
    fun keyDown() = click(VibrationEffect.Composition.PRIMITIVE_CLICK, 1f)

    /** Delete repeating while held. */
    fun repeat() = click(VibrationEffect.Composition.PRIMITIVE_TICK, 0.6f)

    /** Long press recognized. */
    fun longPress() = click(VibrationEffect.Composition.PRIMITIVE_CLICK, 1.4f)

    /** A swiped word was recognized: two quick ticks, distinct from a key press. */
    fun wordDone() {
        val v = vibrator ?: return
        if (strength == 0) return
        if (primitives) {
            val s = (level * 0.7f).coerceIn(0.05f, 1f)
            play(
                VibrationEffect.startComposition()
                    .addPrimitive(VibrationEffect.Composition.PRIMITIVE_TICK, s)
                    .addPrimitive(VibrationEffect.Composition.PRIMITIVE_TICK, s, 45)
                    .compose(),
                v,
            )
        } else {
            play(VibrationEffect.createPredefined(VibrationEffect.EFFECT_DOUBLE_CLICK), v)
        }
    }

    private fun click(primitive: Int, scale: Float) {
        val v = vibrator ?: return
        if (strength == 0) return
        val effect = if (primitives) {
            VibrationEffect.startComposition()
                .addPrimitive(primitive, (level * scale).coerceIn(0.05f, 1f))
                .compose()
        } else {
            VibrationEffect.createPredefined(
                when {
                    scale < 1f || strength == 1 -> VibrationEffect.EFFECT_TICK
                    strength == 3 || scale > 1f -> VibrationEffect.EFFECT_HEAVY_CLICK
                    else -> VibrationEffect.EFFECT_CLICK
                },
            )
        }
        play(effect, v)
    }

    private fun play(effect: VibrationEffect, v: Vibrator) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            v.vibrate(effect, VibrationAttributes.createForUsage(VibrationAttributes.USAGE_TOUCH))
        } else {
            @Suppress("DEPRECATION")
            v.vibrate(effect, android.media.AudioAttributes.Builder()
                .setUsage(android.media.AudioAttributes.USAGE_ASSISTANCE_SONIFICATION).build())
        }
    }
}
