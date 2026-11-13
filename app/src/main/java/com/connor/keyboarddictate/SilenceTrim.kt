package com.connor.keyboarddictate

import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.os.SystemClock
import android.util.Log
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Trims dangling silence off a recording before it goes to Whisper. Trailing
 * silence is what whisper-large-v3-turbo hallucinates into doubled output and
 * an appended "Thank you."; trimming it before upload kills the hallucination
 * at the source and shrinks the upload.
 *
 * One MediaCodec decode pass measures a 20ms-window RMS energy profile; the
 * speech span is padded by [PAD_MS] on both sides so word endings survive,
 * then the AAC frames covering that span are copied into a fresh MP4 with
 * MediaExtractor + MediaMuxer. No re-encode, no model, no extra network hop:
 * decode of AAC runs far faster than realtime on a phone, so the whole trim
 * is milliseconds for a typical dictation and runs while the button already
 * shows "Transcribing".
 *
 * Pure logic lives in [windowDb] and [speechSpan] (unit tests cover them on
 * the JVM); [trim] is the only part that touches android.media. Any failure
 * leaves the original file for upload; a dictation is never lost to this.
 */
object SilenceTrim {
    private const val TAG = "KeyboardDictate"

    /** Energy analysis window. */
    const val WINDOW_MS = 20

    /** Safety pad kept on both sides of the detected speech. */
    const val PAD_MS = 150

    /**
     * A window is voiced when it is within this many dB of the loudest
     * window. This ceiling keeps soft word endings (final consonants, a
     * trailing whisper) from ever being trimmed.
     */
    const val SPAN_DB = 25f

    /** ...and when it is at least this many dB above the noise floor. */
    const val SNR_DB = 12f

    /** AAC frame length in PCM samples per channel (1024 = one container frame). */
    const val FRAME_SAMPLES = 1024

    private const val MIN_INPUT_BYTES = 2048L
    private const val QUIET_FLOOR_DB = -120f

    data class Span(val startShort: Int, val endShort: Int)

    /** Per-window RMS in dBFS over 16-bit PCM. Visible for tests. */
    internal fun windowDb(pcm: ShortArray, windowShorts: Int): FloatArray {
        val windows = (pcm.size + windowShorts - 1) / windowShorts
        if (windows == 0) return FloatArray(0)
        val db = FloatArray(windows)
        for (w in 0 until windows) {
            val from = w * windowShorts
            val to = min(pcm.size, from + windowShorts)
            var sum = 0.0
            for (i in from until to) {
                val s = pcm[i].toDouble()
                sum += s * s
            }
            val rms = sqrt(sum / (to - from))
            db[w] = (20 * kotlin.math.log10(rms / 32768.0)).toFloat()
                .coerceAtLeast(QUIET_FLOOR_DB)
        }
        return db
    }

    /**
     * Speech span (in PCM shorts) from the window profile, pads included.
     * Null when nothing stands out (all quiet; caller keeps the recording)
     * or when the span already covers the whole recording.
     * Visible for tests.
     */
    internal fun speechSpan(
        windowDb: FloatArray,
        windowShorts: Int,
        sampleRate: Int,
        totalShorts: Int,
    ): Span? {
        if (windowDb.isEmpty() || sampleRate <= 0) return null
        val sorted = windowDb.clone()
        sorted.sort()
        val maxDb = sorted[sorted.size - 1]
        // Noise floor: the quietest decile of windows. Room tone dominates it
        // in any recording that has a leading or trailing lull, and speech
        // closures keep it honest otherwise. (The absolute minimum is not a
        // floor; a window of digital near-silence reads far below the real
        // noise floor and would open the floodgates.)
        val floor = sorted[(sorted.size * 10) / 100]
        // Threshold = the quieter of "near the loudest speech" and "clear of
        // the noise floor". The peak-relative bound keeps soft word endings
        // voiced even when the floor estimate is high, so the failure
        // direction is conservative: trim less, never clip speech.
        val threshold = minOf(maxDb - SPAN_DB, floor + SNR_DB)
        var first = -1
        var last = -1
        for (i in windowDb.indices) {
            if (windowDb[i] >= threshold) {
                if (first < 0) first = i
                last = i
            }
        }
        if (first < 0) return null
        val padShorts = sampleRate * PAD_MS / 1000
        val start = (first * windowShorts - padShorts).coerceAtLeast(0)
        val end = min(totalShorts, (last + 1) * windowShorts + padShorts)
        if (start <= 0 && end >= totalShorts) return null
        return Span(start, end)
    }

