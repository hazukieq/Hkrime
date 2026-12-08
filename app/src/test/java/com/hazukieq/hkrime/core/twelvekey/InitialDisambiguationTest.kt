package com.hazukieq.hkrime.core.twelvekey

import com.hazukieq.hkrime.core.panel.CONFIRM_COMBO_SEGMENT
import com.hazukieq.hkrime.core.panel.INITIAL_CHAR_SEGMENT
import com.hazukieq.hkrime.core.panel.InputCodeSpan

import com.hazukieq.hkrime.core.multikey.CandidateSelection
import com.hazukieq.hkrime.core.multikey.CompositionSession
import com.hazukieq.hkrime.core.multikey.InitialDisambiguation
import com.hazukieq.hkrime.core.multikey.PhoneticSelection
import com.hazukieq.hkrime.core.multikey.PreeditPresentation
import com.hazukieq.hkrime.core.panel.CandidateItem
import com.hazukieq.hkrime.core.panel.CandidateRanking
import com.hazukieq.hkrime.core.panel.EngineCandidateSpan
import com.hazukieq.hkrime.core.panel.INITIAL_LETTER_SEGMENT
import com.hazukieq.hkrime.core.panel.TwelveKeySnapshot

import org.junit.Assert.*
import org.junit.BeforeClass
import org.junit.Test

class InitialDisambiguationTest {
    companion object {
        @JvmStatic @BeforeClass fun load() { OfflineDictionary.load() }
    }

    @Test fun typedPrefixDoesNotCompleteFirstCandidateReading() {
        assertEquals("sin k", TwelveKeyPreedit.rewrite("7i4 5‸", "升起", "sin ki"))
        assertEquals("sin ki", TwelveKeyPreedit.rewrite("7i4 5i‸", "升起", "sin ki"))
        assertEquals("s k", TwelveKeyPreedit.rewrite("75‸", "升起", "sin ki"))
        assertEquals("sin", TwelveKeyPreedit.rewrite("7i4‸", "升起", "sin ki"))
        assertEquals("5i", TwelveKeyPreedit.rewrite("5i‸", "升起", "sin ki"))
    }

    @Test fun everyRuntimeSyllablePrefixPreservesExactlyTheTypedKeyCount() {
        var checked = 0
        for (syllable in OfflineDictionary.runtimeSyllables) {
            val full = TwelveKeyPreedit.codeOf(syllable)
            for (length in 1..full.length) {
                val code = full.take(length)
                val rendered = TwelveKeyPreedit.rewrite(code, "", syllable)!!
                assertEquals("$code / $syllable -> $rendered", code, TwelveKeyPreedit.codeOf(rendered))
                assertTrue("must be a typed prefix: $syllable -> $rendered", syllable.startsWith(rendered))
                checked++
            }
        }
        assertTrue(checked > 1800)
        println("PREEDIT_SYLLABLE_PREFIXES=$checked")
    }

    @Test fun letterConfirmIsChronologicalWithPicksAndUndo() {
        val session = CompositionSession()
        session.input("5ai8i")
        assertEquals(listOf("k", "l"), InitialDisambiguation.choices(session.remaining))
        assertTrue(session.onInitialLetter("k"))
        assertEquals(listOf(PhoneticSelection("k", "5", true)), session.phonetics)
        assertEquals("ai8i", session.pending)
        assertFalse(session.allowsCommit("开"))
        assertEquals("", session.selectedText)
        assertTrue(session.pick("开", "kai", 3, CompositionSession.Origin.PANEL))
        assertEquals("8i", session.remaining)
        assertEquals(emptyList<PhoneticSelection>(), session.phonetics)
        assertTrue(session.onInitialLetter("j"))
        assertEquals(listOf(PhoneticSelection("j", "8", true)), session.phonetics)
        assertEquals("i", session.pending)
        assertEquals("8i", session.undo())
        assertEquals(emptyList<PhoneticSelection>(), session.phonetics)
        assertEquals("开", session.selectedText)
        assertEquals("5ai8i", session.undo())
        assertEquals(listOf(PhoneticSelection("k", "5", true)), session.phonetics)
        assertEquals("k", session.initial)
        assertEquals("", session.selectedText)
        assertEquals("5ai8i", session.undo())
        assertNull(session.initial)
        assertFalse(session.canUndo)
        assertFalse(session.allowsCommit("开"))
    }

