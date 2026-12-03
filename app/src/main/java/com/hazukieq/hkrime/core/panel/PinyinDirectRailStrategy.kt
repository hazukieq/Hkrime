package com.hazukieq.hkrime.core.panel

/**
 * 26 鍵音碼 / 雙拼方案（`phonology:`、`double_pinyin:`）原生左列策略：
 *
 * 徹底由 librime 原生音節圖（Patch 0022）驅動，零暴力深掃、零猜測：
 * - 引擎自動導出當前活躍段首音節邊界與音節列表：`hkrime_first_syllable_options = "<firstLen>|<syl1>,<syl2>,..."`；
 * - 點擊左列任一選項即設置 `hkrime_first_syllable`（`""` / `"<len>"` / `"<len>:<syl>"`），
 *   由 librime 建圖期 O(1) 剪枝直出單字，點擊右格單字後引擎自動鎖定推進並清空過濾約束；
 * - 每一段行為 100% 統一（方案 1-B）：
 *   - 多音節 + 簡拼首段（如 `g c c`、`高 c c`、`ng g c`）：`全部` | `<首音節>` | `<細化音節1>` | `<細化音節2>` ...
 *   - 末段單音節 + 簡拼（如 `高层 c`）：`全部` | `<細化音節1>` | `<細化音節2>` ...
 *   - 多音節 + 完整首音節（如 `zhong hua`、`vshx`）：`全部` | `<首音節>`
 *   - 單音節 + 完整音節（如 `hao`）：`<音節>`
 */
internal object PinyinDirectRailStrategy : DirectRailStrategy {

    const val FILTER_PROPERTY = "hkrime_first_syllable"
    const val OPTIONS_PROPERTY = "hkrime_first_syllable_options"

    data class NativeFirstSyllable(
        val length: Int,
        val syllables: List<String>,
    )

    fun parseNativeOptions(raw: String?): NativeFirstSyllable? {
        if (raw.isNullOrBlank()) return null
        val sep = raw.indexOf('|')
        if (sep <= 0) return null
        val len = raw.substring(0, sep).trim().toIntOrNull() ?: return null
        if (len <= 0) return null
        val syls = raw.substring(sep + 1)
            .split(',')
            .map { it.trim() }
            .filter { it.isNotEmpty() }
        if (syls.isEmpty()) return null
        return NativeFirstSyllable(len, syls)
    }

    override fun buildGroups(ctx: DirectRailContext): List<SyllableGroup> {
        val local = ctx.local
        val displayFlat = ctx.displayFlat
        val effectivePreedit = ctx.effectivePreedit
        val fallbackReading = ctx.fallbackReading
        val nativeOptionsRaw = ctx.nativeOptionsRaw
        if (displayFlat.isEmpty()) return emptyList()

        val nativeOpt = parseNativeOptions(nativeOptionsRaw)
        val cleanRemaining = local.remaining.trimEnd('\'')
        val remainingLen = cleanRemaining.length

        // 1. 優先走 librime 0022 原生首音節元數據（真機 100% 命中）
        val validNativeOpt = nativeOpt?.takeIf { opt ->
            val firstChar = cleanRemaining.firstOrNull()?.lowercaseChar()
            // 26 鍵全拼防禦性校驗：若簡拼細化音節首字母與剩餘碼首字母不符（如舊段殘留），拒絕誤用。
            opt.syllables.size <= 1 || firstChar == null ||
                opt.syllables.any { it.firstOrNull()?.lowercaseChar() == firstChar }
        }
        if (validNativeOpt != null && remainingLen > 0) {
            val firstLen = validNativeOpt.length.coerceIn(1, remainingLen)
            val isMultiSyllable = firstLen < remainingLen
            val isAbbrev = validNativeOpt.syllables.size > 1
            val firstLabel = resolveFirstSyllableLabel(
                local = local,
                effectivePreedit = effectivePreedit,
                firstLen = firstLen,
                singleExactSyllable = validNativeOpt.syllables.singleOrNull(),
            )
            val groups = ArrayList<SyllableGroup>(2 + validNativeOpt.syllables.size)
            if (isMultiSyllable) {
                val panelAllItems = RecommendationLayer.limitLongSentences(displayFlat, maxLongSentences = 1)
                groups.add(
                    SyllableGroup(
                        reading = "全部",
                        syllables = emptyList(),
                        items = panelAllItems,
                        segment = 0,
                        railFilter = "",
                    ),
                )
                groups.add(
                    SyllableGroup(
                        reading = firstLabel,
                        syllables = listOf(firstLabel),
                        items = displayFlat,
                        segment = 0,
                        targetEnd = local.consumedEnd + firstLen,
                        railFilter = firstLen.toString(),
                    ),
                )
                if (isAbbrev) {
                    for (syl in validNativeOpt.syllables) {
                        if (syl == firstLabel) continue
                        groups.add(
                            SyllableGroup(
                                reading = syl,
                                syllables = listOf(syl),
                                items = displayFlat,
                                segment = 0,
                                targetEnd = local.consumedEnd + firstLen,
                                railFilter = "$firstLen:$syl",
                            ),
                        )
                    }
                }
            } else if (isAbbrev) {
                // 最後一段仍是簡拼（如 `高层 c`）：與前段統一提供「全部」+ 各確切音節細化
                groups.add(
                    SyllableGroup(
                        reading = "全部",
                        syllables = emptyList(),
                        items = displayFlat,
                        segment = 0,
                        railFilter = "",
                    ),
                )
                for (syl in validNativeOpt.syllables) {
                    groups.add(
                        SyllableGroup(
                            reading = syl,
                            syllables = listOf(syl),
                            items = displayFlat,
                            segment = 0,
                            targetEnd = local.consumedEnd + firstLen,
                            railFilter = "$firstLen:$syl",
                        ),
                    )
                }
            } else {
                val label = firstLabel.ifEmpty { fallbackReading.ifEmpty { "全部" } }
                groups.add(
                    SyllableGroup(
                        reading = label,
                        syllables = listOf(label),
                        items = displayFlat,
                        segment = 0,
                        railFilter = "",
                    ),
                )
            }
            return groups
        }

        // 2. 無原生元數據時（如離線 JVM 單測未傳 nativeOptionsRaw）：按候選跨度輕量回退，不做深掃
        val fallbackEnd = inferFirstSpanEnd(local, displayFlat, effectivePreedit)
        if (fallbackEnd != null) {
            val firstLen = fallbackEnd - local.consumedEnd
            val firstLabel = resolveFirstSyllableLabel(local, effectivePreedit, firstLen, null)
            val singleChars = displayFlat.filter { it.engineSpan?.end == fallbackEnd }
            return listOf(
                SyllableGroup("全部", emptyList(), displayFlat, segment = 0),
                SyllableGroup(firstLabel, listOf(firstLabel), singleChars.ifEmpty { displayFlat }, segment = 0),
            )
        }

        val label = fallbackReading.ifEmpty { "全部" }
        return listOf(SyllableGroup(label, listOf(label), displayFlat, segment = 0))
    }

