package com.hazukieq.hkrime.core.twelvekey

import com.hazukieq.hkrime.core.panel.CandidateItem

import org.junit.Assert.assertEquals
import org.junit.Test

class RecommendQuotaTest {
    private fun cjk(index: Int): String = (0x4E00 + index).toChar().toString()

    private fun word(len: Int, index: Int): CandidateItem {
        val text = when (len) {
            2 -> "字" + cjk(index)
            3 -> "字" + cjk(index) + "词"
            else -> "字" + cjk(index) + cjk(index + 200) + "词"
        }
        return CandidateItem(text = text, comment = "", index = index)
    }

    private fun words(len: Int, count: Int, base: Int): List<CandidateItem> =
        (0 until count).map { word(len, base + it) }

    @Test
    fun recommendedWordsPreserveStrictEngineOrderAcrossLengths() {
        val all = words(2, 5, 0) + words(3, 5, 100) + words(4, 4, 200)
        val picked = TwelveKeySnapshotBuilder.recommendWords(all, emptyList())

        assertEquals(10, picked.size)
        assertEquals((all.take(9) + all[10]).map { it.text }, picked.map { it.text })
    }

    @Test
    fun fourCharWordsAreCappedAtTwoToPreventScreenFlooding() {
        val all = words(4, 12, 0)
        val picked = TwelveKeySnapshotBuilder.recommendWords(all, emptyList())
        assertEquals(com.hazukieq.hkrime.core.panel.PanelTuning.RECOMMEND_WORDS_FOUR_PLUS, picked.size)
        assertEquals(2, picked.size)
    }

    @Test
    fun confirmedTwoSyllablesDropsPartialOverLongGarbageBeforeSingleChars() {
        fun spanItem(text: String, end: Int, idx: Int) = CandidateItem(
            text = text,
            comment = "",
            index = idx,
            sourceType = if (idx < 5) "sentence" else "phrase",
            inputSpan = com.hazukieq.hkrime.core.panel.InputCodeSpan(
                code = "HFBCAGEFCBEAGEF",
                end = end,
                reading = "",
            ),
        )
        val engineWords = listOf(
            spanItem("月影电影", end = 15, idx = 0),
            spanItem("热映电影", end = 15, idx = 1),
            spanItem("月正电影", end = 15, idx = 2),
            spanItem("月影天也", end = 13, idx = 3),
            spanItem("月影天", end = 11, idx = 4),
            spanItem("月影", end = 8, idx = 5),
            spanItem("热映", end = 8, idx = 6),
        )
        val firstChars = listOf(
            CandidateItem(text = "月", comment = "nziet", index = -1),
            CandidateItem(text = "热", comment = "nziet", index = -1),
        )
        val res = com.hazukieq.hkrime.core.panel.RecommendationLayer.confirmed(
            engineWords = engineWords,
            barEngineWords = engineWords,
            firstChars = firstChars,
            confirmedExactEnd = 8,
            codeLength = 15,
            exactCount = 2,
            wantGroups = true,
            remaining = "HFBCAGEFCBEAGEF",
        )
        val texts = res.recommend.map { it.text }
        assertEquals(listOf("月影电影", "热映电影", "月影", "热映", "月", "热"), texts)
    }

    @Test
    fun recommendedLongSentencesAreCollapsedToSingleBest() {
        val long1 = CandidateItem(text = "今天天气真不错", comment = "", index = 0)
        val long2 = CandidateItem(text = "今天天气真好啊", comment = "", index = 1)
        val w2 = word(2, 0)
        val picked = TwelveKeySnapshotBuilder.recommendWords(listOf(long1, long2, w2), emptyList())

        assertEquals(listOf("今天天气真不错", w2.text), picked.map { it.text })
    }

    @Test
    fun tier1TwoCharWordsAreCappedByPanelTuningSoSingleCharsStayReachable() {
        val manyTwoChar = words(2, 40, 0)
        val singles = listOf(
            CandidateItem(text = "雨", comment = "ji", index = 50),
            CandidateItem(text = "医", comment = "ji", index = 51),
        )
        val picked = TwelveKeySnapshotBuilder.recommendWords(manyTwoChar + singles, emptyList())
        val wordCount = picked.count { it.text.length >= 2 }
        val charTexts = picked.filter { it.text.length == 1 }.map { it.text }
        assertEquals(com.hazukieq.hkrime.core.panel.PanelTuning.RECOMMEND_WORDS_TWO, wordCount)
        assertEquals(listOf("雨", "医"), charTexts)
    }
}