    @Test fun lastInitialCanBeRefinedWithoutLosingKeys() {
        val session = CompositionSession()
        session.input("5")
        assertTrue(session.onInitialLetter("k"))
        assertEquals("", session.pending)
        assertTrue(session.refinable)
        assertFalse(session.onInitialLetter("k"))
        assertTrue(session.onInitialLetter("l"))
        assertTrue(session.onInitialLetter("k"))
        assertTrue(session.onInitialLetter("l"))
        assertEquals("l", session.initial)
        assertEquals(listOf(PhoneticSelection("l", "5", true)), session.phonetics)
        // 反覆切換末段首拼不堆積撤銷棧，退格一次直接撤回該段
        assertEquals("5", session.undo())
        assertNull(session.initial)
        assertFalse(session.canUndo)
        // 追加按鍵：已確認段（原碼前綴）保留，待確認尾碼增長。
        assertTrue(session.onInitialLetter("k"))
        session.input("5i")
        assertEquals(listOf(PhoneticSelection("k", "5", true)), session.phonetics)
        assertEquals("i", session.pending)
        assertFalse(session.refinable)
        assertEquals(emptyList<CompositionSession.Pick>(), session.picks)
        assertNull(session.completed())
    }

    @Test fun editingTheHeadDropsConfirmedSegmentsButKeepsSelectedPicks() {
        val session = CompositionSession()
        session.input("5ai8i")
        assertTrue(session.onInitialLetter("k"))
        assertTrue(session.pick("开", "kai", 3, CompositionSession.Origin.BAR))
        assertTrue(session.onInitialLetter("j"))
        session.input("i4")
        assertEquals(emptyList<PhoneticSelection>(), session.phonetics)
        assertEquals("开", session.selectedText)
        assertEquals("5ai8i", session.undo())
        assertEquals(listOf(PhoneticSelection("k", "5", true)), session.phonetics)
        assertEquals("k", session.initial)
        assertEquals("", session.selectedText)
        assertEquals("5ai8i", session.undo())
        assertNull(session.initial)
        assertFalse(session.canUndo)
        assertNull(session.completed())
    }

    @Test fun confirmedInitialUsesEngineWordsAndAppFirstSegmentChars() {
        val code = "5a"
        val local = TwelveKeySnapshotBuilder.Local(code, 0, code, "")
        val engine = listOf(
            CandidateItem("其妻", "ki ci", 0, engineSpan = EngineCandidateSpan(0, 2, "ki ci")),
            CandidateItem("去吧", "ki ba", 1, engineSpan = EngineCandidateSpan(0, 2, "ki ba")),
            CandidateItem("卡", "ka", 2, engineSpan = EngineCandidateSpan(0, 2, "ka")),
        )
        val k = PhoneticSelection("k", "5", true)
        val snap = TwelveKeySnapshotBuilder.build(
            local, 600, wantGroups = true, candidatesOverride = engine, phonetics = listOf(k),
        )
        // 待確認鍵（a = abc）的合法首拼：b/c；a 是元音，不作首字母。
        assertEquals(listOf("b", "c"), snap.initialChoices)
        assertNull(snap.initial)
        // 引擎詞在前；單音節 卡（跨度 2）與已確認的切分衝突，被跨度校驗排除。
        assertEquals("其妻", snap.barItems.first().text)
        assertEquals(listOf("其妻", "去吧"), snap.recommend.filter { it.index >= 0 }.map { it.text })
        // 首段漢字來自 App 字表，跨度只到首段（1 鍵）。
        val chars = snap.groups.flatMap { it.items }.filter { it.segment == INITIAL_CHAR_SEGMENT }
        assertTrue(chars.isNotEmpty())
        assertTrue(chars.all { it.inputSpan?.end == 1 })
        assertTrue(chars.any { it.text == "卡" && it.comment == "ka" })
        // 左列字母行與音節組在同一份 groups，排在最後。
        assertTrue(snap.groups.takeLast(2).all { it.segment == INITIAL_LETTER_SEGMENT })
        assertEquals(listOf("b", "c"), snap.groups.takeLast(2).map { it.reading })
    }

