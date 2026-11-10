package com.connor.keyboarddictate

import kotlin.math.max
import kotlin.math.min

/**
 * Pure text splicing for accessibility insertion. The focused field's current
 * text and selection are the source of truth; the transcript is inserted at
 * the caret, or replaces the highlighted range.
 */
object DictationText {
    fun insert(existing: String, selectionStart: Int, selectionEnd: Int, transcript: String): Result {
        val trimmed = transcript.trim()
        if (trimmed.isEmpty()) {
            val caret = selectionStart.coerceIn(0, existing.length)
            return Result(existing, caret)
        }
        val lo = min(selectionStart, selectionEnd).coerceIn(0, existing.length)
        val hi = max(selectionStart, selectionEnd).coerceIn(0, existing.length)
        val spaced = applySpacing(existing, lo, trimmed)
        val merged = existing.substring(0, lo) + spaced + existing.substring(hi)
        return Result(merged, lo + spaced.length)
    }

    private fun applySpacing(existing: String, caret: Int, transcript: String): String {
        if (caret <= 0) return transcript
        val prev = existing[caret - 1]
        val nextStartsWithWord = transcript.first().isLetterOrDigit()
        if (!prev.isWhitespace() && nextStartsWithWord) return " $transcript"
        return transcript
    }

    data class Result(val text: String, val caret: Int)
}
