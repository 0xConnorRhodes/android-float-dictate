package com.connor.keyboarddictate

import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import java.time.Instant
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/** One rule: [correct] replaces every whole-word occurrence of any variant. */
data class ReplacementRule(
    val id: String,
    val correct: String,
    val variants: List<String>,
    val updatedAt: String = "",
    val rev: String? = null,
    val dirty: Boolean = false,
)

/**
 * Deterministic word replacements. Local-first in
 * SharedPreferences file "replacements", synced as ONE doc
 * (id "replacements") in the same CouchDB database as Templates
 * (the default database name is Templates.DEFAULT_DB), so the list
 * survives reinstalls and syncs across phones and dictation never
 * blocks on the server.
 * Templates.templateFromDoc ignores this doc id.
 */
object WordReplacements {
    const val DOC_ID = "replacements"
    const val DB = Templates.DEFAULT_DB
    private const val TAG = "KeyboardDictate"
    private const val MAX_RETRIES = 3
    private const val PREFS = "replacements"
    private const val KEY_CACHE = "cache_json"
    private const val KEY_DIRTY = "dirty"
    private const val KEY_UPDATED = "updated_at"

    val SEEDED: List<ReplacementRule> = emptyList()

    private fun seed(slug: String, correct: String, variants: List<String>) =
        ReplacementRule("replacement:$slug", correct, variants, dirty = true)

    // -- pure replacement (unit-tested) -------------------------------------

    fun apply(text: String, rules: List<ReplacementRule>): String {
        var out = text
        for (rule in rules) {
            if (rule.correct.isBlank()) continue
            for (variant in rule.variants) {
                if (variant.isBlank()) continue
                val pattern = Regex("\\b" + Regex.escape(variant) + "\\b", RegexOption.IGNORE_CASE)
                out = pattern.replace(out) { rule.correct }
            }
        }
        return out
    }

    fun apply(text: String, correctToVariants: Map<String, List<String>>): String =
        apply(text, correctToVariants.map { (c, v) -> ReplacementRule("", c, v) })

    /** Parse editor text: variants split on newlines/commas, trimmed, deduped. */
    fun parseVariants(text: String): List<String> =
        text.split('\n', ',').map { it.trim() }.filter { it.isNotEmpty() }.distinctBy { it.lowercase() }

    // -- state / reads --------------------------------------------------------

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val _state = MutableStateFlow<List<ReplacementRule>>(emptyList())
    val state: StateFlow<List<ReplacementRule>> = _state.asStateFlow()
    private val syncMutex = Mutex()

    fun cached(context: Context): List<ReplacementRule> {
        val prefs = prefs(context)
        if (!prefs.contains(KEY_CACHE)) seedCache(prefs)
        return rulesFromJson(prefs.getString(KEY_CACHE, null))
    }

    fun refresh(context: Context) {
        val next = cached(context)
        if (next.map { it.id to (it.correct to it.variants) } != _state.value.map { it.id to (it.correct to it.variants) }) {
            _state.value = next
        }
    }

    // -- writes ---------------------------------------------------------------

    fun createRule(context: Context, correct: String, variants: List<String>) {
        val rule = ReplacementRule("replacement:" + UUID.randomUUID(), correct.trim(), variants, now(), dirty = true)
        writeCache(context, cached(context) + rule, dirty = true)
        refresh(context); sync(context)
    }

    fun saveRule(context: Context, rule: ReplacementRule, correct: String, variants: List<String>) {
        val next = cached(context).map {
            if (it.id == rule.id) it.copy(correct = correct.trim(), variants = variants, updatedAt = now(), dirty = true) else it
        }
        writeCache(context, next, dirty = true)
        refresh(context); sync(context)
    }

    fun deleteRule(context: Context, id: String) {
        writeCache(context, cached(context).filterNot { it.id == id }, dirty = true)
        refresh(context); sync(context)
    }

    // -- sync: push dirty single doc, then pull -------------------------------

    fun sync(context: Context) {
        val appContext = context.applicationContext
        scope.launch {
            syncMutex.withLock {
                runCatching { syncOnce(appContext) }
                    .onSuccess { attempted ->
                        if (attempted) SyncHealth.recordSuccess(appContext, SyncHealth.REPLACEMENTS)
                    }
                    .onFailure {
                        Log.w(TAG, "replacements sync: ${it.message}")
                        SyncHealth.recordFailure(appContext, SyncHealth.REPLACEMENTS, it.message ?: it.toString())
                    }
            }
            refresh(appContext)
        }
    }

