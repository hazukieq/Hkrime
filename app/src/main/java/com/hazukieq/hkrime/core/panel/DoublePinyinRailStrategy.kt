package com.hazukieq.hkrime.core.panel

/**
 * 26 鍵雙拼方案（`double_pinyin:`，如小鶴雙拼 `double_pinyin_flypy`）專屬左列策略：
 * - 與全拼簡拼細化完全解耦：雙拼每 2 鍵（或零聲母展開）對應唯一確定音節，不做多音節簡拼展開；
 * - 多音節輸入（如 `vshx` → `zhong hua`、`wovshw` → `我 zhong hua`）：
 *   左列固定「全部」+ 展開後當前首音節（`zhong`，`railFilter = "<firstLen>"`），
 *   點擊首音節由 librime 0022 原生 O(1) 剪枝直出首音節單字並推進；
 * - 單音節輸入（如 `hc` → `hao`）：統一收口為單一展開音節膠囊（`hao`）。
 */
internal object DoublePinyinRailStrategy : DirectRailStrategy {

    override fun buildGroups(ctx: DirectRailContext): List<SyllableGroup> {
        val displayFlat = ctx.displayFlat
        if (displayFlat.isEmpty()) return emptyList()

        val local = ctx.local
        val cleanRemainingLen = local.remaining.trimEnd('\'').length
        val nativeOpt = PinyinDirectRailStrategy.parseNativeOptions(ctx.nativeOptionsRaw)

        if (nativeOpt != null && cleanRemainingLen > 0) {
            val firstLen = nativeOpt.length.coerceIn(1, cleanRemainingLen)
            val isMultiSyllable = firstLen < cleanRemainingLen
            val firstLabel = resolveExpandedLabel(ctx, firstLen, nativeOpt.syllables.firstOrNull())
            return if (isMultiSyllable) {
                listOf(
                    SyllableGroup(
                        reading = "全部",
                        syllables = emptyList(),
                        items = displayFlat,
                        segment = 0,
                        railFilter = "",
                    ),
                    SyllableGroup(
                        reading = firstLabel,
                        syllables = listOf(firstLabel),
                        items = displayFlat,
                        segment = 0,
                        targetEnd = local.consumedEnd + firstLen,
                        railFilter = firstLen.toString(),
                    ),
                )
            } else {
                val label = firstLabel.ifEmpty { ctx.fallbackReading.ifEmpty { "全部" } }
                listOf(
                    SyllableGroup(
                        reading = label,
                        syllables = listOf(label),
                        items = displayFlat,
                        segment = 0,
                        railFilter = "",
                    ),
                )
            }
        }

        // 無 nativeOptionsRaw 時（hkrime-core 真機與離線單測共用路徑），與 26 鍵全拼
        // （PinyinDirectRailStrategy）保持完全一致的推進語義：
        // 依次按 syllableVertices → 候選 engineSpan 最小前綴終點 → 展開後多音節 preedit 切分首音節，
        // 穩定生成「全部 + 首音節」，點擊首音節篩選對應首音節單字並隨部分選字逐段推進。
        val fallbackEnd = inferFirstSpanEnd(local, displayFlat, ctx.effectivePreedit)
        if (fallbackEnd != null) {
            val firstLen = fallbackEnd - local.consumedEnd
            val singleChars = displayFlat.filter { it.engineSpan?.end == fallbackEnd }
            val firstCandReading = singleChars.firstOrNull()?.let {
                PanelSnapshotCommon.cleanComment(it.engineSpan?.sourceComment ?: it.comment)
                    .substringBefore(' ')
            }
            val firstLabel = firstExpandedToken(ctx.effectivePreedit)
                .ifEmpty { resolveExpandedLabel(ctx, firstLen, firstCandReading) }
            return listOf(
                SyllableGroup("全部", emptyList(), displayFlat, segment = 0),
                SyllableGroup(firstLabel, listOf(firstLabel), singleChars.ifEmpty { displayFlat }, segment = 0),
            )
        }

        val label = firstExpandedToken(ctx.effectivePreedit)
            .ifEmpty { ctx.fallbackReading.ifEmpty { "全部" } }
        return listOf(SyllableGroup(label, listOf(label), displayFlat, segment = 0))
    }

