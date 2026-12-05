package com.hazukieq.hkrime.core.twelvekey

import com.hazukieq.hkrime.core.panel.INITIAL_CHAR_SEGMENT

import com.hazukieq.hkrime.core.multikey.CandidateInputBoundary
import com.hazukieq.hkrime.core.multikey.CandidateSelection
import com.hazukieq.hkrime.core.multikey.InitialDisambiguation
import com.hazukieq.hkrime.core.multikey.MultiKeyProfile
import com.hazukieq.hkrime.core.multikey.PhoneticSelection
import com.hazukieq.hkrime.core.panel.CandidateItem
import com.hazukieq.hkrime.core.panel.CandidateRanking
import com.hazukieq.hkrime.core.panel.EngineCandidateSpan
import com.hazukieq.hkrime.core.panel.Fallback
import com.hazukieq.hkrime.core.panel.INITIAL_LETTER_SEGMENT
import com.hazukieq.hkrime.core.panel.RECOMMEND_SEGMENT
import com.hazukieq.hkrime.core.panel.RecommendationLayer
import com.hazukieq.hkrime.core.panel.SyllableGroup
import com.hazukieq.hkrime.core.panel.TwelveKeySnapshot

import com.hazukieq.hkrime.util.DiagLog
import com.hazukieq.hkrime.BuildConfig
import com.hazukieq.hkrime.core.Rime
import com.hazukieq.hkrime.core.panel.EngineLocalState
import timber.log.Timber

/**
 * 構建不可變候選快照。調用方持 ENGINE_LOCK，local 讀取輸入/分段，
 * build 枚舉候選並生成候選條、面板與預覽。普通刷新在後台執行。
 */
object TwelveKeySnapshotBuilder {


    /** 一次向 librime 要多少條候選（見 [TwelveKeyTuning.MAX_CANDIDATES]）。 */
    const val MAX_CANDIDATES = TwelveKeyTuning.MAX_CANDIDATES

    /** 候選條一頁顯示幾條（見 [TwelveKeyTuning.BAR_ITEMS]）。 */
    private const val BAR_ITEMS = TwelveKeyTuning.BAR_ITEMS

    /** 無候選時「本地原文」最多顯示多少碼位字母（見 [TwelveKeyTuning.MAX_FALLBACK_CODE]）。 */
    private const val MAX_FALLBACK_CODE = TwelveKeyTuning.MAX_FALLBACK_CODE

    private const val FIRST_SEGMENT_CHARS = TwelveKeyTuning.FIRST_SEGMENT_CHARS

    /** 兼容工廠方法：實際引擎無關結構已抽離至 `core.panel.EngineLocalState`。 */
    fun Local(
        input: String,
        consumedEnd: Int,
        remaining: String,
        segmentsKey: String,
        rawPreedit: String = "",
    ): EngineLocalState = EngineLocalState(input, consumedEnd, remaining, segmentsKey, rawPreedit)

    private val FALLBACK_LETTERS = mapOf(
        '3' to "u",
        '1' to "ng",
        'w' to "th",
        'y' to "nz",
        '4' to "m",
        '5' to "k",
        '7' to "p",
        '8' to "z",
        '9' to "q",
    )

    /** 只讀 input/segments/remaining，不做枚舉；調用方需持引擎鎖。 */
    fun local(): EngineLocalState = EngineLocalState.read()

    /** 快照緩存鍵：input + 分段（status 也會影響 consumedEnd）。 */
    fun cacheKey(
        local: EngineLocalState,
        full: Boolean,
        segmentAnchor: Char? = null,
        segmented: Boolean = false,
        appRankingEnabled: Boolean = true,
    ): String =
        local.contextKey +
            "|p" + MultiKeyProfile.active.id +
            (if (full) "|full" else "|bar") +
            (if (segmentAnchor == null) "" else "|a" + segmentAnchor.code) +
            (if (segmented) "|seg" else "") + "|r" + (if (appRankingEnabled) "1" else "0")

