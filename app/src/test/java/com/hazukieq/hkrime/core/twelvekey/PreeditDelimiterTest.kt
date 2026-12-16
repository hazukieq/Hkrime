package com.hazukieq.hkrime.core.twelvekey

import com.hazukieq.hkrime.core.multikey.CompositionInput
import com.hazukieq.hkrime.core.multikey.PhoneticSelection
import com.hazukieq.hkrime.core.multikey.PreeditPresentation
import com.hazukieq.hkrime.core.panel.CandidateItem
import com.hazukieq.hkrime.core.panel.EngineCandidateSpan
import com.hazukieq.hkrime.core.panel.TwelveKeySnapshot

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.BeforeClass
import org.junit.Test

class PreeditDelimiterTest {

    companion object {
        @JvmStatic
        @BeforeClass
        fun loadDict() {
            OfflineDictionary.load()
        }
    }

    @Test
    fun twelveKeyPreservesExplicitApostropheInPreedit() {
        // 尾部剛按下分詞鍵：顯示 `sin'` 而非 `sin` 或 `sin `
        assertEquals("sin'", TwelveKeyPreedit.rewrite("7i4 ‸", "升", "sin", rawInput = "7i4'"))
        // 分詞鍵後繼續輸入首碼：`sin'k`
        assertEquals("sin'k", TwelveKeyPreedit.rewrite("7i4 5‸", "升起", "sin ki", rawInput = "7i4'5"))
        // 分詞鍵後輸入完整音節：`sin'ki`
        assertEquals("sin'ki", TwelveKeyPreedit.rewrite("7i4 5i‸", "升起", "sin ki", rawInput = "7i4'5i"))
        // 未按分詞鍵時維持空格：`sin ki`
        assertEquals("sin ki", TwelveKeyPreedit.rewrite("7i4 5i‸", "升起", "sin ki", rawInput = "7i45i"))
    }

    @Test
    fun qwertyRestoresExplicitApostropheWithoutTouchingAutoSpaces() {
        assertEquals("an'", TwelveKeyPreedit.restoreDelimiters("an ‸", "an'"))
        assertEquals("an'ki", TwelveKeyPreedit.restoreDelimiters("an ki‸", "an'ki"))
        assertEquals("an ki", TwelveKeyPreedit.restoreDelimiters("an ki", "anki"))
    }

    @Test
    fun confirmedPhoneticPreeditPreservesTrailingAndInfixApostrophe() {
        val tai = listOf(PhoneticSelection("tai", "9ai", false))
        PreeditPresentation.invalidate("", tai)
        assertEquals("tai'", PreeditPresentation.render("9ai ‸", "9ai'"))
        assertEquals("tai'go", PreeditPresentation.render("9ai i4‸", "9ai'i4", "太哥", "tai go"))
        PreeditPresentation.invalidate("")
    }

    @Test
    fun composingCodeCapBlocksExtraAppendsAboveLimitWhileAllowingControlKeys() {
        val under = "a".repeat(CompositionInput.MAX_CODE_LENGTH - 1)
        val atLimit = "a".repeat(CompositionInput.MAX_CODE_LENGTH)
        assertFalse(CompositionInput.isCodeLimitReached(under))
        assertTrue(CompositionInput.isCodeLimitReached(atLimit))
        assertFalse(CompositionInput.shouldBlockOverLimit(under, 'b'.code, allowAppend = true))
        assertTrue(CompositionInput.shouldBlockOverLimit(atLimit, 'b'.code, allowAppend = true))
        assertTrue(CompositionInput.shouldBlockOverLimit(atLimit, '\''.code, allowAppend = true))
        // 退格、回車、空格及控制組合鍵不受編碼上限阻斷
        assertFalse(CompositionInput.shouldBlockOverLimit(atLimit, 0xff08, allowAppend = true))
        assertFalse(CompositionInput.shouldBlockOverLimit(atLimit, ' '.code, allowAppend = true))
        assertFalse(CompositionInput.shouldBlockOverLimit(atLimit, 'b'.code, allowAppend = false))
    }

