package com.hazukieq.hkrime.settings.components

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class CustomPhraseStoreTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun parseAndSerializePreservesHeadersAndEntries() {
        val raw = """
            # Hkrime table
            #@/db_name	custom_phrase
            #@/db_type	tabledb
            # 注释行保留
            客语输入法	hkrime	10
            默认权重词	mrqz
            非法无编码行
            带空格词	abc	0
        """.trimIndent()

        val (headers, entries) = CustomPhraseStore.parse(raw)
        assertEquals(4, headers.size)
        assertEquals(3, entries.size)
        assertEquals(CustomPhraseEntry("客语输入法", "hkrime", 10), entries[0])
        assertEquals(CustomPhraseEntry("默认权重词", "mrqz", 1), entries[1])
        assertEquals(CustomPhraseEntry("带空格词", "abc", 1), entries[2])

        val serialized = CustomPhraseStore.serialize(headers, entries)
        val (headers2, entries2) = CustomPhraseStore.parse(serialized)
        assertEquals(headers, headers2)
        assertEquals(entries, entries2)
    }

    @Test
    fun saveLoadAndSummarizeRoundTrip() {
        val dir = tempFolder.newFolder("rime_user")
        val file = CustomPhraseStore.resolveFile(dir.absolutePath)
        assertEquals(File(dir, "dicts/custom_phrase.tsv"), file)

        assertTrue(CustomPhraseStore.summarize(file).contains("暂无短语"))

        val entries = listOf(
            CustomPhraseEntry("你好世界", "nhsj", 5),
            CustomPhraseEntry("测试短语", "csdy", 2),
            CustomPhraseEntry("快捷输入", "kjsr", 1),
            CustomPhraseEntry("第四条", "dst", 3),
        )
        assertTrue(CustomPhraseStore.save(file, emptyList(), entries))

        val (hdr, loaded) = CustomPhraseStore.load(File(dir, "dicts/custom_phrase.tsv"))
        assertTrue(hdr.any { it.startsWith("# Hkrime table") })
        assertEquals(entries, loaded)

        val summary = CustomPhraseStore.summarize(file)
        assertTrue(summary.startsWith("共 4 条："))
        assertTrue(summary.contains("nhsj→你好世界"))
        assertTrue(summary.endsWith("等"))
    }

    @Test
    fun resolveFileFallsBackToRootWhenDictsMissing() {
        val dir = tempFolder.newFolder("rime_root_only")
        val rootFile = File(dir, "custom_phrase.txt")
        rootFile.writeText("测试\tcs\t1\n", Charsets.UTF_8)

        assertEquals(rootFile, CustomPhraseStore.resolveFile(dir.absolutePath))
    }
}
