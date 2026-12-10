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
        val all = words(2, 5, 0) + words(3, 5, 100) + words(4, 5, 200)
        val picked = TwelveKeySnapshotBuilder.recommendWords(all, emptyList())

        assertEquals(15, picked.size)
        assertEquals(all.map { it.text }, picked.map { it.text })
    }

    @Test
    fun recommendedLongSentencesAreCollapsedToSingleBest() {
        val long1 = CandidateItem(text = "今天天气真不错", comment = "", index = 0)
        val long2 = CandidateItem(text = "今天天气真好啊", comment = "", index = 1)
        val w2 = word(2, 0)
        val picked = TwelveKeySnapshotBuilder.recommendWords(listOf(long1, long2, w2), emptyList())

        assertEquals(listOf("今天天气真不错", w2.text), picked.map { it.text })
    }
}
