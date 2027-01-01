package com.ioszhuyin.keyboard

import android.content.Context
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator

/**
 * Key vibration strength. The system presets feel right on most phones but are
 * faint on some, so [STRONGEST] drives the motor directly at full power.
 */
internal object KeyHaptics {
    const val OFF = 0
    const val LIGHT = 1
    const val NORMAL = 2
    const val STRONG = 3
    const val STRONGEST = 4
    val LABELS = listOf("關閉", "輕", "標準", "強", "最強")

    private const val PREFS = "key_haptics"
    private const val KEY_LEVEL = "level"
    private const val STRONGEST_MS = 20L

    fun level(context: Context): Int = normalize(
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getInt(KEY_LEVEL, NORMAL))

    fun setLevel(context: Context, level: Int) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putInt(KEY_LEVEL, normalize(level)).apply()
    }

    fun normalize(level: Int): Int = if (level in OFF..STRONGEST) level else NORMAL

    /** Raw pulse for phones without presets (before Android 10) and for [STRONGEST]. */
    fun pulseMillis(level: Int): Long = when (normalize(level)) {
        OFF -> 0L
        LIGHT -> 5L
        NORMAL -> 8L
        STRONG -> 14L
        else -> STRONGEST_MS
    }

    fun play(context: Context, vibrator: Vibrator?) {
        if (vibrator == null) return
        val level = level(context)
        if (level == OFF) return
        runCatching {
            when {
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && level != STRONGEST ->
                    vibrator.vibrate(VibrationEffect.createPredefined(when (level) {
                        LIGHT -> VibrationEffect.EFFECT_TICK
                        STRONG -> VibrationEffect.EFFECT_HEAVY_CLICK
                        else -> VibrationEffect.EFFECT_CLICK
                    }))
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.O ->
                    vibrator.vibrate(VibrationEffect.createOneShot(pulseMillis(level),
                        if (level == STRONGEST) 255 else VibrationEffect.DEFAULT_AMPLITUDE))
                else -> @Suppress("DEPRECATION") vibrator.vibrate(pulseMillis(level))
            }
        }
    }
}