    /**
     * 全量枚舉 + 分組；不讀引擎以外的東西。調用方需持引擎鎖（可在後台線程）。
     *
     * @param applyLearning 是否套用 App 側學習排序（12 鍵候選條自己排序；非 12 鍵方案的
     *   候選條由 librime 直接提供，面板必須保持引擎順序，否則面板順序 ≠ 候選條順序）。
     * @param mapFallbackLetters 兜底是否把 12 鍵碼映射成拼音字母（非 12 鍵方案輸入的就是
     *   字母，原樣上屏即可）。
     */
    fun build(
        local: EngineLocalState,
        maxCandidates: Int = MAX_CANDIDATES,
        applyLearning: Boolean = true,
        mapFallbackLetters: Boolean = true,
        segmentAnchor: Char? = null,
        segmented: Boolean = false,
        wantGroups: Boolean = true,
        /** 單測注入：非 null 時不碰引擎，直接用這份候選（text/comment/index）。 */
        candidatesOverride: List<CandidateItem>? = null,
        initial: String? = null,
        appRankingEnabled: Boolean = true,
        phonetics: List<PhoneticSelection> = emptyList(),
        preFetchedSnapshot: List<Array<String>>? = null,
        preFetchedInlinePrefix: String? = null,
        /** 本輪連續輸入中已經成句的真實前綴候選（如 `我敢肯定`），防止長句尾段崩塌時前半句消失。 */
        prefixCandidates: List<CandidateItem> = emptyList(),
    ): TwelveKeySnapshot {
        if (local.isEmpty) return TwelveKeySnapshot.EMPTY
        val input = local.input
        val consumedEnd = local.consumedEnd
        val remaining = local.remaining

        // 全量枚舉：native 由 engine-probe 並行補，可能 UnsatisfiedLinkError → 降級單頁。
        // 每條候選必須帶著「引擎全域下標」——重排後顯示順序 ≠ 引擎順序，
        // 點擊時要回傳原始下標（否則就是「貨不對版」）。
        val flat: List<CandidateItem>
        var degraded = false
        val probeMore = wantGroups && phonetics.isNotEmpty() &&
            maxCandidates >= TwelveKeyTuning.CONFIRM_RECOMMEND_LIMIT &&
            maxCandidates < TwelveKeyTuning.CONFIRM_ALL_LIMIT
        val hasEngineMore: Boolean
        var __enumStartNs = System.nanoTime()
        var __enumMs = 0L
        if (candidatesOverride != null) {
            // 單測：完全繞開引擎（bar/full 兩條構建路徑要對同一份候選給出同一份「候選條 + 預覽 + 兜底」）。
            val filtered = candidatesOverride.filter { InitialDisambiguation.matches(initial, it.engineSpan?.sourceComment ?: it.comment) }
            hasEngineMore = probeMore && filtered.size > maxCandidates
            flat = filtered.take(maxCandidates)
        } else {
            __enumStartNs = System.nanoTime()
            val fetchLimit = if (probeMore) maxCandidates + 1 else maxCandidates
            val snapshot = preFetchedSnapshot ?: runCatching { Rime.candidatesSnapshot(fetchLimit) }.getOrNull()
            __enumMs = (System.nanoTime() - __enumStartNs) / 1_000_000
            if (__enumMs >= 8) DiagLog.d("perf", "enum=${__enumMs}ms code=$input n=${snapshot?.size ?: -1}")

        if (snapshot != null) {
            hasEngineMore = probeMore && snapshot.size > maxCandidates
            flat = snapshot.take(maxCandidates).mapIndexed { index, row ->
                CandidateItem(
                    text = row.getOrNull(0) ?: "",
                    comment = cleanComment(row.getOrNull(1)),
                    index = row.getOrNull(5)?.toIntOrNull() ?: index,
                    engineSpan = EngineCandidateSpan.fromRow(row),
                    openccModified = row.getOrNull(6) == "1",
                    isUserPhrase = row.getOrNull(8) == "1",
                )
            }
        } else {
                degraded = true
                hasEngineMore = false
                flat = singlePageFallback().mapIndexed { index, (text, comment) ->
                    CandidateItem(text, cleanComment(comment), index)
                }
            }
        }

        if (phonetics.isNotEmpty()) {
            return phoneticSnapshot(local, flat, wantGroups, phonetics, appRankingEnabled, degraded, maxCandidates, hasEngineMore)
        }
        if (!appRankingEnabled) return engineOnlySnapshot(local, flat, wantGroups, mapFallbackLetters, initial, degraded)

        val __tFlat = System.nanoTime()
        // 排序與學習已收歸 librime 原生引擎（Table 烘焙字頻 + UserDictionary + Bigram + Gram），
        // App 側不再對常規態候選做二次重排。
        val ordered = flat
        val __tRanked = System.nanoTime()
        val __tMerge0 = __tRanked
        // 僅在引擎完全無候選時才查 App 字典單字兜底。
        val fallbackChars = if (ordered.isEmpty() && remaining.isNotEmpty()) {
            dictionaryFallbackChars(remaining, initial)
        } else {
            emptyList()
        }
        // 候選條固定從前 BAR_CANDIDATES 條引擎窗口計算，確保 bar/full 前 12 項一致。
        val barOrdered = if (wantGroups && flat.size > TwelveKeyTuning.BAR_CANDIDATES) {
            flat.subList(0, TwelveKeyTuning.BAR_CANDIDATES)
        } else {
            ordered
        }
        val inputBinder = CandidateSelection.InputBinder(remaining, consumedEnd)
        val firstSegSyllables = splitParts(remaining, initial).firstOrNull()
            ?.takeIf { it.rest.isNotEmpty() }
            ?.syllables
            ?.take(TwelveKeyTuning.FIRST_SEGMENT_CHARS)
            ?.toSet()
            .orEmpty()
        val rec = RecommendationLayer.normal(
            ordered = ordered,
            barOrdered = barOrdered,
            fallbackChars = fallbackChars,
            prefixCandidates = prefixCandidates,
            remaining = remaining,
            inputBinder = inputBinder,
            wantGroups = wantGroups,
            mapFallbackLetters = mapFallbackLetters,
            firstSegmentSyllables = firstSegSyllables,
        )
        val barWithPrefix = rec.barEntries
        val recommendWithPrefix = rec.recommend
        // 推薦組固定排左列第一（reading 為空 + [RECOMMEND_SEGMENT] 標記）；空的就不插，
        // 這樣「候選全上了條」時段組自然回到第 0 組。
        val sidebarConfirm = if (mapFallbackLetters) confirmGroups(remaining, emptyList()) else emptyList()
        val groupsWithRecommend = if (!wantGroups) {
            emptyList()
        } else {
            val recommendRow = if (recommendWithPrefix.isEmpty()) {
                emptyList()
            } else {
                listOf(
                    SyllableGroup(
                        reading = "",
                        syllables = emptyList(),
                        items = recommendWithPrefix,
                        segment = RECOMMEND_SEGMENT,
                    ),
                )
            }
            if (mapFallbackLetters) {
                recommendRow + sidebarConfirm
            } else {
                recommendRow
            }
        }
        // 預覽文字與候選條第 0 條同源：一次算好，隨快照發佈。
        val previewText = barWithPrefix.firstOrNull { it.text.isNotEmpty() }?.text ?: ""
        // 已選前綴（librime context 裡尚未 commit 的字）+ 第一條候選 = 嵌入式預覽全文
        // App 側暫存的字（兜底逐段選字）也要算進嵌入式預覽，否則選中的字在輸入框裡看不到。
        val inlineText = (preFetchedInlinePrefix ?: runCatching { Rime.getCompositionPrefix() }.getOrDefault("")) + previewText
        // 兜底按引擎和字典候選是否可用判斷，不能把面板關閉的空 groups 當成無候選。
        val fallback = if (shouldShowFallback(barWithPrefix.size, remaining)) {
            val raw = remaining.takeLast(MAX_FALLBACK_CODE)
            val dbg = runCatching { Rime.debug_enumerate_info() }.getOrElse { "n/a(${it.javaClass.simpleName})" }
            Timber.i("twelvekey: fallback remaining=%s flat=%d composing=%b %s",
                remaining, flat.size, runCatching { Rime.isComposing() }.getOrDefault(false), dbg)
            Fallback(rawCode = raw, letters = if (mapFallbackLetters) toLetters(raw) else raw)
        } else {
            null
        }
        if (degraded) {
            Timber.w("twelvekey: enumerate native missing, degraded to single page (%d)", flat.size)
        }
        val boundGroups = if (wantGroups) {
            groupsWithRecommend.map { group -> group.copy(items = group.items.map { if (it.inputSpan != null) it else inputBinder.bind(it) }) }
        } else {
            emptyList()
        }
        val boundBar = barWithPrefix.take(BAR_ITEMS).map { if (it.inputSpan != null) it else inputBinder.bind(it) }
        val boundRecommend = recommendWithPrefix.map { if (it.inputSpan != null) it else inputBinder.bind(it) }
        DiagLog.d(
            "snapshot",
            "build code=${input} mode=app wantGroups=$wantGroups groups=${groupsWithRecommend.size}" +
                " bar=${barWithPrefix.size} engine=${flat.size}" +
                " all=[" + groupsWithRecommend.joinToString(",") { it.reading.ifEmpty { "推荐" } } + "]",
        )
        val __tEnd = System.nanoTime()
        val __totalMs = (__tEnd - __tFlat) / 1_000_000
        if (__totalMs >= 10) {
            DiagLog.d(
                "perf",
                "build java: create=${((__tFlat - __enumStartNs) / 1_000_000) - __enumMs}ms rank=${(__tRanked - __tFlat) / 1_000_000}ms rest=${(__tEnd - __tMerge0) / 1_000_000}ms total=${__totalMs}ms n=${flat.size} code=$input",
            )
        }
        return TwelveKeySnapshot(
            input = input,
            consumedEnd = consumedEnd,
            remaining = remaining,
            groups = boundGroups,
            fallback = fallback,
            degradedToSinglePage = degraded,
            barEntries = boundBar,
            recommend = boundRecommend,
            previewText = previewText,
            inlineText = inlineText,
            contextKey = local.contextKey,
            rawPreedit = local.rawPreedit,
            initialChoices = if (mapFallbackLetters && wantGroups) InitialDisambiguation.choices(remaining) else emptyList(),
            initial = null,
            phoneticNavigation = mapFallbackLetters,
            sidebarGroups = sidebarConfirm,
        )
    }

