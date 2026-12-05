package com.hazukieq.hkrime.core.multikey

import com.hazukieq.hkrime.core.panel.EngineLocalState
import com.hazukieq.hkrime.core.panel.PanelMode
import com.hazukieq.hkrime.core.panel.PanelSnapshot
import com.hazukieq.hkrime.core.panel.PanelSnapshotCommon
import com.hazukieq.hkrime.core.panel.PanelTuning

import com.hazukieq.hkrime.core.Rime
import com.hazukieq.hkrime.core.panel.CandidateItem
import com.hazukieq.hkrime.core.panel.EngineCandidateSpan
import com.hazukieq.hkrime.core.panel.Fallback
import com.hazukieq.hkrime.core.panel.INITIAL_LETTER_SEGMENT
import com.hazukieq.hkrime.core.panel.RECOMMEND_SEGMENT
import com.hazukieq.hkrime.core.panel.RecommendationLayer
import com.hazukieq.hkrime.core.panel.SyllableGroup
import com.hazukieq.hkrime.util.DiagLog

/**
 * 非客語多鍵模糊方案專用快照構建器（如普通話 9 鍵 `rime_ice_t9` 及後續其他非客語 9 鍵/多鍵方案）。
 *
 * 與客語 12 鍵 `TwelveKeySnapshotBuilder` / `TwelveKeyPreedit` 徹底隔離：
 * - 不依賴任何客語詞典、單字表或 12 鍵折疊邏輯；
 * - 推薦編排統一委託 [RecommendationLayer]；
 * - 左列確認行遵守「同段恆定順序」不變量：無論處於初始態、選中完整音節（如 `e`）還是選中聲母（如 `f`），
 *   同鍵候選始終維持同一順序（單鍵按自然鍵位字母序 `d, e, f`），只切高亮、嚴禁選中後重排。
 */
object MultiKeySnapshotBuilder {

