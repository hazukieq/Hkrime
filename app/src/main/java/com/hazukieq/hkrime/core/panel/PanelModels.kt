package com.hazukieq.hkrime.core.panel

import com.hazukieq.hkrime.core.multikey.PhoneticSelection


/**
 * 不可變候選快照模型；候選條、面板、preedit 與預覽共享。
 * CandidateItem.index 保留引擎全局下標，reading 使用具體讀音。
 */
/**
 * 合成候選（App 側「逐段拼出來的組詞」）的 [CandidateItem.segment] 標記。
 *
 * 它不來自 librime；選擇依綁定的原碼跨度進入同一份選擇日誌，不用引擎下標選中。
 */
const val SYNTHETIC_SEGMENT = -2

/**
 * 展開面板「推薦」組的 [SyllableGroup.segment] 標記。
 *
 * 推薦組 = 聯想詞 + 單字（候選條同一套順序；40 個 = 30 詞 + 10 單字，
 * 見 [PanelTuning.RECOMMEND_WORDS] / [PanelTuning.RECOMMEND_CHARS]），
 * 它沒有讀音（reading 為空），在左列固定排第一。用負數與段組（>=0）、合成候選（-2）區分。
 */
const val RECOMMEND_SEGMENT = -3

/**
 * 展開面板「孤單聯想」字母行的 [SyllableGroup.segment] 標記。
 *
 * reading = 首鍵字母（`d`/`f`），items 是該字母下可延伸的單音節名；點擊它進入該音節的字。
 * 只在剩餘碼 >=2 鍵且整串不是完整音節時生成。
 */
const val ISOLATED_SEGMENT = -4

/** 孤單聯想鑽取到音節後的「字」格子 [CandidateItem.segment] 標記。 */
const val ISOLATED_CHAR_SEGMENT = -5

/** 孤單聯想鑽取層的「返回」項 [CandidateItem.segment] 標記。 */
const val ISOLATED_BACK_SEGMENT = -6

/**
 * 展開面板左列「字母行」的 [SyllableGroup.segment] 標記。
 *
 * 已確認拼音序列後，待確認/可切換的原碼鍵列出其合法首拼（`b`/`c`）；它與音節組同一份左列，
 * 只承擔「細化/確認聲母」，右列內容不動。
 */
const val INITIAL_LETTER_SEGMENT = -7

/**
 * 「首段漢字」[CandidateItem.segment] 標記。
 *
 * 已確認段是簡拼時，首段可選字來自 App 音節→字表（引擎菜單沒有只覆蓋首段的單字）；
 * 跨度由 restCode 證實（`code.length - restCode.length`），只消費首段。
 */
const val INITIAL_CHAR_SEGMENT = -8

/**
 * 展開面板「已確認多音節可組合推薦」[CandidateItem.segment] 標記。
 *
 * 用戶在左列主動推進 >=2 個確切音節後，由 App 詞典 Beam DP 組合出覆蓋整個已確認跨度的推薦詞句；
 * 跨度由 restCode 證實（`code.length - restCode.length`），點擊後精確消費已確認跨度。
 */
const val CONFIRM_COMBO_SEGMENT = -9

data class CandidateItem(
    val text: String,
    val comment: String,
    val index: Int,
    /** >=0 表示「分詞後按段選字」的字典候選（index=-1，不來自引擎）；值為段序號。 */
    val segment: Int = -1,
    /** 選中後要重新餵回引擎的剩餘碼（按段選字用；空表示沒有剩餘）。 */
    val restCode: String = "",
    /** 生成快照時證實的原碼跨度；顯示 comment/左欄折疊不得改寫。 */
    val inputSpan: InputCodeSpan? = null,
    /** 引擎原始輸入的絕對跨度，與顯示說明分離；App 合成項沒有此欄。 */
    val engineSpan: EngineCandidateSpan? = null,
    /** 是否經 OpenCC 簡繁/聯想等濾鏡實際改寫（與原詞典文本不同）。 */
    val openccModified: Boolean = false,
    /** 是否來自 librime 持久化用戶詞庫（`user_phrase`）。 */
    val isUserPhrase: Boolean = false,
)

data class EngineCandidateSpan(
    val start: Int,
    val end: Int,
    val sourceComment: String,
    /** ONCT 逐音节真实按键顶点（相对 segment.start，如 `[0, 2, 4, 8, 11, 14]`）。 */
    val syllableVertices: List<Int> = emptyList(),
) {
    companion object {
        fun fromRow(row: Array<String>): EngineCandidateSpan? = if (row.size < 5) null else
            EngineCandidateSpan(
                row[2].toIntOrNull() ?: -1,
                row[3].toIntOrNull() ?: -1,
                row[4],
                parseVertices(row.getOrNull(7)),
            )

        fun parseVertices(raw: String?): List<Int> {
            if (raw.isNullOrBlank()) return emptyList()
            val parts = raw.split(',')
            if (parts.size < 2) return emptyList()
            val out = ArrayList<Int>(parts.size)
            for (p in parts) {
                val v = p.trim().toIntOrNull() ?: return emptyList()
                out.add(v)
            }
            return out
        }
    }
}

