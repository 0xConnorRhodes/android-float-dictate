package com.connor.keyboarddictate

/**
 * Deterministic collapse of Whisper's doubled-output failure mode: the model
 * sometimes returns the whole dictation twice in one transcript (the live
 * example ended "...other options. That's a good point. ...other options.").
 *
 * Two passes over the sentence list:
 *  1. Runs of identical consecutive sentences collapse to one copy.
 *  2. Whole-output doubling collapses: if the sentence sequence starts with a
 *     block that then repeats (the second half a copy of the first), all
 *     repetitions collapse to one copy. Anything after the repeated block -
 *     e.g. a trailing "Thank you."; is kept untouched.
 *
 * Comparison normalizes case, punctuation, and whitespace. Sentences that
 * repeat NON-consecutively ("A. B. A.") are genuine dictation and survive.
 * A transcript that does not match either pattern is returned byte-for-byte
 * unchanged; this code never rewrites a transcript it does not recognize,
 * and in particular never touches trailing "Thank you." on its own.
 */
object TranscriptDedupe {
    /**
     * Sentence boundary: [.!?] followed by whitespace followed by something
     * that plausibly starts a sentence (capital, quote, digit). Lowercase
     * continuations ("e.g. code") and abbreviations followed by lowercase
     * stay inside one sentence. Whisper capitalizes sentence starts, so this
     * matches its output shape.
     */
    private val BOUNDARY = Regex("""(?<=[.!?])\s+(?=["'A-Z0-9])""")

    fun collapse(text: String): String {
        if (text.isBlank()) return text
        val sentences = text.split(BOUNDARY).filter { it.isNotEmpty() }
        if (sentences.size < 2) return text

        // Pass 1: a run of identical consecutive sentences keeps one copy.
        val runs = ArrayList<String>()
        for (s in sentences) {
            if (runs.isEmpty() || normalize(runs.last()) != normalize(s)) runs.add(s)
        }

        // Pass 2: whole-output doubling (possibly with a tail after the
        // repeated block, and possibly more than two copies).
        val kept = collapseRepeats(runs)

        if (kept === runs && runs.size == sentences.size) return text
        return kept.joinToString(" ").trim()
    }

    /** Visible for tests. */
    internal fun normalize(sentence: String): String =
        sentence.lowercase().filter { it.isLetterOrDigit() }

    /**
     * Smallest p >= 2 such that sentences [0, p) equal sentences [p, 2p)
     * under [normalize], extended over further full repetitions. Returns
     * first-copy + everything after the last repetition, or the input list.
     */
    private fun collapseRepeats(runs: List<String>): List<String> {
        val n = runs.size
        outer@ for (p in 2..n / 2) {
            for (i in 0 until p) {
                if (normalize(runs[i]) != normalize(runs[p + i])) continue@outer
            }
            var copies = 2
            extend@ while (copies * p + p <= n) {
                for (i in 0 until p) {
                    if (normalize(runs[copies * p + i]) != normalize(runs[i])) break@extend
                }
                copies++
            }
            return runs.subList(0, p) + runs.subList(copies * p, n)
        }
        return runs
    }
}
