package com.hazukieq.hkrime.core.twelvekey

import com.hazukieq.hkrime.core.multikey.CandidateInputBoundary
import com.hazukieq.hkrime.core.multikey.CompositionInput
import com.hazukieq.hkrime.core.multikey.InitialDisambiguation
import com.hazukieq.hkrime.core.multikey.MultiKeyProfile
import com.hazukieq.hkrime.core.multikey.PhoneticSelection

import com.hazukieq.hkrime.core.multikey.MultiKeySnapshotBuilder
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MultiKeyProfileTest {

    @After
    fun tearDown() {
        MultiKeyProfile.syllableSortModeOverrideForTest = null
        TwelveKeyPreedit.updateTokenBindings(emptyMap())
        TwelveKeyPreedit.updatePhonology(com.hazukieq.hkrime.core.multikey.PhonologySpec.DEFAULT_HAKKA)
        MultiKeyProfile.active = MultiKeyProfile.Hakka12Key
    }

    @Test
    fun mandarin9KeyPartialSelectionKeepsRemainingBaWithoutEarlyCommit() {
        MultiKeyProfile.active = MultiKeyProfile.Mandarin9Key
        val fullCode = "82453725322" // tai(824) ke(53) pa(72) le(53) ba(22)

        val end = CandidateInputBoundary.selectedInputEnd("tai ke pa le", fullCode)
        assertEquals(9, end)
        assertFalse(CompositionInput.coversFullCode(fullCode, end!!))
        assertEquals("22", CandidateInputBoundary.remainingCodeAfter("tai ke pa le", fullCode))

        // 確認完整串覆蓋
        val fullEnd = CandidateInputBoundary.selectedInputEnd("tai ke pa le ba", fullCode)
        assertEquals(11, fullEnd)
        assertTrue(CompositionInput.coversFullCode(fullCode, fullEnd!!))
    }

    @Test
    fun mandarin9KeyConfirmPhoneticAdvancesLeftRailStepByStep() {
        MultiKeyProfile.active = MultiKeyProfile.Mandarin9Key
        val fullCode = "82453725322"

        val step0 = TwelveKeySnapshotBuilder.confirmGroups(fullCode, emptyList()).map { it.reading }
        assertTrue("tai should appear in step 0: $step0", "tai" in step0)
        assertTrue("t should appear in step 0: $step0", "t" in step0)
        assertFalse("u must not appear as Mandarin initial", "u" in step0)

        val first = PhoneticSelection.resolve("tai", fullCode, initialOnly = false)!!
        assertEquals("824", first.code)
        assertEquals("53725322", PhoneticSelection.pending(fullCode, listOf(first)))

        val step1 = TwelveKeySnapshotBuilder.confirmGroups(fullCode, listOf(first)).map { it.reading }
        assertTrue("ke should appear after confirming tai: $step1", "ke" in step1)
        assertTrue("le should appear after confirming tai: $step1", "le" in step1)
        assertTrue("k should appear after confirming tai: $step1", "k" in step1)

        val second = PhoneticSelection.resolve("ke", "53725322", initialOnly = false)!!
        assertEquals("53", second.code)
        assertEquals("725322", PhoneticSelection.pending(fullCode, listOf(first, second)))

        val step2 = TwelveKeySnapshotBuilder.confirmGroups(fullCode, listOf(first, second)).map { it.reading }
        assertTrue("pa should appear after confirming tai+ke: $step2", "pa" in step2)
    }

    @Test
    fun mandarin9KeyWxyzMnoProducesOnlyValidSyllablesAndComboInitials() {
        MultiKeyProfile.active = MultiKeyProfile.Mandarin9Key
        val code = "96" // wxyz + mno

        assertEquals(listOf("wo", "yo"), MultiKeyProfile.Mandarin9Key.syllablesCompletingPrefix(code))
        assertEquals(listOf("w", "x", "y", "z"), InitialDisambiguation.choices(code))
        assertFalse(MultiKeyProfile.Mandarin9Key.allowLongCodeSynthesis)

        // 簡拼詞「我們」(wo men) 覆蓋完整 96
        assertEquals(2, CandidateInputBoundary.selectedInputEnd("wo men", code))
        assertEquals(2, CandidateInputBoundary.selectedInputEnd("zen me", code))

        // 確認首拼 w 後推進到 6（m/n/o）
        val w = PhoneticSelection.resolve("w", code, initialOnly = true)!!
        assertEquals("9", w.code)
        assertEquals("6", PhoneticSelection.pending(code, listOf(w)))
        assertEquals(listOf("m", "n", "o"), InitialDisambiguation.choices("6"))
        assertEquals("~w", PhoneticSelection.constraint(listOf(w)))
    }

    @Test
    fun hakka12KeyDynamicTokenBindingsDecoupleAppFromManualKeyEncodings() {
        OfflineDictionary.load()
        MultiKeyProfile.active = MultiKeyProfile.Hakka12Key
        // 模擬運行時從 librime Context::GetTokenBindings() 讀到的動態句柄（無需 'w'/'5'/'1' 佔位碼）
        TwelveKeyPreedit.updateTokenBindings(
            mapOf(
                'A' to listOf("th"),
                'B' to listOf("a", "b", "c"),
                'C' to listOf("m", "n", "o"),
                'D' to listOf("d", "e", "f"),
                'E' to listOf("v", "u", "r"),
            ),
        )
        val handles = "ABCDEC" // th-a-m d-u-n
        assertTrue(CompositionInput.isCodeString(handles))
        assertEquals("th", MultiKeyProfile.Hakka12Key.keyLetters('A'))
        assertEquals(listOf("th"), MultiKeyProfile.Hakka12Key.keyInitialUnits('A', isLast = false))
        assertEquals("ABC", TwelveKeyPreedit.codeOf("tham"))
        assertEquals("ABCDEC", TwelveKeyPreedit.codeOf("tham") + TwelveKeyPreedit.codeOf("dun"))
        assertEquals(listOf("tham", "than"), TwelveKeyPreedit.exactSyllables("ABC").filter { it == "than" || it == "tham" }.sorted())

        // 選擇「三」("tham") 後僅保留剩餘句柄 "DEC"，不依賴原始數字/字母占位
        val end = CandidateInputBoundary.selectedInputEnd("tham", handles)
        assertEquals(3, end)
        assertEquals("DEC", CandidateInputBoundary.remainingCodeAfter("tham", handles))

        // 首字簡拼首字母確認 ('A' -> ["th"]) 與長碼兜底字符解析
        assertEquals(listOf("th"), InitialDisambiguation.choices(handles))
        assertEquals("th", MultiKeyProfile.Hakka12Key.fallbackLetter('A'))
        assertEquals("u", MultiKeyProfile.Hakka12Key.fallbackLetter('E'))
    }

    @Test
    fun mandarin9KeyDynamicTokenBindingsDecoupleAppFromDigitEncodings() {
        MultiKeyProfile.active = MultiKeyProfile.Mandarin9Key
        TwelveKeyPreedit.updateTokenBindings(
            mapOf(
                'A' to listOf("t", "u", "v"),
                'B' to listOf("a", "b", "c"),
                'C' to listOf("g", "h", "i"),
                'D' to listOf("j", "k", "l"),
                'E' to listOf("d", "e", "f"),
            ),
        )
        val handles = "ABCDE" // t-a-i k-e
        assertTrue(CompositionInput.isCodeString(handles))
        assertEquals("tuv", MultiKeyProfile.Mandarin9Key.keyLetters('A'))
        assertEquals("ABC", MultiKeyProfile.Mandarin9Key.codeOf("tai"))
        assertEquals("ABCDE", MultiKeyProfile.Mandarin9Key.codeOf("tai") + MultiKeyProfile.Mandarin9Key.codeOf("ke"))
        assertTrue("tai" in MultiKeyProfile.Mandarin9Key.exactSyllables("ABC"))
        assertEquals(listOf("t"), InitialDisambiguation.choices(handles))

        val end = CandidateInputBoundary.selectedInputEnd("tai", handles)
        assertEquals(3, end)
        assertEquals("DE", CandidateInputBoundary.remainingCodeAfter("tai", handles))
        assertEquals(5, CandidateInputBoundary.selectedInputEnd("tai ke", handles))
    }

    @Test
    fun mandarin9KeyConfirmGroupsNeverReorderBetweenInitialAndSyllable() {
        MultiKeyProfile.active = MultiKeyProfile.Mandarin9Key
        TwelveKeyPreedit.updateTokenBindings(emptyMap())
        val code = "3" // def：e 為獨立音節，d/f 為聲母
        val initial = MultiKeySnapshotBuilder.confirmGroups(code, emptyList(), MultiKeyProfile.Mandarin9Key).map { it.reading }
        val afterE = MultiKeySnapshotBuilder.confirmGroups(
            code,
            listOf(PhoneticSelection("e", code, initialOnly = false)),
            MultiKeyProfile.Mandarin9Key,
        ).map { it.reading }
        val afterF = MultiKeySnapshotBuilder.confirmGroups(
            code,
            listOf(PhoneticSelection("f", code, initialOnly = true)),
            MultiKeyProfile.Mandarin9Key,
        ).map { it.reading }
        val afterD = MultiKeySnapshotBuilder.confirmGroups(
            code,
            listOf(PhoneticSelection("d", code, initialOnly = true)),
            MultiKeyProfile.Mandarin9Key,
        ).map { it.reading }
        assertEquals(listOf("d", "e", "f"), initial)
        assertEquals("選中 e 後順序必須恆定不重排", initial, afterE)
        assertEquals("再選中 f 後順序必須恆定不重排", initial, afterF)
        assertEquals("再選中 d 後順序必須恆定不重排", initial, afterD)
    }

    @Test
    fun resolveExactCodeLengthMatchesActualHandlesEvenWithOverlappingBindings() {
        val prev = MultiKeyProfile.active
        try {
            MultiKeyProfile.active = MultiKeyProfile.Mandarin9Key
            // 模擬歷史會話/跨鍵盤殘留重疊句柄：'B' 含 n/m，實際 9 鍵 'H' 也含 m/n/o
            TwelveKeyPreedit.updateTokenBindings(
                mapOf(
                    'B' to listOf("ng", "n", "m"),
                    'D' to listOf("g", "h", "i"),
                    'E' to listOf("w", "x", "y", "z"),
                    'F' to listOf("d", "e", "f"),
                    'H' to listOf("m", "n", "o"),
                ),
            )
            assertEquals(4, MultiKeyProfile.Mandarin9Key.resolveExactCodeLength("zhen", "EDFHFF"))
            assertEquals(2, MultiKeyProfile.Mandarin9Key.resolveExactCodeLength("me", "HFF"))
            assertEquals(3, MultiKeyProfile.Mandarin9Key.resolveExactCodeLength("zhe", "EDFHFF"))
        } finally {
            TwelveKeyPreedit.updateTokenBindings(emptyMap())
            MultiKeyProfile.active = prev
        }
    }

    @Test
    fun hakka12KeyAtomicOnsetBlocksCrossKeyNgWhileKeepingCodaNg() {
        OfflineDictionary.load()
        MultiKeyProfile.active = MultiKeyProfile.Hakka12Key
        TwelveKeyPreedit.updatePhonology(com.hazukieq.hkrime.core.multikey.PhonologySpec.DEFAULT_HAKKA)
        TwelveKeyPreedit.updateTokenBindings(
            mapOf(
                'A' to listOf("ng"),
                'B' to listOf("m", "n", "o"),
                'C' to listOf("g", "h", "i"),
                'D' to listOf("a", "b", "c"),
                'E' to listOf("v", "u", "r"),
            ),
        )
        // ni hau (mno + ghi + ghi + abc + vur) -> 絕不跨鍵拼出 ngia / ngh / ngi / ng
        val niHau = MultiKeyProfile.Hakka12Key.syllablesCompletingPrefix("BCCDE")
        assertTrue("應命中 mi 與 ni: $niHau", "mi" in niHau && "ni" in niHau)
        for (bad in listOf("ngia", "ngh", "ngi", "ng")) {
            assertFalse("不應由 mno+ghi 跨鍵拼出專屬聲母 $bad: $niHau", bad in niHau)
        }

        // 按專屬 ng 鍵 ('A') + ghi + abc -> 正常出 ngia / ngi / ngh / ng
        val withNgKey = MultiKeyProfile.Hakka12Key.syllablesCompletingPrefix("ACD")
        assertTrue("按專屬 ng 鍵應命中 ngia: $withNgKey", "ngia" in withNgKey)

        // 韻尾 -ng (mno + abc + mno + ghi -> mang) 正常工作
        val mang = MultiKeyProfile.Hakka12Key.syllablesCompletingPrefix("BDBC")
        assertTrue("單字母韻尾 -ng (mang) 應保留: $mang", "mang" in mang)
    }

    @Test
    fun syllableSortModeWeightVsAlphaAcrossHakkaAndMandarin() {
        OfflineDictionary.load()
        MultiKeyProfile.active = MultiKeyProfile.Hakka12Key
        val hakkaCode = "4ia4" // 含 mi/ni(2鍵高頻 CV) 與 mia/nia/niam(3~4鍵低頻)

        MultiKeyProfile.syllableSortModeOverrideForTest = "weight"
        val hakkaWeight = MultiKeyProfile.Hakka12Key.syllablesCompletingPrefix(hakkaCode)
        assertTrue("按常用度時 mi 應排在 mia 之前: $hakkaWeight", hakkaWeight.indexOf("mi") in 0 until hakkaWeight.indexOf("mia"))
        assertTrue("按常用度時 ni 應排在 niam 之前: $hakkaWeight", hakkaWeight.indexOf("ni") in 0 until hakkaWeight.indexOf("niam"))

        MultiKeyProfile.syllableSortModeOverrideForTest = "alpha"
        val hakkaAlpha = MultiKeyProfile.Hakka12Key.syllablesCompletingPrefix(hakkaCode)
        assertEquals("按字母序時應全局嚴格 a→z: $hakkaAlpha", hakkaAlpha.sorted(), hakkaAlpha)

        // 普通話 9 鍵同時接入兩種全局排序，且空的 initialOnlyTokens 允许 z+h 拼出 zh*
        val mandarinSpec = com.hazukieq.hkrime.core.multikey.PhonologySpec.fromJson(
            """{"present":true,"multigraphs":["zh","ch","sh"],"initialOnlyTokens":[],"zeroVowels":["a","e","o"]}""",
        )
        assertFalse(mandarinSpec.isInitialOnlyToken("zh"))

        MultiKeyProfile.active = MultiKeyProfile.Mandarin9Key
        MultiKeyProfile.syllableSortModeOverrideForTest = "weight"
        val manWeight = MultiKeyProfile.Mandarin9Key.syllablesCompletingPrefix("9426")
        assertTrue("9鍵應正常拼入 zhan/zhao（z+h不應被誤攔截）: $manWeight", "zhan" in manWeight && "zhao" in manWeight)
        assertTrue("9鍵按常用度時高頻短音節 yi 應排在 zha 前: $manWeight", manWeight.indexOf("yi") in 0 until manWeight.indexOf("zha"))

        MultiKeyProfile.syllableSortModeOverrideForTest = "alpha"
        val manAlpha = MultiKeyProfile.Mandarin9Key.syllablesCompletingPrefix("9426")
        assertEquals("9鍵按字母序應全局嚴格 a→z: $manAlpha", manAlpha.sorted(), manAlpha)
    }
}