/** 相對於當次剩餘原碼的消費終點，並保留選擇用的原始讀音。 */
data class InputCodeSpan(val code: String, val end: Int, val reading: String) {
    fun matches(input: String): Boolean = code == input && end in 1..input.length
}

/** 左列一個音節組：reading 是精確拼音（comment），items 是該讀音下的全部候選。 */
data class SyllableGroup(
    val reading: String,
    val syllables: List<String>,
    val items: List<CandidateItem>,
    /** >=0 表示這組是「分詞段」的字典候選（按段選字）而不是引擎候選組。 */
    val segment: Int = -1,
    /** 26 鍵直出方案多音節左列推進目標：點擊該音節時鎖定至原碼 [targetEnd] 並推進到下一音節。 */
    val targetEnd: Int = -1,
    /**
     * 26 鍵音碼原生左列過濾值（`hkrime_first_syllable` 屬性值）：
     * - `null`：純前端內存切組（碼表/通用）；
     * - `""`：完整多音節候選（「全部」）；
     * - `"<len>"`：首音節全部單字（如 `"1"` / `"2"`）；
     * - `"<len>:<syllable>"`：首音節細化到確切音節（如 `"1:gi"` / `"1:coi"`）。
     */
    val railFilter: String? = null,
) {
    val size: Int get() = items.size
}

/** 引擎無法給出候選、但輸入串還在時的本地兜底：把 12 鍵碼逐字轉成拼音字母。 */
data class Fallback(
    val rawCode: String,
    val letters: String,
)

/**
 * 統一面板與候選條不可變快照模型（客語 12 鍵、通用多鍵 9/12 鍵、26 鍵音碼、碼表共用）。
 * index 始終保留全局引擎下標，reading 使用具體讀音/編碼標籤。
 */
data class PanelSnapshot(
    val input: String,
    val consumedEnd: Int,
    val remaining: String,
    val groups: List<SyllableGroup>,
    val fallback: Fallback?,
    val degradedToSinglePage: Boolean = false,
    val barEntries: List<CandidateItem> = emptyList(),
    /**
     * 面板左列「推薦」組的內容 = 聯想詞 + 單字（按候選條同一套排序；詞在前、單字在後，
     * 最多 [PanelTuning.RECOMMEND_WORDS] 詞 + [PanelTuning.RECOMMEND_CHARS] 單字）。
     */
    val recommend: List<CandidateItem> = emptyList(),
    /**
     * 嵌入式預覽（inline preview）要顯示的文字。
     *
     * 由快照本身算好（= 候選條第一條），隨快照一起發佈，這樣「候選條 / 面板 / preedit 預覽」
     * 三者讀的是同一份狀態；不再讓 EditorInstance 另外去問引擎要 commit_text_preview，
     * 避免「候選欄是第一條、預覽是引擎第 0 條」這種兩套 index 的錯位。
     */
    val previewText: String = "",
    /**
     * 嵌入式預覽要寫進輸入框的完整文本 = 已選前綴 + [previewText]。
     *
     * 12 鍵多音節輸入時選中的字還沒 commit（留在 librime context 裡），預覽只寫第一條候選
     * 會讓「已選的字」在輸入框裡消失；這裡把 librime preedit 的前綴一起帶上。
     */
    val inlineText: String = "",
    val contextKey: String = "",
    val rawPreedit: String = "",
    val initialChoices: List<String> = emptyList(),
    val initial: String? = null,
    val engineOrderOnly: Boolean = false,
    val phonetics: List<PhoneticSelection> = emptyList(),
    val phoneticNavigation: Boolean = false,
    /** 當前快照是否命中了枚舉上限、且仍可點擊「全部」懶加載更多候選。 */
    val hasMore: Boolean = false,
    /** 面板模式顯式標記：徹底隔離客語 12 鍵、非客語多鍵、26 鍵音碼/碼表直出的展示與導航。 */
    val mode: PanelMode = PanelMode.HAKKA_12KEY,
    /** 當前生效的 26 鍵音碼原生首音節過濾值（與 [SyllableGroup.railFilter] 對應）。 */
    val activeRailFilter: String? = null,
    /** 鍵盤左側動態「拼音推進」列輕量確認行（僅非 26 鍵音碼方案填充，不依賴 600 詞全量枚舉）。 */
    val sidebarGroups: List<SyllableGroup> = emptyList(),
) {
    val isEmpty: Boolean get() = input.isEmpty()
    /**
     * 以候選條或面板是否有項判斷可選性；面板關閉時 groups 為空不能單獨作判據。
     */
    val hasCandidates: Boolean get() = barEntries.isNotEmpty() || groups.isNotEmpty()

    /**
     * 候選條展示的條目：優先「選單順序前 N 條」[barEntries]（長輸入時每個候選
     * 的 reading/comment 都不同，按第 0 組取會只剩 1 條）；
     * 舊快照沒有 barEntries 時退回第 0 組，保持兼容。
     */
    val barItems: List<CandidateItem>
        get() = if (barEntries.isNotEmpty()) barEntries
        else groups.firstOrNull()?.items ?: emptyList()

    companion object {
        val EMPTY = PanelSnapshot("", 0, "", emptyList(), null)
    }
}

/** 歷史兼容別名：全量面板模型已統一為 [PanelSnapshot]。 */
typealias TwelveKeySnapshot = PanelSnapshot