    /**
     * 已確認拼音序列：詞條走引擎（會話屬性讓簡拼分支不被全拼剪枝），
     * 首段漢字走 App 音節→字表（引擎菜單只有整串詞，沒有只覆蓋首段的單字）。
     * 左列字母行與音節行同一份 groups；字母由 [letterChoices] 生成。
     */
    private fun phoneticSnapshot(
        local: EngineLocalState,
        flat: List<CandidateItem>,
        wantGroups: Boolean,
        phonetics: List<PhoneticSelection>,
        appRankingEnabled: Boolean,
        degraded: Boolean,
        maxCandidates: Int = TwelveKeyTuning.CONFIRM_RECOMMEND_LIMIT,
        hasEngineMore: Boolean = false,
    ): TwelveKeySnapshot {
        val code = local.remaining
        val plan = CandidateInputBoundary.InputPlan(code)
        val binder = CandidateSelection.InputBinder(code, local.consumedEnd)
        // 引擎已按 hkrime_initial 在窗口前收窄；這裡再用「完整序列 + 實際跨度」校驗：
        // 只覆蓋前幾段的整音節單字不能冒充已確認序列。
        val matchCache = HashMap<Pair<String, Int>, Boolean>()
        val matched = ArrayList<CandidateItem>(flat.size)
        val barMatched = ArrayList<CandidateItem>(minOf(flat.size, TwelveKeyTuning.BAR_CANDIDATES))
        flat.forEachIndexed { idx, rawItem ->
            val item = binder.bind(rawItem)
            val span = item.inputSpan ?: return@forEachIndexed
            val ok = matchCache.getOrPut(span.reading to span.end) {
                val parsedTokens = TwelveKeyPreedit.parseComment(span.reading)
                PhoneticSelection.matches(span.reading, phonetics, parsedTokens) &&
                    PhoneticSelection.matchesInput(span.reading, code, span.end, phonetics, parsedTokens, plan)
            }
            if (ok) {
                matched.add(item)
                if (idx < TwelveKeyTuning.BAR_CANDIDATES) barMatched.add(item)
            }
        }
        val words = matched.distinctBy { it.text }
        val first = phonetics.firstOrNull()
        val exactRun = phonetics.takeWhile { !it.initialOnly && it.reading.isNotBlank() }
        val confirmedExactEnd = exactRun.sumOf { it.code.length }
        // 候選條與面板都需要首段漢字（引擎菜單沒有只覆蓋首段的單字）。
        val firstChars = if (appRankingEnabled && first != null) {
            firstSegmentChars(first, code).map(binder::bind)
        } else emptyList()
        val rec = if (appRankingEnabled) {
            RecommendationLayer.confirmed(
                engineWords = words.take(maxCandidates),
                barEngineWords = barMatched.distinctBy { it.text },
                firstChars = firstChars,
                confirmedExactEnd = confirmedExactEnd,
                codeLength = code.length,
                exactCount = exactRun.size,
                wantGroups = wantGroups,
            )
        } else {
            RecommendationLayer.Result(
                barEntries = barMatched.distinctBy { it.text }.take(TwelveKeyTuning.BAR_ITEMS),
                recommend = if (wantGroups) words.take(maxCandidates) else emptyList(),
            )
        }
        val recommend = rec.recommend
        val hasMore = wantGroups && !degraded &&
            hasEngineMore &&
            recommend.size >= TwelveKeyTuning.CONFIRM_RECOMMEND_LIMIT &&
            maxCandidates < TwelveKeyTuning.CONFIRM_ALL_LIMIT
        val bar = rec.barEntries
        val letters = letterChoices(code, phonetics)
        val sidebarConfirm = confirmGroups(code, phonetics)
        val groups = if (wantGroups) {
            listOf(SyllableGroup("", emptyList(), recommend, RECOMMEND_SEGMENT)) +
                sidebarConfirm
        } else emptyList()
        val preview = bar.firstOrNull()?.text.orEmpty()
        DiagLog.d("snapshot", "build code=${local.input} mode=confirm wantGroups=$wantGroups" +
            " groups=${groups.size} bar=${bar.size} words=${words.size} chars=${firstChars.size}" +
            " hasMore=$hasMore phonetics=${phonetics.joinToString(" ")}")
        return TwelveKeySnapshot(
            input = local.input, consumedEnd = local.consumedEnd, remaining = code,
            groups = groups, fallback = null, degradedToSinglePage = degraded,
            barEntries = bar, recommend = recommend,
            previewText = preview,
            inlineText = runCatching { Rime.getCompositionPrefix() }.getOrDefault("") + preview,
            contextKey = local.contextKey, rawPreedit = local.rawPreedit,
            initialChoices = letters,
            initial = selectedLetter(code, phonetics),
            engineOrderOnly = !appRankingEnabled,
            phonetics = phonetics, phoneticNavigation = true,
            hasMore = hasMore,
            sidebarGroups = sidebarConfirm,
        )
    }