    @Test fun refinedLetterFiltersWordsWithoutChangingTheCode() {
        val code = "5a"
        val local = TwelveKeySnapshotBuilder.Local(code, 0, code, "")
        val engine = listOf(
            CandidateItem("其妻", "ki ci", 0, engineSpan = EngineCandidateSpan(0, 2, "ki ci")),
            CandidateItem("去吧", "ki ba", 1, engineSpan = EngineCandidateSpan(0, 2, "ki ba")),
        )
        val k = PhoneticSelection("k", "5", true)
        val kb = PhoneticSelection("b", "a", true)
        val snap = TwelveKeySnapshotBuilder.build(
            local, 600, wantGroups = true, candidatesOverride = engine, phonetics = listOf(k, kb),
        )
        assertEquals(code, snap.remaining)
        assertEquals("b", snap.initial)
        assertEquals(listOf("b", "c"), snap.initialChoices)
        assertEquals(listOf("去吧"), snap.recommend.filter { it.index >= 0 }.map { it.text })
        // 首段仍是 k：跨两段的整音节字（ka）不能冒充已确认序列。
        assertTrue(snap.recommend.none { it.text == "卡" && it.index >= 0 })
    }

    @Test fun initialLetterChoicesFollowPendingAndRefinableSegments() {
        assertEquals(listOf("k", "l"), TwelveKeySnapshotBuilder.letterChoices("5a", emptyList()))
        val k = PhoneticSelection("k", "5", true)
        assertEquals(listOf("b", "c"), TwelveKeySnapshotBuilder.letterChoices("5a", listOf(k)))
        assertNull(TwelveKeySnapshotBuilder.selectedLetter("5a", listOf(k)))
        val kb = PhoneticSelection("b", "a", true)
        assertEquals(listOf("b", "c"), TwelveKeySnapshotBuilder.letterChoices("5a", listOf(k, kb)))
        assertEquals("b", TwelveKeySnapshotBuilder.selectedLetter("5a", listOf(k, kb)))
        assertTrue(TwelveKeySnapshotBuilder.letterChoices("5a", listOf(k, PhoneticSelection("ka", "5a", false))).isEmpty())
    }

    @Test fun firstSegmentCharSpanConsumesOnlyThatSegment() {
        val item = CandidateItem("康", "kang", -1, segment = INITIAL_CHAR_SEGMENT, restCode = "a")
        val bound = CandidateSelection.bind(item, "5a")
        assertEquals(1, bound.inputSpan?.end)
        assertEquals("a", "5a".substring(bound.inputSpan!!.end))
    }

    @Test fun constraintIsAppliedBeforeCartesianProductBudget() {
        assertTrue(TwelveKeyPreedit.initialCombos("5555555").isEmpty())
        val constrained = TwelveKeyPreedit.initialCombos("5555555", "l")
        assertEquals(64, constrained.size)
        assertTrue(constrained.all { it.first() == "l" && it.size == 7 })
        assertEquals(64, constrained.distinct().size)
    }

    @Test fun segmentCharacterSupplementCannotReplaceTheFirstMatchingWord() {
        val code = "7i4aa4"
        val words = List(12) { i -> CandidateItem(if (i == 0) "平板" else "候选$i", "pin ban", i,
            engineSpan = EngineCandidateSpan(0, 6, "pin ban")) }
        val all = words + CandidateItem("身", "sin", 12, engineSpan = EngineCandidateSpan(0, 3, "sin"))
        val local = TwelveKeySnapshotBuilder.Local(code, 0, code, "", "7i4 aa4‸")
        val bar = TwelveKeySnapshotBuilder.build(local, 64, applyLearning = false, wantGroups = false, candidatesOverride = all)
        val full = TwelveKeySnapshotBuilder.build(local, applyLearning = false, candidatesOverride = all)
        assertEquals("平板", bar.barItems.first().text)
        assertEquals("身", bar.barItems[11].text)
        assertEquals(13, bar.barItems.size)
        assertEquals(bar.barItems, full.barItems)
        PreeditPresentation.publish(bar, "")
        assertEquals("pin ban", PreeditPresentation.render(local.rawPreedit, code))
    }

