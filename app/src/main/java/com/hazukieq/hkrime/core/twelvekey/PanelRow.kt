package com.hazukieq.hkrime.core.twelvekey

import com.hazukieq.hkrime.core.panel.CandidateItem
import com.hazukieq.hkrime.core.panel.ISOLATED_SEGMENT
import com.hazukieq.hkrime.core.panel.PanelMode
import com.hazukieq.hkrime.core.panel.PanelNavigation
import com.hazukieq.hkrime.core.panel.SyllableGroup

import com.hazukieq.hkrime.core.panel.PanelDisplayGroup

/**
 * 客語 12 鍵專屬左列折疊：多音節詞行並進第一個音節的組；孤立音節行與推薦組不受影響。
 * 26 鍵直出方案與非客語多鍵方案嚴禁呼叫此函數（由 `core.panel.PanelNavigation` 按 `PanelMode` 徹底隔離）。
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