    /**
     * 樂觀瞬時快照（<1ms，不碰引擎）：左列點擊確認或退格撤回時，立刻推進左列與預覽，
     * 右列先從當前內存候選 + 首段漢字過濾展示，後台引擎枚舉完成後再無縫補齊。
     */
    fun optimisticPhonetic(
        previous: TwelveKeySnapshot,
        remaining: String,
        phonetics: List<PhoneticSelection>,
        appRankingEnabled: Boolean,
    ): TwelveKeySnapshot? {
        if (remaining.isEmpty() || previous.isEmpty || previous.remaining != remaining) return null
        val binder = CandidateSelection.InputBinder(remaining, 0)
        val pool = if (previous.recommend.isNotEmpty()) previous.recommend else previous.barEntries
        // 互斥聲母/音節切換（如 d↔f、b↔c）時，previous 裡不可能有任何匹配新序列的詞，
        // 直接跳過主線程對舊池數百條候選的無效 binder.bind()，避免卡頓主線程。
        val prevFirst = previous.phonetics.firstOrNull()
        val nextFirst = phonetics.firstOrNull()
        val disjointFirst = prevFirst != null && nextFirst != null &&
            prevFirst.reading != nextFirst.reading &&
            !nextFirst.reading.startsWith(prevFirst.reading) &&
            !prevFirst.reading.startsWith(nextFirst.reading)
        val matched = when {
            phonetics.isEmpty() -> pool
            disjointFirst -> emptyList()
            else -> pool.take(TwelveKeyTuning.CONFIRM_RECOMMEND_LIMIT).map { item ->
                // 樂觀預覽不走引擎 index，避免後台尚未重放完成時誤觸舊菜單下標。
                binder.bind(item.copy(index = -1, engineSpan = null))
            }.filter { item ->
                val span = item.inputSpan ?: return@filter false
                PhoneticSelection.matches(span.reading, phonetics) &&
                    PhoneticSelection.matchesInput(span.reading, remaining, span.end, phonetics)
            }
        }
        val words = matched.distinctBy { it.text }
        val first = phonetics.firstOrNull()
        val firstChars = if (appRankingEnabled && first != null) {
            firstSegmentChars(first, remaining).take(32).map(binder::bind)
        } else emptyList()
        val rankedWords = words.take(TwelveKeyTuning.CONFIRM_RECOMMEND_LIMIT)
        val split = TwelveKeyTuning.CONFIRM_CHARS_AFTER_WORDS.coerceIn(0, rankedWords.size)
        val recommend = (rankedWords.take(split) + firstChars + rankedWords.drop(split)).distinctBy { it.text }
        val bar = (words.take(TwelveKeyTuning.BAR_CANDIDATES) + firstChars).distinctBy { it.text }
            .take(TwelveKeyTuning.BAR_ITEMS)
        val letters = letterChoices(remaining, phonetics)
        val sidebarConfirm = confirmGroups(remaining, phonetics)
        val groups = listOf(SyllableGroup("", emptyList(), recommend, RECOMMEND_SEGMENT)) +
            sidebarConfirm
        val preview = bar.firstOrNull()?.text.orEmpty()
        return TwelveKeySnapshot(
            input = remaining,
            consumedEnd = 0,
            remaining = remaining,
            groups = groups,
            fallback = null,
            degradedToSinglePage = false,
            barEntries = bar,
            recommend = recommend,
            previewText = preview,
            inlineText = preview,
            contextKey = previous.contextKey,
            rawPreedit = previous.rawPreedit.ifEmpty { remaining },
            initialChoices = letters,
            initial = selectedLetter(remaining, phonetics),
            engineOrderOnly = !appRankingEnabled,
            phonetics = phonetics,
            phoneticNavigation = true,
            sidebarGroups = sidebarConfirm,
        )
    }

