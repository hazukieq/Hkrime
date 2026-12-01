package com.hazukieq.hkrime.core.twelvekey

/**
 * 左列展示組（由 [foldGroupsForDisplay] 從快照 [SyllableGroup] 投影）。
 * 多音節詞行會折進首音節組展示；推薦組與孤立音節行保持獨立。
 */
internal data class PanelDisplayGroup(
    val reading: String,
    val items: List<CandidateItem>,
    /** 折疊後第一行的組型（0=分詞段、1=詞行、-3=推薦、-4..=-6 孤立音節）。 */
    val segment: Int,
)

/**
 * 左列邏輯：多音節詞行並進第一個音節的組；孤立音節行與推薦組不受影響。
 * 只改展示，不改快照分組、點擊語義與推薦來源。
 */
internal fun foldGroupsForDisplay(groups: List<SyllableGroup>, engineOrderOnly: Boolean = false): List<PanelDisplayGroup> {
    val order = LinkedHashMap<String, MutableList<CandidateItem>>()
    val segments = HashMap<String, Int>()
    groups.forEach { group ->
        val tokens = group.reading.split(' ').filter { it.isNotBlank() }
        // 詞行可能來自引擎組（segment=-1）或詞行（segment=1），都折；
        // 推薦組（-3，reading 空）與孤立音節（-4..-6）保持獨立。
        val fold = tokens.size > 1 && group.segment > ISOLATED_SEGMENT
        val key = if (fold) tokens.first() else group.reading
        val bucket = order.getOrPut(key) { ArrayList() }
        if (segments[key] == null) segments[key] = group.segment
        bucket.addAll(group.items)
    }
    return order.map { (reading, items) ->
        if (engineOrderOnly) return@map PanelDisplayGroup(
            reading, items.sortedBy { it.index }, segments[reading] ?: -1,
        )
        val seen = HashSet<String>()
        val unique = items.filter { seen.add(it.text) }
        // 單字在前、折進來的詞在後：三音節碼時第一音節組會併入大量詞行，
        // 詞若排在單字前面，逐段選字要翻十幾屏（自造詞因此拼不完）。
        PanelDisplayGroup(
            reading = reading,
            items = unique.sortedBy { if (it.segment == 0) 0 else 1 },
            segment = segments[reading] ?: -1,
        )
    }
}
