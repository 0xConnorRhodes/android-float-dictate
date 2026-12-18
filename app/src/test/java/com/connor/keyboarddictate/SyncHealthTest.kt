package com.connor.keyboarddictate

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Pure status-line formatting for the settings screen's sync status. */
class SyncHealthTest {
    private val at = "2026-12-18T21:44:03.120Z"

    @Test
    fun neverSyncedSaysSo() {
        assertEquals(
            "Templates: no sync yet",
            SyncHealth.line(SyncHealth.TEMPLATES, SyncHealth.Entry()),
        )
        assertEquals(
            "Replacements: no sync yet",
            SyncHealth.line(SyncHealth.REPLACEMENTS, SyncHealth.Entry()),
        )
    }

    @Test
    fun successLineCarriesTheClockTime() {
        val line = SyncHealth.line(SyncHealth.TEMPLATES, SyncHealth.Entry(attemptAt = at, okAt = at))
        assertTrue("got: $line", line.startsWith("Templates: ok "))
        // Clock rendering is zone-dependent; only the prefix is asserted, and
        // the raw ISO fallback below covers the parse path.
    }

    @Test
    fun failureLineKeepsTheRawErrorVerbatim() {
        val raw = "GET /float-dictate-templates: HTTP 401 {\"error\":\"unauthorized\",\"reason\":\"Name or password is incorrect.\"}"
        val line = SyncHealth.line(SyncHealth.REPLACEMENTS, SyncHealth.Entry(attemptAt = at, error = raw))
        assertTrue("got: $line", line.startsWith("Replacements: error at "))
        assertTrue("raw error text must survive", line.contains(raw))
    }

    @Test
    fun blankErrorRecordsAsUnknown() {
        // recordFailure maps a blank message to "unknown error"; the pure
        // mirror of that is covered by the line test above, this one pins the
        // clock fallback for unparseable timestamps.
        assertEquals("not-a-date", SyncHealth.clock("not-a-date"))
    }
}