    @Test fun completeFirstUsesRawSpanAndKeepsOtherCandidatesInOrder() {
        val code = "7i4aa4"
        val partial = CandidateItem("肾", "pin ban", 0, inputSpan = InputCodeSpan(code, 3, "sin"))
        val stale = CandidateItem("旧", "pin ban", 1, inputSpan = InputCodeSpan("123456", 6, "pin ban"))
        val full = CandidateItem("平板", "[说明]", 2, inputSpan = InputCodeSpan(code, 6, "pin ban"))
        val rest = CandidateItem("身", "sin", 3, inputSpan = InputCodeSpan(code, 3, "sin"))
        assertEquals(listOf(full, partial, stale, rest), CandidateRanking.preferCompleteFirst(listOf(partial, stale, full, rest), code))
        assertEquals(listOf(partial, stale, rest), CandidateRanking.preferCompleteFirst(listOf(partial, stale, rest), code))
    }

    @Test fun completeMatchOutsideTheFixedWindowCannotChangeTheFirstCandidate() {
        val code = "7i4aa4"
        val all = List(64) { i -> CandidateItem("候$i", "sin", i, engineSpan = EngineCandidateSpan(0, 3, "sin")) } +
            CandidateItem("平板", "pin ban", 64, engineSpan = EngineCandidateSpan(0, 6, "pin ban"))
        val local = TwelveKeySnapshotBuilder.Local(code, 0, code, "")
        val bar = TwelveKeySnapshotBuilder.build(local, 64, applyLearning = false, wantGroups = false, candidatesOverride = all)
        val full = TwelveKeySnapshotBuilder.build(local, applyLearning = false, candidatesOverride = all)
        // 窗口外的整串詞不能改變條首；可完整切分的全拼碼不插入逐鍵造詞。
        assertEquals("候0", bar.barItems.first().text)
        assertEquals(bar.barItems, full.barItems)
    }

    @Test fun fullEnumerationCannotPromoteACharacterOutsideTheFixedBarWindow() {
        val input = "5i5i"
        val all = List(64) { index -> CandidateItem("词$index", "ki ki", index,
            engineSpan = EngineCandidateSpan(0, 4, "ki ki")) } +
            CandidateItem("起", "ki", 64, engineSpan = EngineCandidateSpan(0, 2, "ki"))
        val local = TwelveKeySnapshotBuilder.Local(input, 0, input, "")
        val bar = TwelveKeySnapshotBuilder.build(local, 64, wantGroups = false, candidatesOverride = all, initial = "k")
        val full = TwelveKeySnapshotBuilder.build(local, wantGroups = true, candidatesOverride = all, initial = "k")
        assertEquals(bar.barItems, full.barItems)
        assertEquals(bar.previewText, full.previewText)
        assertTrue(full.groups.flatMap { it.items }.any { it.index == 64 })
        assertTrue(full.barItems.none { it.index == 64 })
    }

    @Test fun filteredWindowRetainsGlobalIndexAndRawSpanAndDoesNotDrift() {
        val input = "55i"
        val all = List(700) { i -> CandidateItem("候$i", "li ki", i,
            engineSpan = EngineCandidateSpan(0, 3, "li ki")) } +
            CandidateItem("开启", "kai ki", 700, engineSpan = EngineCandidateSpan(0, 3, "kai ki"))
        val local = TwelveKeySnapshotBuilder.Local(input, 0, input, "")
        val bar = TwelveKeySnapshotBuilder.build(local, 64, wantGroups = false, candidatesOverride = all, initial = "k")
        val full = TwelveKeySnapshotBuilder.build(local, wantGroups = true, candidatesOverride = all, initial = "k")
        assertEquals("开启", bar.barItems.first().text)
        assertEquals(700, bar.barItems.first().index)
        assertEquals(3, bar.barItems.first().inputSpan?.end)
        assertEquals(bar.barItems, full.barItems)
        assertEquals(input, full.remaining)
        assertEquals(listOf("k", "l"), full.initialChoices)
    }

