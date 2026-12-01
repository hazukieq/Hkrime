package com.hazukieq.hkrime.core.panel

/**
 * 碼表與通用直出方案（`table:` 如 `wubi86`、`stroke`、`ipa_yunlong`、`radical_pinyin`，以及非拼音通用方案）專屬左列策略：
 * - 帶 `~` 或前綴補全後綴的碼表：頂部「全部」+「精确」+ 按下一碼聚合（`+ ⼀` / `+ ⼁` / `+ t` / `+ g`）；
 * - 部件拆字（`radical_pinyin` 帶 `'` 分詞符的 `~'ji / ~i'mu`）與通用共享讀音：保留原分組標籤；
 * - 無補全分桶時收口為單一當前編碼膠囊。
 */
internal object TableDirectRailStrategy : DirectRailStrategy {

    private const val MAX_GROUPS = 48

    override fun buildGroups(ctx: DirectRailContext): List<SyllableGroup> {
        val rawFlat = ctx.rawFlat
        val displayFlat = ctx.displayFlat
        val local = ctx.local
        val effectivePreedit = ctx.effectivePreedit
        val fallbackReading = ctx.fallbackReading
        val mode = ctx.commentMode
        if (displayFlat.isEmpty()) return emptyList()

        if (ctx.tableRailMode != TableRailMode.COMPONENT_GROUPS) {
            buildNextKeyCompletionGroups(
                rawFlat = rawFlat,
                displayFlat = displayFlat,
                effectivePreedit = effectivePreedit,
                remaining = local.remaining,
                mode = mode,
                explicitCompletion = ctx.tableRailMode == TableRailMode.COMPLETION_NEXT_KEY,
            )?.let { return it }
        }

        val grouped = LinkedHashMap<String, MutableList<CandidateItem>>()
        for (i in rawFlat.indices) {
            val label = resolveRailGroupLabel(
                item = rawFlat[i],
                input = local.input,
                rawPreedit = effectivePreedit,
                fallbackReading = fallbackReading,
                mode = mode,
                consumedEnd = local.consumedEnd,
            )
            if (label.isNotEmpty()) {
                grouped.getOrPut(label) { ArrayList() }.add(displayFlat[i])
            }
        }
        return assembleGroups(displayFlat, grouped, fallbackReading)
    }

    private fun buildNextKeyCompletionGroups(
        rawFlat: List<CandidateItem>,
        displayFlat: List<CandidateItem>,
        effectivePreedit: String,
        remaining: String,
        mode: DirectPreeditHelper.CommentMode,
        explicitCompletion: Boolean,
    ): List<SyllableGroup>? {
        if (rawFlat.size != displayFlat.size || displayFlat.isEmpty()) return null
        val prefix = effectivePreedit.trim().ifEmpty { remaining.trim() }
        if (prefix.isEmpty()) return null

        // AUTO 模式下：radical_pinyin 部件拆字（帶 `'` 的 `~'ji / ~i'mu`）保留原樣分組
        if (!explicitCompletion &&
            mode == DirectPreeditHelper.CommentMode.SHARED_READINGS &&
            rawFlat.any {
                val c = PanelSnapshotCommon.cleanComment(it.comment)
                c.startsWith("~") && c.contains('\'')
            }
        ) {
            return null
        }

        val exactItems = ArrayList<CandidateItem>()
        val nextBuckets = LinkedHashMap<String, MutableList<CandidateItem>>()
        var matchedAnySuffix = false

        for (i in rawFlat.indices) {
            val rawComment = PanelSnapshotCommon.cleanComment(rawFlat[i].comment)
            val disp = displayFlat[i]
            val suffix = when {
                rawComment.isEmpty() || rawComment == prefix || rawComment == remaining -> ""
                rawComment.startsWith("~") -> rawComment.removePrefix("~").trim()
                rawComment.startsWith(prefix) && rawComment.length > prefix.length ->
                    rawComment.substring(prefix.length).trim()
                rawComment.startsWith(remaining) && rawComment.length > remaining.length ->
                    rawComment.substring(remaining.length).trim()
                else -> null
            } ?: return null

            if (suffix.isEmpty()) {
                exactItems.add(disp)
            } else {
                matchedAnySuffix = true
                val firstCp = suffix.codePointAt(0)
                val nextKey = String(Character.toChars(firstCp))
                nextBuckets.getOrPut("+ $nextKey") { ArrayList() }.add(disp)
            }
        }

        if (!matchedAnySuffix) return null

        val subGroups = ArrayList<SyllableGroup>(1 + nextBuckets.size)
        if (exactItems.isNotEmpty()) {
            subGroups.add(SyllableGroup("精确", emptyList(), exactItems, segment = 0))
        }
        nextBuckets.entries.take(MAX_GROUPS - 2).forEach { (label, items) ->
            subGroups.add(SyllableGroup(label, emptyList(), items, segment = 0))
        }
        if (subGroups.size <= 1) return null
        return listOf(SyllableGroup("全部", emptyList(), displayFlat, segment = 0)) + subGroups
    }

    private fun resolveRailGroupLabel(
        item: CandidateItem,
        input: String,
        rawPreedit: String,
        fallbackReading: String,
        mode: DirectPreeditHelper.CommentMode,
        consumedEnd: Int,
    ): String {
        val raw = PanelSnapshotCommon.cleanComment(item.comment)
        if (mode == DirectPreeditHelper.CommentMode.SHARED_READINGS) {
            return raw
        }
        val span = item.engineSpan
        if (span != null && input.isNotEmpty()) {
            val s = span.start.coerceIn(0, input.length)
            val e = span.end.coerceIn(s, input.length)
            if (e > s) {
                val baseInput = if (consumedEnd in 1 until input.length && s >= consumedEnd) {
                    input.substring(consumedEnd)
                } else {
                    input
                }
                val relStart = if (consumedEnd in 1 until input.length && s >= consumedEnd) s - consumedEnd else s
                val relEnd = if (consumedEnd in 1 until input.length && s >= consumedEnd) e - consumedEnd else e
                val mapped = DirectPreeditHelper.slicePreeditByInputSpan(baseInput, rawPreedit, relStart, relEnd)
                if (mapped.isNotEmpty()) return mapped
                return input.substring(s, e)
            }
        }
        if (raw.isNotEmpty()) return raw
        return fallbackReading
    }

    private fun assembleGroups(
        displayFlat: List<CandidateItem>,
        grouped: Map<String, List<CandidateItem>>,
        fallbackReading: String,
    ): List<SyllableGroup> {
        if (displayFlat.isEmpty()) return emptyList()
        val readingGroups = grouped.entries
            .take(MAX_GROUPS - 1)
            .map { (reading, items) ->
                SyllableGroup(
                    reading = reading,
                    syllables = reading.split(' ').filter { it.isNotEmpty() },
                    items = items,
                    segment = 0,
                )
            }
        return when {
            readingGroups.isEmpty() -> listOf(
                SyllableGroup(
                    reading = fallbackReading.ifEmpty { "全部" },
                    syllables = emptyList(),
                    items = displayFlat,
                    segment = 0,
                ),
            )
            readingGroups.size == 1 -> readingGroups
            else -> listOf(
                SyllableGroup(
                    reading = "全部",
                    syllables = emptyList(),
                    items = displayFlat,
                    segment = 0,
                ),
            ) + readingGroups
        }
    }
}
