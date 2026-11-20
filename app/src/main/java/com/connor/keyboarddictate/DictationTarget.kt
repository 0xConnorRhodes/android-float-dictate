package com.connor.keyboarddictate

/**
 * Pure decision core for picking the dictation insertion target. The
 * accessibility service gathers a probe from the live node tree; this
 * decides, so the policy is unit-testable without a node tree.
 *
 * Policy: the field that holds the input focus owns the decision. It is
 * used directly, or through an editable descendant, or through the nearest
 * editable ancestor. If the focused field exists but no text can reach it
 * (an a11y-opaque rich-text editor exposes no editability and no text
 * actions), NO other field is taken; dictation falls back to the
 * clipboard instead of landing in a neighboring field. That fall-through
 * to the first editable on screen was the wrong-field bug: on Gmail
 * compose the Subject sits above the body and is the first editable the
 * walk meets, so the dictation was appended there.
 *
 * The remaining fallbacks cover the states where no live focus lookup
 * exists: the last TYPE_VIEW_FOCUSED source (tracked by the service, never
 * the keyboard's own fields), and the try-field case of a focused window
 * with exactly one editable field on it.
 */
enum class TargetDecision {
    FOCUSED,
    FOCUSED_SUBTREE,
    FOCUSED_ANCESTOR,
    TRACKED,
    SOLE_FIELD,
    NONE,
}

data class TargetProbe(
    val focusedFound: Boolean = false,
    val focusedAcceptable: Boolean = false,
    val focusedSubtreeAcceptable: Boolean = false,
    val focusedAncestorAcceptable: Boolean = false,
    val trackedUsable: Boolean = false,
    val windowFocused: Boolean = false,
    val editableCount: Int = 0,
)

fun decideTarget(probe: TargetProbe): TargetDecision = when {
    probe.focusedFound && probe.focusedAcceptable -> TargetDecision.FOCUSED
    probe.focusedFound && probe.focusedSubtreeAcceptable -> TargetDecision.FOCUSED_SUBTREE
    probe.focusedFound && probe.focusedAncestorAcceptable -> TargetDecision.FOCUSED_ANCESTOR
    // Input focus exists but is unreachable for text: refuse. Inserting
    // into any other editable field would repeat the wrong-field bug.
    probe.focusedFound -> TargetDecision.NONE
    probe.trackedUsable -> TargetDecision.TRACKED
    probe.windowFocused && probe.editableCount == 1 -> TargetDecision.SOLE_FIELD
    else -> TargetDecision.NONE
}