    fun build(
        local: EngineLocalState,
        maxCandidates: Int = PanelTuning.MAX_CANDIDATES,
        wantGroups: Boolean = true,
        candidatesOverride: List<CandidateItem>? = null,
        appRankingEnabled: Boolean = true,
        phonetics: List<PhoneticSelection> = emptyList(),
        preFetchedSnapshot: List<Array<String>>? = null,
        preFetchedInlinePrefix: String? = null,
        prefixCandidates: List<CandidateItem> = emptyList(),
        profile: MultiKeyProfile = MultiKeyProfile.active,
    ): PanelSnapshot {
        if (local.isEmpty) return PanelSnapshot.EMPTY
        val input = local.input
        val consumedEnd = local.consumedEnd
        val remaining = local.remaining
        val probeMore = wantGroups && phonetics.isNotEmpty() &&
            maxCandidates >= PanelTuning.CONFIRM_RECOMMEND_LIMIT &&
            maxCandidates < PanelTuning.CONFIRM_ALL_LIMIT

        val flat: List<CandidateItem>
        var degraded = false
        val hasEngineMore: Boolean
        if (candidatesOverride != null) {
            hasEngineMore = probeMore && candidatesOverride.size > maxCandidates
            flat = candidatesOverride.take(maxCandidates)
        } else {
            val fetchLimit = if (probeMore) maxCandidates + 1 else maxCandidates
            val snapshot = preFetchedSnapshot ?: runCatching { Rime.candidatesSnapshot(fetchLimit) }.getOrNull()
            if (snapshot != null) {
                hasEngineMore = probeMore && snapshot.size > maxCandidates
                flat = snapshot.take(maxCandidates).mapIndexed { index, row ->
                    CandidateItem(
                        text = row.getOrNull(0) ?: "",
                        comment = PanelSnapshotCommon.cleanComment(row.getOrNull(1)),
                        index = row.getOrNull(5)?.toIntOrNull() ?: index,
                        engineSpan = EngineCandidateSpan.fromRow(row),
                        openccModified = row.getOrNull(6) == "1",
                        isUserPhrase = row.getOrNull(8) == "1",
                    )
                }
            } else {
                degraded = true
                hasEngineMore = false
                val page = runCatching { Rime.getCandidatesWithoutSwitch() }.getOrNull().orEmpty()
                flat = page.mapIndexed { index, cand ->
                    CandidateItem(
                        text = cand.text ?: "",
                        comment = PanelSnapshotCommon.cleanComment(cand.comment),
                        index = index,
                    )
                }
            }
        }

        if (phonetics.isNotEmpty()) {
            return phoneticSnapshot(local, flat, wantGroups, phonetics, appRankingEnabled, degraded, maxCandidates, hasEngineMore, profile)
        }
        if (!appRankingEnabled) {
            val binder = CandidateSelection.InputBinder(remaining, consumedEnd)
            val candidates = flat.map(binder::bind)
            val rec = RecommendationLayer.engineOnly(candidates, wantGroups)
            val sidebarConfirm = confirmGroups(remaining, emptyList(), profile)
            val groups = if (wantGroups && candidates.isNotEmpty()) {
                listOf(SyllableGroup("", emptyList(), rec.recommend, RECOMMEND_SEGMENT)) +
                    sidebarConfirm
            } else {
                emptyList()
            }
            val preview = rec.barEntries.firstOrNull()?.text.orEmpty()
            return PanelSnapshot(
                input = input,
                consumedEnd = consumedEnd,
                remaining = remaining,
                groups = groups,
                fallback = null,
                degradedToSinglePage = degraded,
                barEntries = rec.barEntries,
                recommend = rec.recommend,
                previewText = preview,
                inlineText = (preFetchedInlinePrefix ?: runCatching { Rime.getCompositionPrefix() }.getOrDefault("")) + preview,
                contextKey = local.contextKey,
                rawPreedit = local.rawPreedit,
                initialChoices = if (wantGroups) InitialDisambiguation.choices(remaining) else emptyList(),
                initial = null,
                engineOrderOnly = true,
                phoneticNavigation = true,
                mode = PanelMode.MULTI_KEY,
                sidebarGroups = sidebarConfirm,
            )
        }

        val barOrdered = if (wantGroups && flat.size > PanelTuning.BAR_CANDIDATES) {
            flat.subList(0, PanelTuning.BAR_CANDIDATES)
        } else {
            flat
        }
        val inputBinder = CandidateSelection.InputBinder(remaining, consumedEnd)
        val rec = RecommendationLayer.normal(
            ordered = flat,
            barOrdered = barOrdered,
            fallbackChars = emptyList(),
            prefixCandidates = prefixCandidates,
            remaining = remaining,
            inputBinder = inputBinder,
            wantGroups = wantGroups,
            mapFallbackLetters = true,
            firstSegmentSyllables = emptySet(),
        )
        val boundBar = rec.barEntries.take(PanelTuning.BAR_ITEMS).map { if (it.inputSpan != null) it else inputBinder.bind(it) }
        val boundRecommend = rec.recommend.map { if (it.inputSpan != null) it else inputBinder.bind(it) }
        val sidebarConfirm = confirmGroups(remaining, emptyList(), profile)
        val groupsWithRecommend = if (!wantGroups) {
            emptyList()
        } else {
            val recommendRow = if (boundRecommend.isEmpty()) {
                emptyList()
            } else {
                listOf(SyllableGroup("", emptyList(), boundRecommend, RECOMMEND_SEGMENT))
            }
            recommendRow + sidebarConfirm
        }
        val previewText = boundBar.firstOrNull { it.text.isNotEmpty() }?.text ?: ""
        val inlineText = (preFetchedInlinePrefix ?: runCatching { Rime.getCompositionPrefix() }.getOrDefault("")) + previewText
        val fallback = if (boundBar.isEmpty() && remaining.isNotEmpty()) {
            val raw = remaining.takeLast(PanelTuning.MAX_FALLBACK_CODE)
            val letters = buildString {
                for (ch in raw) append(profile.keyLetters(ch).firstOrNull() ?: ch)
            }
            Fallback(rawCode = raw, letters = letters)
        } else {
            null
        }
        DiagLog.d(
            "snapshot",
            "build code=$input mode=multikey(${profile.id}) wantGroups=$wantGroups groups=${groupsWithRecommend.size}" +
                " bar=${boundBar.size} engine=${flat.size}",
        )
        return PanelSnapshot(
            input = input,
            consumedEnd = consumedEnd,
            remaining = remaining,
            groups = groupsWithRecommend,
            fallback = fallback,
            degradedToSinglePage = degraded,
            barEntries = boundBar,
            recommend = boundRecommend,
            previewText = previewText,
            inlineText = inlineText,
            contextKey = local.contextKey,
            rawPreedit = local.rawPreedit,
            initialChoices = if (wantGroups) InitialDisambiguation.choices(remaining) else emptyList(),
            initial = null,
            phoneticNavigation = true,
            mode = PanelMode.MULTI_KEY,
            sidebarGroups = sidebarConfirm,
        )
    }