    /**
     * 左列「確認」行：把當前待確認碼轉成確切音節或首字母。
     *
     * 完整音節 = 碼前綴命中的音節（`5a → ka/la`，`we → the`，`5we → 無`）；
     * 字母 = 下一個碼鍵的合法首拼（`5a → k/l`）。點按即確認該段並推進；
     * 待確認碼為空時，列最後一段簡拼可切換的字母（`b ↔ c`）。
     */
    internal fun confirmGroups(code: String, phonetics: List<PhoneticSelection>): List<SyllableGroup> {
        val profile = MultiKeyProfile.active
        val pending = PhoneticSelection.pending(code, phonetics)
        val rows = ArrayList<SyllableGroup>()
        if (pending.isNotEmpty()) {
            profile.syllablesCompletingPrefix(pending)
                .take(TwelveKeyTuning.MAX_CONFIRM_SYLLABLES)
                .forEach { syllable ->
                    rows.add(SyllableGroup(syllable, listOf(syllable), emptyList()))
                }
            InitialDisambiguation.choices(pending).forEach { letter ->
                rows.add(SyllableGroup(letter, emptyList(), emptyList(), INITIAL_LETTER_SEGMENT))
            }
            return rows
        }
        val last = phonetics.lastOrNull() ?: return rows
        val lastCode = last.code.trim { it == '\'' || it.isWhitespace() }
        if (lastCode.isEmpty()) return rows
        if (!last.initialOnly) {
            // 末段已確認為完整音節（含單音節如 pau / tai）：保留左列該段候選音節並高亮當前選中項，
            // 不再隱藏左列，方便直覺查看已選音節或同段切換（如 pau ↔ sau、ke ↔ le）。
            val syllables = profile.syllablesCompletingPrefix(lastCode)
                .take(TwelveKeyTuning.MAX_CONFIRM_SYLLABLES)
            val ordered = if (last.reading in syllables) syllables else listOf(last.reading) + syllables
            ordered.forEach { syllable ->
                rows.add(SyllableGroup(syllable, listOf(syllable), emptyList()))
            }
            InitialDisambiguation.choices(lastCode).forEach { letter ->
                rows.add(SyllableGroup(letter, emptyList(), emptyList(), INITIAL_LETTER_SEGMENT))
            }
            return rows
        }
        InitialDisambiguation.choices(lastCode).forEach { letter ->
            rows.add(SyllableGroup(letter, emptyList(), emptyList(), INITIAL_LETTER_SEGMENT))
        }
        return rows
    }

