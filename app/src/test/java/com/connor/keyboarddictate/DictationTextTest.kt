package com.connor.keyboarddictate

import org.junit.Assert.assertEquals
import org.junit.Test

class DictationTextTest {
    @Test
    fun appendsAtEndWithASpace() {
        val result = DictationText.insert("Hello", 5, 5, "there")
        assertEquals("Hello there", result.text)
        assertEquals(11, result.caret)
    }

    @Test
    fun replacesASelection() {
        val result = DictationText.insert("cats and dogs", 5, 8, "or")
        assertEquals("cats or dogs", result.text)
        assertEquals(7, result.caret)
    }

    @Test
    fun doesNotAddASpaceAtTheStartOrAfterWhitespace() {
        assertEquals("Hello", DictationText.insert("", 0, 0, "  Hello ").text)
        assertEquals("Hello there", DictationText.insert("Hello ", 6, 6, "there").text)
    }

    @Test
    fun emptyTranscriptLeavesTheFieldAlone() {
        val result = DictationText.insert("Hello", 2, 2, "   ")
        assertEquals("Hello", result.text)
        assertEquals(2, result.caret)
    }
}