    private fun resolveFirstSyllableLabel(
        local: EngineLocalState,
        effectivePreedit: String,
        firstLen: Int,
        singleExactSyllable: String?,
    ): String {
        val start = local.consumedEnd.coerceIn(0, local.input.length)
        val end = (start + firstLen).coerceIn(start, local.input.length)
        val baseInput = if (start in 1 until local.input.length) local.input.substring(start) else local.input
        val relEnd = (end - start).coerceIn(1, baseInput.length)
        val mapped = DirectPreeditHelper.slicePreeditByInputSpan(baseInput, effectivePreedit, 0, relEnd)
        if (mapped.isNotEmpty()) return mapped
        // 優先剝離游標符 `‸`，避免未分詞殘留把光標帶進左列標籤
        val firstToken = effectivePreedit
            .replace("\u2038", "")
            .split(' ', '\'', '\u200B')
            .firstOrNull { it.isNotEmpty() }
        if (!firstToken.isNullOrEmpty() && firstToken.any { DirectPreeditHelper.normalizeToneBase(it) in 'a'..'z' }) {
            return firstToken
        }
        if (!singleExactSyllable.isNullOrEmpty()) return singleExactSyllable
        return local.input.substring(start, end).trim('\'', ' ')
    }

    private fun inferFirstSpanEnd(
        local: EngineLocalState,
        candidates: List<CandidateItem>,
        effectivePreedit: String,
    ): Int? {
        val input = local.input
        val start = local.consumedEnd.coerceIn(0, input.length)
        if (input.length - start < 2) return null
        for (item in candidates) {
            val span = item.engineSpan ?: continue
            val verts = span.syllableVertices
            if (verts.size < 2) continue
            val base = if (verts.first() == 0 && span.start > 0) span.start else 0
            val nextEnd = verts.map { base + it }.firstOrNull { it > start && it < input.length }
            if (nextEnd != null) return nextEnd
        }
        val tokens = effectivePreedit.split(' ', '\'', '\u200B').filter { it.isNotEmpty() }
        if (tokens.size >= 2 && tokens.all { tok -> tok.any { DirectPreeditHelper.normalizeToneBase(it) in 'a'..'z' } }) {
            val end = alignFirstTokenEnd(input, start, tokens[0])
            if (end in (start + 1) until input.length) return end
        }
        var minPrefixEnd = Int.MAX_VALUE
        for (item in candidates) {
            val span = item.engineSpan ?: continue
            if (span.start == start && span.end in (start + 1) until input.length && span.end < minPrefixEnd) {
                minPrefixEnd = span.end
            }
        }
        return minPrefixEnd.takeIf { it in (start + 1) until input.length }
    }

    private fun alignFirstTokenEnd(input: String, start: Int, firstToken: String): Int {
        var inIdx = start
        while (inIdx < input.length && (input[inIdx] == '\'' || input[inIdx] == ' ')) inIdx++
        val tokenStart = inIdx
        for (ch in firstToken) {
            while (inIdx < input.length && (input[inIdx] == '\'' || DirectPreeditHelper.isToneInputSymbol(input[inIdx]))) {
                inIdx++
            }
            if (inIdx >= input.length) return -1
            val normPreedit = DirectPreeditHelper.normalizeToneBase(ch)
            val normInput = input[inIdx].lowercaseChar()
            if (normPreedit != normInput && !(normPreedit == 'u' && normInput == 'v')) return -1
            inIdx++
        }
        while (inIdx < input.length && DirectPreeditHelper.isToneInputSymbol(input[inIdx])) inIdx++
        return if (inIdx > tokenStart) inIdx else -1
    }
}
