package com.connor.keyboarddictate

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GroqClientTest {
    @Test
    fun multipartCarriesModelLanguageAudioButNotAKey() {
        val body = GroqClient.multipart("whisper-large-v3-turbo", "audio-bytes".encodeToByteArray(), "dictate.m4a")
        val text = body.decodeToString()
        assertTrue(text.contains("name=\"model\""))
        assertTrue(text.contains("whisper-large-v3-turbo"))
        assertTrue(text.contains("name=\"language\"\r\n\r\nen\r\n"))
        assertTrue(text.contains("name=\"response_format\""))
        assertTrue(text.contains("filename=\"dictate.m4a\""))
        assertTrue(text.contains("audio-bytes"))
        assertFalse(text.contains("Bearer"))
        assertFalse(text.contains("api_key"))
    }

    @Test
    fun parseTranscriptReadsBackendJsonShape() {
        assertEquals("hello world", GroqClient.parseTranscript("{\"text\": \"hello world\"}"))
        assertEquals("plain text", GroqClient.parseTranscript("plain text"))
    }

    @Test
    fun backendEndpointDetection() {
        assertTrue(GroqClient.isBackendEndpoint(SettingsStore.DEFAULT_ENDPOINT))
        assertFalse(GroqClient.isBackendEndpoint(SettingsStore.LEGACY_GROQ_ENDPOINT))
    }

    @Test
    fun defaultEndpointIsTheBackend() {
        assertEquals(
            "https://dictation.example.com/transcribe",
            SettingsStore.DEFAULT_ENDPOINT,
        )
    }
}
