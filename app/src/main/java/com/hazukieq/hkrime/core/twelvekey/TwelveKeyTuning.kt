package com.hazukieq.hkrime.core.twelvekey

import com.hazukieq.hkrime.core.panel.PanelTuning

/**
 * 客語 12 鍵專屬候選與面板配額常量（通用面板配額統一引用 [PanelTuning]，杜絕雙份硬編碼分叉）。
 */
object TwelveKeyTuning {

    // ---------- 通用候選枚舉（單一真相來源：PanelTuning） ----------

    const val BAR_CANDIDATES = PanelTuning.BAR_CANDIDATES
    const val MAX_CANDIDATES = PanelTuning.MAX_CANDIDATES
    const val BAR_ITEMS = PanelTuning.BAR_ITEMS
    const val FIRST_SEGMENT_CHARS = PanelTuning.FIRST_SEGMENT_CHARS
    const val INITIAL_CHARS_LIMIT = PanelTuning.INITIAL_CHARS_LIMIT
    const val CONFIRM_RECOMMEND_LIMIT = PanelTuning.CONFIRM_RECOMMEND_LIMIT
    const val CONFIRM_ALL_LIMIT = PanelTuning.CONFIRM_ALL_LIMIT
    const val CONFIRM_CHARS_AFTER_WORDS = PanelTuning.CONFIRM_CHARS_AFTER_WORDS
    const val MAX_CONFIRM_SYLLABLES = PanelTuning.MAX_CONFIRM_SYLLABLES

    /** 每音節最多 1000 字，供面板完整列字。調小可能缺字，調大增加構建成本。 */
    const val SEGMENT_CHARS_LIMIT = 1000

    const val RECOMMEND_WORDS = PanelTuning.RECOMMEND_WORDS
    const val MAX_GROUPS = PanelTuning.MAX_GROUPS

    // ---------- 單音節組：每個碼位給幾個音節 ----------

    /** 普通鍵的單音節組上限：一個碼位最多列 16 個「音節 → 單字」組。 */
    const val SEGMENT_SYLLABLE_LIMIT = 16

    /** 「音節構成豐富」的鍵放開到 24 個單音節組。 */
    const val SEGMENT_SYLLABLE_LIMIT_RICH = 24

    /** 「豐富」的判定閾值 = 該碼位可用音節數（精確碼 + 前綴命中）。 */
    const val RICH_SYLLABLE_THRESHOLD = SEGMENT_SYLLABLE_LIMIT

    /** 單次 `syllablesForSegment` 的默認總上限（= [SEGMENT_SYLLABLE_LIMIT]，16）。 */
    const val MAX_SYLLABLES_TOTAL = SEGMENT_SYLLABLE_LIMIT

    /** 同一個碼位的「備選切法」拿多少配額（按一半算）。 */
    const val SECONDARY_SPLIT_DIVISOR = 2

    /** 元音字母：不能作音節首字母。 */
    val VOWEL_LETTERS: Set<Char> = setOf('a', 'e', 'i', 'o', 'u')

    /** 首字母組合數上限。 */
    const val INITIAL_COMBO_PATTERN_LIMIT = 64

    // ---------- 兜底 ----------

    /** 無候選時「本地原文」最多顯示多少個碼位對應的字母。 */
    const val MAX_FALLBACK_CODE = PanelTuning.MAX_FALLBACK_CODE
}
