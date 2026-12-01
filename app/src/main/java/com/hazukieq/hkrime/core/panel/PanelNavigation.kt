package com.hazukieq.hkrime.core.panel

import com.hazukieq.hkrime.core.multikey.CandidateSelection
import com.hazukieq.hkrime.core.multikey.PhoneticSelection
import com.hazukieq.hkrime.core.twelvekey.foldGroupsForDisplay

/**
 * 通用展開面板左列導航狀態；不持有引擎、preedit、選擇日誌或提交回調。
 *
 * 按 [PanelMode] 嚴格分流：
 * - [PanelMode.DIRECT]（26 鍵/直出）與 [PanelMode.MULTI_KEY]（非客語 9 鍵等）：1:1 直出，絕不觸發客語 12 鍵折疊；
 * - [PanelMode.HAKKA_12KEY]：沿用客語 12 鍵專屬折疊規則。
 */
internal class PanelNavigation {
    var groups: List<PanelDisplayGroup> = emptyList()
        private set
    var activeIndex: Int = 0
        private set
    private var lastRemaining: String? = null
    private var contextKey: String = ""
    private var phonetics: List<PhoneticSelection> = emptyList()

    fun submit(snapshot: TwelveKeySnapshot, preserveReading: Boolean = false) {
        val previous = groups.getOrNull(activeIndex)?.reading?.takeIf { it.isNotEmpty() }
        val changed = snapshot.remaining != lastRemaining || snapshot.phonetics != phonetics
        groups = when (snapshot.mode) {
            PanelMode.HAKKA_12KEY -> foldGroupsForDisplay(snapshot.groups, snapshot.engineOrderOnly)
            PanelMode.MULTI_KEY, PanelMode.DIRECT -> directDisplayGroups(snapshot.groups)
        }
        // 確認導航模式（12 鍵/9 鍵）左列是確認行、右列固定推薦組：不做「保留上次讀音」的選組。
        activeIndex = if (snapshot.phoneticNavigation || (changed && !preserveReading)) 0 else {
            groups.indexOfFirst { it.reading == previous && it.segment != RECOMMEND_SEGMENT }
                .coerceAtLeast(0)
        }
        contextKey = snapshot.contextKey
        lastRemaining = snapshot.remaining
        phonetics = snapshot.phonetics
    }

    fun select(index: Int, reading: String, key: String): Boolean {
        if (!CandidateSelection.isCurrent(key, contextKey) ||
            groups.getOrNull(index)?.reading != reading) return false
        if (index == activeIndex) {
            if (index > 0 && groups.firstOrNull()?.segment == RECOMMEND_SEGMENT) {
                activeIndex = 0
                return true
            }
            return false
        }
        activeIndex = index
        return true
    }

    fun resetSelection() {
        activeIndex = 0
        lastRemaining = null
    }
}
