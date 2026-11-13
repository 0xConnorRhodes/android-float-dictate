package com.connor.keyboarddictate

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

class InsertFallbackTest {
    @Test
    fun failureReturnsTheExactTextInsertionWasAttemptedWith() {
        val attempted = "Good morning."
        assertSame(attempted, InsertFallback.clipboardText(inserted = false, transcript = attempted))
    }

    @Test
    fun failureKeepsSurroundingWhitespaceInsteadOfTrimming() {
        val attempted = "\n good afternoon, team \n"
        assertEquals(attempted, InsertFallback.clipboardText(inserted = false, transcript = attempted))
    }

    @Test
    fun successNeverProducesAClipboardCopy() {
        assertNull(InsertFallback.clipboardText(inserted = true, transcript = "Good morning."))
    }
}
