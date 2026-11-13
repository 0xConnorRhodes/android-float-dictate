package com.connor.keyboarddictate

/**
 * What happens to the dictated text when the target field rejects it.
 * Pure policy, kept out of the accessibility service so the contract can
 * be unit tested: a failure leaves the exact text insertion was attempted
 * with on the clipboard; a success never produces a clipboard copy.
 */
object InsertFallback {
    const val TOAST = "Couldn't insert text into this field; copied to clipboard"

    /**
     * Text to put on the clipboard, or null when the insertion succeeded
     * and the clipboard must be left alone.
     */
    fun clipboardText(inserted: Boolean, transcript: String): String? =
        if (inserted) null else transcript
}
