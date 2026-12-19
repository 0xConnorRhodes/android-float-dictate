package com.connor.keyboarddictate

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * The settings bundle: parse (format, app-id rejection, scalar
 * coercion) and apply through the same store save the setup screen
 * uses (the password encrypted at rest, surviving a rebuild).
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35])
class SettingsImportTest {

    private val context: Context get() = ApplicationProvider.getApplicationContext()

    @Before
    fun clearPrefs() {
        context.getSharedPreferences("settings", Context.MODE_PRIVATE)
            .edit().clear().commit()
    }

    // A fixed offset cipher: round-trips without the Android Keystore,
    // and the stored form differs from any plaintext.
    private class ShiftCipher : SecretCipher {
        override fun encrypt(plain: String) =
            plain.map { it + 1 }.joinToString("")
        override fun decrypt(encoded: String) =
            encoded.map { it - 1 }.joinToString("")
    }

    private fun store() = SettingsStore(context, ShiftCipher())

    private fun bundle(fields: String, appId: String = SettingsImport.APP_ID) = """
        {"appId": "$appId", "formatVersion": 1, "fields": {$fields}}
    """.trimIndent()

    @Test
    fun parseValidBundle() {
        val parsed = SettingsImport.parse(
            bundle("\"Server URL\": \"https://db.example.com\", \"Username\": \"float-dictate\"")
        )
        assertEquals(SettingsImport.APP_ID, parsed.appId)
        assertEquals(1, parsed.formatVersion)
        assertEquals("https://db.example.com", parsed.fields["Server URL"])
        assertEquals("float-dictate", parsed.fields["Username"])
    }

    @Test
    fun wrongAppIsRejectedByName() {
        try {
            SettingsImport.parse(
                bundle("\"Server URL\": \"x\"", appId = "com.connor.notes")
            )
            fail("expected WrongAppException")
        } catch (e: WrongAppException) {
            assertEquals("com.connor.notes", e.bundleAppId)
            assertTrue(e.message!!.contains("com.connor.notes"))
        }
    }

    @Test
    fun malformedAndUnversionedFilesAreRefused() {
        for (text in listOf(
            "not json at all",
            "{\"fields\": {}}",
            "{\"appId\": \"${SettingsImport.APP_ID}\"}",
            "{\"appId\": \"${SettingsImport.APP_ID}\", \"formatVersion\": 2, \"fields\": {}}",
            "{\"appId\": \"${SettingsImport.APP_ID}\", \"formatVersion\": 1}",
            "{\"appId\": \"${SettingsImport.APP_ID}\", \"formatVersion\": 1, " +
                "\"fields\": {\"Password\": {\"nested\": true}}}",
        )) {
            try {
                SettingsImport.parse(text)
                fail("expected InvalidBundleException for: $text")
            } catch (expected: InvalidBundleException) {
                // one of the six malformed shapes above
            } catch (wrong: WrongAppException) {
                fail("wrong-app rejection must not fire for: $text")
            }
        }
    }

    @Test
    fun applyWritesTheSameStoreTheSetupScreenSaves() {
        val s = store()
        val parsed = SettingsImport.parse(
            bundle(
                "\"Transcription API key\": \"groq-key\"," +
                    "\"Transcription endpoint\": \"https://api.example.com/transcribe\"," +
                    "\"Server URL\": \"https://db.example.com\"," +
                    "\"Username\": \"float-dictate\"," +
                    "\"Password\": \"pw-123\"," +
                    "\"Database\": \"dictate-db\"," +
                    "\"futureField\": \"ignored\""
            )
        )
        val applied = SettingsImport.apply(parsed, s)
        assertEquals(
            listOf(
                "Transcription API key", "Transcription endpoint",
                "Server URL", "Username", "Password", "Database",
            ),
            applied,
        )
        val settings = s.get()
        assertEquals("groq-key", settings.apiKey)
        assertEquals("https://api.example.com/transcribe", settings.endpoint)
        assertEquals("https://db.example.com", settings.couchUrl)
        assertEquals("float-dictate", settings.couchUser)
        assertEquals("pw-123", settings.couchPassword)
        assertEquals("dictate-db", settings.couchDb)
        assertTrue(s.couchConfigured())
    }

    @Test
    fun importedPasswordSurvivesARebuild() {
        val parsed = SettingsImport.parse(bundle("\"Password\": \"pw-123\""))
        SettingsImport.apply(parsed, store())
        assertEquals("pw-123", store().get().couchPassword)
    }

    @Test
    fun fieldSectionsCoverEveryKnownField() {
        assertEquals(
            setOf(
                "Transcription API key", "Transcription endpoint",
                "Server URL", "Username", "Password", "Database",
            ),
            SettingsImport.FIELD_SECTIONS.keys,
        )
        assertEquals(
            setOf("Transcription", "Template sync"),
            SettingsImport.FIELD_SECTIONS.values.toSet(),
        )
    }
}
