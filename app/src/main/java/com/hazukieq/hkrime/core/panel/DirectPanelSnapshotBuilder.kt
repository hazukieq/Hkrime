package com.hazukieq.hkrime.core.panel

import com.hazukieq.hkrime.core.Hkrime

/**
 * 26 鍵直出與碼表直出方案展開面板快照構建器（薄編排層）：
 * 嚴格按 [InputPipeline] 顯式分發到獨立 [DirectRailStrategy] 實現：
 * - [InputPipeline.PHONETIC_QWERTY] → [PinyinDirectRailStrategy]
 * - [InputPipeline.DOUBLE_PINYIN] → [DoublePinyinRailStrategy]
 * - [InputPipeline.TABLE] / [InputPipeline.GENERIC_DIRECT] → [TableDirectRailStrategy]
 * 各範式之間完全隔離，互不串擾。
 */
object DirectPanelSnapshotBuilder {

    data class LinearResult(
        val items: List<CandidateItem>,
        val hasMore: Boolean,
    )

    /**
     * 物理鍵盤線性分頁候選構建（免構建觸屏左列分組與展開網格）：
     * 經由 [RecommendationLayer.directBar] 嚴格保留引擎 userdb 調頻序與端側神經精排，
     * 同時過濾半截拼句、長句限流（≤1）並沉底 OpenCC 顏文字。
     */
    fun buildLinear(
        local: EngineLocalState,
        maxCandidates: Int = PanelTuning.CONFIRM_RECOMMEND_LIMIT,
    ): LinearResult {
        if (local.isEmpty) return LinearResult(emptyList(), false)
        var degraded = false
        val probeMore = maxCandidates >= PanelTuning.CONFIRM_RECOMMEND_LIMIT &&
            maxCandidates < PanelTuning.CONFIRM_ALL_LIMIT
        val fetchLimit = if (probeMore) maxCandidates + 1 else maxCandidates
        val snapshot = runCatching { Hkrime.candidatesSnapshot(fetchLimit) }.getOrNull()
        val hasEngineMore: Boolean
        val flat: List<CandidateItem> = if (snapshot != null) {
            hasEngineMore = probeMore && snapshot.size > maxCandidates
            snapshot.take(maxCandidates).mapIndexed { index, row ->
                CandidateItem(
                    text = row.getOrNull(0) ?: "",
                    comment = PanelSnapshotCommon.cleanComment(row.getOrNull(1)),
                    index = row.getOrNull(5)?.toIntOrNull() ?: index,
                    engineSpan = EngineCandidateSpan.fromRow(row),
                    openccModified = row.getOrNull(6) == "1",
                    isUserPhrase = row.getOrNull(8) == "1",
                    sourceType = row.getOrNull(9),
                )
            }
        } else {
            degraded = true
            hasEngineMore = false
            singlePageFallback()
        }
        val effectivePreedit = DirectPreeditHelper.pendingPreeditTail(local)
        val fallbackReading = effectivePreedit.ifEmpty { local.remaining }
        val displayFlat = ArrayList<CandidateItem>(flat.size)
        for (item in flat) {
            val cardAnnotation = DirectPreeditHelper.formatCardAnnotation(
                item = item,
                input = local.input,
                rawPreedit = effectivePreedit,
                fallbackReading = fallbackReading,
                consumedEnd = local.consumedEnd,
            )
            displayFlat.add(if (cardAnnotation != item.comment) item.copy(comment = cardAnnotation) else item)
        }
        val items = RecommendationLayer.directBar(
            displayFlat = displayFlat,
            remaining = local.remaining,
            consumedEnd = local.consumedEnd,
            limit = maxCandidates,
        )
        val hasMore = !degraded && hasEngineMore && maxCandidates < PanelTuning.CONFIRM_ALL_LIMIT
        return LinearResult(items = items, hasMore = hasMore)
    }

