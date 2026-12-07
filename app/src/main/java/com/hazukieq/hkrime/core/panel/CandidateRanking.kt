package com.hazukieq.hkrime.core.panel

import com.hazukieq.hkrime.core.multikey.CompositionInput

/**
 * 候選條與面板排序純函數；裝配與 UI 不在此處。
 * 候選條以引擎/學習混排為基礎，首位優先完整原碼匹配；面板行最終合併與分檔由 PanelRow 負責。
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

    /** 含至少一個漢字（混合詞，如 `b站`、`QQ群`、`3D打印`）。 */
    fun containsCjk(text: String): Boolean =
        text.any { it.code in 0x3400..0x4DBF || it.code in 0x4E00..0x9FFF }

    /**
     * 推薦組的詞條判定：至少兩個字元且至少含一個漢字，允許 b站 等混合文字。
     * 純 ASCII 不作引擎推薦詞。
     */
    fun isWordLike(text: String): Boolean = text.length >= 2 && containsCjk(text)

    /** 單個漢字（段組只會從字典拿這種字）。ASCII/符號/顏文字一律不算。 */
    fun isSingleCjkChar(text: String): Boolean =
        text.length == 1 && (text[0].code in 0x3400..0x4DBF || text[0].code in 0x4E00..0x9FFF)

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
     * 按 comment 分組；空 comment 使用 blankReading。
     * 組間按讀音 token 數與字典序排序；最終面板排序由 PanelRow 流水線決定。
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
