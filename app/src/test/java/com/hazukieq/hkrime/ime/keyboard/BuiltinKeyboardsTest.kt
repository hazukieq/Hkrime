package com.hazukieq.hkrime.ime.keyboard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BuiltinKeyboardsTest {

    @Test
    fun allStandardAndUtilityBuiltinsHaveValidSpecs() {
        assertEquals(listOf("english", "number"), BuiltinKeyboards.utilityNames())
        assertEquals(
            listOf("hakka_12key", "letter", "pinyin_9key", "wubi_qwerty", "stroke_9key", "bopomofo_kbd"),
            BuiltinKeyboards.typingMetadata().map { it.id },
        )

        for (id in BuiltinKeyboards.allNames()) {
            assertTrue("isBuiltin($id) should be true", BuiltinKeyboards.isBuiltin(id))
            val spec = BuiltinKeyboards.specOf(id)
            assertTrue("name missing for $id", spec.name.isNotBlank())
            assertTrue("type missing for $id", spec.type.isNotBlank())
            assertTrue("rows empty for $id", spec.rows.isNotEmpty())
            assertTrue("keys empty for $id", spec.rows.any { it.keys.isNotEmpty() })
        }
    }

    @Test
    fun canonicalAliasesMapLegacyIdsCleanly() {
        assertEquals("hakka_12key", BuiltinKeyboards.canonicalName("jiugong_simp"))
        assertTrue(BuiltinKeyboards.isBuiltin("jiugong_simp"))
        assertEquals("english", BuiltinKeyboards.canonicalName("qwerty_cn2en"))
        assertTrue(BuiltinKeyboards.isUtility("qwerty_cn2en"))
        assertTrue(BuiltinKeyboards.isUtility("english"))
        assertTrue(BuiltinKeyboards.isUtility("number"))
        assertFalse(BuiltinKeyboards.isUtility("jiugong_simp"))
        assertFalse(BuiltinKeyboards.isBuiltin("symbols"))
        assertFalse(BuiltinKeyboards.isBuiltin(null))
    }

    @Test
    fun registerPresetKeysAddsAllCoreKeysWithoutOverwritingTheme() {
        val custom = linkedMapOf<String, Map<String, String>>(
            "Keyboard_number" to mapOf("label" to "自定义123", "select" to "number"),
        )
        BuiltinKeyboards.registerPresetKeys(custom)

        assertEquals("自定义123", custom["Keyboard_number"]?.get("label"))
        assertEquals(".default", custom["Keyboard_en"]?.get("keyboard1"))
        assertEquals("english", custom["Keyboard_en"]?.get("keyboard2"))
        assertEquals(".default", custom["Keyboard_cn_en"]?.get("keyboard1"))
        assertEquals("english", custom["Keyboard_cn_en"]?.get("keyboard2"))
        assertEquals("edit", custom["Keyboard_edit"]?.get("select"))
        assertEquals("symbols", custom["Keyboard_symbols"]?.get("select"))
        assertEquals("symbols", custom["Keyboard_bcfh"]?.get("select"))
        assertEquals("symbols", custom["Keyboard_bqfh"]?.get("select"))
        assertEquals("ABC", custom["t9_2"]?.get("label"))
        assertEquals("一", custom["stroke_h"]?.get("label"))
        for (d in 0..9) {
            assertEquals(d.toString(), custom["num_$d"]?.get("commit"))
            assertEquals(null, custom["num_$d"]?.get("send"))
        }
    }

    @Test
    fun numberAndTypingKeyboardsDeclareAsciiResetAndFallback() {
        val number = BuiltinKeyboards.specOf("number")
        assertEquals(1, number.asciiMode)
        assertEquals(true, number.resetAsciiMode)

        val english = BuiltinKeyboards.specOf("english")
        assertEquals(1, english.asciiMode)
        assertEquals(true, english.resetAsciiMode)

        for (meta in BuiltinKeyboards.typingMetadata()) {
            val spec = BuiltinKeyboards.specOf(meta.id)
            assertEquals("reset_ascii_mode for ${meta.id}", true, spec.resetAsciiMode)
            assertEquals("ascii_keyboard for ${meta.id}", "english", spec.asciiKeyboard)
        }
    }
}