    /**
     * 左列字母：有待確認碼就列待確認首鍵的合法首拼；否則列最後一段（簡拼）可切換的首拼。
     * 與 [TwelveKeyPreedit.keyInitialLetters] 同口徑，不在 UI 重複判定。
     */
    internal fun letterChoices(code: String, phonetics: List<PhoneticSelection>): List<String> {
        val pending = PhoneticSelection.pending(code, phonetics)
        if (pending.isNotEmpty()) return InitialDisambiguation.choices(pending)
        val last = phonetics.lastOrNull() ?: return InitialDisambiguation.choices(code)
        if (!last.initialOnly) return emptyList()
        return InitialDisambiguation.choices(last.code)
    }

    /** 選中態：只有「原碼已到尾、最後一段是簡拼」時才高亮字母（可切換）。 */
    internal fun selectedLetter(code: String, phonetics: List<PhoneticSelection>): String? {
        val last = phonetics.lastOrNull() ?: return null
        if (!last.initialOnly) return null
        if (PhoneticSelection.pending(code, phonetics).isNotEmpty()) return null
        return last.reading
    }

    /** 首段漢字：簡拼段取該首字母下全部音節的字；完整音節取該音節的字。 */
    private fun firstSegmentChars(first: PhoneticSelection, code: String): List<CandidateItem> {
        val profile = MultiKeyProfile.active
        val unit = profile.initialUnit(first.reading)
        val syllables = if (first.initialOnly) {
            profile.syllablesByInitials(listOf(unit))
        } else {
            listOf(first.reading)
        }
        if (syllables.isEmpty()) return emptyList()
        if (!code.startsWith(first.code)) return emptyList()
        val rest = code.substring(first.code.length)
        val seen = HashSet<String>()
        val chars = ArrayList<Triple<String, String, Int>>()
        val perSyllableLimit = if (first.initialOnly && syllables.size > 4) 24 else TwelveKeyTuning.SEGMENT_CHARS_LIMIT
        for (syllable in syllables) {
            val nativeChars = if (first.initialOnly && chars.size >= TwelveKeyTuning.SEGMENT_CHARS_LIMIT) {
                emptyList()
            } else {
                runCatching {
                    synchronized(Rime.ENGINE_LOCK) {
                        Rime.query_syllable_chars(syllable, perSyllableLimit)?.toList()
                    }
                }.getOrNull().orEmpty()
            }
            val list = if (nativeChars.isNotEmpty()) {
                nativeChars
            } else {
                TwelveKeyPreedit.charsForSyllable(syllable, TwelveKeyTuning.SEGMENT_CHARS_LIMIT)
            }
            for ((rankIdx, ch) in list.withIndex()) {
                if (!seen.add(ch)) continue
                val baseScore = if (nativeChars.isNotEmpty()) {
                    100_000 - rankIdx
                } else {
                    TwelveKeyPreedit.generalScore(ch)
                }
                // 首拼確認態（如點 b）：若詞典裡有對應的單字母候選（b/B），確保直接露出在前排不被 120 上限截掉。
                val score = if (first.initialOnly && unit.length == 1 &&
                    ch.length == 1 && ch[0].lowercaseChar() == unit[0]
                ) {
                    maxOf(baseScore, 100_000)
                } else {
                    baseScore
                }
                chars.add(Triple(syllable, ch, score))
            }
        }
        return chars.sortedWith(
            compareByDescending<Triple<String, String, Int>> { it.third }.thenBy { it.second },
        ).take(TwelveKeyTuning.INITIAL_CHARS_LIMIT).map { (syllable, ch, _) ->
            CandidateItem(
                text = ch,
                comment = syllable,
                index = -1,
                segment = INITIAL_CHAR_SEGMENT,
                restCode = rest,
            )
        }
    }

