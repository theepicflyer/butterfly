package io.github.theepicflyer.butterfly.ime

import android.content.Context
import android.os.Build
import android.os.SystemClock
import android.os.VibrationAttributes
import android.os.VibrationEffect
import android.os.VibrationEffect.Composition
import android.os.Vibrator
import android.os.VibratorManager

/**
 * Key feedback through the vibration motor directly, with a user-chosen strength.
 * Uses crisp haptic "primitives" where the phone supports them (Pixels do), and the
 * standard click effects otherwise. Respects the system's touch-feedback switch.
 *
 * There is one motor, and a new vibration cuts off the one playing. So each effect holds the
 * motor for a short while, and a weaker swipe effect that arrives meanwhile is dropped
 * instead of cutting off a key click or a corner. Times are touch-event times (the same
 * clock as [SystemClock.uptimeMillis]).
 */
class Haptics(context: Context) {
    private val vibrator: Vibrator? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        context.getSystemService(VibratorManager::class.java)?.defaultVibrator
    } else {
        @Suppress("DEPRECATION")
        context.getSystemService(Vibrator::class.java)
    }?.takeIf { it.hasVibrator() }

    private val primitives = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R &&
        vibrator?.areAllPrimitivesSupported(Composition.PRIMITIVE_CLICK, Composition.PRIMITIVE_TICK) == true

    /** The softest primitive, for the texture of a moving swipe (Android 12+). */
    private val lowTick = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
        vibrator?.areAllPrimitivesSupported(Composition.PRIMITIVE_LOW_TICK) == true

    /** 0 = off, 1 = light, 2 = medium, 3 = strong. */
    var strength = 2

    /** Feel a moving swipe: keys passing under the finger, corners and turns. */
    var swipeFeel = true

    private val level: Float get() = when (strength) {
        1 -> 0.35f
        2 -> 0.65f
        else -> 1f
    }

    // Until when the motor is taken, and by how strong an effect (see the RANK_ constants).
    private var busyUntil = 0L
    private var busyRank = 0

    /** A finger lands on a key. */
    fun keyDown(now: Long = SystemClock.uptimeMillis()) = click(Composition.PRIMITIVE_CLICK, 1f, now)

    /** Delete repeating while held. */
    fun repeat() = click(Composition.PRIMITIVE_TICK, 0.6f)

    /** Long press recognized. */
    fun longPress() = click(Composition.PRIMITIVE_CLICK, 1.4f)

    /** A swiped word was recognized: two quick ticks, distinct from a key press. */
    fun wordDone() {
        val v = vibrator ?: return
        if (strength == 0) return
        if (primitives) {
            val s = (level * 0.7f).coerceIn(0.05f, 1f)
            play(
                VibrationEffect.startComposition()
                    .addPrimitive(Composition.PRIMITIVE_TICK, s)
                    .addPrimitive(Composition.PRIMITIVE_TICK, s, 45)
                    .compose(),
                v,
            )
        } else {
            play(VibrationEffect.createPredefined(VibrationEffect.EFFECT_DOUBLE_CLICK), v)
        }
        hold(SystemClock.uptimeMillis(), 70, RANK_CLICK)
    }

    /** A phrase on the collection screen is done: three rising taps. */
    fun phraseDone() {
        val v = vibrator ?: return
        if (strength == 0) return
        if (primitives) {
            play(
                VibrationEffect.startComposition()
                    .addPrimitive(Composition.PRIMITIVE_TICK, (level * 0.5f).coerceIn(0.05f, 1f))
                    .addPrimitive(Composition.PRIMITIVE_TICK, (level * 0.75f).coerceIn(0.05f, 1f), 70)
                    .addPrimitive(Composition.PRIMITIVE_CLICK, level, 70)
                    .compose(),
                v,
            )
        } else {
            play(VibrationEffect.createPredefined(VibrationEffect.EFFECT_HEAVY_CLICK), v)
        }
    }

    // ---- a moving swipe (see SwipeFeel) ----
    // Soft to strong: a low tick per key passed, a tick at a corner, a click where the path
    // turns back. All well below a key press, and only with primitives: the predefined
    // effects are too coarse for a texture.

    /** The finger moved onto another key, at [speed] key widths per second. */
    fun swipeKey(speed: Float, now: Long) {
        // Faster is a little stronger; the rate of ticks already tells the speed.
        val fast = ((speed - 3f) / 12f).coerceIn(0f, 1f)
        val scale = 0.3f + 0.3f * fast
        if (lowTick) swipe(RANK_KEY, Composition.PRIMITIVE_LOW_TICK, scale, now, 22)
        else swipe(RANK_KEY, Composition.PRIMITIVE_TICK, scale * 0.6f, now, 22)
    }

    /** The path bent by [degrees]. */
    fun swipeCorner(degrees: Float, now: Long) {
        val sharp = ((degrees - SwipeFeel.CORNER_DEG) / (SwipeFeel.TURN_DEG - SwipeFeel.CORNER_DEG)).coerceIn(0f, 1f)
        swipe(RANK_CORNER, Composition.PRIMITIVE_TICK, 0.45f + 0.3f * sharp, now, 35)
    }

    /** The path doubled back. */
    fun swipeTurn(now: Long) = swipe(RANK_TURN, Composition.PRIMITIVE_CLICK, 0.75f, now, 45)

    private fun swipe(rank: Int, primitive: Int, scale: Float, now: Long, holdMs: Long) {
        val v = vibrator ?: return
        if (strength == 0 || !swipeFeel || !primitives) return
        if (now < busyUntil && rank <= busyRank) return
        play(VibrationEffect.startComposition().addPrimitive(primitive, (level * scale).coerceIn(0.05f, 1f)).compose(), v)
        hold(now, holdMs, rank)
    }

    private fun hold(now: Long, ms: Long, rank: Int) {
        busyUntil = now + ms
        busyRank = rank
    }

    private fun click(primitive: Int, scale: Float, now: Long = SystemClock.uptimeMillis()) {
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
        hold(now, 30, RANK_CLICK)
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

    private companion object {
        const val RANK_KEY = 1
        const val RANK_CORNER = 2
        const val RANK_TURN = 3
        const val RANK_CLICK = 4
    }
}
