package com.hazukieq.hkrime.core.panel

import org.junit.Assert.assertEquals
import org.junit.Test

class NeuralLmRerankerTest {

    private fun cand(text: String, spanEnd: Int, code: String = "CBDIDDEC", index: Int = 0): CandidateItem =
        CandidateItem(
            text = text,
            comment = "",
            index = index,
            inputSpan = InputCodeSpan(code = code, end = spanEnd, reading = ""),
        )

    @Test
    fun `full span multi-char never mixes with shorter-span single chars`() {
        val bar = listOf(
            cand("美利坚", spanEnd = 8, index = 0),
            cand("美丽", spanEnd = 5, index = 1),
            cand("每", spanEnd = 3, index = 2),
            cand("美", spanEnd = 3, index = 3),
            cand("内", spanEnd = 3, index = 4),
            cand("每期跟", spanEnd = 8, index = 5),
        )
        // 僅允許同跨度 (end=8) 且同字長 (3 字) 的候選競爭，單字「每/美/內」與二字「美麗」絕不入池
        val slots = NeuralLmReranker.selectEligibleSlots(bar, cleanLen = 8)
        assertEquals(listOf(0, 5), slots)
    }

    @Test
    fun `single-char anchor still reranks competing same-span single chars`() {
        val bar = listOf(
            cand("每", spanEnd = 3, code = "CBI", index = 0),
            cand("美", spanEnd = 3, code = "CBI", index = 1),
            cand("内", spanEnd = 3, code = "CBI", index = 2),
            cand("未", spanEnd = 3, code = "CBI", index = 3),
        )
        val slots = NeuralLmReranker.selectEligibleSlots(bar, cleanLen = 3)
        assertEquals(listOf(0, 1, 2, 3), slots)
    }

    @Test
    fun `long sentence anchor only competes with same-span long sentences`() {
        val code = "A".repeat(22)
        val bar = listOf(
            cand("中国成功发射空间站", spanEnd = 22, code = code, index = 0),
            cand("中共成功发射空间站", spanEnd = 22, code = code, index = 1),
            cand("中国成功", spanEnd = 10, code = code, index = 2),
            cand("中", spanEnd = 4, code = code, index = 3),
        )
        val slots = NeuralLmReranker.selectEligibleSlots(bar, cleanLen = 22)
        assertEquals(listOf(0, 1), slots)
    }
}