    private fun resolveExpandedLabel(
        ctx: DirectRailContext,
        firstLen: Int,
        engineFirstSyllable: String?,
    ): String {
        // 雙拼單鍵（firstLen == 1，如剩餘碼 `g`）尚未構成完整音節，保留原聲母 `g` 而非展開成 `ge`；
        // 完整雙拼段（firstLen >= 2，如 `zv` → `zui`）優先採用引擎導出的真實首音節，
        // 避免激活首音節過濾後 `rawPreedit` 變成未分詞的 `zuig‸` 導致左列標籤變形與高亮丟失。
        if (firstLen >= 2 && !engineFirstSyllable.isNullOrEmpty()) return engineFirstSyllable
        val token = firstExpandedToken(ctx.effectivePreedit)
        if (token.isNotEmpty()) return token
        if (!engineFirstSyllable.isNullOrEmpty()) return engineFirstSyllable
        val start = ctx.local.consumedEnd.coerceIn(0, ctx.local.input.length)
        val end = (start + firstLen).coerceIn(start, ctx.local.input.length)
        return ctx.local.input.substring(start, end).trim('\'', ' ')
    }

    private fun firstExpandedToken(effectivePreedit: String): String {
        val token = effectivePreedit
            .replace("\u2038", "")
            .split(' ', '\'', '\u200B')
            .firstOrNull { it.isNotEmpty() }
            .orEmpty()
        return if (token.any { DirectPreeditHelper.normalizeToneBase(it) in 'a'..'z' }) token else ""
    }

    private fun inferFirstSpanEnd(
        local: EngineLocalState,
        candidates: List<CandidateItem>,
        effectivePreedit: String,
    ): Int? {
        val input = local.input
        val start = local.consumedEnd.coerceIn(0, input.length)
        val cleanEnd = (start + local.remaining.trimEnd('\'').length).coerceIn(start, input.length)
        if (cleanEnd - start < 2) return null

        // 1. 若引擎提供了真實音節頂點，優先採用
        for (item in candidates) {
            val span = item.engineSpan ?: continue
            val verts = span.syllableVertices
            if (verts.size < 2) continue
            val base = if (verts.first() == 0 && span.start > 0) span.start else 0
            val nextEnd = verts.map { base + it }.firstOrNull { it > start && it < cleanEnd }
            if (nextEnd != null) return nextEnd
        }

        // 2. 與 26 鍵全拼一致：按候選 engineSpan 取最小合法前綴終點（如 `vshx` 首音節單字 end=2）
        var minPrefixEnd = Int.MAX_VALUE
        for (item in candidates) {
            val span = item.engineSpan ?: continue
            if (span.start == start && span.end in (start + 1) until cleanEnd && span.end < minPrefixEnd) {
                minPrefixEnd = span.end
            }
        }
        if (minPrefixEnd in (start + 1) until cleanEnd) return minPrefixEnd

        // 3. 若候選暫無前綴單字但展開 preedit 明確含 >=2 個音節（如 `zhong hua`），按雙拼 2 鍵步進推算首段終點
        val tokens = effectivePreedit
            .replace("\u2038", "")
            .split(' ', '\'', '\u200B')
            .filter { it.isNotEmpty() }
        if (tokens.size >= 2 && tokens.all { tok -> tok.any { DirectPreeditHelper.normalizeToneBase(it) in 'a'..'z' } }) {
            var end = start
            var nonDelim = 0
            while (end < cleanEnd && nonDelim < 2) {
                if (input[end] != '\'' && input[end] != ' ') nonDelim++
                end++
            }
            if (end < cleanEnd && input[end] == '\'') end++
            if (end in (start + 1) until cleanEnd) return end
        }
        return null
    }
}
