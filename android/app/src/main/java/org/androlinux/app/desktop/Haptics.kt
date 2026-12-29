package org.androlinux.app.desktop

import android.content.Context
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager

/** The buzzes named in the settings: none, tick, click, double, heavy. */
class Haptics(context: Context) {
    private val vibrator: Vibrator? =
        if (Build.VERSION.SDK_INT >= 31) context.getSystemService(VibratorManager::class.java)?.defaultVibrator
        else @Suppress("DEPRECATION") context.getSystemService(Vibrator::class.java)

    fun play(kind: String) {
        val v = vibrator?.takeIf { it.hasVibrator() } ?: return
        val effect = when {
            kind == "none" -> return
            Build.VERSION.SDK_INT >= 29 -> VibrationEffect.createPredefined(
                when (kind) {
                    "tick" -> VibrationEffect.EFFECT_TICK
                    "double" -> VibrationEffect.EFFECT_DOUBLE_CLICK
                    "heavy" -> VibrationEffect.EFFECT_HEAVY_CLICK
                    else -> VibrationEffect.EFFECT_CLICK
                }
            )
            else -> when (kind) {
                "tick" -> VibrationEffect.createOneShot(8, 80)
                "double" -> VibrationEffect.createWaveform(longArrayOf(0, 18, 70, 18), -1)
                "heavy" -> VibrationEffect.createOneShot(35, 255)
                else -> VibrationEffect.createOneShot(15, 160)
            }
        }
        runCatching { v.vibrate(effect) }
    }
}
