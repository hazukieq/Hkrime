package com.hazukieq.hkrime.core.panel

import com.hazukieq.hkrime.core.multikey.MultiKeyProfile
import com.hazukieq.hkrime.core.multikey.MultiKeyTokenBindings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 管線邊界守護測試：
 * 確保非客語 12 鍵的通用層（`core/panel` 與 `core/multikey`）不會回流耦合 `core/twelvekey`。
 */
class PipelineBoundaryTest {

    private fun mainJavaDir(relative: String): File {
        val candidates = listOf(
            File("src/main/java/com/hazukieq/hkrime/$relative"),
            File("app/src/main/java/com/hazukieq/hkrime/$relative"),
        )
        return candidates.firstOrNull { it.isDirectory }
            ?: error("Source directory not found for $relative (cwd=${File(".").absolutePath})")
    }

    @Test
    fun corePanelMustNotDependOnTwelveKey() {
        val allowed = setOf("PanelNavigation.kt") // 僅 PanelMode.HAKKA_12KEY 顯式調用折疊
        val violations = ArrayList<String>()
        mainJavaDir("core/panel").listFiles { f -> f.extension == "kt" }?.forEach { file ->
            if (file.name in allowed) return@forEach
            val text = file.readText()
            if ("core.twelvekey" in text) {
                violations.add(file.name)
            }
        }
        assertTrue(
            "core/panel 不得反向依賴 core.twelvekey：$violations",
            violations.isEmpty(),
        )
    }

    @Test
    fun coreMultiKeyMustNotDependOnTwelveKey() {
        val allowed = setOf("MultiKeyProfile.kt") // 僅包含 Hakka12Key 單一橋接對象
        val violations = ArrayList<String>()
        mainJavaDir("core/multikey").listFiles { f -> f.extension == "kt" }?.forEach { file ->
            if (file.name in allowed) return@forEach
            val text = file.readText()
            if ("core.twelvekey" in text) {
                violations.add(file.name)
            }
        }
        assertTrue(
            "core/multikey（非客語 12 鍵控制器/構建器）不得依賴 core.twelvekey：$violations",
            violations.isEmpty(),
        )
    }

    @Test
    fun mandarin9KeyWorksPurelyThroughMultiKeyTokenBindings() {
        try {
            MultiKeyTokenBindings.update(
                mapOf(
                    'A' to listOf("a", "b", "c"),
                    'B' to listOf("d", "e", "f"),
                    'C' to listOf("g", "h", "i"),
                    'D' to listOf("j", "k", "l"),
                    'E' to listOf("m", "n", "o"),
                    'F' to listOf("p", "q", "r", "s"),
                    'G' to listOf("t", "u", "v"),
                    'H' to listOf("w", "x", "y", "z"),
                ),
            )
            assertEquals("EC", MultiKeyProfile.Mandarin9Key.codeOf("ni"))
            assertTrue("ni" in MultiKeyProfile.Mandarin9Key.exactSyllables("EC"))
            assertEquals(2, MultiKeyProfile.Mandarin9Key.resolveExactCodeLength("ni", "ECCG"))
        } finally {
            MultiKeyTokenBindings.update(emptyMap())
        }
    }
}
