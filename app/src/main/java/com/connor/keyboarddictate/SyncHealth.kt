package com.connor.keyboarddictate

import android.content.Context
import android.content.SharedPreferences
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Last sync outcome per synced store, shown on the settings screen so a
 * broken sync is visible instead of silent. [Templates] and
 * [WordReplacements] record after each sync attempt; the raw error text is
 * kept verbatim (settings-sync standing rule: raw errors in the UI). The
 * last attempt, last success, and last error survive process restarts via
 * SharedPreferences.
 */
object SyncHealth {
    /** Store keys used in prefs and by callers. */
    const val TEMPLATES = "templates"
    const val REPLACEMENTS = "replacements"

    data class Entry(
        val attemptAt: String = "",
        val okAt: String = "",
        val error: String = "",
    )

    data class State(
        val templates: Entry = Entry(),
        val replacements: Entry = Entry(),
    )

    private const val PREFS = "sync_health"
    private const val KEY_ATTEMPT = "attempt_at"
    private const val KEY_OK = "ok_at"
    private const val KEY_ERROR = "error"

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state.asStateFlow()

    /** Load persisted outcomes into the flow. Safe to call repeatedly. */
    fun load(context: Context) {
        val prefs = prefs(context)
        _state.value = State(
            templates = entryFrom(prefs, TEMPLATES),
            replacements = entryFrom(prefs, REPLACEMENTS),
        )
    }

    fun recordSuccess(context: Context, store: String) {
        val entry = Entry(attemptAt = now(), okAt = now())
        persist(prefs(context), store, entry)
        publish(store, entry)
    }

    fun recordFailure(context: Context, store: String, raw: String) {
        val entry = Entry(attemptAt = now(), error = raw.ifBlank { "unknown error" })
        persist(prefs(context), store, entry)
        publish(store, entry)
    }

    private fun publish(store: String, entry: Entry) {
        val prev = _state.value
        _state.value = when (store) {
            TEMPLATES -> prev.copy(templates = entry)
            else -> prev.copy(replacements = entry)
        }
    }

    private fun entryFrom(prefs: SharedPreferences, store: String): Entry = Entry(
        attemptAt = prefs.getString("${store}_$KEY_ATTEMPT", null).orEmpty(),
        okAt = prefs.getString("${store}_$KEY_OK", null).orEmpty(),
        error = prefs.getString("${store}_$KEY_ERROR", null).orEmpty(),
    )

    private fun persist(prefs: SharedPreferences, store: String, entry: Entry) {
        prefs.edit()
            .putString("${store}_$KEY_ATTEMPT", entry.attemptAt)
            .putString("${store}_$KEY_OK", entry.okAt)
            .putString("${store}_$KEY_ERROR", entry.error)
            .apply()
    }

    private fun prefs(context: Context): SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun now(): String = Instant.now().toString()

    /** One settings-screen status line. Pure for tests. */
    fun line(store: String, entry: Entry): String {
        val label = when (store) {
            TEMPLATES -> "Templates"
            else -> "Replacements"
        }
        if (entry.attemptAt.isEmpty()) return "$label: no sync yet"
        return if (entry.error.isNotEmpty()) {
            "$label: error at ${clock(entry.attemptAt)}: ${entry.error}"
        } else {
            "$label: ok ${clock(entry.okAt.ifBlank { entry.attemptAt })}"
        }
    }

    /** ISO timestamp to a clock string; falls back to the raw text. Pure for tests. */
    internal fun clock(iso: String): String = runCatching {
        DateTimeFormatter.ofPattern("HH:mm").withZone(ZoneId.systemDefault())
            .format(Instant.parse(iso))
    }.getOrDefault(iso)
}