    private fun engineOnlySnapshot(
        local: EngineLocalState,
        flat: List<CandidateItem>,
        wantGroups: Boolean,
        mapFallbackLetters: Boolean,
        initial: String?,
        degraded: Boolean,
    ): TwelveKeySnapshot {
        val binder = CandidateSelection.InputBinder(local.remaining, local.consumedEnd)
        val candidates = flat.map(binder::bind)
        val rec = RecommendationLayer.engineOnly(candidates, wantGroups)
        val bar = rec.barEntries
        val groups = if (wantGroups && candidates.isNotEmpty()) {
            listOf(SyllableGroup("", emptyList(), rec.recommend, RECOMMEND_SEGMENT)) +
                CandidateRanking.groupCandidates(candidates, maxGroups = TwelveKeyTuning.MAX_GROUPS - 1)
        } else emptyList()
        val preview = bar.firstOrNull()?.text.orEmpty()
        DiagLog.d("snapshot", "build code=${local.input} mode=engine wantGroups=$wantGroups" +
            " groups=${groups.size} bar=${bar.size} engine=${candidates.size}" +
            " indices=${bar.joinToString(",") { it.index.toString() }}")
        return TwelveKeySnapshot(
            input = local.input,
            consumedEnd = local.consumedEnd,
            remaining = local.remaining,
            groups = groups,
            fallback = null,
            degradedToSinglePage = degraded,
            barEntries = bar,
            recommend = if (wantGroups) candidates else emptyList(),
            previewText = preview,
            inlineText = runCatching { Rime.getCompositionPrefix() }.getOrDefault("") + preview,
            contextKey = local.contextKey,
            rawPreedit = local.rawPreedit,
            initialChoices = if (mapFallbackLetters) InitialDisambiguation.choices(local.remaining) else emptyList(),
            initial = null,
            engineOrderOnly = true,
            phoneticNavigation = mapFallbackLetters,
            sidebarGroups = if (mapFallbackLetters) confirmGroups(local.remaining, emptyList()) else emptyList(),
        )
    }

    /**
     * 判斷引擎候選數是否為零；面板關閉時 groups 為空不能用作此判據。
     */
    internal fun shouldShowFallback(engineCandidateCount: Int, remaining: String): Boolean =
        engineCandidateCount == 0 && remaining.isNotEmpty()

    internal data class SplitPart(
        val head: String,
        val rest: String,
        val syllables: List<String>,
        val headIsCompleteSyllable: Boolean,
        val allowSuffixOnly: Boolean,
    )

    /**
     * 把碼串拆成「合法第一段切法」並展開第一段音節（供 CandidateSelection、首段單字補位、半音節補全與字典兜底共用）。
     */
    internal fun splitParts(codes: String, initial: String? = null): List<SplitPart> {
        if (codes.isEmpty()) return emptyList()
        val single = if (TwelveKeyPreedit.isSingleSyllable(codes)) listOf(codes to "") else emptyList()
        val splits = (single + TwelveKeyPreedit.splitHeads(codes)).distinctBy { it.first }
        if (splits.isEmpty()) return emptyList()
        return splits.mapIndexed { index, (head, rest) ->
            val headPool = TwelveKeyPreedit.syllableCountForCode(head)
            val baseLimit = if (headPool >= TwelveKeyTuning.RICH_SYLLABLE_THRESHOLD) {
                TwelveKeyTuning.SEGMENT_SYLLABLE_LIMIT_RICH
            } else {
                TwelveKeyTuning.SEGMENT_SYLLABLE_LIMIT
            }
            val quota = if (index == 0) baseLimit else baseLimit / TwelveKeyTuning.SECONDARY_SPLIT_DIVISOR
            val headIsCompleteSyllable = TwelveKeyPreedit.isSingleSyllable(head)
            val allowSuffixOnly = rest.isEmpty()
            val syllables = TwelveKeyPreedit
                .syllablesForSegment(head, quota, headIsCompleteSyllable, allowSuffixOnly = allowSuffixOnly, initial = initial)
                .ifEmpty {
                    TwelveKeyPreedit.syllablesForSegment(
                        head, quota, false, allowSuffixOnly = allowSuffixOnly, initial = initial,
                    )
                }
            SplitPart(
                head = head,
                rest = rest,
                syllables = syllables,
                headIsCompleteSyllable = headIsCompleteSyllable,
                allowSuffixOnly = allowSuffixOnly,
            )
        }
    }

