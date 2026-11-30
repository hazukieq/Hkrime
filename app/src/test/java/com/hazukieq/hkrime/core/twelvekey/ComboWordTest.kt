package com.hazukieq.hkrime.core.twelvekey

import com.hazukieq.hkrime.core.TwelveKeyPreedit
import org.junit.Assert.assertTrue
import org.junit.BeforeClass
import org.junit.Test
import java.io.File

/** 四鍵首字母組合要能命中純詞表裡的多字詞（`ay7w -> c·nz·s·th -> 七月十四`）。 */
class ComboWordTest {

    @Test
    fun fourKeyComboIncludesMultiCharPureWord() {
        val rows = TwelveKeySnapshotBuilder.initialComboRows("ay7w")
        val hit = rows.firstOrNull { row -> row.items.any { it.text == "七月十四" } }
        assertTrue("ay7w 的四鍵組合應包含 七月十四，實際 rows=${rows.map { it.reading }}", hit != null)
        assertTrue(hit!!.reading == "cit nziet sip thi")
    }

    companion object {
        @BeforeClass
        @JvmStatic
        fun load() {
            OfflineDictionary.load()
        }
    }
}