    @Test fun delimiterAfterConfirmedPhoneticKeepsConfirmRowsAndMatchesInput() {
        val code = "9ai'i4"
        val taiWithQuote = PhoneticSelection("tai", "9ai'", false)
        val taiNoQuote = PhoneticSelection("tai", "9ai", false)

        // 前導分詞符不阻斷第二段待確認碼與左列確認項
        assertEquals("i4", PhoneticSelection.pending(code, listOf(taiNoQuote)))
        assertEquals(listOf("g", "h"), InitialDisambiguation.choices("'i4"))
        assertTrue(TwelveKeySnapshotBuilder.confirmGroups(code, listOf(taiNoQuote)).any { it.reading == "go" })

        // 候選跨度在引號前（end=3）或引號後（end=4）皆視為合法匹配
        assertTrue(PhoneticSelection.matchesInput("tai", code, 3, listOf(taiWithQuote)))
        assertTrue(PhoneticSelection.matchesInput("tai", code, 4, listOf(taiWithQuote)))
        assertTrue(PhoneticSelection.matchesInput("tai", code, 3, listOf(taiNoQuote)))
        assertTrue(PhoneticSelection.matchesInput("tai", code, 4, listOf(taiNoQuote)))
        assertFalse(PhoneticSelection.matchesInput("tai", code, 2, listOf(taiWithQuote)))

        // 尾端含分詞符的全碼候選仍置頂
        val codeWithTrailingQuote = "7i4aa4'"
        val partial = CandidateItem("身", "sin", 0, inputSpan = InputCodeSpan(codeWithTrailingQuote, 3, "sin"))
        val full = CandidateItem("平板", "pin ban", 1, inputSpan = InputCodeSpan(codeWithTrailingQuote, 6, "pin ban"))
        assertEquals(
            listOf(full, partial),
            CandidateRanking.preferCompleteFirst(listOf(partial, full), codeWithTrailingQuote),
        )
    }

    @Test fun optimisticPhoneticRefusesStaleRemainingAfterPickUndo() {
        val prev = TwelveKeySnapshot(
            input = "i4",
            consumedEnd = 0,
            remaining = "i4",
            groups = emptyList(),
            fallback = null,
            barEntries = listOf(CandidateItem("哥", "go", 0, inputSpan = InputCodeSpan("i4", 2, "go"))),
            recommend = listOf(CandidateItem("哥", "go", 0, inputSpan = InputCodeSpan("i4", 2, "go"))),
            contextKey = "stale-i4",
            rawPreedit = "i4",
        )
        // 撤銷選字後 remaining 從 "i4" 變回 "9aii4"：絕不能復用 "i4" 的舊候選與 contextKey
        assertNull(TwelveKeySnapshotBuilder.optimisticPhonetic(prev, "9aii4", emptyList()))
        assertNull(TwelveKeySnapshotBuilder.optimisticPhonetic(TwelveKeySnapshot.EMPTY, "i4", emptyList()))

        // 同一 remaining 上的拼音確認/撤銷可安全產生樂觀快照
        val same = TwelveKeySnapshotBuilder.optimisticPhonetic(
            prev, "i4", listOf(PhoneticSelection("g", "i", true)),
        )
        assertNotNull(same)
        assertEquals("i4", same!!.input)
        assertEquals("i4", same.remaining)
    }

    @Test fun confirmingSingleSyllableKeepsLeftRailVisibleForHighlightAndSiblingSwitch() {
        val code = "7a3" // pau / sau / pa / sa / p / s
        val pau = PhoneticSelection("pau", code, false)
        val rows = TwelveKeySnapshotBuilder.confirmGroups(code, listOf(pau))
        assertTrue("單音節確認後左列不能為空", rows.isNotEmpty())
        assertTrue("左列必須保留當前已選音節 pau", rows.any { it.reading == "pau" && it.segment != INITIAL_LETTER_SEGMENT })
        assertTrue("左列應保留同段其他可選音節 sau", rows.any { it.reading == "sau" && it.segment != INITIAL_LETTER_SEGMENT })
        assertTrue("左列應保留該段首拼行 p/s", rows.any { it.reading == "p" && it.segment == INITIAL_LETTER_SEGMENT })

        // 多音節末段確認後同理保留末段左列音節
        val multi = "7i45i"
        val sin = PhoneticSelection("sin", "7i4", false)
        val ki = PhoneticSelection("ki", "5i", false)
        val tailRows = TwelveKeySnapshotBuilder.confirmGroups(multi, listOf(sin, ki))
        assertTrue(tailRows.any { it.reading == "ki" && it.segment != INITIAL_LETTER_SEGMENT })
        assertTrue(tailRows.any { it.reading == "li" && it.segment != INITIAL_LETTER_SEGMENT })
    }

