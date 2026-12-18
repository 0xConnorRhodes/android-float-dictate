package com.connor.keyboarddictate

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Settings "Test connection" probes (the estate ConnectionTest pattern,
 * the notes app's shape). Each probe makes the same kind of request the
 * real feature makes, with the values currently entered in the form, and
 * returns plain text for the UI: raw HTTP status and body, or the raw
 * exception. Nothing is sanitized into a friendly message; the point is
 * to see exactly what the server said.
 */
object ConnectionTest {

    /** GET the configured sync database with the entered credentials,
     *  the same request the sync engine's first call makes. */
    suspend fun couch(url: String, user: String, password: String, db: String, defaultDb: String): String =
        withContext(Dispatchers.IO) {
            blank("server URL" to url, "username" to user, "password" to password)?.let { return@withContext it }
            try {
                val info = Couch(url, user, password).dbInfo(db.trim().ifBlank { defaultDb })
                "ok: ${info.optString("db_name")}, ${info.optInt("doc_count")} docs"
            } catch (e: Exception) {
                e.message ?: e.toString()
            }
        }

    /**
     * POST a small labeled test recording through the transcription
     * endpoint with the entered key, exactly like a real dictation. A
     * bare reachability check would not prove the key is accepted; a
     * real transcription request does. Returns the raw transcript on
     * success (proof the whole path decoded).
     */
    suspend fun transcribe(endpoint: String, apiKey: String, model: String): String =
        withContext(Dispatchers.IO) {
            blank("endpoint" to endpoint, "API key" to apiKey)?.let { return@withContext it }
            try {
                val audio = testWav()
                val body = GroqClient.multipart(
                    model.trim().ifBlank { SettingsStore.DEFAULT_MODEL },
                    audio, "connection-test.wav",
                )
                val text = GroqClient.postMultipart(endpoint, apiKey, body)
                "ok transcript: ${text.take(80)}"
            } catch (e: Exception) {
                e.message ?: e.toString()
            }
        }

    private fun blank(vararg fields: Pair<String, String>): String? =
        fields.firstOrNull { it.second.isBlank() }?.let { "Enter the ${it.first} first." }

    /** A ~0.3 s mono 16 kHz PCM WAV of near-silence, labeled by duration. */
    internal fun testWav(): ByteArray {
        val sampleRate = 16_000
        val seconds = 0.3
        val samples = (sampleRate * seconds).toInt()
        val data = ByteArray(samples * 2)
        for (i in 0 until samples) {
            // A quiet 150 Hz tone: not digital zero (some servers reject
            // pure silence), far below speech level.
            val v = (Math.sin(2.0 * Math.PI * 150.0 * i / sampleRate) * 200).toInt()
            data[i * 2] = (v and 0xFF).toByte()
            data[i * 2 + 1] = ((v shr 8) and 0xFF).toByte()
        }
        val header = ByteArray(44)
        fun putInt(offset: Int, value: Int) {
            for (b in 0 until 4) header[offset + b] = ((value shr (8 * b)) and 0xFF).toByte()
        }
        fun putShort(offset: Int, value: Int) {
            header[offset] = (value and 0xFF).toByte()
            header[offset + 1] = ((value shr 8) and 0xFF).toByte()
        }
        "RIFF".encodeToByteArray().copyInto(header, 0)
        putInt(4, 36 + data.size)
        "WAVE".encodeToByteArray().copyInto(header, 8)
        "fmt ".encodeToByteArray().copyInto(header, 12)
        putInt(16, 16)
        putShort(20, 1)
        putShort(22, 1)
        putInt(24, sampleRate)
        putInt(28, sampleRate * 2)
        putShort(32, 2)
        putShort(34, 16)
        "data".encodeToByteArray().copyInto(header, 36)
        putInt(40, data.size)
        return header + data
    }
}