    @Test
    fun tokenSetRewriteDecodesUncoveredTailWithoutLeakingRawHandles() {
        val bindings = mapOf(
            'A' to listOf("g", "h", "i"),
            'B' to listOf("m", "n", "o"),
            'C' to listOf("k", "l"),
            'D' to listOf("ng"),
            'E' to listOf("a", "b", "c"),
            'F' to listOf("d", "e", "f"),
        )
        TwelveKeyPreedit.updateTokenBindings(bindings)
        try {
            // ABCBA -> go loi (Candidate 0 = 过来), tail DEFAB -> nga di m (not raw "DEFAB")
            val rendered = TwelveKeyPreedit.rewrite(
                preedit = "go loiDEFAB‸",
                hint = "过来",
                preferred = "go loi",
                rawInput = "ABCBADEFAB",
            )!!
            assertTrue("Expected go loi prefix: $rendered", rendered.startsWith("go loi "))
            assertFalse("Raw handle letters must not leak into preedit: $rendered", rendered.any { it in 'A'..'Z' })
            assertTrue("Decoded tail should contain decoded syllable/letter: $rendered", rendered.contains("nga"))
        } finally {
            TwelveKeyPreedit.updateTokenBindings(emptyMap())
        }
    }

    @Test
    fun onctDigraphDelimiterNeverDropsOrFlickersOnConfirmAndBackspace() {
        val bindings = mapOf(
            'J' to listOf("ng"),
            'C' to listOf("g", "h", "i"),
        )
        TwelveKeyPreedit.updateTokenBindings(bindings)
        try {
            fun onctSnap(input: String, raw: String, text: String, comment: String, verts: List<Int>): TwelveKeySnapshot {
                val item = CandidateItem(
                    text = text,
                    comment = comment,
                    index = 0,
                    engineSpan = EngineCandidateSpan(0, verts.last(), comment, verts),
                )
                return TwelveKeySnapshot(
                    input = input,
                    consumedEnd = 0,
                    remaining = input,
                    groups = emptyList(),
                    fallback = null,
                    barEntries = listOf(item),
                    previewText = text,
                    inlineText = text,
                    rawPreedit = raw,
                    contextKey = input,
                )
            }

            // 1. J' (digraph ng + trailing delimiter): must display "ng'", NOT "ng"
            PreeditPresentation.publish(onctSnap("J'", "ng‸", "五", "ng", listOf(0, 1)), "")
            assertEquals("ng'", PreeditPresentation.render("ng‸", "J'"))
            PreeditPresentation.publish(onctSnap("J'", "ng‸", "五", "ng", listOf(0, 2)), "")
            assertEquals("ng'", PreeditPresentation.render("ng‸", "J'"))

            // 2. J'C (digraph ng + delimiter + C): must display "ng'g", NOT "ng g"
            PreeditPresentation.publish(onctSnap("J'C", "ng g‸", "五個", "ng ge", listOf(0, 1, 3)), "")
            assertEquals("ng'g", PreeditPresentation.render("ng g‸", "J'C"))
            PreeditPresentation.publish(onctSnap("J'C", "ng g‸", "五個", "ng ge", listOf(0, 2, 3)), "")
            assertEquals("ng'g", PreeditPresentation.render("ng g‸", "J'C"))

            // 3. JC (no delimiter): must display "ng g" with space
            PreeditPresentation.publish(onctSnap("JC", "ng g‸", "五個", "ng ge", listOf(0, 1, 2)), "")
            assertEquals("ng g", PreeditPresentation.render("ng g‸", "JC"))

            // 4. Confirming exact syllable WITHOUT delimiter keeps space (no "'" flicker!)
            val noQuotePhonetics = listOf(
                PhoneticSelection("ng", "J", true),
                PhoneticSelection("h", "C", true),
            )
            PreeditPresentation.invalidate("", noQuotePhonetics)
            val renderedNoQuote = PreeditPresentation.render("ng h‸", "JC", "五好", "ng hau")
            assertEquals("ng h", renderedNoQuote)
            assertEquals(0 to 4, PreeditPresentation.confirmedUnderlineRange(renderedNoQuote!!))

            // 5. Confirming exact syllable WITH delimiter preserves "'" consistently across confirm & backspace
            val withQuotePhonetics = listOf(
                PhoneticSelection("ng", "J", true),
                PhoneticSelection("h", "'C", true),
            )
            PreeditPresentation.invalidate("", withQuotePhonetics)
            val renderedWithQuote = PreeditPresentation.render("ng h‸", "J'C", "五好", "ng hau")
            assertEquals("ng'h", renderedWithQuote)
            assertEquals(0 to 4, PreeditPresentation.confirmedUnderlineRange(renderedWithQuote!!))

            // 6. renderReadableCode preserves "'" for digraph keys too
            assertEquals("ng'", PreeditPresentation.renderReadableCode("J'"))
            assertEquals("ng'g", PreeditPresentation.renderReadableCode("J'C"))
        } finally {
            PreeditPresentation.invalidate("")
            TwelveKeyPreedit.updateTokenBindings(emptyMap())
        }
    }