    /**
     * Writes [input] minus the dangling silence to [output]. Returns true
     * only when [output] holds a trimmed copy; on false the caller uploads
     * [input] untouched. Never throws.
     */
    fun trim(input: File, output: File): Boolean {
        if (!input.isFile || input.length() < MIN_INPUT_BYTES) return false
        if (output.exists()) output.delete()
        val started = SystemClock.elapsedRealtime()
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(input.absolutePath)
            var trackIndex = -1
            var format: MediaFormat? = null
            for (i in 0 until extractor.trackCount) {
                val f = extractor.getTrackFormat(i)
                val mime = f.getString(MediaFormat.KEY_MIME) ?: continue
                if (mime.startsWith("audio/")) {
                    trackIndex = i
                    format = f
                    break
                }
            }
            val audioFormat = format
            if (trackIndex < 0 || audioFormat == null) return false
            val mime = audioFormat.getString(MediaFormat.KEY_MIME)!!
            val sampleRate = audioFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            val channels = runCatching {
                audioFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
            }.getOrDefault(1)
            extractor.selectTrack(trackIndex)
            val windowShorts = sampleRate * WINDOW_MS / 1000 * channels
            val measured = measureDb(extractor, mime, audioFormat, windowShorts)
            val span = speechSpan(measured.windowDb, windowShorts, sampleRate, measured.totalShorts)
            if (span == null) {
                Log.i(TAG, "silence trim: no trimmable silence found")
                return false
            }
            val frameShorts = FRAME_SAMPLES * channels
            val firstFrame = span.startShort / frameShorts
            val lastFrame = (span.endShort + frameShorts - 1) / frameShorts - 1
            copyFrames(extractor, audioFormat, output, firstFrame, lastFrame)
            Log.i(
                TAG,
                "silence trim ok in=${input.length()}B out=${output.length()}B " +
                    "keepFrames=$firstFrame..$lastFrame ${SystemClock.elapsedRealtime() - started}ms",
            )
            return output.length() > 0
        } catch (e: Throwable) {
            Log.w(TAG, "silence trim failed; keeping original audio", e)
            output.delete()
            return false
        } finally {
            runCatching { extractor.release() }
        }
    }

    private class Measurement(val windowDb: FloatArray, val totalShorts: Int)

    /** Decodes the whole track once, reducing it to per-window dB. */
    private fun measureDb(
        extractor: MediaExtractor,
        mime: String,
        format: MediaFormat,
        windowShorts: Int,
    ): Measurement {
        val codec = MediaCodec.createDecoderByType(mime)
        try {
            codec.configure(format, null, null, 0)
            codec.start()
            val db = ArrayList<Float>(256)
            val info = MediaCodec.BufferInfo()
            var sum = 0.0
            var counted = 0
            var totalShorts = 0
            var pcmEncoding = AudioFormat.ENCODING_PCM_16BIT
            var inputDone = false
            var outputDone = false

            fun step(v: Double) {
                sum += v * v
                counted++
                totalShorts++
                if (counted == windowShorts) {
                    val rms = sqrt(sum / counted)
                    db.add(
                        (20 * kotlin.math.log10(rms / 32768.0)).toFloat()
                            .coerceAtLeast(QUIET_FLOOR_DB),
                    )
                    sum = 0.0
                    counted = 0
                }
            }

            while (!outputDone) {
                if (!inputDone) {
                    val inIdx = codec.dequeueInputBuffer(10_000)
                    if (inIdx >= 0) {
                        val buf = codec.getInputBuffer(inIdx)!!
                        val size = extractor.readSampleData(buf, 0)
                        if (size < 0) {
                            codec.queueInputBuffer(
                                inIdx, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM,
                            )
                            inputDone = true
                        } else {
                            codec.queueInputBuffer(inIdx, 0, size, extractor.sampleTime, 0)
                            extractor.advance()
                        }
                    }
                }
                val outIdx = codec.dequeueOutputBuffer(info, 10_000)
                when {
                    outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED ->
                        pcmEncoding = runCatching {
                            codec.outputFormat.getInteger(MediaFormat.KEY_PCM_ENCODING)
                        }.getOrDefault(pcmEncoding)
                    outIdx >= 0 -> {
                        if (info.size > 0) {
                            val pcm = codec.getOutputBuffer(outIdx)!!
                            pcm.position(info.offset)
                            pcm.limit(info.offset + info.size)
                            if (pcmEncoding == AudioFormat.ENCODING_PCM_FLOAT) {
                                // Some Codec2 decoders emit float PCM in [-1, 1);
                                // rescale to the int16 domain so dB math is shared.
                                val fl = pcm.order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer()
                                while (fl.hasRemaining()) step(fl.get() * 32768.0)
                            } else {
                                val shorts = pcm.order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
                                while (shorts.hasRemaining()) step(shorts.get().toDouble())
                            }
                        }
                        codec.releaseOutputBuffer(outIdx, false)
                        if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) outputDone = true
                    }
                }
            }
            if (counted > 0) {
                val rms = sqrt(sum / counted)
                db.add(
                    (20 * kotlin.math.log10(rms / 32768.0)).toFloat().coerceAtLeast(QUIET_FLOOR_DB),
                )
            }
            return Measurement(db.toFloatArray(), totalShorts)
        } finally {
            runCatching { codec.stop() }
            runCatching { codec.release() }
        }
    }

    /**
     * Copies AAC frames [firstFrame, lastFrame] (container frames) into a
     * fresh MP4. The compressed samples pass through untouched; same codec
     * config (csd) travels in the track format, so this is a re-mux, not a
     * re-encode.
     */
    private fun copyFrames(
        extractor: MediaExtractor,
        format: MediaFormat,
        output: File,
        firstFrame: Int,
        lastFrame: Int,
    ): Boolean {
        val muxer = MediaMuxer(output.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        try {
            val track = muxer.addTrack(format)
            muxer.start()
            extractor.seekTo(0, MediaExtractor.SEEK_TO_CLOSEST_SYNC)
            val buffer = ByteBuffer.allocateDirect(1 shl 16)
            val info = MediaCodec.BufferInfo()
            var index = 0L
            while (index <= lastFrame) {
                val size = extractor.readSampleData(buffer, 0)
                if (size < 0) break
                if (index >= firstFrame) {
                    info.set(
                        0,
                        size,
                        extractor.sampleTime,
                        if (extractor.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC != 0) {
                            MediaCodec.BUFFER_FLAG_KEY_FRAME
                        } else {
                            0
                        },
                    )
                    muxer.writeSampleData(track, buffer, info)
                }
                extractor.advance()
                index++
            }
            muxer.stop()
            return true
        } catch (e: Throwable) {
            runCatching { muxer.release() }
            output.delete()
            throw e
        } finally {
            runCatching { muxer.release() }
        }
    }
}
