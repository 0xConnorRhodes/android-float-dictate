package com.connor.keyboarddictate

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Both cues are one single tick, matching the voice assistant's attach tick
 * (one 40 ms pulse). No double tick, no long buzz.
 */
class HapticsTest {

    @Test
    fun activateCueIsOne40msPulse() {
        assertEquals(listOf(0L, 40L), HapticPatterns.ACTIVATE.waveformTimings().toList())
        assertEquals(1, HapticPatterns.ACTIVATE.pulses)
    }

    @Test
    fun stopCueIsOne40msPulse() {
        assertEquals(listOf(0L, 40L), HapticPatterns.STOP.waveformTimings().toList())
        assertEquals(1, HapticPatterns.STOP.pulses)
    }

    @Test
    fun bothCuesMatch() {
        assertEquals(HapticPatterns.ACTIVATE, HapticPatterns.STOP)
        assertEquals(HapticPatterns.SINGLE, HapticPatterns.ACTIVATE)
    }
}
