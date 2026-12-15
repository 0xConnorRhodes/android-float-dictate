package com.connor.keyboarddictate

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WordReplacementsTest {
    private fun rule(correct: String, vararg variants: String) =
        ReplacementRule("replacement:test", correct, variants.toList())

    @Test fun wholeWordOnly() {
        val rules = listOf(rule("Acme", "akmi"))
        assertEquals("akmix and xakmi stay", WordReplacements.apply("akmix and xakmi stay", rules))
        assertEquals("Acme, (Acme)", WordReplacements.apply("akmi, (akmi)", rules))
    }
    @Test fun caseInsensitiveMatchingExactCasingReplacement() {
        val rules = listOf(rule("Acme", "akmi"))
        assertEquals("Acme Acme Acme", WordReplacements.apply("AKMI Akmi akmi", rules))
    }
    @Test fun multipleVariantsPerRule() {
        val rules = listOf(rule("Acme", "akmi", "avkmi"))
        assertEquals("Acme and Acme", WordReplacements.apply("akmi and avkmi", rules))
    }
    @Test fun multiWordCorrectTerm() {
        assertEquals("I want to go", WordReplacements.apply("I wanna go", listOf(rule("want to", "wanna"))))
        assertEquals("I want to go", WordReplacements.apply("I WANNA go", listOf(rule("want to", "wanna"))))
    }
    @Test fun shortVariantDoesNotTouchLongerWords() {
        // opp: op must not rewrite "open" or "stop"
        assertEquals("open stop opp", WordReplacements.apply("open stop op", listOf(rule("opp", "op"))))
    }
    @Test fun emptyFactoryList() {
        // The factory list starts empty; rules come from the user (or their
        // own sync server).
        assertEquals(0, WordReplacements.SEEDED.size)
    }
    @Test fun parseVariantsSplitsTrimsDedupes() {
        assertEquals(listOf("a", "B"), WordReplacements.parseVariants(" a \nB, a\n\n"))
    }
    @Test fun jsonAndDocRoundTrip() {
        val rules = listOf(rule("Acme", "akmi", "avkmi"))
        val doc = WordReplacements.docFromRules(rules, "2026-01-01T00:00:00Z").put("_id", WordReplacements.DOC_ID)
        val back = WordReplacements.rulesFromDoc(doc)!!
        assertEquals("Acme", back.single().correct)
        assertEquals(listOf("akmi", "avkmi"), back.single().variants)
        val arr = JSONArray().put(WordReplacements.ruleToJson(rules.single()))
        assertEquals(rules, WordReplacements.rulesFromJson(arr.toString()))
        assertEquals(null, WordReplacements.rulesFromDoc(JSONObject().put("_id", "settings")))
    }
    @Test fun templatesIgnoreReplacementsDoc() {
        assertEquals(null, Templates.templateFromDoc(JSONObject().put("_id", WordReplacements.DOC_ID)))
    }
    // Pipeline order: replacements first, then proofread.
    @Test fun proofreadReceivesReplacedText() {
        var seenBody = ""
        val out = Proofreader.process("akmi is great", listOf(rule("Acme", "akmi")), "Clean.", "m", "http://x", "k") { body ->
            seenBody = body.decodeToString()
            """{"choices":[{"message":{"role":"assistant","content":"Acme is great."},"finish_reason":"stop"}]}"""
        }
        assertEquals("Acme is great.", out)
        assertTrue(seenBody.contains("Acme"))
        assertFalse(seenBody.contains("akmi"))
    }
    @Test fun replacementsApplyWhenProofreadingOff() {
        val out = Proofreader.process("i wanna talk to akmi", listOf(rule("Acme", "akmi"), rule("want to", "wanna")), null, "m", "http://x", "k") { throw AssertionError("no call when off") }
        assertEquals("i want to talk to Acme", out)
    }
}
