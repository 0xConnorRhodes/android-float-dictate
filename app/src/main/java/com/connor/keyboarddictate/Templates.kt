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

/**
 * One proofreading template: a name plus the system prompt sent with every
 * proofread call. Stored in the user's CouchDB sync database (one doc per
 * template) so the library survives reinstalls and syncs across phones, with
 * a local cache so dictation works when the server is unreachable.
 */
data class Template(
    val id: String,
    val name: String,
    val prompt: String,
    val updatedAt: String,
    /** CouchDB _rev; null until this doc has been seen on the server. */
    val rev: String? = null,
    /** Local change not yet pushed to CouchDB. */
    val dirty: Boolean = false,
)

/**
 * The template library and the active selection, synced to CouchDB.
 *
 * Local-first: every read comes from the on-device cache (SharedPreferences
 * file "templates"), writes land in the cache immediately and are pushed
 * best-effort. [sync] pushes dirty templates, pending deletes, and the active
 * selection, then pulls the server's library, merging by `updated_at` and
 * never rewinding a local dirty edit. The Basic template is seeded (locally
 * and remotely) whenever the store is empty, so fallbacks are well-defined.
 */
object Templates {
    const val OFF_ID = "off"
    const val BASIC_ID = "basic"
    const val SETTINGS_DOC_ID = "settings"
    /** Database used when the sync settings do not name one. */
    const val DEFAULT_DB = "float-dictate-templates"
    private const val TAG = "KeyboardDictate"
    private const val MAX_RETRIES = 3

    /**
     * Factory Basic prompt. Scope: cleanup only; fillers, false starts,
     * stutters, punctuation, capitalization, light grammar. No rewording,
     * paraphrasing, tone, or content changes. Restored by the editor's
     * restore-to-factory action.
     */
    const val BASIC_PROMPT =
        "You clean up dictated transcripts. Remove filler words (um, uh, er, ah) " +
            "and false starts. Trim repeated words and phrases left by stutters and " +
            "restarts. Fix punctuation and capitalization, and correct light grammar " +
            "mistakes such as subject-verb agreement and verb tense. Keep the " +
            "speaker's own wording everywhere else. Never reword, paraphrase, " +
            "shorten, expand, change the tone, add information, or remove content. " +
            "If a passage is already clean, return it unchanged. Return only the " +
            "cleaned text, with no commentary, quotes, or labels."

    data class State(val templates: List<Template>, val activeId: String)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val _state = MutableStateFlow(State(emptyList(), BASIC_ID))
    val state: StateFlow<State> = _state.asStateFlow()

    // -- reads (cache only, never the network) ------------------------------

    fun cached(context: Context): List<Template> {
        val prefs = prefs(context)
        if (!prefs.contains(KEY_CACHE)) seed(prefs)
        return templatesFromJson(prefs.getString(KEY_CACHE, null))
    }

    /** Active template id, corrected to a real template when the stored one is gone. */
    /** active_template_id from a settings doc, or null when the selection is
     *  unset (doc absent, key missing, or blank). Visible for tests. */
    internal fun settingsActiveId(doc: JSONObject?): String? =
        doc?.takeIf { it.has("active_template_id") }
            ?.optString("active_template_id")
            ?.ifBlank { null }

    /** Active template id. Nothing stored (fresh install, empty store) means
     *  proofreading defaults to Basic; only an explicit Off is stored as
     *  "off" and persists. */
    fun activeId(context: Context): String =
        resolveActive(prefs(context).getString(KEY_ACTIVE, null) ?: BASIC_ID, cached(context))

    /** System prompt of the active template, or null (Off, or blank prompt) = no proofread. */
    fun activePrompt(context: Context): String? {
        val id = activeId(context)
        if (id == OFF_ID) return null
        return cached(context).firstOrNull { it.id == id }?.prompt?.trim()?.ifEmpty { null }
    }

    fun refresh(context: Context) {
        val next = State(cached(context), activeId(context))
        val prev = _state.value
        // Publish only when something the UI renders changed. Sync completion
        // flips internal bookkeeping (revs, dirty flags) minutes-of-network
        // after a mutation; republishing identical content recomposes and
        // invalidates the a11y tree, which starves uiautomator dumps of idle
        // windows (seen live in the template-editor e2e).
        val same = next.activeId == prev.activeId &&
            next.templates.map { "${it.id}\n${it.name}\n${it.prompt}" } ==
                prev.templates.map { "${it.id}\n${it.name}\n${it.prompt}" }
        if (!same) _state.value = next
    }

