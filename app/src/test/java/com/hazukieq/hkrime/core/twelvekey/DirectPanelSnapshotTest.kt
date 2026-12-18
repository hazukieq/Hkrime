package com.hazukieq.hkrime.core.twelvekey

import com.hazukieq.hkrime.core.multikey.MultiKeyProfile
import com.hazukieq.hkrime.core.multikey.PreeditPresentation
import com.hazukieq.hkrime.core.panel.CandidateItem
import com.hazukieq.hkrime.core.panel.EngineCandidateSpan

import com.hazukieq.hkrime.core.panel.DirectPanelSnapshotBuilder
import com.hazukieq.hkrime.core.panel.EngineLocalState
import com.hazukieq.hkrime.core.panel.PanelMode
import com.hazukieq.hkrime.core.panel.PanelNavigation
import com.hazukieq.hkrime.core.panel.RECOMMEND_SEGMENT
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DirectPanelSnapshotTest {

    @Test
    fun mandarinRimeIceGroupsByPreeditSpanAndKeepsLeftRailVisible() {
        val local = TwelveKeySnapshotBuilder.Local(
            input = "nihao",
            consumedEnd = 0,
            remaining = "nihao",
            segmentsKey = "",
            rawPreedit = "ni hao",
        )
        val engineCandidates = listOf(
            CandidateItem("你好", "", 0, engineSpan = EngineCandidateSpan(0, 5, "")),
            CandidateItem("拟好", "", 1, engineSpan = EngineCandidateSpan(0, 5, "")),
            CandidateItem("你", "", 2, engineSpan = EngineCandidateSpan(0, 2, "")),
            CandidateItem("泥", "", 3, engineSpan = EngineCandidateSpan(0, 2, "")),
        )
        val snap = DirectPanelSnapshotBuilder.build(
            local = local,
            candidatesOverride = engineCandidates,
        )

        assertFalse(snap.phoneticNavigation)
        assertEquals(listOf("全部", "ni"), snap.groups.map { it.reading })
        assertEquals(listOf("你好", "拟好", "你", "泥"), snap.groups[0].items.map { it.text })
        assertEquals(listOf("你", "泥"), snap.groups[1].items.map { it.text })
    }

    @Test
    fun ipaCompletionSuffixCommentsDoNotExplodeLeftRailIntoSingleItemGroups() {
        val local = TwelveKeySnapshotBuilder.Local(
            input = "n",
            consumedEnd = 0,
            remaining = "n",
            segmentsKey = "",
            rawPreedit = "n",
        )
        val engineCandidates = listOf(
            CandidateItem("n", "n", 0, engineSpan = EngineCandidateSpan(0, 1, "n")),
            CandidateItem("ŋ", "ng", 1, engineSpan = EngineCandidateSpan(0, 1, "ng")),
            CandidateItem("ȵ", "nj", 2, engineSpan = EngineCandidateSpan(0, 1, "nj")),
            CandidateItem("ɲ", "nn", 3, engineSpan = EngineCandidateSpan(0, 1, "nn")),
            CandidateItem("ⁿ", "nq", 4, engineSpan = EngineCandidateSpan(0, 1, "nq")),
        )
        val snap = DirectPanelSnapshotBuilder.build(
            local = local,
            candidatesOverride = engineCandidates,
        )

        assertEquals(listOf("全部", "精确", "+ g", "+ j", "+ n", "+ q"), snap.groups.map { it.reading })
        assertEquals(5, snap.groups[0].items.size)
        assertEquals(listOf("n"), snap.groups[1].items.map { it.text })
        assertEquals(listOf("ŋ"), snap.groups[2].items.map { it.text })
        assertEquals(
            listOf("n", "ng", "nj", "nn", "nq"),
            snap.groups[0].items.map { it.comment },
        )
    }

    @Test
    fun phoneticCommentSchemaGroupsBySharedReadings() {
        val local = TwelveKeySnapshotBuilder.Local(
            input = "64",
            consumedEnd = 0,
            remaining = "64",
            segmentsKey = "",
            rawPreedit = "64",
        )
        val engineCandidates = listOf(
            CandidateItem("你", "ni", 0, engineSpan = EngineCandidateSpan(0, 2, "ni")),
            CandidateItem("泥", "ni", 1, engineSpan = EngineCandidateSpan(0, 2, "ni")),
            CandidateItem("米", "mi", 2, engineSpan = EngineCandidateSpan(0, 2, "mi")),
            CandidateItem("迷", "mi", 3, engineSpan = EngineCandidateSpan(0, 2, "mi")),
        )
        val snap = DirectPanelSnapshotBuilder.build(
            local = local,
            candidatesOverride = engineCandidates,
        )

        assertEquals(listOf("全部", "ni", "mi"), snap.groups.map { it.reading })
    }

    @Test
    fun tildeCompletionSuffixKeepsRailLabelAndExpandsRightCardToFullCode() {
        val local = TwelveKeySnapshotBuilder.Local(
            input = "pa",
            consumedEnd = 0,
            remaining = "pa",
            segmentsKey = "",
            rawPreedit = "pa",
        )
        val engineCandidates = listOf(
            CandidateItem("𢥣", "~'ji", 0, engineSpan = EngineCandidateSpan(0, 2, "~'ji")),
            CandidateItem("甲", "~i'mu", 1, engineSpan = EngineCandidateSpan(0, 2, "~i'mu")),
            CandidateItem("乙", "~i'mu", 2, engineSpan = EngineCandidateSpan(0, 2, "~i'mu")),
        )
        val snap = DirectPanelSnapshotBuilder.build(
            local = local,
            candidatesOverride = engineCandidates,
        )

        assertEquals(listOf("全部", "+ '", "+ i"), snap.groups.map { it.reading })
        assertEquals("pa'ji", snap.groups[1].items[0].comment)
        assertEquals(listOf("pai'mu", "pai'mu"), snap.groups[2].items.map { it.comment })
    }

    @Test
    fun radicalPinyinUniqueCompletionCommentsGroupByNextKeyConsistently() {
        val local = TwelveKeySnapshotBuilder.Local(
            input = "gu",
            consumedEnd = 0,
            remaining = "gu",
            segmentsKey = "",
            rawPreedit = "gu",
        )
        val engineCandidates = listOf(
            CandidateItem("𱉔", "~'e", 0, engineSpan = EngineCandidateSpan(0, 2, "~'e")),
            CandidateItem("𰏶", "~'ba", 1, engineSpan = EngineCandidateSpan(0, 2, "~'ba")),
            CandidateItem("𭙤", "~o'gui", 2, engineSpan = EngineCandidateSpan(0, 2, "~o'gui")),
        )
        val snap = DirectPanelSnapshotBuilder.build(
            local = local,
            candidatesOverride = engineCandidates,
        )

        assertEquals(listOf("全部", "+ '", "+ o"), snap.groups.map { it.reading })
    }

    @Test
    fun t9EmojiWithoutCommentStaysInAllGroupWithoutNumericRailPollution() {
        val local = TwelveKeySnapshotBuilder.Local(
            input = "64426",
            consumedEnd = 0,
            remaining = "64426",
            segmentsKey = "",
            rawPreedit = "64 426",
        )
        val engineCandidates = listOf(
            CandidateItem("你好", "ni hao", 0, engineSpan = EngineCandidateSpan(0, 5, "ni hao")),
            CandidateItem("👋", "", 1, engineSpan = EngineCandidateSpan(0, 5, "")),
            CandidateItem("拟好", "ni hao", 2, engineSpan = EngineCandidateSpan(0, 5, "ni hao")),
            CandidateItem("蜜柑", "mi gan", 3, engineSpan = EngineCandidateSpan(0, 5, "mi gan")),
        )
        val snap = DirectPanelSnapshotBuilder.build(
            local = local,
            candidatesOverride = engineCandidates,
        )

        assertEquals(listOf("全部", "ni hao", "mi gan"), snap.groups.map { it.reading })
        assertEquals(listOf("你好", "👋", "拟好", "蜜柑"), snap.groups[0].items.map { it.text })
        assertEquals("表情", snap.groups[0].items[1].comment)
    }

    @Test
    fun nineKeyPreeditMaterializesOnlyTypedCodePositionsLikeTwelveKey() {
        assertEquals("min j", PreeditPresentation.materializeSegmentedPreedit("646 5", "min jian"))
        assertEquals("min ji", PreeditPresentation.materializeSegmentedPreedit("646 54", "min jian"))
        assertEquals("ni hao", PreeditPresentation.materializeSegmentedPreedit("64 426", "ni hao"))
        assertEquals("n h", PreeditPresentation.materializeSegmentedPreedit("6 4", "ni hao"))
        assertEquals("min j 2", PreeditPresentation.materializeSegmentedPreedit("646 5 2", "min jian"))
    }

    @Test
    fun nineKeyTokenSetPreeditDecodesUncoveredHandleTail() {
        val bindings = mapOf(
            'A' to listOf("a", "b", "c"),
            'B' to listOf("d", "e", "f"),
            'C' to listOf("g", "h", "i"),
            'D' to listOf("j", "k", "l"),
            'E' to listOf("m", "n", "o"),
            'F' to listOf("p", "q", "r", "s"),
            'G' to listOf("t", "u", "v"),
            'H' to listOf("w", "x", "y", "z"),
        )
        com.hazukieq.hkrime.core.twelvekey.TwelveKeyPreedit.updateTokenBindings(bindings)
        try {
            val rendered = MultiKeyProfile.Mandarin9Key.rewritePreedit(
                raw = "ni haoEC\u2038",
                firstText = "你好",
                firstComment = "ni hao",
                rawInput = "ECAECEC",
            )!!
            assertFalse("Raw 9-key handles must not leak: $rendered", rendered.any { it in 'A'..'Z' })
            assertTrue("Should keep matched prefix and decode tail: $rendered", rendered.startsWith("ni hao "))

            // 尾碼緊貼在已解碼音節後（如 deD / zengG）：拆出空格並具象化，且不得被更長的首候選音節（deng）吞併
            assertEquals(
                "hui hua li bie de j",
                MultiKeyProfile.Mandarin9Key.rewritePreedit(
                    raw = "hui hua li bie deD\u2038",
                    firstText = "会话离别得",
                    firstComment = "hui hua li bie de",
                    rawInput = "BEBBECGBCBFFFD",
                ),
            )
            assertEquals(
                "hui hua li bie de j",
                MultiKeyProfile.Mandarin9Key.rewritePreedit(
                    raw = "hui hua li bie deD\u2038",
                    firstText = "会话离别等",
                    firstComment = "hui hua li bie deng",
                    rawInput = "BEBBECGBCBFFFD",
                ),
            )
            assertEquals(
                "hui hua li bie de zeng t",
                MultiKeyProfile.Mandarin9Key.rewritePreedit(
                    raw = "hui hua li bie de zengG\u2038",
                    firstText = "会话离别得增",
                    firstComment = "hui hua li bie de zeng",
                    rawInput = "BEBBECGBCBFFFDFABG",
                ),
            )
        } finally {
            com.hazukieq.hkrime.core.twelvekey.TwelveKeyPreedit.updateTokenBindings(emptyMap())
        }
        // 數字 9 鍵（未啟用 tokenBindings）同樣不得把尾碼數字貼在音節後裸露
        assertEquals(
            "hui hua li bie de w",
            MultiKeyProfile.Mandarin9Key.rewritePreedit(
                raw = "hui hua li bie de9\u2038",
                firstText = "会话离别得",
                firstComment = "hui hua li bie de",
                rawInput = "48448254243339",
            ),
        )
    }

    @Test
    fun terraPinyinTonesAndCjkExtBHanziNeverMisclassifiedAsEmoji() {
        val local = TwelveKeySnapshotBuilder.Local(
            input = "wo,men/",
            consumedEnd = 0,
            remaining = "wo,men/",
            segmentsKey = "",
            rawPreedit = "wǒ mén",
        )
        val extBChar = String(Character.toChars(0x20BB6)) // CJK Extension B 漢字
        val snap = DirectPanelSnapshotBuilder.build(
            local = local,
            candidatesOverride = listOf(
                CandidateItem("我們", "", 0, engineSpan = EngineCandidateSpan(0, 7, "")),
                CandidateItem("我", "", 1, engineSpan = EngineCandidateSpan(0, 3, "")),
                CandidateItem(extBChar, "", 2, engineSpan = EngineCandidateSpan(0, 3, "")),
            ),
        )
        assertEquals(listOf("全部", "wǒ"), snap.groups.map { it.reading })
        assertEquals(listOf("我", extBChar), snap.groups[1].items.map { it.text })
        assertEquals("wǒ mén", snap.recommend[0].comment)
        assertEquals("wǒ", snap.recommend[1].comment)
        assertEquals("wǒ", snap.recommend[2].comment)
    }

    @Test
    fun exactFirstCandidateInWubiAndStrokeKeepsAnnotation() {
        val strokeLocal = TwelveKeySnapshotBuilder.Local(
            input = "hs",
            consumedEnd = 0,
            remaining = "hs",
            segmentsKey = "",
            rawPreedit = "⼀⼁",
        )
        val strokeSnap = DirectPanelSnapshotBuilder.build(
            local = strokeLocal,
            candidatesOverride = listOf(
                CandidateItem("一", "", 0, engineSpan = EngineCandidateSpan(0, 1, "")),
                CandidateItem("丁", "⼁", 1, engineSpan = EngineCandidateSpan(0, 2, "⼁")),
                CandidateItem("下", "⼁", 2, engineSpan = EngineCandidateSpan(0, 2, "⼁")),
            ),
        )
        assertEquals("⼀", strokeSnap.recommend[0].comment)

        val wubiLocal = TwelveKeySnapshotBuilder.Local(
            input = "a",
            consumedEnd = 0,
            remaining = "a",
            segmentsKey = "",
            rawPreedit = "a",
        )
        val wubiSnap = DirectPanelSnapshotBuilder.build(
            local = wubiLocal,
            candidatesOverride = listOf(
                CandidateItem("工", "", 0, engineSpan = EngineCandidateSpan(0, 1, "")),
                CandidateItem("式", "~a", 1, engineSpan = EngineCandidateSpan(0, 1, "~a")),
                CandidateItem("匿", "~a", 2, engineSpan = EngineCandidateSpan(0, 1, "~a")),
            ),
        )
        assertEquals("a", wubiSnap.recommend[0].comment)
        assertEquals("aa", wubiSnap.recommend[1].comment)

        // 引擎已返回完整編碼註釋時（五筆 wo -> wo / wov / woy），不得重複拼接成 wowo
        val wubiFullLocal = TwelveKeySnapshotBuilder.Local(
            input = "wo",
            consumedEnd = 0,
            remaining = "wo",
            segmentsKey = "",
            rawPreedit = "wo",
        )
        val wubiFullSnap = DirectPanelSnapshotBuilder.build(
            local = wubiFullLocal,
            candidatesOverride = listOf(
                CandidateItem("伙", "wo", 0, engineSpan = EngineCandidateSpan(0, 2, "wo")),
                CandidateItem("偻", "wov", 1, engineSpan = EngineCandidateSpan(0, 2, "wov")),
                CandidateItem("侉", "woy", 2, engineSpan = EngineCandidateSpan(0, 2, "woy")),
            ),
        )
        assertEquals(listOf("全部", "精确", "+ v", "+ y"), wubiFullSnap.groups.map { it.reading })
        assertEquals(listOf("wo", "wov", "woy"), wubiFullSnap.recommend.map { it.comment })

        // 單候選帶聲調（地球拼音 wo -> wǒ），不得重複拼接成 wowǒ
        val terraSingleSnap = DirectPanelSnapshotBuilder.build(
            local = wubiFullLocal,
            candidatesOverride = listOf(
                CandidateItem("我", "wǒ", 0, engineSpan = EngineCandidateSpan(0, 2, "wǒ")),
            ),
        )
        assertEquals(listOf("wǒ"), terraSingleSnap.recommend.map { it.comment })
    }

    @Test
    fun hasMoreIsFalseWhenTotalCountIsAtOrBelow400AndTrueOnlyWhenMoreExist() {
        val local = TwelveKeySnapshotBuilder.Local(
            input = "wo",
            consumedEnd = 0,
            remaining = "wo",
            segmentsKey = "",
            rawPreedit = "wo",
        )
        fun makeItems(n: Int) = (0 until n).map { idx ->
            CandidateItem((0x4E00 + idx).toChar().toString(), "wo", idx, engineSpan = EngineCandidateSpan(0, 2, "wo"))
        }

        val limit = TwelveKeyTuning.CONFIRM_RECOMMEND_LIMIT
        val snapExact = DirectPanelSnapshotBuilder.build(
            local = local,
            maxCandidates = limit,
            candidatesOverride = makeItems(limit),
        )
        assertFalse(snapExact.hasMore)

        val snapMore = DirectPanelSnapshotBuilder.build(
            local = local,
            maxCandidates = limit,
            candidatesOverride = makeItems(limit + 1),
        )
        assertTrue(snapMore.hasMore)
        assertEquals(limit, snapMore.recommend.size)
    }

    @Test
    fun phoneticQwertyPanelUsesUnifiedRecommendationLayerQuotas() {
        val local = EngineLocalState(
            input = "zhonghuarenmin",
            consumedEnd = 0,
            remaining = "zhonghuarenmin",
            segmentsKey = "",
            rawPreedit = "zhong hua ren min",
        )
        val candidates = listOf(
            CandidateItem("中华人民", "zhong hua ren min", 0, engineSpan = EngineCandidateSpan(0, 14, "zhong hua ren min"), sourceType = "sentence"),
            CandidateItem("中华人", "zhong hua ren", 1, engineSpan = EngineCandidateSpan(0, 11, "zhong hua ren"), sourceType = "sentence"),
            CandidateItem("中华", "zhong hua", 2, engineSpan = EngineCandidateSpan(0, 8, "zhong hua"), sourceType = "phrase"),
            CandidateItem("重华", "zhong hua", 3, engineSpan = EngineCandidateSpan(0, 8, "zhong hua"), sourceType = "phrase"),
            CandidateItem("中", "zhong", 4, engineSpan = EngineCandidateSpan(0, 5, "zhong"), sourceType = "table"),
            CandidateItem("重", "zhong", 5, engineSpan = EngineCandidateSpan(0, 5, "zhong"), sourceType = "table"),
            CandidateItem("(๑•̀ㅂ•́)و✧", "zhong", 6, engineSpan = EngineCandidateSpan(0, 5, "zhong"), openccModified = true, sourceType = "simplified"),
        )
        val snap = DirectPanelSnapshotBuilder.build(
            local = local,
            candidatesOverride = candidates,
            pipeline = com.hazukieq.hkrime.core.panel.InputPipeline.PHONETIC_QWERTY,
            firstSyllableOptionsOverride = "5|zhong",
        )
        val texts = snap.recommend.map { it.text }
        assertTrue("覆盖全码整句保留", "中华人民" in texts)
        assertFalse("未覆盖全码的半截拼句应被统一抽象层淘汰", "中华人" in texts)
        assertEquals("OpenCC 颜文字应沉底", "(๑•̀ㅂ•́)و✧", texts.last())
    }

    @Test
    fun directModeNeverFoldsMultiSyllableGroupsIntoFirstSyllable() {
        val local = EngineLocalState(
            input = "zhonghuarenmingongheguo",
            consumedEnd = 0,
            remaining = "zhonghuarenmingongheguo",
            segmentsKey = "",
            rawPreedit = "zhong hua ren min gong he guo",
        )
        val candidates = listOf(
            CandidateItem("中华人民共和国", "", 0, engineSpan = EngineCandidateSpan(0, 23, "")),
            CandidateItem("中华人民", "", 1, engineSpan = EngineCandidateSpan(0, 14, "")),
            CandidateItem("中华", "", 2, engineSpan = EngineCandidateSpan(0, 8, "")),
            CandidateItem("中", "", 3, engineSpan = EngineCandidateSpan(0, 5, "")),
        )
        val snap = DirectPanelSnapshotBuilder.build(local = local, candidatesOverride = candidates)
        assertEquals(PanelMode.DIRECT, snap.mode)

        val nav = PanelNavigation()
        nav.submit(snap)
        // 26 鍵推進模式：左列頂部固定「全部」（完全編碼候選），其下僅顯示當前待選首音節 `zhong`（選單字）
        assertEquals(listOf("全部", "zhong"), nav.groups.map { it.reading })
        assertEquals(listOf("中华人民共和国", "中华人民", "中华", "中"), nav.groups[0].items.map { it.text })
        assertEquals(listOf("中"), nav.groups[1].items.map { it.text })
    }

    @Test
    fun directModePartialSelectionSlicesRemainingSyllablesCleanly() {
        val local = EngineLocalState(
            input = "zhonghuarenmingongheguo",
            consumedEnd = 8,
            remaining = "renmingongheguo",
            segmentsKey = "0,8,2,8,23,1",
            rawPreedit = "中华 ren min gong he guo",
        )
        val candidates = listOf(
            CandidateItem("人民共和国", "", 0, engineSpan = EngineCandidateSpan(8, 23, "")),
            CandidateItem("人民", "", 1, engineSpan = EngineCandidateSpan(8, 14, "")),
            CandidateItem("人", "", 2, engineSpan = EngineCandidateSpan(8, 11, "")),
        )
        val snap = DirectPanelSnapshotBuilder.build(local = local, candidatesOverride = candidates)
        val nav = PanelNavigation()
        nav.submit(snap)
        // 選完「中华」後左列固定「全部」+ 推進後當前首音節 `ren`
        assertEquals(listOf("全部", "ren"), nav.groups.map { it.reading })
        assertEquals(listOf("人"), nav.groups[1].items.map { it.text })
        assertEquals("ren min gong he guo", snap.recommend[0].comment)
        assertEquals("ren min", snap.recommend[1].comment)
        assertEquals("ren", snap.recommend[2].comment)
    }

    @Test
    fun directModeAbbrevInputWithSharedCommentsStillShowsCleanSyllableRail() {
        val local = EngineLocalState(
            input = "zg",
            consumedEnd = 0,
            remaining = "zg",
            segmentsKey = "",
            rawPreedit = "z g",
        )
        val candidates = listOf(
            CandidateItem("最高", "zui gao", 0, engineSpan = EngineCandidateSpan(0, 2, "zui gao")),
            CandidateItem("最搞", "zui gao", 1, engineSpan = EngineCandidateSpan(0, 2, "zui gao")),
            CandidateItem("资格", "zi ge", 2, engineSpan = EngineCandidateSpan(0, 2, "zi ge")),
            CandidateItem("足够", "zu gou", 3, engineSpan = EngineCandidateSpan(0, 2, "zu gou")),
            CandidateItem("在", "zai", 4, engineSpan = EngineCandidateSpan(0, 1, "zai")),
            CandidateItem("中", "zhong", 5, engineSpan = EngineCandidateSpan(0, 1, "zhong")),
        )
        val snap = DirectPanelSnapshotBuilder.build(local = local, candidatesOverride = candidates)
        val nav = PanelNavigation()
        nav.submit(snap)
        // 輸入 z g 時左列只顯示「全部」+ 當前首音節 `z`，絕不混入 `zui gao / zi ge`
        assertEquals(listOf("全部", "z"), nav.groups.map { it.reading })
        assertEquals(listOf("在", "中"), nav.groups[1].items.map { it.text })
    }

    @Test
    fun directModeBackspacedUnspacedZfpNeverRevertsToMultiSyllableCommentGroups() {
        val local = EngineLocalState(
            input = "zfp",
            consumedEnd = 0,
            remaining = "zfp",
            segmentsKey = "",
            rawPreedit = "zfp", // 退格後 rawPreedit 無空格
        )
        val candidates = listOf(
            CandidateItem("再分配", "zai fen pei", 0, engineSpan = EngineCandidateSpan(0, 3, "zai fen pei", listOf(0, 1, 2, 3))),
            CandidateItem("造反派", "zao fan pai", 1, engineSpan = EngineCandidateSpan(0, 3, "zao fan pai", listOf(0, 1, 2, 3))),
            CandidateItem("做分配", "zuo fen pei", 2, engineSpan = EngineCandidateSpan(0, 3, "zuo fen pei", listOf(0, 1, 2, 3))),
            CandidateItem("做法", "zuo fa", 3, engineSpan = EngineCandidateSpan(0, 2, "zuo fa", listOf(0, 1, 2))),
            CandidateItem("租房", "zu fang", 4, engineSpan = EngineCandidateSpan(0, 2, "zu fang", listOf(0, 1, 2))),
            CandidateItem("在", "zai", 5, engineSpan = EngineCandidateSpan(0, 1, "zai", listOf(0, 1))),
            CandidateItem("子", "zi", 6, engineSpan = EngineCandidateSpan(0, 1, "zi", listOf(0, 1))),
            CandidateItem("自", "zi", 7, engineSpan = EngineCandidateSpan(0, 1, "zi", listOf(0, 1))),
        )
        val snap = DirectPanelSnapshotBuilder.build(local = local, candidatesOverride = candidates)
        val nav = PanelNavigation()
        nav.submit(snap)
        // 即使 rawPreedit 無空格且帶大量共享多音節 comment，左列也穩定只顯示「全部」+ 首音節 `z`
        assertEquals(listOf("全部", "z"), nav.groups.map { it.reading })
        assertEquals(listOf("在", "子", "自"), nav.groups[1].items.map { it.text })
    }

    @Test
    fun doublePinyinFollowsSchemaPreeditFormatAndAdvancesByVertices() {
        // 小鶴雙拼 `wovshw`：已選「我」(0..2)，剩餘 `vshw` 經 preedit_format 展開為 `zhong hua`
        val local = EngineLocalState(
            input = "wovshw",
            consumedEnd = 2,
            remaining = "vshw",
            segmentsKey = "0,2,2,2,6,1",
            rawPreedit = "我 zhong hua",
        )
        val candidates = listOf(
            CandidateItem("中华", "", 0, engineSpan = EngineCandidateSpan(2, 6, "", listOf(0, 2, 4))),
            CandidateItem("中", "", 1, engineSpan = EngineCandidateSpan(2, 4, "", listOf(0, 2))),
            CandidateItem("重", "", 2, engineSpan = EngineCandidateSpan(2, 4, "", listOf(0, 2))),
        )
        val snap = DirectPanelSnapshotBuilder.build(
            local = local,
            candidatesOverride = candidates,
            pipeline = com.hazukieq.hkrime.core.panel.InputPipeline.DOUBLE_PINYIN,
        )
        val nav = PanelNavigation()
        nav.submit(snap)
        // 雙拼左列固定「全部」+ 展開後首音節 `zhong`，右格單字組精確過濾 end==4
        assertEquals(listOf("全部", "zhong"), nav.groups.map { it.reading })
        assertEquals(listOf("中", "重"), nav.groups[1].items.map { it.text })
    }

    @Test
    fun doublePinyinHkCoreProgressionMatchesQwertyAcrossMultiPartialAndLastSyllable() {
        // 模擬 hkrime-core 真實輸出（無 nativeOptionsRaw、無 syllableVertices、consumedEnd=0）
        // 1) 多音節 `vshxrfmn` -> `zhong hua ren min`：與霧淞/客語 26 鍵一致，固定「全部」+「zhong」
        val step1Local = EngineLocalState(
            input = "vshxrfmn",
            consumedEnd = 0,
            remaining = "vshxrfmn",
            segmentsKey = "",
            rawPreedit = "zhong hua ren min",
        )
        val step1Cands = listOf(
            CandidateItem("中华人民", "zhong hua ren min", 0, engineSpan = EngineCandidateSpan(0, 8, "zhong hua ren min"), sourceType = "sentence"),
            CandidateItem("中华", "zhong hua", 1, engineSpan = EngineCandidateSpan(0, 4, "zhong hua"), sourceType = "phrase"),
            CandidateItem("中", "zhong", 2, engineSpan = EngineCandidateSpan(0, 2, "zhong"), sourceType = "char"),
            CandidateItem("重", "zhong", 3, engineSpan = EngineCandidateSpan(0, 2, "zhong"), sourceType = "char"),
        )
        val snap1 = DirectPanelSnapshotBuilder.build(
            local = step1Local,
            candidatesOverride = step1Cands,
            pipeline = com.hazukieq.hkrime.core.panel.InputPipeline.DOUBLE_PINYIN,
        )
        val nav = PanelNavigation()
        nav.submit(snap1)
        assertEquals(listOf("全部", "zhong"), nav.groups.map { it.reading })
        assertEquals(listOf("中", "重"), nav.groups[1].items.map { it.text })

        // 點左列 `zhong` 切到首音節單字
        assertTrue(nav.select(1, "zhong", snap1.contextKey))
        assertEquals(1, nav.activeIndex)

        // 2) 選中「中华」後推進：hkrime-core 剩餘 `rfmn`（consumedEnd=0），rawPreedit 帶前導漢字「中华 ren min」
        val step2Local = EngineLocalState(
            input = "rfmn",
            consumedEnd = 0,
            remaining = "rfmn",
            segmentsKey = "",
            rawPreedit = "中华 ren min",
        )
        val step2Cands = listOf(
            CandidateItem("人民", "ren min", 0, engineSpan = EngineCandidateSpan(0, 4, "ren min"), sourceType = "phrase"),
            CandidateItem("人", "ren", 1, engineSpan = EngineCandidateSpan(0, 2, "ren"), sourceType = "char"),
            CandidateItem("任", "ren", 2, engineSpan = EngineCandidateSpan(0, 2, "ren"), sourceType = "char"),
        )
        val snap2 = DirectPanelSnapshotBuilder.build(
            local = step2Local,
            candidatesOverride = step2Cands,
            pipeline = com.hazukieq.hkrime.core.panel.InputPipeline.DOUBLE_PINYIN,
        )
        nav.submit(snap2)
        assertEquals(listOf("全部", "ren"), nav.groups.map { it.reading })
        assertEquals(listOf("人", "任"), nav.groups[1].items.map { it.text })
        assertEquals(0, nav.activeIndex)

        // 3) 再選「人」後僅餘末段 `mn`（rawPreedit = "中华人 min"）：剝離已選前綴，僅顯示單一「min」
        val step3Local = EngineLocalState(
            input = "mn",
            consumedEnd = 0,
            remaining = "mn",
            segmentsKey = "",
            rawPreedit = "中华人 min",
        )
        val step3Cands = listOf(
            CandidateItem("民", "min", 0, engineSpan = EngineCandidateSpan(0, 2, "min"), sourceType = "char"),
            CandidateItem("敏", "min", 1, engineSpan = EngineCandidateSpan(0, 2, "min"), sourceType = "char"),
        )
        val snap3 = DirectPanelSnapshotBuilder.build(
            local = step3Local,
            candidatesOverride = step3Cands,
            pipeline = com.hazukieq.hkrime.core.panel.InputPipeline.DOUBLE_PINYIN,
        )
        nav.submit(snap3)
        assertEquals(listOf("min"), nav.groups.map { it.reading })
        assertEquals(listOf("民", "敏"), nav.groups[0].items.map { it.text })

        // 4) 3 鍵奇數輸入 `vsh`（zhong h）：同樣切出「全部」+「zhong」
        val oddLocal = EngineLocalState(
            input = "vsh",
            consumedEnd = 0,
            remaining = "vsh",
            segmentsKey = "",
            rawPreedit = "zhong h",
        )
        val oddCands = listOf(
            CandidateItem("中华", "zhong hua", 0, engineSpan = EngineCandidateSpan(0, 3, "zhong hua"), sourceType = "phrase"),
            CandidateItem("中", "zhong", 1, engineSpan = EngineCandidateSpan(0, 2, "zhong"), sourceType = "char"),
        )
        val oddSnap = DirectPanelSnapshotBuilder.build(
            local = oddLocal,
            candidatesOverride = oddCands,
            pipeline = com.hazukieq.hkrime.core.panel.InputPipeline.DOUBLE_PINYIN,
        )
        assertEquals(listOf("全部", "zhong"), oddSnap.groups.map { it.reading })
        assertEquals(listOf("中"), oddSnap.groups[1].items.map { it.text })

        // 5) 26 鍵全拼在 hkrime-core 部分選詞（consumedEnd=0、rawPreedit="你好 ma"）亦同步剝離已選前綴
        val qwertyLastLocal = EngineLocalState(
            input = "ma",
            consumedEnd = 0,
            remaining = "ma",
            segmentsKey = "",
            rawPreedit = "你好 ma",
        )
        val qwertyLastSnap = DirectPanelSnapshotBuilder.build(
            local = qwertyLastLocal,
            candidatesOverride = listOf(
                CandidateItem("吗", "ma", 0, engineSpan = EngineCandidateSpan(0, 2, "ma"), sourceType = "char"),
            ),
            pipeline = com.hazukieq.hkrime.core.panel.InputPipeline.PHONETIC_QWERTY,
        )
        assertEquals(listOf("ma"), qwertyLastSnap.groups.map { it.reading })
    }

    @Test
    fun strokeTableGroupsByExactAndNextStrokeWithoutRepeatedPrefixTruncation() {
        val local = EngineLocalState(
            input = "hspnh",
            consumedEnd = 0,
            remaining = "hspnh",
            segmentsKey = "",
            rawPreedit = "⼀⼁⼃⼂⼀",
        )
        val candidates = listOf(
            CandidateItem("本", "", 0, engineSpan = EngineCandidateSpan(0, 5, "")),
            CandidateItem("杢", "", 1, engineSpan = EngineCandidateSpan(0, 5, "")),
            CandidateItem("朩", "~⼀", 2, engineSpan = EngineCandidateSpan(0, 5, "~⼀")),
            CandidateItem("朾", "~⼁", 3, engineSpan = EngineCandidateSpan(0, 5, "~⼁")),
            CandidateItem("朼", "~⼄", 4, engineSpan = EngineCandidateSpan(0, 5, "~⼄")),
        )
        val snap = DirectPanelSnapshotBuilder.build(local = local, candidatesOverride = candidates)
        val nav = PanelNavigation()
        nav.submit(snap)
        assertEquals(listOf("全部", "精确", "+ ⼀", "+ ⼁", "+ ⼄"), nav.groups.map { it.reading })
        assertEquals(listOf("本", "杢"), nav.groups[1].items.map { it.text })
        assertEquals(listOf("朾"), nav.groups[3].items.map { it.text })
    }

    @Test
    fun nativeFirstSyllableOptionsDriveConsistentAbbrevRailAcrossAllSegments() {
        // 方案 1-B + 原生 0022：多音節簡拼與末段簡拼行為 100% 統一，由引擎元數據直接驅動 railFilter，零 2000 條深掃。
        // 1) 中段 `我g c`（剩餘 `gc`，首音節 `g` 為簡拼）
        val midLocal = EngineLocalState(
            input = "nggc",
            consumedEnd = 2,
            remaining = "gc",
            segmentsKey = "0,2,2,2,4,1",
            rawPreedit = "我g c",
        )
        val midCands = listOf(
            CandidateItem("简直", "gan cit", 0, engineSpan = EngineCandidateSpan(2, 4, "gan cit", listOf(2, 3, 4))),
            CandidateItem("坚持", "gen ci", 1, engineSpan = EngineCandidateSpan(2, 4, "gen ci", listOf(2, 3, 4))),
        )
        val midSnap = DirectPanelSnapshotBuilder.build(
            local = midLocal,
            candidatesOverride = midCands,
            pipeline = com.hazukieq.hkrime.core.panel.InputPipeline.PHONETIC_QWERTY,
            firstSyllableOptionsOverride = "1|ge,gi,go",
            activeRailFilterOverride = "",
        )
        assertEquals(listOf("全部", "g", "ge", "gi", "go"), midSnap.groups.map { it.reading })
        assertEquals(listOf("", "1", "1:ge", "1:gi", "1:go"), midSnap.groups.map { it.railFilter })

        // 2) 末段 `高层 c`（剩餘 `c` 仍為簡拼）：與中段統一提供「全部」+ 細化音節
        val lastLocal = EngineLocalState(
            input = "gcc",
            consumedEnd = 2,
            remaining = "c",
            segmentsKey = "0,2,2,2,3,1",
            rawPreedit = "高层 c",
        )
        val lastCands = listOf(
            CandidateItem("从", "cong", 0, engineSpan = EngineCandidateSpan(2, 3, "cong")),
            CandidateItem("才", "cai", 1, engineSpan = EngineCandidateSpan(2, 3, "cai")),
        )
        val lastSnap = DirectPanelSnapshotBuilder.build(
            local = lastLocal,
            candidatesOverride = lastCands,
            pipeline = com.hazukieq.hkrime.core.panel.InputPipeline.PHONETIC_QWERTY,
            firstSyllableOptionsOverride = "1|cong,cai,ci",
            activeRailFilterOverride = "",
        )
        assertEquals(listOf("全部", "cong", "cai", "ci"), lastSnap.groups.map { it.reading })
        assertEquals(listOf("", "1:cong", "1:cai", "1:ci"), lastSnap.groups.map { it.railFilter })

        // 3) 完整單音節 `hao`（非簡拼，僅 1 個音節）：只顯示單一膠囊 `hao`
        val fullSingleLocal = EngineLocalState(
            input = "hao",
            consumedEnd = 0,
            remaining = "hao",
            segmentsKey = "",
            rawPreedit = "hao",
        )
        val fullSingleSnap = DirectPanelSnapshotBuilder.build(
            local = fullSingleLocal,
            candidatesOverride = listOf(CandidateItem("好", "hao", 0, engineSpan = EngineCandidateSpan(0, 3, "hao"))),
            pipeline = com.hazukieq.hkrime.core.panel.InputPipeline.PHONETIC_QWERTY,
            firstSyllableOptionsOverride = "3|hao",
            activeRailFilterOverride = "",
        )
        assertEquals(listOf("hao"), fullSingleSnap.groups.map { it.reading })
        assertEquals(listOf(""), fullSingleSnap.groups.map { it.railFilter })
    }

    @Test
    fun singleRemainingLetterPinyinKeepsConsistentSingleSyllableCapsule() {
        // 復現 `gcc` 選完「高层」後剩餘單字母 `c`（無原生選項回退時）：只保留單一 `c` 膠囊。
        val local = EngineLocalState(
            input = "gcc",
            consumedEnd = 2,
            remaining = "c",
            segmentsKey = "0,2,2,2,3,1",
            rawPreedit = "高层 c",
        )
        val candidates = listOf(
            CandidateItem("从", "cong", 0, engineSpan = EngineCandidateSpan(2, 3, "cong")),
            CandidateItem("才", "cai", 1, engineSpan = EngineCandidateSpan(2, 3, "cai")),
            CandidateItem("此", "ci", 2, engineSpan = EngineCandidateSpan(2, 3, "ci")),
            CandidateItem("次", "ci", 3, engineSpan = EngineCandidateSpan(2, 3, "ci")),
            CandidateItem("错", "cuo", 4, engineSpan = EngineCandidateSpan(2, 3, "cuo")),
            CandidateItem("❌", "", 5, engineSpan = EngineCandidateSpan(2, 3, "")),
        )
        val snap = DirectPanelSnapshotBuilder.build(
            local = local,
            candidatesOverride = candidates,
            pipeline = com.hazukieq.hkrime.core.panel.InputPipeline.PHONETIC_QWERTY,
        )
        val nav = PanelNavigation()
        nav.submit(snap)
        assertEquals(listOf("c"), nav.groups.map { it.reading })
        assertEquals(6, nav.groups[0].items.size)
    }

    @Test
    fun explicitPipelineStrictlyIsolatesPhoneticDoublePinyinAndTableStrategies() {
        // 同一組含前綴後綴的候選：PHONETIC_QWERTY 走全拼策略，TABLE 走碼表策略，互不串擾。
        val local = EngineLocalState(
            input = "a",
            consumedEnd = 0,
            remaining = "a",
            segmentsKey = "",
            rawPreedit = "a",
        )
        val candidates = listOf(
            CandidateItem("工", "", 0, engineSpan = EngineCandidateSpan(0, 1, "")),
            CandidateItem("式", "aa", 1, engineSpan = EngineCandidateSpan(0, 1, "aa")),
            CandidateItem("七", "ag", 2, engineSpan = EngineCandidateSpan(0, 1, "ag")),
        )
        val phonologySnap = DirectPanelSnapshotBuilder.build(
            local = local,
            candidatesOverride = candidates,
            pipeline = com.hazukieq.hkrime.core.panel.InputPipeline.PHONETIC_QWERTY,
        )
        val tableSnap = DirectPanelSnapshotBuilder.build(
            local = local,
            candidatesOverride = candidates,
            pipeline = com.hazukieq.hkrime.core.panel.InputPipeline.TABLE,
            tableRailMode = com.hazukieq.hkrime.core.panel.TableRailMode.COMPLETION_NEXT_KEY,
        )
        assertEquals(listOf("a"), phonologySnap.groups.map { it.reading })
        assertEquals(listOf("全部", "精确", "+ a", "+ g"), tableSnap.groups.map { it.reading })

        // DOUBLE_PINYIN 獨立策略：即使引擎返回多個音節也不做全拼簡拼展開，只顯示「全部 + 展開首音節」
        val dpLocal = EngineLocalState(
            input = "vshx",
            consumedEnd = 0,
            remaining = "vshx",
            segmentsKey = "",
            rawPreedit = "zhong hua",
        )
        val dpSnap = DirectPanelSnapshotBuilder.build(
            local = dpLocal,
            candidatesOverride = listOf(CandidateItem("中华", "", 0, engineSpan = EngineCandidateSpan(0, 4, ""))),
            pipeline = com.hazukieq.hkrime.core.panel.InputPipeline.DOUBLE_PINYIN,
            firstSyllableOptionsOverride = "2|zhong,zhui",
            activeRailFilterOverride = "",
        )
        assertEquals(listOf("全部", "zhong"), dpSnap.groups.map { it.reading })
        assertEquals(listOf("", "2"), dpSnap.groups.map { it.railFilter })
    }

    @Test
    fun dynamicMultiKeyProfileSupportsArbitrary14KeyAtomsFromYaml() {
        // 驗證主題 YAML 自定義 14 鍵布局（如雙拼/方言 14 鍵）動態構建 MultiKeyProfile.Dynamic，
        // 不寫死 9/12 鍵，直接複用 librime 0011 tokenBindings 與多字母聲母。
        val profile = com.hazukieq.hkrime.core.multikey.MultiKeyProfile.forDynamicKeyboard(
            keyboardId = "dialect_14key",
            atomSets = listOf(listOf("q", "w"), listOf("e", "r"), listOf("t", "y"), listOf("th", "t")),
            multigraphInitials = listOf("th", "ng", "nz"),
        )
        assertEquals("dynamic:dialect_14key", profile.id)
        assertEquals("th", profile.initialUnit("thang"))
        assertEquals("q", profile.initialUnit("qiang"))
        // 相同參數命中緩存，零重複構造
        val cached = com.hazukieq.hkrime.core.multikey.MultiKeyProfile.forDynamicKeyboard(
            keyboardId = "dialect_14key",
            atomSets = listOf(listOf("q", "w"), listOf("e", "r"), listOf("t", "y"), listOf("th", "t")),
            multigraphInitials = listOf("th", "ng", "nz"),
        )
        assertTrue(profile === cached)
        assertTrue(com.hazukieq.hkrime.core.panel.InputPipeline.MULTI_KEY_DYNAMIC.isMultiKey)
    }
}
