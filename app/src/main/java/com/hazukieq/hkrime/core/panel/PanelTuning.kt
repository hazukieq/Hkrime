package com.hazukieq.hkrime.core.panel

/**
 * 全方案通用候選條與展開面板配額常量（不依賴任何客語 12 鍵專屬策略）。
 * 客語 12 鍵專屬詞典/段組/聯想配額保留在 `core/twelvekey/TwelveKeyTuning.kt`。
 */
object PanelTuning {
    /** 固定候選條原料窗口：與全量面板共用同一前 64 條窗口，防止 bar drift。 */
    const val BAR_CANDIDATES = 64

    /** 展開面板默認最多枚舉 600 條引擎候選。 */
    const val MAX_CANDIDATES = 600

    /** 固定候選條首屏參考項數（用於單字補位位置，確保首屏不缺字且與面板前 12 項對齊）。 */
    const val FIRST_SCREEN_BAR_ITEMS = 12

    /** 固定候選條橫向滾動上限（複用現有 64 引擎窗口，零額外 JNI 查詢）。 */
    const val BAR_ITEMS = 48

    /** 多音節條內缺單字時，末尾最多補入的首段單字數。 */
    const val FIRST_SEGMENT_CHARS = 4

    /** 已確認簡拼時首段漢字的候選上限。 */
    const val INITIAL_CHARS_LIMIT = 120

    /** 已確認拼音序列或直出面板默認展示的引擎詞上限。 */
    const val CONFIRM_RECOMMEND_LIMIT = 120

    /** 面板末尾點擊「全部」後的懶加載上限。 */
    const val CONFIRM_ALL_LIMIT = 1000

    /** 已確認拼音序列時首段漢字插入在多少個引擎詞之後。 */
    const val CONFIRM_CHARS_AFTER_WORDS = 6

    /** 左列確認行的完整音節上限。 */
    const val MAX_CONFIRM_SYLLABLES = 24

    /** 推薦組詞數分檔配額：2 字 / 3 字 / 4 字及以上各 10，合計 30。 */
    const val RECOMMEND_WORDS_TWO = 10
    const val RECOMMEND_WORDS_THREE = 10
    const val RECOMMEND_WORDS_FOUR_PLUS = 10
    const val RECOMMEND_WORDS =
        RECOMMEND_WORDS_TWO + RECOMMEND_WORDS_THREE + RECOMMEND_WORDS_FOUR_PLUS

    /** 推薦組單字展示前保留的前排高頻詞數，其餘長尾詞排在單字之後，避免單字被壓出首屏外。 */
    const val RECOMMEND_HEAD_WORDS = 8

    /** 推薦組最多 120 個單字（不再硬截斷為 10 個）。 */
    const val RECOMMEND_CHARS = 120

    /** 面板左列分組總數上限。 */
    const val MAX_GROUPS = 200

    /** 單段輸入防呆上限（兜底展示與碼長保護）。 */
    const val MAX_FALLBACK_CODE = 48
}
