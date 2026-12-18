package com.connor.keyboarddictate

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/**
 * Minimal CouchDB REST client for the user-configured sync server
 * (entered in settings). Used by [Templates] for the proofreading
 * template library and the active-template selection, and by
 * [WordReplacements] for the replacement rules.
 *
 * Auth is HTTP Basic with the credentials from settings. All calls
 * are suspend and run on Dispatchers.IO. Written in this app's
 * HttpURLConnection style (see GroqClient), so no new HTTP dependency.
 */
class Couch(
    url: String,
    private val user: String,
    private val password: String,
) {
    private val base = url.trimEnd('/')

    class Failure(val status: Int, message: String) : Exception(message)

    /** Mango `_find`. Returns the matching docs (full bodies). */
    suspend fun find(db: String, selector: JSONObject, limit: Int = 1000): List<JSONObject> =
        withContext(Dispatchers.IO) {
            val body = JSONObject().put("selector", selector).put("limit", limit).toString()
            val conn = request("POST", "$base/${enc(db)}/_find", hasBody = true)
            try {
                conn.outputStream.use { it.write(body.encodeToByteArray()) }
                JSONObject(readBody(conn)).getJSONArray("docs").toDocs()
            } finally {
                conn.disconnect()
            }
        }

    /** All non-design docs via `_all_docs?include_docs=true`. */
    suspend fun allDocs(db: String, limit: Int = 10000): List<JSONObject> =
        withContext(Dispatchers.IO) {
            val conn = request("GET", "$base/${enc(db)}/_all_docs?include_docs=true&limit=$limit")
            try {
                val rows = JSONObject(readBody(conn)).getJSONArray("rows")
                (0 until rows.length()).mapNotNull { i ->
                    val row = rows.getJSONObject(i)
                    if (row.isNull("doc")) null else row.getJSONObject("doc")
                }.filterNot { it.optString("_id").startsWith("_design") }
            } finally {
                conn.disconnect()
            }
        }

    /** Create [db] if it doesn't exist. Tolerates 412 (already exists). */
    suspend fun ensureDb(db: String): Unit = withContext(Dispatchers.IO) {
        val conn = request("PUT", "$base/${enc(db)}", hasBody = true)
        try {
            conn.outputStream.use { it.write(ByteArray(0)) }
            val status = conn.responseCode
            // 201 created, 202 accepted, 412 already exists
            if (status !in 200..299 && status != 412) {
                throw Failure(status, "couch ensureDb $db: HTTP $status ${errorOf(conn)}")
            }
        } finally {
            conn.disconnect()
        }
    }

    /** GET a doc by id. Returns null on 404. */
    suspend fun get(db: String, id: String): JSONObject? = withContext(Dispatchers.IO) {
        val conn = request("GET", "$base/${enc(db)}/${enc(id)}")
        try {
            if (conn.responseCode == 404) return@withContext null
            JSONObject(readBody(conn))
        } finally {
            conn.disconnect()
        }
    }

    /**
     * GET a database's info (db_name, doc_count). The test-connection
     * probe: one authed round trip that validates the URL, the credentials,
     * and the database name together. Failure carries the HTTP status and
     * CouchDB's own error string, shown verbatim in settings.
     */
    suspend fun dbInfo(db: String): JSONObject = withContext(Dispatchers.IO) {
        val conn = request("GET", "$base/${enc(db)}")
        try {
            val status = conn.responseCode
            if (status !in 200..299) {
                throw Failure(status, "GET /$db: HTTP $status ${errorOf(conn)}")
            }
            JSONObject(readBody(conn))
        } finally {
            conn.disconnect()
        }
    }

    /**
     * PUT a full document to `db/id`. Include `_rev` in [doc] for an update;
     * omit it to create with this fixed id. Returns the new rev.
     */
    suspend fun put(db: String, id: String, doc: JSONObject): String =
        withContext(Dispatchers.IO) {
            val conn = request("PUT", "$base/${enc(db)}/${enc(id)}", hasBody = true)
            try {
                conn.outputStream.use { it.write(doc.toString().encodeToByteArray()) }
                val status = conn.responseCode
                if (status == 409) throw RevConflict(id)
                JSONObject(readBody(conn)).getString("rev")
            } finally {
                conn.disconnect()
            }
        }

    /** Delete by id + rev. Returns true on success, false when already gone (404). */
    suspend fun delete(db: String, id: String, rev: String): Boolean =
        withContext(Dispatchers.IO) {
            val conn = request("DELETE", "$base/${enc(db)}/${enc(id)}?rev=${enc(rev)}")
            try {
                val status = conn.responseCode
                when {
                    status in 200..299 -> true
                    status == 404 -> false
                    else -> throw Failure(status, "couch delete $id: HTTP $status ${errorOf(conn)}")
                }
            } finally {
                conn.disconnect()
            }
        }

    // -- internals ---------------------------------------------------------

    private fun request(method: String, url: String, hasBody: Boolean = false): HttpURLConnection =
        (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = method
            if (hasBody) doOutput = true
            connectTimeout = 15_000
            readTimeout = 30_000
            // Same signature GroqClient sends; some proxies reject the bare Java client.
            setRequestProperty("User-Agent", "KeyboardDictate/1 (Android)")
            setRequestProperty("Authorization", basic())
            setRequestProperty("Accept", "application/json")
            if (hasBody) setRequestProperty("Content-Type", "application/json")
        }

    private fun basic(): String =
        "Basic " + android.util.Base64.encodeToString("$user:$password".encodeToByteArray(), android.util.Base64.NO_WRAP)

    private fun readBody(conn: HttpURLConnection): String {
        val status = conn.responseCode
        val text = (if (status in 200..299) conn.inputStream else conn.errorStream)
            ?.use { it.readBytes().decodeToString() }
            .orEmpty()
            .trim()
        if (status !in 200..299) throw Failure(status, "couch ${conn.url.path}: HTTP $status ${text.take(200)}")
        return text
    }

    private fun errorOf(conn: HttpURLConnection): String = runCatching {
        conn.errorStream?.use { it.readBytes().decodeToString() }?.take(200)
    }.getOrNull().orEmpty()

    private fun JSONArray.toDocs(): List<JSONObject> =
        (0 until length()).map { getJSONObject(it) }

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")
}

/** Thrown when a PUT loses the rev race (409). Callers re-GET and retry. */
class RevConflict(val id: String) : Exception("CouchDB 409 conflict for $id")
