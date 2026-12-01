package com.hazukieq.hkrime.core.twelvekey

import com.hazukieq.hkrime.core.panel.InputCodeSpan
import com.hazukieq.hkrime.core.panel.SYNTHETIC_SEGMENT

import com.hazukieq.hkrime.core.multikey.CandidateSelection
import com.hazukieq.hkrime.core.multikey.CompositionSession
import com.hazukieq.hkrime.core.multikey.PreeditPresentation
import com.hazukieq.hkrime.core.panel.CandidateItem
import com.hazukieq.hkrime.core.panel.EngineCandidateSpan

import org.junit.Assert.*
import org.junit.BeforeClass
import org.junit.Test

/**
 * 路徑 B 輕輔助驗證：
 * 1. 已廢除逐鍵假詞合成（SYNTHETIC_SEGMENT），候選條 #0 永遠保持真實引擎候選；
 * 2. 未覆蓋尾碼由 PreeditPresentation 純展示具象化為可讀小寫拼音/首拼，不裸露原碼；
 * 3. 長句前綴成句保底（injectPrefixSentences）重綁 inputSpan 確保可點擊截斷，且候選條與面板分層配額。
 */
class LongCodeSynthTest {
    companion object {
        @JvmStatic
        @BeforeClass
        fun load() {
            OfflineDictionary.load()
        }
    }

    @Test
    fun unclosedTrailingKeyKeepsRealEngineFirstWithoutFakeSynthesis() {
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
        assertEquals("我敢肯定", first!!.text)
        assertTrue(snap.barItems.none { it.segment == SYNTHETIC_SEGMENT })
    }

    @Test
    fun preeditReadableCodeTranslatesUnclosedKeysWithoutRawLeak() {
        val rendered = PreeditPresentation.renderReadableCode("5we")
        assertTrue("應翻譯為小寫可讀拼音，實際: $rendered", rendered.isNotEmpty())
        assertFalse("不得殘留數字原碼: $rendered", rendered.any { it in '1'..'9' })
        assertFalse("不得殘留大寫鍵位原碼: $rendered", rendered.any { it in 'A'..'L' })
        assertTrue("應包含 th 聲母: $rendered", rendered.contains("th"))
    }

    @Test
    fun injectPrefixSentencesRebindsSpanForClickAndDifferentiatesBarVsPanel() {
        val fullCode = "1aia45e49i45i7i" // 15 鍵
        val base = listOf(
            CandidateItem(
                text = "我根本不知得车系",
                comment = "nga gen bun but zi det ca si",
                index = 0,
                inputSpan = InputCodeSpan(fullCode, fullCode.length, "nga gen bun but zi det ca si"),
            ),
            CandidateItem(
                text = "我",
                comment = "nga",
                index = 1,
                inputSpan = InputCodeSpan(fullCode, 2, "nga"),
            ),
        )
        // 模擬輸入過程中依次記錄下的 4 個里程碑（span.code 仍是當時的較短舊碼！）
        val p1 = CandidateItem("我根本", "nga gen bun", -1, inputSpan = InputCodeSpan(fullCode.substring(0, 6), 6, "nga gen bun"))
        val p2 = CandidateItem("我根本不", "nga gen bun but", -1, inputSpan = InputCodeSpan(fullCode.substring(0, 8), 8, "nga gen bun but"))
        val p3 = CandidateItem("我根本不知得", "nga gen bun but zi det", -1, inputSpan = InputCodeSpan(fullCode.substring(0, 11), 11, "nga gen bun but zi det"))
        val p4 = CandidateItem("我根本不知得其", "nga gen bun but zi det gi", -1, inputSpan = InputCodeSpan(fullCode.substring(0, 13), 13, "nga gen bun but zi det gi"))
        val prefixes = listOf(p4, p3, p2, p1)

        // 候選條：最多插 2 條（最長 + 間隔 >=2 字跳級退路）
        val bar = TwelveKeySnapshotBuilder.injectPrefixSentences(base, prefixes, fullCode, limit = 12, maxInject = 2, minGapChars = 2)
        assertEquals("我根本不知得车系", bar[0].text)
        assertEquals("我根本不知得其", bar[1].text)
        // 跳過只差 1 字的「我根本不知得」，給出差 >=2 字的「我根本不」
        assertEquals("我根本不", bar[2].text)
        assertEquals("我", bar[3].text)
        // 關鍵驗證：注入後 inputSpan 必須重綁到當前 fullCode，點擊校驗 consumedEnd 才能通過！
        assertEquals(fullCode, bar[1].inputSpan?.code)
        assertEquals(13, CandidateSelection.consumedEnd(bar[1], fullCode, CompositionSession.Origin.BAR))
        assertEquals(fullCode.substring(13), bar[1].restCode)

        // 展開面板：最多插 4 條完整里程碑
        val panel = TwelveKeySnapshotBuilder.injectPrefixSentences(base, prefixes, fullCode, limit = 20, maxInject = 4, minGapChars = 1)
        assertEquals(
            listOf("我根本不知得车系", "我根本不知得其", "我根本不知得", "我根本不", "我根本", "我"),
            panel.map { it.text },
        )
    }
}
