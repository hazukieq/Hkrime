package com.hazukieq.hkrime.core.twelvekey

import com.hazukieq.hkrime.core.multikey.PhonologySpec

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PhonologySpecTest {

    @Test
    fun `parses engine json and enforces explicit initialOnlyTokens without length heuristic`() {
        val json = """
            {
              "present": true,
              "multigraphs": ["th","nz","ng"],
              "singles": ["b","c","d","g","h","n","z"],
              "zeroVowels": ["a","e","i","o","u"],
              "syllabicConsonants": ["m","ng"],
              "suffixOnly": ["r"],
              "initialOnlyTokens": ["th","nz","ng"],
              "abbrevEnabled": true,
              "abbrevIncludeZeroVowels": false,
              "toneMode": "none",
              "toneRepresentation": "suffix"
            }
        """.trimIndent()

        val spec = PhonologySpec.fromJson(json)
        assertTrue(spec.present)
        assertTrue(spec.isInitialOnlyToken("ng"))
        assertTrue(spec.isInitialOnlyToken("th"))
        assertTrue(spec.isInitialOnlyToken("nz"))
        // 非聲母的多字母韻母 token（如未來的復韻母鍵 "ang"）不會被錯誤攔截
        assertFalse(spec.isInitialOnlyToken("ang"))
        assertFalse(spec.isInitialOnlyToken("n"))
        assertTrue(spec.isSuffixOnly("r"))
        assertFalse(spec.isSuffixOnly("a"))
        assertEquals("none", spec.toneMode)
        assertEquals("suffix", spec.toneRepresentation)
    }

    @Test
    fun `handles empty or legacy schema without phonology block`() {
        val spec = PhonologySpec.fromJson("")
        assertFalse(spec.present)
        assertTrue(spec.isSuffixOnly("r"))
    }
}