    private fun phoneticSnapshot(
        local: EngineLocalState,
        flat: List<CandidateItem>,
        wantGroups: Boolean,
        phonetics: List<PhoneticSelection>,
        appRankingEnabled: Boolean,
        degraded: Boolean,
        maxCandidates: Int,
        hasEngineMore: Boolean,
        profile: MultiKeyProfile,
    ): PanelSnapshot {
        val code = local.remaining
        val plan = CandidateInputBoundary.InputPlan(code)
        val binder = CandidateSelection.InputBinder(code, local.consumedEnd)
        val matchCache = HashMap<Pair<String, Int>, Boolean>()
        val matched = ArrayList<CandidateItem>(flat.size)
        val barMatched = ArrayList<CandidateItem>(minOf(flat.size, PanelTuning.BAR_CANDIDATES))
        flat.forEachIndexed { idx, rawItem ->
            val item = binder.bind(rawItem)
            val span = item.inputSpan ?: return@forEachIndexed
            val ok = matchCache.getOrPut(span.reading to span.end) {
                val parsedTokens = PanelSnapshotCommon.splitReadingTokens(span.reading)
                PhoneticSelection.matches(span.reading, phonetics, parsedTokens) &&
                    PhoneticSelection.matchesInput(span.reading, code, span.end, phonetics, parsedTokens, plan)
            }
            if (ok) {
                matched.add(item)
                if (idx < PanelTuning.BAR_CANDIDATES) barMatched.add(item)
            }
        }
        val words = matched.distinctBy { it.text }
        val exactRun = phonetics.takeWhile { !it.initialOnly && it.reading.isNotBlank() }
        val confirmedExactEnd = exactRun.sumOf { it.code.length }
        val firstChars = if (appRankingEnabled) {
            words.filter { !it.openccModified && com.hazukieq.hkrime.core.panel.CandidateRanking.isSingleCjkChar(it.text) }
        } else {
            emptyList()
        }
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
                barEntries = barMatched.distinctBy { it.text }.take(PanelTuning.BAR_ITEMS),
                recommend = if (wantGroups) words.take(maxCandidates) else emptyList(),
            )
        }
        val recommend = rec.recommend
        val hasMore = wantGroups && !degraded &&
            hasEngineMore &&
            recommend.size >= PanelTuning.CONFIRM_RECOMMEND_LIMIT &&
            maxCandidates < PanelTuning.CONFIRM_ALL_LIMIT
        val bar = rec.barEntries
        val sidebarConfirm = confirmGroups(code, phonetics, profile)
        val groups = if (wantGroups) {
            listOf(SyllableGroup("", emptyList(), recommend, RECOMMEND_SEGMENT)) +
                sidebarConfirm
        } else emptyList()
        val preview = bar.firstOrNull()?.text.orEmpty()
        DiagLog.d(
            "snapshot",
            "build code=${local.input} mode=multikey-confirm(${profile.id}) wantGroups=$wantGroups" +
                " groups=${groups.size} bar=${bar.size} words=${words.size} hasMore=$hasMore" +
                " phonetics=${phonetics.joinToString(" ")}",
        )
        return PanelSnapshot(
            input = local.input,
            consumedEnd = local.consumedEnd,
            remaining = code,
            groups = groups,
            fallback = null,
            degradedToSinglePage = degraded,
            barEntries = bar,
            recommend = recommend,
            previewText = preview,
            inlineText = runCatching { Rime.getCompositionPrefix() }.getOrDefault("") + preview,
            contextKey = local.contextKey,
            rawPreedit = local.rawPreedit,
            initialChoices = PanelSnapshotCommon.phoneticLetterChoices(code, phonetics),
            initial = PanelSnapshotCommon.phoneticSelectedLetter(code, phonetics),
            engineOrderOnly = !appRankingEnabled,
            phonetics = phonetics,
            phoneticNavigation = true,
            hasMore = hasMore,
            mode = PanelMode.MULTI_KEY,
            sidebarGroups = sidebarConfirm,
        )
    }

    /** 樂觀瞬時快照（<1ms，不碰引擎）：互斥聲母切換時跳過舊池無效綁定，左列保持恆定順序不重排。 */
    fun optimisticPhonetic(
        previous: PanelSnapshot,
        remaining: String,
        phonetics: List<PhoneticSelection>,
        appRankingEnabled: Boolean,
        profile: MultiKeyProfile = MultiKeyProfile.active,
    ): PanelSnapshot? {
        if (remaining.isEmpty() || previous.isEmpty || previous.remaining != remaining) return null
        val binder = CandidateSelection.InputBinder(remaining, 0)
        val pool = if (previous.recommend.isNotEmpty()) previous.recommend else previous.barEntries
        val prevFirst = previous.phonetics.firstOrNull()
        val nextFirst = phonetics.firstOrNull()
        val disjointFirst = prevFirst != null && nextFirst != null &&
            prevFirst.reading != nextFirst.reading &&
            !nextFirst.reading.startsWith(prevFirst.reading) &&
            !prevFirst.reading.startsWith(nextFirst.reading)
        val matched = when {
            phonetics.isEmpty() -> pool
            disjointFirst -> emptyList()
            else -> pool.take(PanelTuning.CONFIRM_RECOMMEND_LIMIT).map { item ->
                binder.bind(item.copy(index = -1, engineSpan = null))
            }.filter { item ->
                val span = item.inputSpan ?: return@filter false
                PhoneticSelection.matches(span.reading, phonetics) &&
                    PhoneticSelection.matchesInput(span.reading, remaining, span.end, phonetics)
            }
        }
        val words = matched.distinctBy { it.text }
        val recommend = words.take(PanelTuning.CONFIRM_RECOMMEND_LIMIT)
        val bar = words.take(PanelTuning.BAR_ITEMS)
        val sidebarConfirm = confirmGroups(remaining, phonetics, profile)
        val groups = listOf(SyllableGroup("", emptyList(), recommend, RECOMMEND_SEGMENT)) +
            sidebarConfirm
        val preview = bar.firstOrNull()?.text.orEmpty()
        return PanelSnapshot(
            input = previous.input,
            consumedEnd = previous.consumedEnd,
            remaining = remaining,
            groups = groups,
            fallback = null,
            degradedToSinglePage = false,
            barEntries = bar,
            recommend = recommend,
            previewText = preview,
            inlineText = runCatching { Rime.getCompositionPrefix() }.getOrDefault("") + preview,
            contextKey = previous.contextKey,
            rawPreedit = previous.rawPreedit,
            initialChoices = PanelSnapshotCommon.phoneticLetterChoices(remaining, phonetics),
            initial = PanelSnapshotCommon.phoneticSelectedLetter(remaining, phonetics),
            engineOrderOnly = !appRankingEnabled,
            phonetics = phonetics,
            phoneticNavigation = true,
            mode = PanelMode.MULTI_KEY,
            sidebarGroups = sidebarConfirm,
        )
    }

    /**
     * 非客語多鍵方案左列確認行（恆定順序不變量）：
     * 無論當前處於未選態、選中完整音節（如普通話 `e`）或選中聲母（如 `f`），
     * 同段編碼 [segCode] 永遠產出完全相同的列表順序，只切換選中高亮，絕不出現 `e d f → d e f` 重排。
     */
    internal fun confirmGroups(
        code: String,
        phonetics: List<PhoneticSelection>,
        profile: MultiKeyProfile = MultiKeyProfile.active,
    ): List<SyllableGroup> {
        val pending = PhoneticSelection.pending(code, phonetics)
        val segCode = if (pending.isNotEmpty()) {
            pending
        } else {
            phonetics.lastOrNull()?.code?.trim { it == '\'' || it.isWhitespace() }.orEmpty()
        }
        if (segCode.isEmpty()) return emptyList()

        val syllables = profile.syllablesCompletingPrefix(segCode)
            .take(PanelTuning.MAX_CONFIRM_SYLLABLES)
        val letters = InitialDisambiguation.choices(segCode)

        // 單鍵（如 9 鍵 `3` = def）：將單字母完整音節（`e`）與聲母（`d`, `f`）合併按自然鍵位字母序排列，
        // 初始態 / 點 e / 點 f 永遠固定顯示 `d, e, f`，絕不跳位重排。
        if (segCode.length == 1) {
            val syllableSet = syllables.toSet()
            val keyOrder = profile.keyLetters(segCode[0]).map { it.toString() }
            val merged = LinkedHashSet<String>(keyOrder.size + syllables.size + letters.size)
            for (k in keyOrder) {
                if (k in syllableSet || k in letters) merged.add(k)
            }
            for (s in syllables) merged.add(s)
            for (l in letters) merged.add(l)
            return merged.map { token ->
                if (token in syllableSet) {
                    SyllableGroup(token, listOf(token), emptyList())
                } else {
                    SyllableGroup(token, emptyList(), emptyList(), INITIAL_LETTER_SEGMENT)
                }
            }
        }

        // 多鍵段（如 `32` = da/fa）：先列完整音節，再列首鍵未重複的聲母，pending 與 atTail 走同一套順序。
        val rows = ArrayList<SyllableGroup>(syllables.size + letters.size)
        val seen = HashSet<String>(syllables.size + letters.size)
        val last = if (pending.isEmpty()) phonetics.lastOrNull() else null
        val orderedSyllables = if (last != null && !last.initialOnly && last.reading.isNotBlank() && last.reading !in syllables) {
            listOf(last.reading) + syllables
        } else {
            syllables
        }
        orderedSyllables.forEach { syllable ->
            if (seen.add(syllable)) {
                rows.add(SyllableGroup(syllable, listOf(syllable), emptyList()))
            }
        }
        letters.forEach { letter ->
            if (seen.add(letter)) {
                rows.add(SyllableGroup(letter, emptyList(), emptyList(), INITIAL_LETTER_SEGMENT))
            }
        }
        return rows
    }
}
