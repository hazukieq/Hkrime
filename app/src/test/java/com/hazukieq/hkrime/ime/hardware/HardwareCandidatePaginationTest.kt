package com.hazukieq.hkrime.ime.hardware

import com.hazukieq.hkrime.core.panel.CandidateItem
import com.hazukieq.hkrime.core.panel.EngineCandidateSpan
import com.hazukieq.hkrime.core.panel.InputPipeline
import com.hazukieq.hkrime.core.panel.RecommendationLayer
import com.hazukieq.hkrime.data.KeyboardLayoutResolver
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HardwareCandidatePaginationTest {

    @Test
    fun supportsAll26KeyTypesAndExplicitPhysicMarker() {
        assertTrue(KeyboardLayoutResolver.supportsPhysicalKeyboard(listOf("qwerty")))
        assertTrue(KeyboardLayoutResolver.supportsPhysicalKeyboard(listOf("wubi")))
        assertTrue(KeyboardLayoutResolver.supportsPhysicalKeyboard(listOf("bopomofo")))
        assertTrue(KeyboardLayoutResolver.supportsPhysicalKeyboard(listOf("english")))
        assertTrue(KeyboardLayoutResolver.supportsPhysicalKeyboard(listOf("12key", "physic")))
        assertTrue(KeyboardLayoutResolver.supportsPhysicalKeyboard(listOf("physical")))
        assertFalse(KeyboardLayoutResolver.supportsPhysicalKeyboard(listOf("12key")))
        assertFalse(KeyboardLayoutResolver.supportsPhysicalKeyboard(listOf("9key")))
        assertFalse(KeyboardLayoutResolver.supportsPhysicalKeyboard(listOf("stroke")))
    }

    @Test
    fun isolatesPhoneticPipelinesFromTableAndGenericPipelines() {
        assertTrue(HardwareCandidateSource.shouldUseUnifiedLayer(InputPipeline.PHONETIC_QWERTY))
        assertTrue(HardwareCandidateSource.shouldUseUnifiedLayer(InputPipeline.DOUBLE_PINYIN))
        assertFalse(HardwareCandidateSource.shouldUseUnifiedLayer(InputPipeline.TABLE))
        assertFalse(HardwareCandidateSource.shouldUseUnifiedLayer(InputPipeline.GENERIC_DIRECT))
    }

    @Test
    fun slicesPagesAndClampsBoundariesCorrectly() {
        val first = HardwareCandidatePagination.slice(
            totalCount = 12,
            pageSize = 5,
            pageNo = 0,
            highlightedSlot = 2,
            hasMoreEngine = false,
        )
        assertEquals(0, first.pageNo)
        assertEquals(0, first.startIndex)
        assertEquals(5, first.endExclusive)
        assertEquals(2, first.highlightedSlot)
        assertFalse(first.isLastPage)

        val last = HardwareCandidatePagination.slice(
            totalCount = 12,
            pageSize = 5,
            pageNo = 2,
            highlightedSlot = 4,
            hasMoreEngine = false,
        )
        assertEquals(2, last.pageNo)
        assertEquals(10, last.startIndex)
        assertEquals(12, last.endExclusive)
        assertEquals(1, last.highlightedSlot)
        assertTrue(last.isLastPage)

        val lastWithMore = HardwareCandidatePagination.slice(
            totalCount = 12,
            pageSize = 5,
            pageNo = 2,
            highlightedSlot = 0,
            hasMoreEngine = true,
        )
        assertFalse(lastWithMore.isLastPage)
    }

    @Test
    fun movesHighlightAcrossPageBoundaries() {
        assertEquals(1 to 0, HardwareCandidatePagination.moveHighlight(12, 5, 0, 4, +1))
        assertEquals(0 to 4, HardwareCandidatePagination.moveHighlight(12, 5, 1, 0, -1))
        assertEquals(0 to 0, HardwareCandidatePagination.moveHighlight(12, 5, 0, 0, -1))
        assertEquals(2 to 1, HardwareCandidatePagination.moveHighlight(12, 5, 2, 1, +1))
    }

    @Test
    fun directBarPreservesUserPromotedSingleCharAheadOfMultiCharWords() {
        val raw = listOf(
            CandidateItem(text = "了", comment = "le", index = 0, engineSpan = EngineCandidateSpan(0, 2, "le"), isUserPhrase = true, sourceType = "user_phrase"),
            CandidateItem(text = "老二", comment = "l e", index = 1, engineSpan = EngineCandidateSpan(0, 2, "l e"), sourceType = "phrase"),
            CandidateItem(text = "(ง •̀_•́)ง", comment = "", index = 2, engineSpan = EngineCandidateSpan(0, 2, ""), openccModified = true, sourceType = "phrase"),
            CandidateItem(text = "乐", comment = "le", index = 3, engineSpan = EngineCandidateSpan(0, 2, "le"), sourceType = "phrase"),
            CandidateItem(text = "半截拼句测试", comment = "", index = 4, engineSpan = EngineCandidateSpan(0, 1, ""), sourceType = "sentence"),
        )
        val out = RecommendationLayer.directBar(raw, remaining = "le", consumedEnd = 0, limit = 64)
        assertEquals(listOf("了", "老二", "乐", "(ง •̀_•́)ง"), out.map { it.text })
    }

    @Test
    fun candidateCommentPolicySupportsAutoOffAndShow() {
        // Off: always hidden even when plenty of space
        assertEquals(
            "",
            HardwareCandidateCommentPolicy.resolveComment(
                mode = HardwareCandidateCommentPolicy.MODE_OFF,
                comment = "liau",
                textWidth = 30f,
                commentWidthWithGap = 25f,
                maxUnscrolledWidth = 200f,
            ),
        )
        // Show: always shown even when exceeding unscrolled width
        assertEquals(
            "liau",
            HardwareCandidateCommentPolicy.resolveComment(
                mode = HardwareCandidateCommentPolicy.MODE_SHOW,
                comment = "liau",
                textWidth = 190f,
                commentWidthWithGap = 35f,
                maxUnscrolledWidth = 200f,
            ),
        )
        // Auto: shown when fitting within unscrolled width, hidden when overflowing
        assertEquals(
            "liau",
            HardwareCandidateCommentPolicy.resolveComment(
                mode = HardwareCandidateCommentPolicy.MODE_AUTO,
                comment = "liau",
                textWidth = 120f,
                commentWidthWithGap = 40f,
                maxUnscrolledWidth = 200f,
            ),
        )
        assertEquals(
            "",
            HardwareCandidateCommentPolicy.resolveComment(
                mode = HardwareCandidateCommentPolicy.MODE_AUTO,
                comment = "liau",
                textWidth = 175f,
                commentWidthWithGap = 40f,
                maxUnscrolledWidth = 200f,
            ),
        )
    }
}