    /** Returns false when sync is not configured (nothing attempted). */
    private suspend fun syncOnce(context: Context): Boolean = withContext(Dispatchers.IO) {
        val store = SettingsStore(context)
        val settings = store.get()
        if (!store.couchConfigured(settings)) return@withContext false
        val couch = Couch(settings.couchUrl, settings.couchUser, settings.couchPassword)
        val db = settings.couchDb.ifBlank { DB }
        val prefs = prefs(context)
        runCatching { couch.ensureDb(db) }
        if (prefs.getBoolean(KEY_DIRTY, false)) {
            var tries = 0
            while (tries < MAX_RETRIES) {
                tries++
                try {
                    val existing = runCatching { couch.get(db, DOC_ID) }.getOrNull()
                    val doc = docFromRules(cached(context), prefs.getString(KEY_UPDATED, null) ?: now())
                    existing?.optString("_rev")?.takeIf { it.isNotBlank() }?.let { doc.put("_rev", it) }
                    couch.put(db, DOC_ID, doc)
                    prefs.edit().putBoolean(KEY_DIRTY, false).apply()
                    break
                } catch (e: RevConflict) { continue } catch (e: Exception) { Log.w(TAG, "replacements push: ${e.message}"); throw e }
            }
        }
        if (!prefs.getBoolean(KEY_DIRTY, false)) {
            // 404 (no doc yet) returns null and counts as a clean pull; a
            // network failure throws so sync health records it.
            val remote = couch.get(db, DOC_ID) ?: return@withContext true
            val remoteRules = rulesFromDoc(remote) ?: return@withContext true
            val remoteUpdated = remote.optString("updated_at")
            val localUpdated = prefs.getString(KEY_UPDATED, null) ?: ""
            if (remoteUpdated > localUpdated) {
                writeCache(context, remoteRules, dirty = false, updatedAt = remoteUpdated)
            }
        }
        true
    }

    // -- pure mapping helpers (unit-tested) -----------------------------------

    fun docFromRules(rules: List<ReplacementRule>, updatedAt: String): JSONObject = JSONObject()
        .put("rules", JSONArray().also { a -> rules.forEach { a.put(ruleToJson(it)) } })
        .put("updated_at", updatedAt)

    fun rulesFromDoc(doc: JSONObject?): List<ReplacementRule>? {
        if (doc == null || doc.optString("_id") != DOC_ID) return null
        if (doc.optBoolean("_deleted")) return null
        val arr = doc.optJSONArray("rules") ?: return emptyList()
        return rulesFromJsonArray(arr)
    }

    fun ruleToJson(r: ReplacementRule): JSONObject = JSONObject()
        .put("id", r.id).put("correct", r.correct)
        .put("variants", JSONArray(r.variants)).put("updated_at", r.updatedAt).put("dirty", r.dirty)

    internal fun rulesFromJson(json: String?): List<ReplacementRule> {
        if (json.isNullOrBlank()) return SEEDED
        return runCatching { rulesFromJsonArray(JSONArray(json)) }.getOrDefault(SEEDED)
    }

    private fun rulesFromJsonArray(arr: JSONArray): List<ReplacementRule> =
        (0 until arr.length()).mapNotNull { i ->
            val o = arr.getJSONObject(i)
            val variantsArr = o.optJSONArray("variants") ?: JSONArray()
            ReplacementRule(
                id = o.optString("id").ifBlank { "replacement:" + UUID.randomUUID() },
                correct = o.optString("correct"),
                variants = (0 until variantsArr.length()).map { variantsArr.optString(it) }.filter { it.isNotBlank() },
                updatedAt = o.optString("updated_at"),
                dirty = o.optBoolean("dirty"),
            )
        }.filter { it.correct.isNotBlank() }

    // -- cache ------------------------------------------------------------------

    private fun seedCache(prefs: SharedPreferences) {
        prefs.edit().putString(KEY_CACHE, JSONArray().also { a -> SEEDED.forEach { a.put(ruleToJson(it)) } }.toString())
            .putBoolean(KEY_DIRTY, true).putString(KEY_UPDATED, now()).apply()
    }

    private fun writeCache(context: Context, rules: List<ReplacementRule>, dirty: Boolean, updatedAt: String = now()) {
        prefs(context).edit()
            .putString(KEY_CACHE, JSONArray().also { a -> rules.forEach { a.put(ruleToJson(it)) } }.toString())
            .putBoolean(KEY_DIRTY, dirty).putString(KEY_UPDATED, updatedAt).apply()
    }

    private fun prefs(context: Context): SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun now(): String = Instant.now().toString()
}
