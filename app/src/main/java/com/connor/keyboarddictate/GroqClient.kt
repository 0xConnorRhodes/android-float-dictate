package com.connor.keyboarddictate

import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/**
 * Groq's OpenAI-compatible transcription endpoint. The API key, model, and
 * URL come from [SettingsStore]; nothing is compiled into the app.
 */
object GroqClient {
    class Failure(val status: Int, message: String) : Exception(message)

    fun transcribe(file: File, settings: SettingsStore.Settings): String {
        val key = settings.apiKey.trim()
        if (key.isEmpty()) throw Failure(0, "Add a Groq API key in Keyboard Dictate settings")
        if (!file.isFile || file.length() == 0L) throw Failure(0, "No audio to transcribe")
        val endpoint = settings.endpoint.trim().ifEmpty { SettingsStore.DEFAULT_ENDPOINT }
        val model = settings.model.trim().ifEmpty { SettingsStore.DEFAULT_MODEL }
        val body = multipart(model, file.readBytes(), file.name, contentType(file.name))
        val conn = (URL(endpoint).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            doOutput = true
            connectTimeout = 20_000
            readTimeout = 90_000
            setRequestProperty("Authorization", "Bearer $key")
            setRequestProperty("Content-Type", "multipart/form-data; boundary=$BOUNDARY")
            setRequestProperty("Accept", "text/plain")
            // Cloudflare rejects the bare Java client signature (error 1010).
            setRequestProperty("User-Agent", "KeyboardDictate/1 (Android)")
        }
        try {
            conn.outputStream.use { it.write(body) }
            val status = conn.responseCode
            val text = (if (status in 200..299) conn.inputStream else conn.errorStream)
                ?.use { it.readBytes().decodeToString() }
                .orEmpty()
                .trim()
            if (status !in 200..299) {
                throw Failure(status, "Groq $status: ${text.take(300)}")
            }
            return text
        } finally {
            conn.disconnect()
        }
    }

    /** Visible for tests. Does not include the API key. */
    internal fun multipart(
        model: String,
        audio: ByteArray,
        filename: String,
        mime: String = contentType(filename),
    ): ByteArray {
        val head = buildString {
            append("--$BOUNDARY\r\n")
            append("Content-Disposition: form-data; name=\"model\"\r\n\r\n")
            append(model)
            append("\r\n--$BOUNDARY\r\n")
            append("Content-Disposition: form-data; name=\"response_format\"\r\n\r\n")
            append("text")
            append("\r\n--$BOUNDARY\r\n")
            append("Content-Disposition: form-data; name=\"file\"; filename=\"$filename\"\r\n")
            append("Content-Type: $mime\r\n\r\n")
        }.encodeToByteArray()
        val tail = "\r\n--$BOUNDARY--\r\n".encodeToByteArray()
        return head + audio + tail
    }

    internal fun contentType(filename: String): String = when {
        filename.endsWith(".wav", ignoreCase = true) -> "audio/wav"
        filename.endsWith(".mp3", ignoreCase = true) -> "audio/mpeg"
        filename.endsWith(".ogg", ignoreCase = true) -> "audio/ogg"
        else -> "audio/mp4"
    }

    private const val BOUNDARY = "keyboard-dictate-boundary"
}
