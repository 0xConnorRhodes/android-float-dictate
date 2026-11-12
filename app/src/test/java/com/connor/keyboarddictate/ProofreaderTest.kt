package com.connor.keyboarddictate

import java.net.InetAddress
import java.net.ServerSocket
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Proofread wrapper behavior: the cleaned text flows through on success, and
 * EVERY failure mode; HTTP error, timeout, empty content, finish_reason
 * "length", malformed body; falls back to the raw transcript. Real-HTTP
 * cases run against a hand-rolled ServerSocket (android.jar has no
 * com.sun.net.httpserver).
 */
class ProofreaderTest {
    private val prompt = "Clean this up. Return only the cleaned text."
    private val raw = "um, uh, good morning"

    /** One-shot HTTP server: captures the request, replies with [response]. */
    private fun withServer(response: String, capture: (String) -> Unit = {}): Pair<String, AutoCloseable> {
        val socket = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))
        val thread = Thread {
            runCatching {
                socket.accept().use { conn ->
                    val reader = conn.getInputStream().bufferedReader()
                    val seen = StringBuilder()
                    var contentLength = 0
                    while (true) {
                        val line = reader.readLine() ?: break
                        seen.append(line).append('\n')
                        if (line.isEmpty()) break
                        if (line.startsWith("Content-Length", ignoreCase = true)) {
                            contentLength = line.substringAfter(':').trim().toInt()
                        }
                    }
                    if (contentLength > 0) {
                        val chars = CharArray(contentLength)
                        var read = 0
                        while (read < contentLength) read += reader.read(chars, read, contentLength - read)
                        seen.append(String(chars))
                    }
                    capture(seen.toString())
                    conn.getOutputStream().write(response.encodeToByteArray())
                    conn.getOutputStream().flush()
                }
            }
        }
        thread.start()
        return "http://127.0.0.1:${socket.localPort}/v1/chat/completions" to AutoCloseable {
            socket.close()
            thread.join(5000)
        }
    }

    private fun ok(body: String): String {
        val bytes = body.encodeToByteArray()
        return "HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: ${bytes.size}\r\nConnection: close\r\n\r\n$body"
    }

    private fun choiceJson(content: String, finishReason: String = "stop"): String =
        """{"choices":[{"message":{"role":"assistant","content":"${content.replace("\"", "\\\"")}"},"finish_reason":"$finishReason"}]}"""

    // -- fallback rules (fake transport) --------------------------------------

    @Test
    fun returnsCleanedTextOnSuccess() {
        val out = Proofreader.clean(raw, prompt, "m", "http://x", "k") { choiceJson("Good morning.") }
        assertEquals("Good morning.", out)
    }

    @Test
    fun trimsSurroundingWhitespaceFromTheAnswer() {
        val out = Proofreader.clean(raw, prompt, "m", "http://x", "k") { choiceJson("  Cleaned.  ") }
        assertEquals("Cleaned.", out)
    }

    @Test
    fun emptyContentKeepsRaw() {
        val out = Proofreader.clean(raw, prompt, "m", "http://x", "k") { ok(choiceJson("")) }
        assertEquals(raw, out)
    }

    @Test
    fun finishReasonLengthKeepsRaw() {
        val out = Proofreader.clean(raw, prompt, "m", "http://x", "k") { ok(choiceJson("partial ans", "length")) }
        assertEquals(raw, out)
    }

    @Test
    fun malformedBodyKeepsRaw() {
        val out = Proofreader.clean(raw, prompt, "m", "http://x", "k") { ok("not json at all") }
        assertEquals(raw, out)
    }

    @Test
    fun thrownTransportErrorKeepsRaw() {
        val out = Proofreader.clean(raw, prompt, "m", "http://x", "k") {
            throw GroqClient.Failure(0, "Read timed out")
        }
        assertEquals(raw, out)
    }

    @Test
    fun offOrBlankPromptOrKeyMakesNoCall() {
        var calls = 0
        val chat: (ByteArray) -> String = { calls++; "" }
        assertEquals(raw, Proofreader.clean(raw, null, "m", "http://x", "k", chat))
        assertEquals(raw, Proofreader.clean(raw, "  ", "m", "http://x", "k", chat))
        assertEquals("", Proofreader.clean("", prompt, "m", "http://x", "k", chat))
        assertEquals(raw, Proofreader.clean(raw, prompt, "m", "http://x", "  ", chat))
        assertEquals(0, calls)
    }

    // -- real HTTP through GroqClient.chat -------------------------------------

    @Test
    fun realRequestCarriesModelAndPromptButNeverTheKey() {
        var seen = ""
        val (endpoint, server) = withServer(ok(choiceJson("Good morning."))) { seen = it }
        server.use {
            assertEquals("Good morning.", Proofreader.clean(raw, prompt, "openai/gpt-oss-20b", endpoint, "sk-secret"))
            assertTrue(seen.startsWith("POST /v1/chat/completions"))
            assertTrue(seen.contains("Authorization: Bearer sk-secret"))
            val body = seen.substringAfter("\n\n")
            assertTrue(body.contains("\"model\":\"openai/gpt-oss-20b\""))
            assertTrue(body.contains("\"role\":\"system\""))
            assertTrue(body.contains("\"role\":\"user\""))
            assertTrue(body.contains("\"temperature\":0"))
            assertTrue(body.contains("\"reasoning_effort\":\"low\""))
            assertTrue(body.contains("\"include_reasoning\":false"))
            assertTrue(body.contains("\"max_completion_tokens\":"))
            assertFalse(body.contains("sk-secret"))
            assertFalse(body.contains("Bearer"))
        }
    }

    @Test
    fun httpErrorKeepsRaw() {
        val (endpoint, server) = withServer(
            "HTTP/1.1 500 Internal Server Error\r\nContent-Length: 0\r\nConnection: close\r\n\r\n",
        )
        server.use {
            assertEquals(raw, Proofreader.clean(raw, prompt, "m", endpoint, "k"))
        }
    }

    @Test
    fun unreachableEndpointKeepsRaw() {
        // Port 1 on localhost: connection refused immediately.
        assertEquals(raw, Proofreader.clean(raw, prompt, "m", "http://127.0.0.1:1/v1/chat/completions", "k"))
    }

    // -- pure helpers ------------------------------------------------------------

    @Test
    fun completionBudgetScalesWithTranscriptAndFloors() {
        assertEquals(1024, GroqClient.completionBudget("short"))
        assertTrue(GroqClient.completionBudget("x".repeat(10_000)) > GroqClient.completionBudget("x".repeat(1_000)))
        assertTrue(GroqClient.completionBudget("x".repeat(200_000)) <= 16_384)
    }

    @Test
    fun parseChatExtractsContentAndFinishReason() {
        val parsed = GroqClient.parseChat(choiceJson("hi"))
        assertEquals("hi", parsed?.content)
        assertEquals("stop", parsed?.finishReason)
        assertEquals(null, GroqClient.parseChat("{\"choices\":[]}"))
        assertEquals(null, GroqClient.parseChat("garbage"))
    }

    @Test
    fun chatBodyCarriesModelAndMessagesButNotAKey() {
        val body = GroqClient.chatBody("openai/gpt-oss-20b", "system prompt", "user text", 2048)
            .decodeToString()
        assertTrue(body.contains("\"model\":\"openai/gpt-oss-20b\""))
        assertTrue(body.contains("\"system prompt\""))
        assertTrue(body.contains("\"user text\""))
        assertTrue(body.contains("\"max_completion_tokens\":2048"))
        assertFalse(body.contains("Bearer"))
        assertFalse(body.contains("api_key"))
    }
}
