package com.hazukieq.hkrime.data

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class MigrationManifestTest {
    @get:Rule val folder = TemporaryFolder()
    private val first = "migrations:\n  - version: 1\n    replace: []\n"
    private val second = first + "  - version: 2\n    replace: []\n"

    @Test
    fun installUpgradeAndDowngrade() {
        val file = File(folder.root, "dicts/example.migrations.yaml")
        for (release in listOf(first, second, second, first)) {
            MigrationManifest.install(file, release.toByteArray())
            if (release == second) assertEquals(second, file.readText())
        }
        assertEquals(second, file.readText())
        assertEquals(1, file.parentFile!!.listFiles()!!.size)
    }

    @Test
    fun preserveLocalEditsAndIncompletePrefixes() {
        val file = folder.newFile()
        for (local in listOf(first + "# local\n", first.dropLast(2), first + "  - version: 2\n")) {
            file.writeText(local)
            MigrationManifest.install(file, second.toByteArray())
            assertEquals(local, file.readText())
        }
    }
}
