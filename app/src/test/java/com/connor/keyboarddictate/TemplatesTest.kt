package com.connor.keyboarddictate

import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TemplatesTest {
    private fun t(id: String, updatedAt: String, dirty: Boolean = false, prompt: String = "p") =
        Template(id = id, name = id, prompt = prompt, updatedAt = updatedAt, dirty = dirty)

    // -- merge ----------------------------------------------------------------

    @Test
    fun localDirtyEditBeatsRemote() {
        val local = listOf(t("a", "2026-01-02T00:00:00Z", dirty = true, prompt = "edited offline"))
        val remote = listOf(t("a", "2026-01-03T00:00:00Z", prompt = "server copy"))
        val merged = Templates.merge(local, remote)
        assertEquals("edited offline", merged.single { it.id == "a" }.prompt)
        assertTrue(merged.single { it.id == "a" }.dirty)
    }

    @Test
    fun newerRemoteWinsWhenLocalIsClean() {
        val local = listOf(t("a", "2026-01-01T00:00:00Z", prompt = "old"))
        val remote = listOf(t("a", "2026-01-02T00:00:00Z", prompt = "new"))
        val merged = Templates.merge(local, remote)
        assertEquals("new", merged.single { it.id == "a" }.prompt)
        assertFalse(merged.single { it.id == "a" }.dirty)
    }

    @Test
    fun olderRemoteDoesNotRewindLocal() {
        val local = listOf(t("a", "2026-01-05T00:00:00Z", prompt = "local newer"))
        val remote = listOf(t("a", "2026-01-02T00:00:00Z", prompt = "stale server"))
        assertEquals("local newer", Templates.merge(local, remote).single { it.id == "a" }.prompt)
    }

    @Test
    fun localOnlyEntriesSurviveSoSyncPushesThem() {
        val local = listOf(Templates.basicTemplate())
        val merged = Templates.merge(local, emptyList())
        assertEquals(listOf(Templates.BASIC_ID), merged.map { it.id })
    }

    @Test
    fun remoteOnlyEntriesAreAdded() {
        val merged = Templates.merge(emptyList(), listOf(t("template:x", "2026-01-01T00:00:00Z")))
        assertEquals(listOf("template:x"), merged.map { it.id })
    }

    // -- active selection -------------------------------------------------------

    @Test
    fun offStaysOff() {
        assertEquals(Templates.OFF_ID, Templates.resolveActive(Templates.OFF_ID, listOf(Templates.basicTemplate())))
    }

    @Test
    fun knownTemplateStaysSelected() {
        assertEquals("template:x", Templates.resolveActive("template:x", listOf(Templates.basicTemplate(), t("template:x", "u"))))
    }

    @Test
    fun deletedTemplateFallsBackToBasic() {
        assertEquals(Templates.BASIC_ID, Templates.resolveActive("template:gone", listOf(Templates.basicTemplate())))
        assertEquals(Templates.BASIC_ID, Templates.resolveActive("template:gone", emptyList()))
    }

    // -- basic seed ---------------------------------------------------------------

    @Test
    fun basicSeedIsDirtySoFirstSyncCreatesItRemotely() {
        val basic = Templates.basicTemplate()
        assertEquals(Templates.BASIC_ID, basic.id)
        assertEquals("Basic", basic.name)
        assertTrue(basic.dirty)
        assertTrue(basic.prompt.contains("filler words"))
        assertTrue(basic.prompt.contains("Never reword"))
    }

    // -- document mapping -----------------------------------------------------------

    @Test
    fun templateToDocAndBackKeepsFields() {
        val doc = org.json.JSONObject()
            .put("_id", "template:x")
            .put("_rev", "2-abc")
            .put("name", "Work")
            .put("prompt", "Fix it")
            .put("updated_at", "2026-01-01T00:00:00Z")
        val template = Templates.templateFromDoc(doc)!!
        assertEquals("template:x", template.id)
        assertEquals("2-abc", template.rev)
        assertEquals("Work", template.name)
        assertEquals("Fix it", template.prompt)
        assertFalse(template.dirty)
    }

    @Test
    fun settingsActiveIdReadsExplicitSelectionOnly() {
        assertEquals(
            "basic",
            Templates.settingsActiveId(org.json.JSONObject().put("active_template_id", "basic")),
        )
        assertEquals(
            Templates.OFF_ID,
            Templates.settingsActiveId(org.json.JSONObject().put("active_template_id", "off")),
        )
        // No key (or blank) means the selection is unset, not off.
        assertEquals(null, Templates.settingsActiveId(org.json.JSONObject()))
        assertEquals(
            null,
            Templates.settingsActiveId(org.json.JSONObject().put("active_template_id", "  ")),
        )
        assertEquals(null, Templates.settingsActiveId(null))
    }

    @Test
    fun settingsDocIsNotATemplate() {
        assertEquals(null, Templates.templateFromDoc(org.json.JSONObject().put("_id", "settings")))
    }

    @Test
    fun deletedTombstoneIsNotATemplate() {
        val tombstone = org.json.JSONObject()
            .put("_id", "template:x")
            .put("_rev", "3-def")
            .put("_deleted", true)
        assertEquals(null, Templates.templateFromDoc(tombstone))
    }

    @Test
    fun cacheJsonRoundTripKeepsDirtyFlag() {
        val json = Templates.templateToJson(t("a", "u", dirty = true)).toString()
        val arr = JSONArray().put(org.json.JSONObject(json))
        val back = Templates.templatesFromJson(arr.toString()).single()
        assertTrue(back.dirty)
        assertEquals("a", back.id)
    }
}
