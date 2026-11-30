package com.hazukieq.hkrime.core.twelvekey

import org.junit.Assert.*
import org.junit.BeforeClass
import org.junit.Test

/** 過長編碼：找不到覆蓋全碼的詞時，按「每鍵第一個首拼單元」造一個組詞。 */
class LongCodeSynthTest {
    companion object {
        @JvmStatic
        @BeforeClass
        fun load() {
            OfflineDictionary.load()
        }
    }

    @Test
    fun synthTakesFirstInitialUnitPerKey() {
        val synth = TwelveKeySnapshotBuilder.synthesizeLongCode("5we")
        assertNotNull(synth)
        // kl→k、th 整段、d；reading 是單元串，text 是三個漢字。
        assertEquals("k th d", synth!!.comment)
        assertEquals(3, synth.text.length)
        assertTrue(synth.text.all { it.code in 0x3400..0x9FFF })
        assertEquals(SYNTHETIC_SEGMENT, synth.segment)
        // 組合聲母不拆：th 是單個單元。
        assertEquals(listOf("k", "th", "d"), synth.comment.split(" "))
    }

    @Test
    fun synthIsInsertedFirstWhenNoCandidateCoversWholeCode() {
        val code = "5we5we"
        val snap = TwelveKeySnapshotBuilder.build(
            TwelveKeySnapshotBuilder.Local(code, 0, code, "", code),
            applyLearning = false,
            candidatesOverride = emptyList(),
            wantGroups = false,
            mapFallbackLetters = true,
        )
        val first = snap.barItems.firstOrNull()
        assertNotNull("長碼無整串詞時必須有合成的組詞在條首", first)
        assertEquals(6, first!!.text.length)
        assertEquals("k th d k th d", first.comment)
        assertEquals(first.text, snap.previewText)
        // 右列推薦同樣以它開頭，preedit 不裸露原碼。
        assertEquals(first.text, snap.recommend.firstOrNull()?.text)
        assertFalse(snap.barItems.any { it.text == code })
    }

    @Test
    fun synthesisKeepsTheCandidateBarWithinTwelveItems() {
        val code = "5we5we"
        val snap = TwelveKeySnapshotBuilder.build(
            TwelveKeySnapshotBuilder.Local(code, 0, code, "", code),
            candidatesOverride = List(64) { index ->
                CandidateItem("候选$index", "ka", index,
                    engineSpan = EngineCandidateSpan(0, 1, "ka"))
            },
            wantGroups = false,
        )
        assertEquals(TwelveKeyTuning.BAR_ITEMS, snap.barItems.size)
        assertEquals(SYNTHETIC_SEGMENT, snap.barItems.first().segment)
        assertEquals((0 until 11).toList(), snap.barItems.drop(1).map { it.index })
    }

    @Test
    fun synthIsNotInsertedWhenAnEngineCandidateCoversWholeCode() {
        val code = "5we"
        val covered = CandidateItem(text = "看心的", comment = "k th d", index = 0)
        val snap = TwelveKeySnapshotBuilder.build(
            TwelveKeySnapshotBuilder.Local(code, 0, code, "", code),
            applyLearning = false,
            candidatesOverride = listOf(covered),
            wantGroups = false,
            mapFallbackLetters = true,
        )
        assertEquals("看心的", snap.barItems.firstOrNull()?.text)
        assertTrue(snap.barItems.none { it.segment == SYNTHETIC_SEGMENT })
    }

    @Test
    fun synthIsNotInsertedForFullSyllableLongSentence() {
        // 全拼長句（zung het nzin min kiung fo get）可完整切分為音節，不得造 23 字假詞劫持 preedit。
        val code = "834iie9yi44i45i34ie4ie9"
        val prefix = CandidateItem(text = "中", comment = "zung", index = 0,
            engineSpan = EngineCandidateSpan(0, 4, "zung"))
        val snap = TwelveKeySnapshotBuilder.build(
            TwelveKeySnapshotBuilder.Local(code, 0, code, "", code),
            applyLearning = false,
            candidatesOverride = listOf(prefix),
            wantGroups = false,
            mapFallbackLetters = true,
        )
        assertEquals("中", snap.barItems.firstOrNull()?.text)
        assertTrue(snap.barItems.none { it.segment == SYNTHETIC_SEGMENT })
    }

    @Test
    fun prefixTailCompletionPreservesBestPrefixOnUnclosedTrailingKey() {
        // 模擬輸入「我敢肯定」(1aia45e49i4, 11 鍵) 後再多打一個未閉合聲母鍵 `w` (th)
        val code = "1aia45e49i4w"
        val prefix = CandidateItem(
            text = "我敢肯定",
            comment = "nga gam ken tin",
            index = 0,
            engineSpan = EngineCandidateSpan(0, 11, "nga gam ken tin"),
        )
        val snap = TwelveKeySnapshotBuilder.build(
            TwelveKeySnapshotBuilder.Local(code, 0, code, "", code),
            applyLearning = false,
            candidatesOverride = listOf(prefix),
            wantGroups = false,
            mapFallbackLetters = true,
        )
        val first = snap.barItems.firstOrNull()
        assertNotNull(first)
        assertEquals(SYNTHETIC_SEGMENT, first!!.segment)
        // 必須保留完整前綴「我敢肯定」，而非退化成 12 個無意義單字
        assertTrue("應保留前綴「我敢肯定」，實際為 ${first.text}", first.text.startsWith("我敢肯定"))
        assertEquals(5, first.text.length)
        // preedit 讀音嚴格對齊已輸入碼位（末尾只出首拼 th，不洩露未輸入韻母）
        assertEquals("nga gam ken tin th", first.comment)
    }
}