    @Test
    fun onctSpanNeverLeaksUntypedFinalsAndRespectsExplicitDelimiter() {
        val bindings = mapOf(
            'A' to listOf("ng"),
            'D' to listOf("a", "b", "c"),
            'E' to listOf("g", "h", "i"),
        )
        TwelveKeyPreedit.updateTokenBindings(bindings)
        try {
            fun onctSnap(input: String, raw: String, text: String, comment: String, verts: List<Int>): TwelveKeySnapshot {
                val item = CandidateItem(
                    text = text,
                    comment = comment,
                    index = 0,
                    engineSpan = EngineCandidateSpan(0, verts.last(), comment, verts),
                )
                return TwelveKeySnapshot(
                    input = input,
                    consumedEnd = 0,
                    remaining = input,
                    groups = emptyList(),
                    fallback = null,
                    barEntries = listOf(item),
                    previewText = text,
                    inlineText = text,
                    rawPreedit = raw,
                    contextKey = input,
                )
            }

            // 1. 2-key span AD matching "ngai" must materialize as "nga", NEVER leak untyped "i" ("ngai g'g")
            assertEquals("nga", PreeditPresentation.materializeSyllableForSpan("AD", "ngai", com.hazukieq.hkrime.core.multikey.MultiKeyProfile.active))
            assertEquals("ngai", PreeditPresentation.materializeSyllableForSpan("ADE'", "ngai", com.hazukieq.hkrime.core.multikey.MultiKeyProfile.active))

            PreeditPresentation.publish(onctSnap("ADE'E", "nga g g‸", "我个个", "ngai ge ge", listOf(0, 2, 4, 5)), "")
            assertEquals("nga g'g", PreeditPresentation.render("nga g g‸", "ADE'E"))

            // 2. 2-syllable ADE' + E -> "ngai'g"
            PreeditPresentation.publish(onctSnap("ADE'E", "ngai g‸", "吾个", "ngai ge", listOf(0, 4, 5)), "")
            assertEquals("ngai'g", PreeditPresentation.render("ngai g‸", "ADE'E"))

            // 3. Confirmed "ngai" (code="ADE") + rawTail="'E" -> "ngai'g"
            val confirmedNgai = listOf(PhoneticSelection("ngai", "ADE", false))
            PreeditPresentation.invalidate("", confirmedNgai)
            assertEquals("ngai'g", PreeditPresentation.render("ngai g‸", "ADE'E", "吾个", "ngai ge"))
            assertEquals("ngai'", PreeditPresentation.render("ngai‸", "ADE'"))
        } finally {
            PreeditPresentation.invalidate("")
            TwelveKeyPreedit.updateTokenBindings(emptyMap())
        }
    }
}