    /**
     * 引擎完全無候選時的輕量單字兜底：取第一待選段的合法音節並查字典單字。
     */
    private fun dictionaryFallbackChars(remaining: String, initial: String? = null): List<CandidateItem> {
        val codes = remaining.replace("'", "")
        if (codes.isEmpty()) return emptyList()
        val out = ArrayList<CandidateItem>(TwelveKeyTuning.BAR_ITEMS)
        val seen = HashSet<String>()
        for (part in splitParts(codes, initial)) {
            for (syl in part.syllables) {
                for (ch in TwelveKeyPreedit.charsForSyllable(syl, TwelveKeyTuning.BAR_ITEMS)) {
                    if (!seen.add(ch)) continue
                    out.add(CandidateItem(ch, syl, index = -1, segment = 0, restCode = part.rest))
                    if (out.size >= TwelveKeyTuning.BAR_ITEMS * 2) return out
                }
            }
        }
        return out
    }

    /**
     * 同步完成 local 與 build；調用方負責執行線程和引擎鎖。
     */
    fun build(): TwelveKeySnapshot = build(local())

    /**
     * 已選/已確認（status>=2）段的最大 end，使用 raw input 的 UTF-8 字節偏移。
     */
    fun consumedEnd(input: String): Int {
        val segs = runCatching { Rime.getRimeCompositionSegments() }.getOrNull() ?: return 0
        return consumedEndOf(segs, input)
    }

    private fun consumedEndOf(segs: IntArray, input: String): Int {
        val inputBytes = input.toByteArray(Charsets.UTF_8).size
        var end = 0
        var i = 0
        while (i + 2 < segs.size) {
            val segEnd = segs[i + 1]
            val status = segs[i + 2]
            if (status >= 2) end = maxOf(end, segEnd.coerceIn(0, inputBytes))
            i += 3
        }
        return end
    }

    fun remainingOf(input: String, consumedEnd: Int): String {
        if (consumedEnd <= 0 || input.isEmpty()) return input
        val bytes = input.toByteArray(Charsets.UTF_8)
        if (consumedEnd >= bytes.size) return ""
        return String(bytes, consumedEnd, bytes.size - consumedEnd, Charsets.UTF_8)
    }

    /** 多鍵碼 → 代表字母（只用於本地兜底上屏，不影響引擎）。 */
    fun toLetters(rawCode: String): String = buildString(rawCode.length + 8) {
        val profile = MultiKeyProfile.active
        rawCode.forEach { code ->
            append(profile.fallbackLetter(code))
        }
    }

    /**
     * rime-ice 這類方案的 `translator/comment_format` 會把拼音包成 `［…］`
     * （`xform/^/［/` + `xform/$/］/`），面板左列的分組鍵與候選下面那行註釋都不該帶全角括號，
     * 這裡統一把包裝剝掉；其他形式的 comment 原樣保留。
     */
    internal fun cleanCommentForSelection(comment: String?): String = cleanComment(comment)

    private fun cleanComment(raw: String?): String {
        val text = raw?.trim().orEmpty()
        if (text.length >= 2 && text.startsWith("\uFF3B") && text.endsWith("\uFF3D")) {
            return text.substring(1, text.length - 1).trim()
        }
        return text
    }

    private fun singlePageFallback(): List<Pair<String, String>> {
        val page = runCatching { Rime.getCandidatesWithoutSwitch() }.getOrNull() ?: return emptyList()
        return page.map { (it.text ?: "") to (it.comment ?: "") }
    }

    internal fun injectPrefixSentences(
        base: List<CandidateItem>,
        prefixes: List<CandidateItem>,
        remaining: String,
        limit: Int,
        maxInject: Int = 2,
        minGapChars: Int = 2,
    ): List<CandidateItem> = RecommendationLayer.injectPrefixSentences(base, prefixes, remaining, limit, maxInject, minGapChars)

    internal fun recommendWords(
        engineCandidates: List<CandidateItem>,
        fallbackChars: List<CandidateItem> = emptyList(),
    ): List<CandidateItem> = RecommendationLayer.recommendWords(engineCandidates, fallbackChars)
}