    @Test fun wEndingMapsToUKeyAndRemovedApDeriveNoLongerPollutesAtKey() {
        // xform/w$/u/：cw→a3、zw→83 直接歸位到 u 鍵，不再產生 aw/8w 死碼
        assertEquals("a3", TwelveKeyPreedit.codeOf("cw"))
        assertEquals("83", TwelveKeyPreedit.codeOf("zw"))

        val a3Syllables = TwelveKeySnapshotBuilder.confirmGroups("a3", emptyList())
            .filter { it.segment != INITIAL_LETTER_SEGMENT }
            .map { it.reading }
        assertTrue("a3 左列應包含 cu: $a3Syllables", "cu" in a3Syllables)
        assertFalse("w 韻母已合併，不再列 cw: $a3Syllables", "cw" in a3Syllables)
        val cuSel = PhoneticSelection.resolve("cu", "a3", initialOnly = false)
        assertNotNull(cuSel)
        assertEquals("a3", cuSel!!.code)
        val afterConfirm = TwelveKeySnapshotBuilder.confirmGroups("a3", listOf(cuSel))
            .filter { it.segment != INITIAL_LETTER_SEGMENT }.map { it.reading }
        assertTrue("確認後保留 cu 高亮: $afterConfirm", "cu" in afterConfirm)
        assertFalse("確認後也不復活 cw: $afterConfirm", "cw" in afterConfirm)

        // derive/ap$/at/ 已移除：ia9 只列原生 -at 音節，不再混入 -ap
        val ia9Syllables = TwelveKeySnapshotBuilder.confirmGroups("ia9", emptyList())
            .filter { it.segment != INITIAL_LETTER_SEGMENT }
            .map { it.reading }
        assertTrue("ia9 應包含原生音節 gat: $ia9Syllables", "gat" in ia9Syllables)
        assertFalse("移除 derive/ap$/at/ 後 ia9 不應包含 gap: $ia9Syllables", "gap" in ia9Syllables)
    }

    @Test fun confirmedTieringKeepsFullCodeTopAndSurfacesExactWordsBeforeSingleChars() {
        // 模擬輸入長碼，用戶已確認前 2 個確切音節 jiu + gi（跨度 5），引擎返回 20 條更長尾碼猜測（end=9）
        val code = "8i3iia49e"
        val phonetics = listOf(
            PhoneticSelection("jiu", "8i3", false),
            PhoneticSelection("gi", "ii", false),
        )
        val overLongEngine = List(20) { i ->
            CandidateItem(
                text = "长句猜$i",
                comment = "jiu gi bot den",
                index = i,
                engineSpan = EngineCandidateSpan(0, code.length, "jiu gi bot den"),
            )
        }
        val exactEngine = CandidateItem(
            text = "有机",
            comment = "jiu gi",
            index = 20,
            engineSpan = EngineCandidateSpan(0, 5, "jiu gi"),
        )
        val snap = TwelveKeySnapshotBuilder.build(
            local = TwelveKeySnapshotBuilder.Local(code, 0, code, "", code),
            wantGroups = true,
            candidatesOverride = overLongEngine + exactEngine,
            phonetics = phonetics,
        )
        val recTexts = snap.recommend.map { it.text }
        assertEquals("长句猜0", recTexts[0])
        assertEquals("长句猜1", recTexts[1])
        val exactIdx = recTexts.indexOf("有机")
        val firstSingleIdx = recTexts.indexOfFirst { it.length == 1 }
        assertTrue("精確確認詞『有机』應排在第一區前 12 席，實際 idx=$exactIdx", exactIdx in 2..11)
        assertTrue("精確確認詞應排在首段單字之前（exact=$exactIdx, single=$firstSingleIdx）", firstSingleIdx < 0 || exactIdx < firstSingleIdx)
    }

    @Test fun confirmedPrefixMultiWordsAppearInZone1BeforeSingleChars() {
        val code = "9i973a38i" // tit(9i9) + su(73) + cu(a3) + zi(8i)
        val phonetics = listOf(
            PhoneticSelection("tit", "9i9", false),
            PhoneticSelection("su", "73", false),
            PhoneticSelection("cu", "a3", false),
            PhoneticSelection("zi", "8i", false),
        )
        val enginePrefix = listOf(
            CandidateItem("特殊", "tit su", 0, engineSpan = EngineCandidateSpan(0, 5, "tit su")),
            CandidateItem("直抒", "tit su", 1, engineSpan = EngineCandidateSpan(0, 5, "tit su")),
            CandidateItem("直书", "tit su", 2, engineSpan = EngineCandidateSpan(0, 5, "tit su")),
        )
        val snap = TwelveKeySnapshotBuilder.build(
            local = TwelveKeySnapshotBuilder.Local(code, 0, code, "", code),
            wantGroups = true,
            candidatesOverride = enginePrefix,
            phonetics = phonetics,
        )
        val recTexts = snap.recommend.map { it.text }
        val specialIdx = recTexts.indexOf("特殊")
        val firstSingleIdx = recTexts.indexOfFirst { it.length == 1 }
        assertEquals("引擎真詞『特殊』必須保持 #0", 0, specialIdx)
        assertTrue("多字詞『特殊』必須排在首段單字之前（special=$specialIdx, single=$firstSingleIdx）", firstSingleIdx < 0 || specialIdx < firstSingleIdx)
    }

