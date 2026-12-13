package com.hazukieq.hkrime.core.panel

import com.hazukieq.hkrime.core.multikey.CompositionInput

/**
 * 候選條與面板排序純函數；裝配與 UI 不在此處。
 * 候選條以引擎（+ 可選神經精排）順序為基礎，首位優先完整原碼匹配。
 */
object CandidateRanking {

    /** 首位優先取已證實覆蓋全部剩餘原碼的候選；其餘保序，不按顯示讀音或文字長度分區。 */
    fun preferCompleteFirst(ranked: List<CandidateItem>, code: String): List<CandidateItem> {
        val position = ranked.indexOfFirst { item ->
            item.inputSpan?.let { it.matches(code) && CompositionInput.coversFullCode(code, it.end) } == true
        }
        if (position <= 0) return ranked
        return listOf(ranked[position]) + ranked.filterIndexed { index, _ -> index != position }
    }

    /** 單個 Unicode 碼點是否屬於 CJK 漢字區（含 BMP、Ext-A、兼容漢字及 Ext-B..I 代理對漢字如「𠊎」）。 */
    fun isCjkCodePoint(cp: Int): Boolean =
        cp in 0x3400..0x4DBF ||
            cp in 0x4E00..0x9FFF ||
            cp in 0xF900..0xFAFF ||
            cp in 0x20000..0x323AF ||
            cp in 0x2F800..0x2FA1F

    /** 含至少一個漢字（混合詞，如 `b站`、`QQ群`、`3D打印`、含擴展區漢字如 `𠊎个`）。 */
    fun containsCjk(text: String): Boolean {
        var i = 0
        while (i < text.length) {
            val cp = text.codePointAt(i)
            if (isCjkCodePoint(cp)) return true
            i += Character.charCount(cp)
        }
        return false
    }

    /**
     * 推薦組的詞條判定：至少兩個 Unicode 字元且至少含一個漢字，允許 b站 等混合文字。
     * 純 ASCII 及單個擴展區漢字（如「𠊎」，UTF-16 長度 2 但僅 1 個碼點）不作多字詞。
     */
    fun isWordLike(text: String): Boolean =
        text.codePointCount(0, text.length) >= 2 && containsCjk(text)

    /** 單個漢字（含 Ext-B..I 代理對單字如「𠊎」）。ASCII/符號/Emoji/顏文字一律不算。 */
    fun isSingleCjkChar(text: String): Boolean =
        text.isNotEmpty() &&
            text.codePointCount(0, text.length) == 1 &&
            isCjkCodePoint(text.codePointAt(0))

    /** 判定文本是否包含非字母/數字/漢字的符號（用於區分 OpenCC 顏文字/Emoji 與 OpenCC 簡繁轉換詞）。 */
    fun hasNonTextSymbol(text: String): Boolean {
        var i = 0
        while (i < text.length) {
            val cp = text.codePointAt(i)
            if (!Character.isLetterOrDigit(cp) && !isCjkCodePoint(cp)) return true
            i += Character.charCount(cp)
        }
        return false
    }

    /**
     * 固定候選條：按文字去重並保序，過濾空文字後截斷到 barSize。
     * 輸入已完成引擎/學習混排；詞與單字同池競爭。
     */
    fun rankBar(
        ranked: List<CandidateItem>,
        barSize: Int = 12,
    ): List<CandidateItem> {
        if (ranked.isEmpty()) return ranked
        return fullBarOrder(ranked).asSequence()
            .filter { it.text.isNotEmpty() }
            .take(barSize)
            .toList()
    }

    /**
     * 按文字去重，保留首次出現項和輸入順序。
     * 候選條與推薦排序使用此基礎順序，推薦另按自身詞/單字配額取項。
     */
    fun fullBarOrder(ranked: List<CandidateItem>): List<CandidateItem> {
        if (ranked.isEmpty()) return ranked
        return ranked.distinctBy { it.text }
    }

    /**
     * 按 comment 分組；空 comment 使用 blankReading，組間按讀音 token 數與字典序排序。
     */
    fun groupCandidates(
        items: List<CandidateItem>,
        blankReading: String = "…",
        maxGroups: Int = 200,
    ): List<SyllableGroup> {
        if (items.isEmpty()) return emptyList()
        val grouped = LinkedHashMap<String, MutableList<CandidateItem>>()
        items.forEach { item ->
            if (item.text.isEmpty()) return@forEach
            val reading = if (item.comment.isBlank()) blankReading else item.comment
            grouped.getOrPut(reading) { ArrayList() }.add(item)
        }
        return grouped.entries.take(maxGroups).map { (reading, groupItems) ->
            SyllableGroup(
                reading = reading,
                syllables = if (reading == blankReading) emptyList() else {
                    reading.split(' ').filter { it.isNotBlank() }
                },
                items = groupItems,
            )
        }.sortedWith(
            // 讀音未知（comment 空）的組永遠排最後：它是兜底分組，不該擋在真正的單字組前面。
            compareBy(
                // 分檔依據 reading 的非空 token 數，與模型 syllables 容器長度無關。
                { if (it.syllables.isEmpty()) Int.MAX_VALUE else it.reading.split(' ').size },
                { it.reading.lowercase() },
            ),
        )
    }
}