    // -- writes (cache first, push best-effort) ------------------------------

    fun setActive(context: Context, id: String) {
        val prefs = prefs(context)
        prefs.edit().putString(KEY_ACTIVE, resolveActive(id, cached(context)))
            .putBoolean(KEY_ACTIVE_DIRTY, true)
            .apply()
        refresh(context)
        sync(context)
    }

    /** Create or update. Persists locally, then pushes. */
    fun saveTemplate(context: Context, template: Template) {
        upsert(context, template, id = template.id)
    }

    /** New template with a fresh id. */
    fun createTemplate(context: Context, name: String, prompt: String) {
        upsert(context, Template("", name, prompt, now()), id = "template:" + UUID.randomUUID())
    }

    fun duplicate(context: Context, sourceId: String) {
        val source = cached(context).firstOrNull { it.id == sourceId } ?: return
        upsert(context, source.copy(name = source.name + " copy"), id = "template:" + UUID.randomUUID())
    }

    private fun upsert(context: Context, template: Template, id: String) {
        // Carry the latest known rev: the caller's snapshot may predate this
        // device's own push of the create (a rename dialog opened before the
        // create-sync wrote the rev back). Without it, the update PUT hits a
        // 409 with rev==null and the conflict path would adopt the stale
        // remote body over the user's edit.
        val knownRev = cached(context).firstOrNull { it.id == id }?.rev
        val stamped = template.copy(id = id, updatedAt = now(), dirty = true, rev = template.rev ?: knownRev)
        val existing = cached(context)
        val next = if (existing.any { it.id == id }) {
            existing.map { if (it.id == id) stamped else it }
        } else {
            existing + stamped
        }
        writeCache(context, next)
        refresh(context)
        sync(context)
    }

    /** Deletes locally and queues a remote delete. Basic cannot be deleted. */
    fun deleteTemplate(context: Context, id: String) {
        if (id == BASIC_ID) return
        val prefs = prefs(context)
        val template = cached(context).firstOrNull { it.id == id } ?: return
        writeCache(context, cached(context).filterNot { it.id == id })
        if (template.rev != null) {
            val pending = JSONArray(prefs.getString(KEY_DELETES, null) ?: "[]")
            pending.put(JSONObject().put("id", id).put("rev", template.rev))
            prefs.edit().putString(KEY_DELETES, pending.toString()).apply()
        }
        if (activeId(context) == id) setActive(context, BASIC_ID)
        refresh(context)
        sync(context)
    }

    /** Puts Basic's prompt back to the factory copy baked into the app. */
    fun restoreBasic(context: Context) {
        val basic = cached(context).firstOrNull { it.id == BASIC_ID } ?: return
        saveTemplate(context, basic.copy(name = BASIC_NAME, prompt = BASIC_PROMPT))
    }

    // -- sync -----------------------------------------------------------------

