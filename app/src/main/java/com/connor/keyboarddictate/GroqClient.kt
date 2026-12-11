package com.connor.keyboarddictate

import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import org.json.JSONArray
import org.json.JSONObject

/**
 * Transcription client. By default it talks to the shared backend
 * dictation endpoint (SettingsStore.DEFAULT_ENDPOINT), which owns the
 * Groq daily counter and model rotation; that endpoint's dedicated
 * token is configured in the app settings and sent as the
 * Bearer token. A custom endpoint the user typed is called directly
 * with the settings API key instead (the old Groq-direct behavior).
 * The chat/proofread path below still calls Groq directly with the
 * settings API key, unchanged.
 */
object GroqClient {
    class Failure(val status: Int, message: String) : Exception(message)

    internal fun isBackendEndpoint(endpoint: String): Boolean =
        endpoint == SettingsStore.DEFAULT_ENDPOINT ||
            endpoint.startsWith("https://api.example.com/")

    internal fun transcriptionToken(settings: SettingsStore.Settings): String {
        val endpoint = settings.endpoint.trim().ifEmpty { SettingsStore.DEFAULT_ENDPOINT }
        return settings.apiKey.trim()
        else settings.apiKey.trim()
    }

    fun hasTranscriptionToken(settings: SettingsStore.Settings): Boolean =
        transcriptionToken(settings).let { it.isNotEmpty() && it != "test-secret-unavailable" }

    fun transcribe(file: File, settings: SettingsStore.Settings): String {
        val endpoint = settings.endpoint.trim().ifEmpty { SettingsStore.DEFAULT_ENDPOINT }
        val key = transcriptionToken(settings)
        if (key.isEmpty() || key == "test-secret-unavailable") {
            throw Failure(0, "Add a Groq API key in Float Dictate settings")
        }
        if (!file.isFile || file.length() == 0L) throw Failure(0, "No audio to transcribe")
        val model = settings.model.trim().ifEmpty { SettingsStore.DEFAULT_MODEL }
        val body = multipart(model, file.readBytes(), file.name, contentType(file.name))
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
            return parseTranscript(text)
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
