package com.hazukieq.hkrime.util

import java.io.File
import org.junit.Assert.assertEquals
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
    fun allBuiltinAssetsSchemasPassTomlSpec() {
        val dir = assetsRimeDir()
        val builtinIds = listOf("hakka", "rime_ice")
        for (id in builtinIds) {
            val res = SchemaSpecValidator.validateSchemaFiles(dir, null, id)
            assertTrue("Expected $id to pass TOML spec, but failed: ${res.formatMessage()}", res.valid)
        }
        // Builtin assets must no longer carry legacy .schema.yaml files.
        val schemasDir = File(dir, "schemas")
        val legacyYaml = schemasDir.listFiles()?.filter { it.name.endsWith(".schema.yaml") }.orEmpty()
        assertTrue("Legacy .schema.yaml files must be removed: $legacyYaml", legacyYaml.isEmpty())
    }

    @Test
    fun tomlTableSchemaPasses() {
        val wubiToml = """
            [schema]
            id = "wubi86"
            name = "五笔86"
            paradigm = "table"
            layouts = ["wubi", "physic"]

            [table]
            alphabet = "abcdefghijklmnopqrstuvwxy"
            max_code_length = 4
            auto_select = true
            completion = true

            [lexicon]
            sources = [{ file = "wubi86.tsv", tier = "core" }]
            sentence = false
        """.trimIndent()
        val res = SchemaSpecValidator.validateTomlText("wubi86", wubiToml)
        assertTrue("Expected TOML table schema to pass: ${res.formatMessage()}", res.valid)
        assertEquals("wubi", res.keyboardType)
    }

    @Test
    fun incompleteOrMissingTomlSchemaIsRejected() {
        val incomplete = """
            [schema]
            id = "broken"
            name = "缺词库方案"
            paradigm = "phonology"

            [phonology]
            single_initials = ["b", "p", "m", "f"]
        """.trimIndent()
        val res = SchemaSpecValidator.validateTomlText("broken", incomplete)
        assertFalse(res.valid)
        assertTrue(res.reasons.any { it.contains("lexicon") })

        val dir = java.nio.file.Files.createTempDirectory("hkrime-no-yaml-").toFile()
        try {
            val schemasDir = File(dir, "schemas").apply { mkdirs() }
            File(schemasDir, "legacy.schema.yaml").writeText("schema:\n  schema_id: legacy\n")
            val missing = SchemaSpecValidator.validateSchemaFiles(dir, null, "legacy")
            assertFalse("Legacy .schema.yaml without .toml must be rejected", missing.valid)
        } finally {
            dir.deleteRecursively()
        }
    }
}