    /**
     * Push dirty state, then pull. Fire-and-forget; every failure is logged
     * and leaves the local cache authoritative. Syncs are serialized: each
     * mutation kicks one, and two overlapping syncs (slow pulls over the
     * emulator NAT) used to interleave pushes and publish stale merges that
     * reverted a rename to an earlier pushed name.
     */
    fun sync(context: Context) {
        val appContext = context.applicationContext
        scope.launch {
            syncMutex.withLock {
                runCatching { syncOnce(appContext) }
                    .onSuccess { attempted ->
                        if (attempted) SyncHealth.recordSuccess(appContext, SyncHealth.TEMPLATES)
                    }
                    .onFailure {
                        Log.w(TAG, "template sync: ${it.message}")
                        SyncHealth.recordFailure(appContext, SyncHealth.TEMPLATES, it.message ?: it.toString())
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
        val db = settings.couchDb.ifBlank { DEFAULT_DB }
        val prefs = prefs(context)
        runCatching { couch.ensureDb(db) }
            .onFailure { Log.w(TAG, "template sync: ensureDb ${it.message}") }

        pushDeletes(prefs, couch, db)
        pushDirty(context, prefs, couch, db)
        pushActive(context, prefs, couch, db)

        // Pull. A remote template replaces the local copy only when the local
        // copy is not dirty and the remote is strictly newer (own pushes are
        // already in the cache, so they never read as "newer remote state").
        // A pull failure throws: pushes above stay done, and sync health
        // records the failure instead of reporting a clean run.
        val remote = couch.allDocs(db)
        val remoteTemplates = remote.filterNot { it.optString("_id") == SETTINGS_DOC_ID }
            .mapNotNull { templateFromDoc(it) }
        val merged = merge(cached(context), remoteTemplates)
        writeCache(context, merged)

        // Adopt the synced selection unless a local change is still pending.
        // A settings doc without active_template_id (or no doc at all) means
        // the selection is unset: leave the local default (Basic) in place.
        if (!prefs.getBoolean(KEY_ACTIVE_DIRTY, false)) {
            val settingsDoc = remote.firstOrNull { it.optString("_id") == SETTINGS_DOC_ID }
            val remoteActive = settingsActiveId(settingsDoc)
            if (remoteActive != null) {
                val local = prefs.getString(KEY_ACTIVE, null) ?: BASIC_ID
                if (remoteActive != local) {
                    prefs.edit().putString(KEY_ACTIVE, remoteActive).apply()
                }
            }
        }
        val active = prefs.getString(KEY_ACTIVE, null) ?: BASIC_ID
        val resolved = resolveActive(active, merged)
        if (resolved != active) {
            // The synced selection pointed at a deleted template: fall back to
            // Basic locally and correct the settings doc on the server.
            prefs.edit().putString(KEY_ACTIVE, resolved).putBoolean(KEY_ACTIVE_DIRTY, true).apply()
            pushActive(context, prefs, couch, db)
            prefs.edit().putBoolean(KEY_ACTIVE_DIRTY, false).apply()
        }
        true
    }

    private suspend fun pushDirty(context: Context, prefs: SharedPreferences, couch: Couch, db: String) {
        val dirty = cached(context).filter { it.dirty }
        if (dirty.isEmpty()) return
        val pushed = mutableListOf<Template>()
        for (template in dirty) {
            var current = template
            var tries = 0
            while (tries < MAX_RETRIES) {
                tries++
                val doc = JSONObject()
                    .put("name", current.name)
                    .put("prompt", current.prompt)
                    .put("updated_at", current.updatedAt)
                current.rev?.let { doc.put("_rev", it) }
                try {
                    val rev = couch.put(db, current.id, doc)
                    pushed += current.copy(rev = rev, dirty = false)
                    break
                } catch (e: RevConflict) {
                    // 409: re-read, re-apply, retry. A template this device has
                    // never seen on the server (rev == null) is a seed of a doc
                    // someone else already has; adopt theirs instead.
                    val remote = runCatching { couch.get(db, current.id) }.getOrNull()
                    if (remote == null) break
                    if (current.rev == null) {
                        templateFromDoc(remote)?.let { pushed += it }
                        break
                    }
                    current = current.copy(rev = remote.optString("_rev"))
                } catch (e: Exception) {
                    Log.w(TAG, "template sync: push ${current.id}: ${e.message}")
                    break
                }
            }
        }
        if (pushed.isNotEmpty()) {
            val templates = cached(context).map { local -> pushed.firstOrNull { it.id == local.id } ?: local }
            writeCache(context, templates)
        }
    }

    private suspend fun pushDeletes(prefs: SharedPreferences, couch: Couch, db: String) {
        val pending = JSONArray(prefs.getString(KEY_DELETES, null) ?: "[]")
        if (pending.length() == 0) return
        val remaining = JSONArray()
        for (i in 0 until pending.length()) {
            val entry = pending.getJSONObject(i)
            val id = entry.optString("id")
            val rev = entry.optString("rev")
            try {
                couch.delete(db, id, rev)
            } catch (e: RevConflict) {
                // Edited elsewhere since: delete at its newest rev, once.
                try {
                    val doc = couch.get(db, id)
                    if (doc == null) continue
                    couch.delete(db, id, doc.optString("_rev"))
                } catch (e2: Exception) {
                    Log.w(TAG, "template sync: delete $id: ${e2.message}")
                    remaining.put(entry)
                }
            } catch (e: Exception) {
                Log.w(TAG, "template sync: delete $id: ${e.message}")
                remaining.put(entry)
            }
        }
        prefs.edit().putString(KEY_DELETES, remaining.toString()).apply()
    }

    private suspend fun pushActive(context: Context, prefs: SharedPreferences, couch: Couch, db: String) {
        if (!prefs.getBoolean(KEY_ACTIVE_DIRTY, false)) return
        val active = prefs.getString(KEY_ACTIVE, null) ?: BASIC_ID
        var tries = 0
        while (tries < MAX_RETRIES) {
            tries++
            try {
                val existing = couch.get(db, SETTINGS_DOC_ID)
                val doc = existing ?: JSONObject().put("_id", SETTINGS_DOC_ID)
                doc.put("active_template_id", active).put("updated_at", now())
                couch.put(db, SETTINGS_DOC_ID, doc)
                prefs.edit().putBoolean(KEY_ACTIVE_DIRTY, false).apply()
                return
            } catch (e: RevConflict) {
                continue // re-read happens at the top of the loop
            } catch (e: Exception) {
                Log.w(TAG, "template sync: push active: ${e.message}")
                return
            }
        }
    }

    // -- pure logic (unit-tested) ---------------------------------------------

    /**
     * Merge a pulled remote library into the local cache. Local dirty edits
     * always win; otherwise the strictly newer side wins; local-only entries
     * (including the seeded Basic) stay so sync pushes them.
     */
    fun merge(local: List<Template>, remote: List<Template>): List<Template> {
        val merged = mutableListOf<Template>()
        for (r in remote) {
            val l = local.firstOrNull { it.id == r.id }
            when {
                l == null -> merged += r
                l.dirty -> merged += l
                r.updatedAt > l.updatedAt -> merged += r
                else -> merged += l
            }
        }
        for (l in local) {
            if (merged.none { it.id == l.id }) merged += l
        }
        return merged
    }

    /** "off" and known ids pass through; anything else falls back to Basic. */
    fun resolveActive(activeId: String, templates: List<Template>): String {
        if (activeId == OFF_ID) return OFF_ID
        return if (templates.any { it.id == activeId }) activeId else BASIC_ID
    }

    /** The factory Basic template, marked dirty so the first sync seeds the server. */
    fun basicTemplate(): Template = Template(BASIC_ID, BASIC_NAME, BASIC_PROMPT, now(), dirty = true)

    fun templateFromDoc(doc: JSONObject): Template? {
        val id = doc.optString("_id")
        if (id.isEmpty() || id == SETTINGS_DOC_ID || id == WordReplacements.DOC_ID) return null
        if (doc.optBoolean("_deleted")) return null // CouchDB tombstone
        return Template(
            id = id,
            name = doc.optString("name"),
            prompt = doc.optString("prompt"),
            updatedAt = doc.optString("updated_at"),
            rev = doc.optString("_rev").takeIf { it.isNotBlank() },
        )
    }

    // -- cache storage ----------------------------------------------------------

    private fun seed(prefs: SharedPreferences) {
        prefs.edit()
            .putString(KEY_CACHE, JSONArray().put(templateToJson(basicTemplate())).toString())
            .putString(KEY_ACTIVE, prefs.getString(KEY_ACTIVE, null) ?: BASIC_ID)
            .putString(KEY_DELETES, "[]")
            .apply()
    }

    private fun writeCache(context: Context, templates: List<Template>) {
        prefs(context).edit()
            .putString(KEY_CACHE, JSONArray().also { a -> templates.forEach { a.put(templateToJson(it)) } }.toString())
            .apply()
    }

    internal fun templatesFromJson(json: String?): List<Template> {
        if (json.isNullOrBlank()) return listOf(basicTemplate())
        return runCatching {
            val arr = JSONArray(json)
            (0 until arr.length()).mapNotNull { i ->
                val o = arr.getJSONObject(i)
                Template(
                    id = o.optString("id"),
                    name = o.optString("name"),
                    prompt = o.optString("prompt"),
                    updatedAt = o.optString("updated_at"),
                    rev = o.optString("rev").takeIf { it.isNotBlank() },
                    dirty = o.optBoolean("dirty"),
                )
            }.filter { it.id.isNotBlank() }
        }.getOrDefault(listOf(basicTemplate()))
    }

    fun templateToJson(t: Template): JSONObject = JSONObject()
        .put("id", t.id)
        .put("name", t.name)
        .put("prompt", t.prompt)
        .put("updated_at", t.updatedAt)
        .put("rev", t.rev.orEmpty())
        .put("dirty", t.dirty)

    private fun prefs(context: Context): SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun now(): String = Instant.now().toString()

    const val BASIC_NAME = "Basic"
    private const val PREFS = "templates"
    private const val KEY_CACHE = "cache_json"
    private const val KEY_ACTIVE = "active_id"
    private const val KEY_ACTIVE_DIRTY = "active_dirty"
    private const val KEY_DELETES = "pending_deletes"
    private val syncMutex = Mutex()
}
