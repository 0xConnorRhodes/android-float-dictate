package com.connor.keyboarddictate

import kotlin.math.PI
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Tests for the pure half of [SilenceTrim] ([SilenceTrim.windowDb] and
 * [SilenceTrim.speechSpan]): synthetic "recordings" made of tones (speech)
 * and low-level noise (room tone). The android.media re-mux half cannot run
 * on the JVM; it is covered by the e2e silence-trim scenario.
 */
class SilenceTrimTest {

    private val sampleRate = 16_000
    private val windowShorts = sampleRate * SilenceTrim.WINDOW_MS / 1000
    private val padShorts = sampleRate * SilenceTrim.PAD_MS / 1000

    private fun tone(count: Int, amplitude: Int, freq: Double = 220.0): ShortArray =
        ShortArray(count) { i ->
            (amplitude * sin(2 * PI * freq * i / sampleRate)).toInt().toShort()
        }

    /** Uniform noise; RMS lands about 10 dB below the peak amplitude. */
    private fun noise(count: Int, amplitude: Int, seed: Long = 1): ShortArray {
        val rng = Random(seed)
        return ShortArray(count) { rng.nextInt(-amplitude, amplitude + 1).toShort() }
    }

    private fun dbfs(rms: Double): Double = 20 * kotlin.math.log10(rms / 32768.0)

    private fun rmsUniformNoise(amplitude: Int): Double = amplitude / sqrt(3.0)

    private fun rmsTone(amplitude: Int): Double = amplitude / sqrt(2.0)

    @Test
    fun trimsTrailingSilenceToTheExpectedLengthWithoutClippingSpeech() {
        // 0.5s room tone, 1.5s "speech", 4s room tone.
        val speechStart = 8_000
        val speechEnd = speechStart + 24_000
        val pcm = noise(8_000, 40) + tone(24_000, 6_000) + noise(64_000, 40)
        val total = pcm.size
        assertEquals(96_000, total)
        val db = SilenceTrim.windowDb(pcm, windowShorts)
        assertEquals(total / windowShorts, db.size)
        // The profile really separates speech from room tone.
        assertTrue(db[0] < dbfs(rmsUniformNoise(40)) + 3)
        assertTrue(db[50] > dbfs(rmsTone(6_000)) - 3)

        val span = SilenceTrim.speechSpan(db, windowShorts, sampleRate, total)
        assertNotNull(span)
        span!!
        // Speech fully inside the span: no clipped word endings.
        assertTrue("start $span before speech", span.startShort <= speechStart)
        assertTrue("end $span inside speech", span.endShort >= speechEnd)
        // Trailing silence cut down to the 150ms pad (± one window).
        val keptTail = span.endShort - speechEnd
        assertTrue("kept tail $keptTail", keptTail in (padShorts - windowShorts)..(padShorts + windowShorts))
        // Leading silence cut down to the pad (± one window), never negative.
        val keptLead = speechStart - span.startShort
        assertTrue("kept lead $keptLead", keptLead in (padShorts - windowShorts)..(padShorts + windowShorts))
        // And the trim actually removed the bulk of the 64k-sample tail.
        assertTrue(span.endShort < speechEnd + 3_000)
    }

    @Test
    fun quietFinalWordSurvivesWithItsPad() {
        // A loud word followed by a much quieter one, then room tone.
        val quietEnd = 4_000 + 12_000 + 8_000
        val pcm = noise(4_000, 40) + tone(12_000, 6_000) + tone(8_000, 1_200) + noise(40_000, 40)
        val total = pcm.size
        val db = SilenceTrim.windowDb(pcm, windowShorts)
        val span = SilenceTrim.speechSpan(db, windowShorts, sampleRate, total)
        assertNotNull(span)
        span!!
        assertTrue(span.endShort >= quietEnd)
        val keptTail = span.endShort - quietEnd
        assertTrue("kept tail $keptTail", keptTail in (padShorts - windowShorts)..(padShorts + windowShorts))
    }

    @Test
    fun allQuietRecordingIsLeftUntouched() {
        val pcm = noise(96_000, 40)
        val db = SilenceTrim.windowDb(pcm, windowShorts)
        assertNull(SilenceTrim.speechSpan(db, windowShorts, sampleRate, pcm.size))
    }

    @Test
    fun noisyRoomFloorStillTrims() {
        // Room tone ~28 dB under the speech peak: clearly separable.
        val speechStart = 8_000
        val speechEnd = speechStart + 48_000
        val pcm = noise(8_000, 300, seed = 7) + tone(48_000, 6_000) + noise(64_000, 300, seed = 9)
        val db = SilenceTrim.windowDb(pcm, windowShorts)
        val span = SilenceTrim.speechSpan(db, windowShorts, sampleRate, pcm.size)
        assertNotNull(span)
        span!!
        assertTrue(span.startShort <= speechStart)
        assertTrue(span.endShort >= speechEnd)
        assertTrue(span.endShort < speechEnd + padShorts + windowShorts)
    }

    @Test
    fun wallToWallSpeechFailsSafe() {
        // Constant speech-level signal: nothing stands out, nothing to trim.
        val pcm = tone(96_000, 6_000)
        val db = SilenceTrim.windowDb(pcm, windowShorts)
        assertNull(SilenceTrim.speechSpan(db, windowShorts, sampleRate, pcm.size))
    }

    @Test
    fun speechWithClosureGapsStillTrims() {
        // Real speech contains near-silent stop closures; the floor estimate
        // must find the room tone through them.
        val speechEnd = 4_000 + 10_000 + 1_000 + 10_000
        val pcm = noise(4_000, 40) + tone(10_000, 6_000) + noise(1_000, 40) +
            tone(10_000, 6_000) + noise(48_000, 40)
        val db = SilenceTrim.windowDb(pcm, windowShorts)
        val span = SilenceTrim.speechSpan(db, windowShorts, sampleRate, pcm.size)
        assertNotNull(span)
        span!!
        assertTrue(span.endShort >= speechEnd)
        assertTrue(span.endShort < speechEnd + padShorts + windowShorts)
    }
}