    @Test fun confirmedRecommendationLayerFiltersKaomojiOutOfZone1AndNeverFabricatesCombos() {
        val code = "8aia4944a44wi3wi9"
        val phonetics = listOf(
            PhoneticSelection("ja", "8a", false),
            PhoneticSelection("gan", "ia4", false),
            PhoneticSelection("qon", "944", false),
            PhoneticSelection("cin", "a44", false),
            PhoneticSelection("thiu", "wi3", false),
            PhoneticSelection("thit", "wi9", false),
        )
        val engine = listOf(
            CandidateItem("夜间", "ja gan", 0, engineSpan = EngineCandidateSpan(0, 5, "ja gan")),
            CandidateItem(">ㅂ<", "ja", 1, engineSpan = EngineCandidateSpan(0, 2, "ja"), openccModified = true),
            CandidateItem("挜(ja,抓取)", "ja", 2, engineSpan = EngineCandidateSpan(0, 2, "ja"), openccModified = true),
        )
        val snap = TwelveKeySnapshotBuilder.build(
            local = TwelveKeySnapshotBuilder.Local(code, 0, code, "", code),
            wantGroups = true,
            candidatesOverride = engine,
            phonetics = phonetics,
        )
        val recTexts = snap.recommend.map { it.text }
        assertEquals("引擎真詞『夜间』必須保持首位", "夜间", recTexts.first())
        assertTrue("App 側不再硬造確認態組合詞", snap.recommend.none { it.segment == CONFIRM_COMBO_SEGMENT })
        val singleIdx = recTexts.indexOfFirst { it.length == 1 }
        val kaomojiIdx = recTexts.indexOf(">ㅂ<")
        val glossIdx = recTexts.indexOf("挜(ja,抓取)")
        assertTrue("顏文字必須排在常用單字之後（single=$singleIdx, kaomoji=$kaomojiIdx）", singleIdx == 1 && kaomojiIdx > singleIdx)
        assertTrue("帶註釋單字必須排在常用單字之後（single=$singleIdx, gloss=$glossIdx）", glossIdx > singleIdx)
    }

