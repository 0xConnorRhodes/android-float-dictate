package com.connor.keyboarddictate

import android.util.Log

/**
 * The proofread transform between transcription and insertion. Calls the chat
 * endpoint with the active template's prompt and returns only the cleaned
 * text. Any failure; HTTP error, timeout, unparseable body, empty content,
 * or finish_reason "length" (the answer was cut off); returns the RAW
 * transcript: a dictation is never lost because cleanup failed.
 */
object Proofreader {
    private const val TAG = "KeyboardDictate"

    fun clean(
        raw: String,
        prompt: String?,
        model: String,
        endpoint: String,
        apiKey: String,
        chat: (ByteArray) -> String = { GroqClient.chat(endpoint, apiKey, it) },
    ): String {
        if (prompt.isNullOrBlank() || raw.isBlank()) return raw
        if (apiKey.isBlank()) return raw
        return try {
            val body = GroqClient.chatBody(
                model.trim().ifEmpty { SettingsStore.DEFAULT_PROOFREAD_MODEL },
                prompt,
                raw,
                GroqClient.completionBudget(raw),
            )
            val parsed = GroqClient.parseChat(chat(body))
            if (parsed == null) {
                Log.w(TAG, "proofread: no choice in response; keeping raw")
                raw
            } else if (parsed.finishReason == "length") {
                Log.w(TAG, "proofread: finish_reason=length; keeping raw")
                raw
            } else {
                val cleaned = parsed.content.trim()
                if (cleaned.isEmpty()) {
                    Log.w(TAG, "proofread: empty content; keeping raw")
                    raw
                } else {
                    Log.i(TAG, "proofread ok chars=${cleaned.length}")
                    cleaned
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "proofread failed (${e.message}); keeping raw")
            raw
        }
    }
}
