package com.hazukieq.hkrime.util

import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SchemaSpecValidatorTest {

    private fun assetsRimeDir(): File {
        val candidates = listOf(
            File("app/src/main/assets/rime"),
            File("src/main/assets/rime"),
        )
        return candidates.firstOrNull { it.isDirectory }
            ?: error("Cannot locate src/main/assets/rime from ${File(".").absolutePath}")
    }

    @Test
    fun allBuiltinAssetsSchemasPassV2Spec() {
        val dir = assetsRimeDir()
        val builtinIds = listOf(
            "hakka_jiugong",
            "hakka_qwerty",
            "rime_ice_qwerty",
            "rime_ice_t9",
        )
        for (id in builtinIds) {
            val res = SchemaSpecValidator.validateSchemaFiles(dir, null, id)
            assertTrue("Expected $id to pass v2 spec, but failed: ${res.formatMessage()}", res.valid)
        }
    }

    @Test
    fun v2TableSchemaIpaYunlongPasses() {
        val ipaV2 = """
            schema:
              schema_id: ipa_yunlong
              name: 雲龍國際音標
            keyboard:
              type: qwerty
            table:
              alphabet: "!'()+-./0123456789:<=>?HL[\\]^`abcdefghijklmnopqrstuvwxyz|~"
              initials: "!()/0123456789:?HL\\]abcdefghijklmnopqrstuvwxyz|"
              auto_select: true
            lexicon:
              dictionary: ipa_yunlong
              user_dict: false
              sentence: false
              strip_completion_prefix: "~"
        """.trimIndent()
        val res = SchemaSpecValidator.validateYamlText("ipa_yunlong", ipaV2)
        assertTrue("Expected v2 table schema to pass: ${res.formatMessage()}", res.valid)
    }

    @Test
    fun legacySpellerAndEngineSchemasAreRejected() {
        val legacySchema = """
            schema:
              schema_id: old_pinyin
              name: "旧式方案"
            keyboard:
              type: qwerty
            engine:
              processors:
                - speller
            speller:
              alphabet: zyxwvutsrqponmlkjihgfedcba
            translator:
              dictionary: old_pinyin
        """.trimIndent()
        val res = SchemaSpecValidator.validateYamlText("old_pinyin", legacySchema)
        assertFalse(res.valid)
        assertTrue("Reasons should mention forbidden legacy sections: ${res.reasons}",
            res.reasons.any { it.contains("speller") && it.contains("engine") && it.contains("translator") })
    }

    @Test
    fun schemaMissingLexiconOrKeyboardTypeIsRejected() {
        val incomplete = """
            schema:
              schema_id: broken
              name: "缺字段方案"
            phonology:
              initials:
                singles: [b, p, m, f]
        """.trimIndent()
        val res = SchemaSpecValidator.validateYamlText("broken", incomplete)
        assertFalse(res.valid)
        assertTrue(res.reasons.any { it.contains("keyboard/type") })
        assertTrue(res.reasons.any { it.contains("lexicon/dictionary") })
    }

    @Test
    fun v2MultiKeyInheritancePasses() {
        val parentQwerty = """
            keyboard:
              type: qwerty
            phonology:
              initials:
                multigraphs: [zh, ch, sh]
                singles: [b, p, m, f]
            lexicon:
              dictionary: rime_ice
        """.trimIndent()
        val child9Key = """
            __include: rime_ice_qwerty.schema.yaml:/
            keyboard:
              type: 9key
        """.trimIndent()
        val res = SchemaSpecValidator.validateYamlText("custom_9key", child9Key) { file ->
            if (file == "rime_ice_qwerty.schema.yaml") parentQwerty else null
        }
        assertTrue("Unexpected failure: ${res.formatMessage()}", res.valid)
    }
}
