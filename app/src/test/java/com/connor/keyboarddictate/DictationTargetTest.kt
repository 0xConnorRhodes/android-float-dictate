package com.connor.keyboarddictate

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Target-selection policy for dictation insertions. The case behind the
 * wrong-field bug: the focused field is not the first editable on screen
 * (Gmail compose; Subject above the focused Body), and when the focused
 * field is unwritable the inserter must NOT fall through to any other
 * editable field.
 */
class DictationTargetTest {

    private val probe = TargetProbe(
        focusedFound = true,
        focusedAcceptable = true,
        windowFocused = true,
        editableCount = 4,
    )

    @Test
    fun `focused editable field wins even when it is not the first editable on screen`() {
        // Gmail compose: From/To rows are collapsed, Subject is editable,
        // the focused Body is editable. The focused Body must win; not
        // the first (earlier) editable the screen walk would find.
        assertEquals(TargetDecision.FOCUSED, decideTarget(probe))
    }

    @Test
    fun `editable descendant of the focused node is used`() {
        assertEquals(
            TargetDecision.FOCUSED_SUBTREE,
            decideTarget(probe.copy(focusedAcceptable = false, focusedSubtreeAcceptable = true)),
        )
    }

    @Test
    fun `editable ancestor of the focused node is used`() {
        // Focus on an inner editor view inside an editable container.
        assertEquals(
            TargetDecision.FOCUSED_ANCESTOR,
            decideTarget(
                probe.copy(
                    focusedAcceptable = false,
                    focusedSubtreeAcceptable = false,
                    focusedAncestorAcceptable = true,
                ),
            ),
        )
    }

    @Test
    fun `focused but unwritable field refuses every other field`() {
        // The wrong-field bug: a11y-opaque focused editor (rich text),
        // Subject editable above it, tracked focus available, other
        // editables on screen. Everything except refusal is wrong.
        assertEquals(
            TargetDecision.NONE,
            decideTarget(
                probe.copy(
                    focusedAcceptable = false,
                    focusedSubtreeAcceptable = false,
                    focusedAncestorAcceptable = false,
                    trackedUsable = true,
                ),
            ),
        )
        assertEquals(
            TargetDecision.NONE,
            decideTarget(
                probe.copy(
                    focusedAcceptable = false,
                    focusedSubtreeAcceptable = false,
                    focusedAncestorAcceptable = false,
                ),
            ),
        )
    }

    @Test
    fun `tracked focus is used only when live focus lookup found nothing`() {
        assertEquals(
            TargetDecision.TRACKED,
            decideTarget(
                probe.copy(
                    focusedFound = false,
                    focusedAcceptable = false,
                    trackedUsable = true,
                ),
            ),
        )
    }

    @Test
    fun `sole editable field of the focused window is used when nothing is focused`() {
        // Single-field screens (the e2e try field): findFocus may come up
        // empty, the only editable on screen is still unambiguous.
        assertEquals(
            TargetDecision.SOLE_FIELD,
            decideTarget(
                probe.copy(focusedFound = false, focusedAcceptable = false, editableCount = 1),
            ),
        )
    }

    @Test
    fun `sole-field pick never applies to an unfocused window`() {
        assertEquals(
            TargetDecision.NONE,
            decideTarget(
                probe.copy(
                    focusedFound = false,
                    focusedAcceptable = false,
                    windowFocused = false,
                    editableCount = 1,
                ),
            ),
        )
    }

    @Test
    fun `multiple editables with no focus and no tracked node refuse to pick`() {
        assertEquals(
            TargetDecision.NONE,
            decideTarget(
                probe.copy(
                    focusedFound = false,
                    focusedAcceptable = false,
                    trackedUsable = false,
                    editableCount = 2,
                ),
            ),
        )
    }

    @Test
    fun `no editable fields anywhere refuses`() {
        assertEquals(
            TargetDecision.NONE,
            decideTarget(
                probe.copy(
                    focusedFound = false,
                    focusedAcceptable = false,
                    trackedUsable = false,
                    editableCount = 0,
                ),
            ),
        )
    }
}
