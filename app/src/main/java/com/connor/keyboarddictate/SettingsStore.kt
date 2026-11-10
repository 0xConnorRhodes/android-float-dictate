package com.connor.keyboarddictate

import android.content.Context

/**
 * Private shared preferences. Android keeps this directory across updates of
 * the same package name and signing key, and drops it only on uninstall.
 * [android:allowBackup] is false so the API key is not copied into backups.
 */
class SettingsStore(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun get(): Settings = Settings(
        apiKey = prefs.getString(KEY_API, "") ?: "",
        model = prefs.getString(KEY_MODEL, null)?.ifBlank { null } ?: DEFAULT_MODEL,
        endpoint = prefs.getString(KEY_ENDPOINT, null)?.ifBlank { null } ?: DEFAULT_ENDPOINT,
    )

    fun save(settings: Settings) {
        prefs.edit()
            .putString(KEY_API, settings.apiKey)
            .putString(KEY_MODEL, settings.model)
            .putString(KEY_ENDPOINT, settings.endpoint)
            .apply()
    }

    data class Settings(val apiKey: String, val model: String, val endpoint: String)

    companion object {
        const val PREFS = "settings"
        const val KEY_API = "api_key"
        const val KEY_MODEL = "model"
        const val KEY_ENDPOINT = "endpoint"
        const val DEFAULT_MODEL = "whisper-large-v3-turbo"
        const val DEFAULT_ENDPOINT = "https://api.groq.com/openai/v1/audio/transcriptions"
    }
}
