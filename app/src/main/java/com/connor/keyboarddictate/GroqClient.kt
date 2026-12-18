package com.connor.keyboarddictate

import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import org.json.JSONArray
import org.json.JSONObject

/**
 * Transcription client. Talks to the endpoint configured in settings
 * (SettingsStore.DEFAULT_ENDPOINT is Groq's public transcription API);
 * the configured API key is sent as the Bearer credential. The
 * chat/proofread path uses the same key.
 */
object GroqClient {
    class Failure(val status: Int, message: String) : Exception(message)

    fun hasTranscriptionToken(settings: SettingsStore.Settings): Boolean =
        settings.apiKey.trim().isNotEmpty()

    fun transcribe(file: File, settings: SettingsStore.Settings): String {
        val endpoint = settings.endpoint.trim().ifEmpty { SettingsStore.DEFAULT_ENDPOINT }
        val key = settings.apiKey.trim()
        if (key.isEmpty()) {
            throw Failure(0, "Add a transcription API key in Float Dictate settings")
        }
        if (!file.isFile || file.length() == 0L) throw Failure(0, "No audio to transcribe")
        val model = settings.model.trim().ifEmpty { SettingsStore.DEFAULT_MODEL }
        val body = multipart(model, file.readBytes(), file.name, contentType(file.name))
        val text = postMultipart(endpoint, key, body)
        return parseTranscript(text)
    }

    /** The raw POST every transcription call makes. Returns the raw
     *  response body; throws [Failure] on any non-2xx. Also the
     *  test-connection probe's request (ConnectionTest.transcribe). */
    fun postMultipart(endpoint: String, key: String, body: ByteArray): String {
        val conn = (URL(endpoint).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            doOutput = true
            connectTimeout = 20_000
            readTimeout = 90_000
            setRequestProperty("Authorization", "Bearer $key")
            setRequestProperty("Content-Type", "multipart/form-data; boundary=$BOUNDARY")
            setRequestProperty("Accept", "application/json")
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

    /** Visible for tests. The backend (and Groq with response_format=json)
     *  answers {"text": ...}; a plain-text body passes through as-is. */
    internal fun parseTranscript(body: String): String {
        val trimmed = body.trim()
        if (!trimmed.startsWith("{")) return trimmed
        return try {
            JSONObject(trimmed).optString("text").trim().ifEmpty { trimmed }
        } catch (e: Exception) {
            trimmed
        }
    }

    /**
     * OpenAI-compatible chat completion, used for proofreading. Returns the raw
     * response body; throws [Failure] on any non-2xx. Shorter timeouts than
     * transcription: a hung proofread must not hold a dictation hostage, the
     * raw transcript is the fallback.
     */
    fun chat(endpoint: String, apiKey: String, body: ByteArray): String {
        val conn = (URL(endpoint).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            doOutput = true
            connectTimeout = 20_000
            readTimeout = 30_000
            setRequestProperty("Authorization", "Bearer $apiKey")
            setRequestProperty("Content-Type", "application/json")
            setRequestProperty("Accept", "application/json")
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
    internal fun chatBody(
        model: String,
        system: String,
        user: String,
        maxCompletionTokens: Int,
    ): ByteArray = JSONObject()
        .put("model", model)
        .put(
            "messages",
            JSONArray()
                .put(JSONObject().put("role", "system").put("content", system))
                .put(JSONObject().put("role", "user").put("content", user)),
        )
        .put("temperature", 0)
        .put("reasoning_effort", "low")
        .put("include_reasoning", false)
        .put("max_completion_tokens", maxCompletionTokens)
        .toString()
        .encodeToByteArray()

    /** Reasoning tokens spend the same completion budget as the answer, so the
     *  budget scales with the transcript and never starts below a floor. */
    internal fun completionBudget(transcript: String): Int =
        (transcript.length / 2 + 512).coerceIn(1024, 16_384)

    class ProofreadResult(val content: String, val finishReason: String)

    /** Visible for tests. Null when the body has no choice to read. */
    internal fun parseChat(body: String): ProofreadResult? = try {
        val choice = JSONObject(body).optJSONArray("choices")?.optJSONObject(0) ?: return null
        ProofreadResult(
            content = choice.optJSONObject("message")?.optString("content").orEmpty(),
            finishReason = choice.optString("finish_reason"),
        )
    } catch (e: Exception) {
        null
    }

    /** Visible for tests. Does not include the API key. language=en pins
     *  decoding to English on the Groq-direct path (no auto-detect on short
     *  clips); the backend endpoint ignores client form fields and pins en
     *  server-side itself. */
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
            append("Content-Disposition: form-data; name=\"language\"\r\n\r\n")
            append("en")
            append("\r\n--$BOUNDARY\r\n")
            append("Content-Disposition: form-data; name=\"response_format\"\r\n\r\n")
            append("json")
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
