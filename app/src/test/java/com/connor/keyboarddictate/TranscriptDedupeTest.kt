package com.connor.keyboarddictate

import org.junit.Assert.assertEquals
import org.junit.Test

class TranscriptDedupeTest {

    /** The live example from the doubled-output bug report. */
    private val dictation =
        "That's a good point. I'll message the seller to see if the base is hollow and " +
            "could be filled with something to weight it down. If not, I can look at other options."

    @Test
    fun doubledExampleCollapsesToASingleCopy() {
        val doubled = "$dictation $dictation Thank you."
        assertEquals("$dictation Thank you.", TranscriptDedupe.collapse(doubled))
    }

    @Test
    fun doubledOutputWithoutTailCollapsesToASingleCopy() {
        assertEquals(dictation, TranscriptDedupe.collapse("$dictation $dictation"))
    }

    @Test
    fun genuineTranscriptEndingInThankYouPassesThroughCompletelyUnchanged() {
        val real = "Great session today. I'll send the notes. Thank you."
        assertEquals(real, TranscriptDedupe.collapse(real))
        assertEquals("Thank you.", TranscriptDedupe.collapse("Thank you."))
    }

    @Test
    fun normalTranscriptPassesThroughUnchanged() {
        val normal = "The meeting starts at nine. Please move my noon call. I'll join from the road."
        assertEquals(normal, TranscriptDedupe.collapse(normal))
    }

    @Test
    fun legitimatelyRepeatedNonConsecutiveSentenceSurvives() {
        val text = "Please buy milk. Also grab eggs. Please buy milk."
        assertEquals(text, TranscriptDedupe.collapse(text))
    }

    @Test
    fun repeatedConsecutiveSentencesCollapseToASingleCopy() {
        assertEquals("Yes. I'll do it.", TranscriptDedupe.collapse("Yes. Yes. I'll do it."))
    }

    @Test
    fun nearDuplicateHalvesCollapseIgnoringCaseAndPunctuation() {
        assertEquals(
            "I'll call you tomorrow.",
            TranscriptDedupe.collapse("I'll call you tomorrow. I'll call you tomorrow!"),
        )
        assertEquals("Go home now.", TranscriptDedupe.collapse("Go home now. GO HOME NOW."))
    }

    @Test
    fun tripledOutputCollapsesToOneCopy() {
        val text = "Check the door. Check the window."
        assertEquals(text, TranscriptDedupe.collapse("$text $text $text"))
    }

    @Test
    fun blankAndSingleSentencePassThrough() {
        assertEquals("", TranscriptDedupe.collapse(""))
        assertEquals("Hello there.", TranscriptDedupe.collapse("Hello there."))
    }
}
