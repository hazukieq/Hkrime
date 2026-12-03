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
        val remainingLen = local.remaining.length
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

        // 離線單測無 nativeOptionsRaw 時，按 syllableVertices 切分雙拼首音節（不依賴原碼字符相等）
        val fallbackEnd = inferFirstSpanEndByVertices(local, displayFlat)
        if (fallbackEnd != null) {
            val firstLen = fallbackEnd - local.consumedEnd
            val firstLabel = resolveExpandedLabel(ctx, firstLen, null)
            val singleChars = displayFlat.filter { it.engineSpan?.end == fallbackEnd }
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

    private fun inferFirstSpanEndByVertices(
        local: EngineLocalState,
        candidates: List<CandidateItem>,
    ): Int? {
        val start = local.consumedEnd.coerceIn(0, local.input.length)
        if (local.input.length - start < 2) return null
        for (item in candidates) {
            val span = item.engineSpan ?: continue
            val verts = span.syllableVertices
            if (verts.size < 2) continue
            val base = if (verts.first() == 0 && span.start > 0) span.start else 0
            val nextEnd = verts.map { base + it }.firstOrNull { it > start && it < local.input.length }
            if (nextEnd != null) return nextEnd
        }
        return null
    }
}