    @Test fun singleSyllableConfirmKeepsHighFreqCharsVisibleOnFirstBarScreen() {
        // 1) 普通話 9 鍵確認 de：引擎返回 15 個多字詞 + 單字「的」時，「的」必須出現在候選條前排（不再被 12/120 個多字詞擠出）
        val multiWords = (1..15).map { idx ->
            CandidateItem("词$idx", "de ci", idx - 1, engineSpan = EngineCandidateSpan(0, 4, "de ci"))
        }
        val deChar = CandidateItem("的", "de", 15, engineSpan = EngineCandidateSpan(0, 2, "de"))
        val prevProfile = com.hazukieq.hkrime.core.multikey.MultiKeyProfile.active
        try {
            com.hazukieq.hkrime.core.multikey.MultiKeyProfile.active =
                com.hazukieq.hkrime.core.multikey.MultiKeyProfile.Mandarin9Key
            val snap9 = com.hazukieq.hkrime.core.multikey.MultiKeySnapshotBuilder.build(
                local = com.hazukieq.hkrime.core.panel.EngineLocalState("3324", 0, "3324", "", "3324"),
                wantGroups = true,
                candidatesOverride = multiWords + deChar,
                phonetics = listOf(PhoneticSelection("de", "33", false)),
                profile = com.hazukieq.hkrime.core.multikey.MultiKeyProfile.Mandarin9Key,
            )
            val deBarIdx = snap9.barItems.indexOfFirst { it.text == "的" }
            assertTrue("9 鍵確認 de 時「的」必須出現在候選條第 5 位以內（actual=$deBarIdx, bar=${snap9.barItems.map { it.text }}）", deBarIdx in 0..4)

            // 2) 若引擎原生已將「的」排在 #0，必須直接保留 #0，不得反壓到多字詞後面
            val snap9Lead = com.hazukieq.hkrime.core.multikey.MultiKeySnapshotBuilder.build(
                local = com.hazukieq.hkrime.core.panel.EngineLocalState("3324", 0, "3324", "", "3324"),
                wantGroups = true,
                candidatesOverride = listOf(deChar.copy(index = 0)) + multiWords,
                phonetics = listOf(PhoneticSelection("de", "33", false)),
                profile = com.hazukieq.hkrime.core.multikey.MultiKeyProfile.Mandarin9Key,
            )
            assertEquals("引擎原生排首位的「的」必須保持 #0", "的", snap9Lead.barItems.first().text)
        } finally {
            com.hazukieq.hkrime.core.multikey.MultiKeyProfile.active = prevProfile
        }

        // 3) 客語 12 鍵確認 ge：即使有 15 個引擎多字詞，首段單字（含「个」）也必須在候選條第一屏可見
        val hakkaMulti = (1..15).map { idx ->
            CandidateItem("客词$idx", "ge ci", idx - 1, engineSpan = EngineCandidateSpan(0, 4, "ge ci"))
        }
        val snap12 = TwelveKeySnapshotBuilder.build(
            local = TwelveKeySnapshotBuilder.Local("iea4", 0, "iea4", "", "iea4"),
            wantGroups = true,
            candidatesOverride = hakkaMulti,
            phonetics = listOf(PhoneticSelection("ge", "ie", false)),
        )
        val firstSingleInBar = snap12.barItems.indexOfFirst { it.text.length == 1 }
        assertTrue("12 鍵確認 ge 時首段單字必須出現在候選條前 5 格內（actual=$firstSingleInBar, bar=${snap12.barItems.map { it.text }}）", firstSingleInBar in 0..4)
    }

    @Test fun singleSyllableConfirmCompactsLongSentencesBeforeFillingWordZone() {
        // 真機回歸：確認首音節 jok 時引擎前 4 條全是 5 字長句，後面緊接 2~4 字短詞（药膏/约稿/药膏侠侣）。
        // 先收束 5 字長句為 1 條再填前 4 格，確保「药膏」「约稿」不會被 16 個單字擠到第 17 位以後。
        val code = "845ia3ia75i4e4"
        val engine = listOf(
            CandidateItem("药膏盒里面", "jok gau hap li men", 0, engineSpan = EngineCandidateSpan(0, code.length, "jok gau hap li men")),
            CandidateItem("药膏盒内面", "jok gau hap nui men", 1, engineSpan = EngineCandidateSpan(0, code.length, "jok gau hap nui men")),
            CandidateItem("约稿盒里面", "jok gau hap li men", 2, engineSpan = EngineCandidateSpan(0, code.length, "jok gau hap li men")),
            CandidateItem("药膏盒里边", "jok gau hap li ben", 3, engineSpan = EngineCandidateSpan(0, code.length, "jok gau hap li ben")),
            CandidateItem("药膏", "jok gau", 4, engineSpan = EngineCandidateSpan(0, 6, "jok gau")),
            CandidateItem("约稿", "jok gau", 5, engineSpan = EngineCandidateSpan(0, 6, "jok gau")),
            CandidateItem("药膏侠侣", "jok gau hap li", 6, engineSpan = EngineCandidateSpan(0, 11, "jok gau hap li")),
        )
        val snap = TwelveKeySnapshotBuilder.build(
            local = TwelveKeySnapshotBuilder.Local(code, 0, code, "", code),
            wantGroups = true,
            candidatesOverride = engine,
            phonetics = listOf(PhoneticSelection("jok", "845", false)),
        )
        val top4 = snap.barItems.take(4).map { it.text }
        assertEquals("首位應為唯一保留的最優 5 字長句", "药膏盒里面", top4[0])
        assertTrue("2~4 字短詞「药膏」應緊接長句出現在前 4 格（actual=$top4）", "药膏" in top4)
        assertTrue("2~4 字短詞「约稿」應緊接長句出現在前 4 格（actual=$top4）", "约稿" in top4)
    }
}
