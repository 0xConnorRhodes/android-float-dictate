package com.connor.keyboarddictate

import android.content.Context
import android.os.VibrationEffect
import android.os.Vibrator
import android.util.Log

/**
 * Single-tick haptic cues, and no others.
 *
 * Both cues are the single tick the other apps use for a tap
 * confirmation: the voice assistant's attach tick (one 40 ms pulse,
 * [HapticPatterns.ATTACH] in the assistant app) played through
 * the Vibrator service the same way the voice assistant plays it. Notes'
 * single tick is the same idea in Compose form
 * (HapticFeedbackType.LongPress, one tick). There is deliberately
 * no double tick, no long buzz, and no cue for any other action,
 * state change, or error.
 *
 * The timings live as plain data so unit tests can pin the shape
 * without a vibrator.
 */
internal object HapticPatterns {
    /** Single tick: one 40 ms pulse, matching the voice assistant's attach tick. */
    val SINGLE = HapticPattern(pulses = 1, lengthMs = 40, gapMs = 0)

    /** Activate cue: the same single tick. */
    val ACTIVATE = SINGLE

    /** Stop-and-send cue: the same single tick. */
    val STOP = SINGLE
}

internal data class HapticPattern(
    val pulses: Int,
    val lengthMs: Long,
    val gapMs: Long,
) {
    /** VibrationEffect waveform timings: delay 0, then pulse/gap pairs. */
    fun waveformTimings(): LongArray {
        val timings = LongArray(1 + pulses + (pulses - 1))
        timings[0] = 0L
        var i = 1
        repeat(pulses) { p ->
            timings[i++] = lengthMs
            if (p < pulses - 1) timings[i++] = gapMs
        }
        return timings
    }
}

internal object Haptics {

    /** Recording actually started: one single tick. */
    fun activate(context: Context) {
        play(context, HapticPatterns.ACTIVATE, "activate")
    }

    /** Stop-and-send action taken: one single tick. */
    fun stopAndSend(context: Context) {
        play(context, HapticPatterns.STOP, "stopAndSend")
    }

    /**
     * Play a pattern, logging the effective shape under the
     * FloatDictateHaptics tag at the moment the effect is handed to
     * the Vibrator service (this is what the emulator e2e asserts on;
     * the emulator has no physical vibrator).
     */
    private fun play(context: Context, pattern: HapticPattern, label: String) {
        Log.i(
            "FloatDictateHaptics",
            "$label: waveform=${pattern.waveformTimings().toList()}",
        )
        val effect = if (pattern.pulses == 1) {
            VibrationEffect.createOneShot(pattern.lengthMs, VibrationEffect.DEFAULT_AMPLITUDE)
        } else {
            VibrationEffect.createWaveform(pattern.waveformTimings(), -1)
        }
        vibrate(context, effect)
    }

    private fun vibrate(context: Context, effect: VibrationEffect) {
        try {
            @Suppress("DEPRECATION")
            val vibrator = context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
                ?: return
            if (!vibrator.hasVibrator()) return
            vibrator.vibrate(effect)
        } catch (_: Exception) {
            // Haptics are a cue, never a blocker: a missing or failed
            // vibrator must not affect recording or sending.
        }
    }
}