    fun build(
        local: EngineLocalState,
        maxCandidates: Int = PanelTuning.MAX_CANDIDATES,
        candidatesOverride: List<CandidateItem>? = null,
        pipeline: InputPipeline? = null,
        tableRailMode: TableRailMode = TableRailMode.AUTO,
        firstSyllableOptionsOverride: String? = null,
        activeRailFilterOverride: String? = null,
    ): PanelSnapshot {
        if (local.isEmpty) return PanelSnapshot.EMPTY

        var degraded = false
        val probeMore = maxCandidates >= PanelTuning.CONFIRM_RECOMMEND_LIMIT &&
            maxCandidates < PanelTuning.CONFIRM_ALL_LIMIT
        val hasEngineMore: Boolean
        val flat: List<CandidateItem> = if (candidatesOverride != null) {
            hasEngineMore = probeMore && candidatesOverride.size > maxCandidates
            candidatesOverride.take(maxCandidates)
        } else {
            val fetchLimit = if (probeMore) maxCandidates + 1 else maxCandidates
            val snapshot = runCatching { Hkrime.candidatesSnapshot(fetchLimit) }.getOrNull()
            if (snapshot != null) {
                hasEngineMore = probeMore && snapshot.size > maxCandidates
                snapshot.take(maxCandidates).mapIndexed { index, row ->
                    CandidateItem(
                        text = row.getOrNull(0) ?: "",
                        comment = PanelSnapshotCommon.cleanComment(row.getOrNull(1)),
                        index = row.getOrNull(5)?.toIntOrNull() ?: index,
                        engineSpan = EngineCandidateSpan.fromRow(row),
                        openccModified = row.getOrNull(6) == "1",
                        isUserPhrase = row.getOrNull(8) == "1",
                        sourceType = row.getOrNull(9),
                    )
                }
            } else {
                degraded = true
                hasEngineMore = false
                singlePageFallback()
            }
        }

        val effectivePreedit = DirectPreeditHelper.pendingPreeditTail(local)
        val fallbackReading = effectivePreedit.ifEmpty { local.remaining }
        val mode = DirectPreeditHelper.classifyCommentMode(flat)

        val displayFlat = ArrayList<CandidateItem>(flat.size)
        for (item in flat) {
            val cardAnnotation = DirectPreeditHelper.formatCardAnnotation(
                item = item,
                input = local.input,
                rawPreedit = effectivePreedit,
                fallbackReading = fallbackReading,
                consumedEnd = local.consumedEnd,
            )
            displayFlat.add(if (cardAnnotation != item.comment) item.copy(comment = cardAnnotation) else item)
        }

        val resolvedPipeline = pipeline ?: inferPipelineForTests(local, flat, mode)
        val nativeOptionsRaw = firstSyllableOptionsOverride ?: if (candidatesOverride == null) {
            runCatching { Hkrime.getProperty(PinyinDirectRailStrategy.OPTIONS_PROPERTY) }.getOrNull()
        } else {
            null
        }
        val activeRailFilter = activeRailFilterOverride ?: if (candidatesOverride == null) {
            runCatching { Hkrime.getProperty(PinyinDirectRailStrategy.FILTER_PROPERTY) }.getOrDefault("")
        } else {
            null
        }

        val isPhoneticDirect = resolvedPipeline == InputPipeline.PHONETIC_QWERTY ||
            resolvedPipeline == InputPipeline.DOUBLE_PINYIN
        val bar: List<CandidateItem>
        val panelDisplayFlat: List<CandidateItem>
        if (isPhoneticDirect) {
            val cleanRemainingLen = local.remaining.trimEnd('\'').length
            val parsedNativeOpt = PinyinDirectRailStrategy.parseNativeOptions(nativeOptionsRaw)
            val isSingleMode = !activeRailFilter.isNullOrEmpty() ||
                (parsedNativeOpt != null && cleanRemainingLen > 0 &&
                    parsedNativeOpt.length >= cleanRemainingLen && parsedNativeOpt.syllables.size <= 1)
            val rec = RecommendationLayer.direct(
                displayFlat = displayFlat,
                remaining = local.remaining,
                consumedEnd = local.consumedEnd,
                single = isSingleMode,
                maxCandidates = maxCandidates,
            )
            bar = rec.barEntries
            panelDisplayFlat = rec.recommend
        } else {
            bar = RecommendationLayer.limitLongSentences(displayFlat, maxLongSentences = 1)
                .take(PanelTuning.BAR_ITEMS)
            panelDisplayFlat = displayFlat
        }

        val strategy: DirectRailStrategy = when (resolvedPipeline) {
            InputPipeline.PHONETIC_QWERTY -> PinyinDirectRailStrategy
            InputPipeline.DOUBLE_PINYIN -> DoublePinyinRailStrategy
            InputPipeline.TABLE,
            InputPipeline.GENERIC_DIRECT,
            InputPipeline.HAKKA_12KEY,
            InputPipeline.MULTI_KEY_9,
            InputPipeline.MULTI_KEY_DYNAMIC,
            -> TableDirectRailStrategy
        }
        val railCtx = DirectRailContext(
            local = local,
            rawFlat = flat,
            displayFlat = panelDisplayFlat,
            effectivePreedit = effectivePreedit,
            fallbackReading = fallbackReading,
            commentMode = mode,
            nativeOptionsRaw = nativeOptionsRaw,
            tableRailMode = tableRailMode,
        )
        val groups = strategy.buildGroups(railCtx)
        val fallback = if (displayFlat.isEmpty() && local.remaining.isNotEmpty() && resolvedPipeline != InputPipeline.TABLE) {
            val mapped = if (candidatesOverride == null) {
                TableDisplayXlit.apply(runCatching { Hkrime.getSchemaId() }.getOrNull(), local.remaining)
            } else {
                local.remaining
            }
            Fallback(rawCode = mapped, letters = mapped)
        } else {
            null
        }
        val preview = bar.firstOrNull()?.text.orEmpty()
        val inline = runCatching { Hkrime.getCompositionPrefix() }.getOrDefault("") + preview
        val hasMore = !degraded && hasEngineMore && maxCandidates < PanelTuning.CONFIRM_ALL_LIMIT

        return PanelSnapshot(
            input = local.input,
            consumedEnd = local.consumedEnd,
            remaining = local.remaining,
            groups = groups,
            fallback = fallback,
            degradedToSinglePage = degraded,
            barEntries = bar,
            recommend = panelDisplayFlat,
            previewText = preview,
            inlineText = inline,
            contextKey = local.contextKey,
            rawPreedit = local.rawPreedit,
            initialChoices = emptyList(),
            initial = null,
            phoneticNavigation = false,
            hasMore = hasMore,
            mode = PanelMode.DIRECT,
            activeRailFilter = activeRailFilter,
        )
    }

    /** 僅在單測未顯式指定 [InputPipeline] 時使用；真機運行一律由方案 YAML 顯式決定。 */
    private fun inferPipelineForTests(
        local: EngineLocalState,
        flat: List<CandidateItem>,
        mode: DirectPreeditHelper.CommentMode,
    ): InputPipeline {
        if (local.remaining.isEmpty() || local.remaining.none { it.lowercaseChar() in 'a'..'z' }) {
            return InputPipeline.GENERIC_DIRECT
        }
        if (mode == DirectPreeditHelper.CommentMode.COMPLETION_SUFFIX) return InputPipeline.TABLE
        if (flat.any { PanelSnapshotCommon.cleanComment(it.comment).startsWith("~") }) {
            return InputPipeline.TABLE
        }
        return InputPipeline.PHONETIC_QWERTY
    }

    private fun singlePageFallback(): List<CandidateItem> =
        (Hkrime.getCandidates() ?: emptyArray()).mapIndexedNotNull { idx, c ->
            val t = c?.text ?: return@mapIndexedNotNull null
            CandidateItem(t, PanelSnapshotCommon.cleanComment(c.comment), idx, openccModified = c.opencc_modified)
        }
}
