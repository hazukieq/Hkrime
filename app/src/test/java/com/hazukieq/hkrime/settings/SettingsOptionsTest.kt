package com.hazukieq.hkrime.settings

import com.hazukieq.hkrime.core.AppSchemaConfig
import com.hazukieq.hkrime.settings.fragments.TableSchemaConfigUpdater
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SettingsOptionsTest {

    @Test
    fun tomlTableSchemaUpdaterEditsAndInsertsKeysWithoutCorruptingOtherSections() {
        val dir = java.nio.file.Files.createTempDirectory("hkrime-settings-toml-").toFile()
        try {
            val schemasDir = File(dir, "schemas").apply { mkdirs() }
            val tomlFile = File(schemasDir, "wubi86.toml")
            tomlFile.writeText(
                """
                [schema]
                id = "wubi86"
                name = "五笔86"
                paradigm = "table"

                [table]
                alphabet = "abcdefghijklmnopqrstuvwxy"
                max_code_length = 4
                auto_select = false
                completion = true

                [lexicon]
                sentence = false
                """.trimIndent() + "\n",
                Charsets.UTF_8,
            )

            assertEquals(false, AppSchemaConfig.getSchemaValue("wubi86", "table/auto_select", dir.absolutePath))
            assertEquals(true, AppSchemaConfig.getSchemaValue("wubi86", "table/enable_completion", dir.absolutePath))
            assertEquals(4, AppSchemaConfig.getSchemaValue("wubi86", "table/max_code_length", dir.absolutePath))

            assertTrue(TableSchemaConfigUpdater.updateFile("wubi86", "auto_select", "true", dir.absolutePath))
            assertTrue(TableSchemaConfigUpdater.updateFile("wubi86", "enable_completion", "false", dir.absolutePath))
            assertTrue(TableSchemaConfigUpdater.updateFile("wubi86", "max_code_length", "5", dir.absolutePath))

            assertEquals(true, AppSchemaConfig.getSchemaValue("wubi86", "table/auto_select", dir.absolutePath))
            assertEquals(false, AppSchemaConfig.getSchemaValue("wubi86", "table/enable_completion", dir.absolutePath))
            assertEquals(5, AppSchemaConfig.getSchemaValue("wubi86", "table/max_code_length", dir.absolutePath))
            assertEquals("五笔86", AppSchemaConfig.getSchemaValue("wubi86", "schema/name", dir.absolutePath))
        } finally {
            dir.deleteRecursively()
        }
    }
}
