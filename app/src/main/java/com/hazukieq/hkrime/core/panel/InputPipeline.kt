package com.hazukieq.hkrime.core.panel

import com.hazukieq.hkrime.core.Hkrime

/**
 * 全應用統一的輸入方案管線分類（單一真相來源）：
 * 所有按鍵路由、面板快照構建與左列策略均按此枚舉顯式分發，杜絕靠字符串特徵猜方案。
 */
enum class InputPipeline {
    /** 客語 12 鍵（`keyboard/type: 12key`）→ `core/twelvekey` */
    HAKKA_12KEY,

    /** 通用 9 鍵拼音（`keyboard/type: 9key`）→ `core/multikey` */
    MULTI_KEY_9,

    /** 主題 YAML 動態多鍵（任意 14 鍵 / 16 鍵 / 18 鍵聲明了 `atoms` 的非標布局）→ `core/multikey` */
    MULTI_KEY_DYNAMIC,

    /** 26 鍵全拼 / 方言音碼（`phonology:` + `qwerty`）→ [PinyinDirectRailStrategy] */
    PHONETIC_QWERTY,

    /** 26 鍵雙拼（`double_pinyin:` + `qwerty`）→ [DoublePinyinRailStrategy] */
    DOUBLE_PINYIN,

    /** 碼表 / 筆畫 / 五筆 / 音標 / 拆字（`table:`）→ [TableDirectRailStrategy] */
    TABLE,

    /** 非 v2 或純數字等通用直出兜底 → [TableDirectRailStrategy] */
    GENERIC_DIRECT,
    ;

    val isMultiKey: Boolean
        get() = this == HAKKA_12KEY || this == MULTI_KEY_9 || this == MULTI_KEY_DYNAMIC

    val isDirect: Boolean
        get() = !isMultiKey

    companion object {
        /** 從已加載方案的緩存 YAML 聲明直接解析直出管線類型（O(1)，零猜測）。 */
        @JvmStatic
        fun fromLoadedDirectSchema(schemaId: String?): InputPipeline {
            val id = schemaId?.trim().orEmpty()
            if (id.isEmpty() || id == ".default") return GENERIC_DIRECT
            return when {
                Hkrime.getSchemaValueCached(id, "double_pinyin") != null -> DOUBLE_PINYIN
                Hkrime.getSchemaValueCached(id, "phonology") != null -> PHONETIC_QWERTY
                Hkrime.getSchemaValueCached(id, "table") != null -> TABLE
                else -> GENERIC_DIRECT
            }
        }
    }
}

/**
 * 碼表方案左列模式（可在方案 YAML 中透過 `table/rail_mode` 顯式聲明）：
 * - [COMPLETION_NEXT_KEY]：前綴補全按下一碼聚合（`精确 / + ⼀ / + ⼁ / + t / + g`，如筆畫、五筆、音標）
 * - [COMPONENT_GROUPS]：按部件/共享注釋原樣分組（如 `radical_pinyin` 的 `~'ji / ~i'mu`）
 * - [AUTO]：未顯式聲明時按注釋結構安全推斷
 */
enum class TableRailMode {
    AUTO,
    COMPLETION_NEXT_KEY,
    COMPONENT_GROUPS,
    ;

    companion object {
        @JvmStatic
        fun fromLoadedSchema(schemaId: String?): TableRailMode {
            val id = schemaId?.trim().orEmpty()
            if (id.isEmpty() || id == ".default") return AUTO
            val raw = Hkrime.getSchemaValueCached(id, "table/rail_mode")?.toString()?.trim()?.lowercase()
            return when (raw) {
                "completion", "next_key", "completion_next_key" -> COMPLETION_NEXT_KEY
                "component", "components", "component_groups" -> COMPONENT_GROUPS
                else -> AUTO
            }
        }
    }
}

/**
 * 碼表方案 `table/display_xlit` 顯示映射（數據驅動，如五筆畫 `hspnz → ⼀⼁⼃⼂⼄`）：
 * 當引擎無匹配候選回退展示原始輸入串（preedit / 候選條空碼 / 展開面板兜底）時，
 * 仍套用方案聲明的顯示映射，避免裸露底層拉丁碼位。
 */
object TableDisplayXlit {
    @JvmStatic
    fun apply(schemaId: String?, text: String): String =
        applyKey(schemaId, text, "table/display_xlit/from", "table/display_xlit/to")

    internal fun applyKey(
        schemaId: String?,
        text: String,
        fromKey: String,
        toKey: String,
    ): String {
        if (text.isEmpty()) return text
        val id = schemaId?.trim().orEmpty()
        if (id.isEmpty() || id == ".default") return text
        val from = Hkrime.getSchemaValueCached(id, fromKey)?.toString().orEmpty()
        val to = Hkrime.getSchemaValueCached(id, toKey)?.toString().orEmpty()
        if (from.isEmpty() || to.isEmpty()) return text
        val fromCps = codePointsOf(from)
        val toCps = codePointsOf(to)
        val n = minOf(fromCps.size, toCps.size)
        if (n <= 0) return text
        val sb = StringBuilder(text.length)
        var i = 0
        var changed = false
        while (i < text.length) {
            val cp = text.codePointAt(i)
            i += Character.charCount(cp)
            var mapped = cp
            for (k in 0 until n) {
                if (fromCps[k] == cp) {
                    mapped = toCps[k]
                    changed = true
                    break
                }
            }
            sb.appendCodePoint(mapped)
        }
        return if (changed) sb.toString() else text
    }

    private fun codePointsOf(s: String): IntArray {
        val count = s.codePointCount(0, s.length)
        val out = IntArray(count)
        var idx = 0
        var i = 0
        while (i < s.length && idx < count) {
            val cp = s.codePointAt(i)
            out[idx++] = cp
            i += Character.charCount(cp)
        }
        return out
    }
}

/**
 * 音碼方案 `phonology/display_xlit` 展示映射（數據驅動，如普通話拼音 `v → ü`，
 * 使 `lv`/`lve`/`nv`/`nve` 在左欄音節與 preedit 中標準顯示為 `lü`/`lüe`/`nü`/`nüe`；
 * 未聲明該字段的方案如客家話 `hakka` 原樣透傳，不影響內部音節碼與引擎交互）。
 */
object PhoneticDisplayXlit {
    @JvmStatic
    fun apply(schemaId: String?, text: String): String =
        TableDisplayXlit.applyKey(schemaId, text, "phonology/display_xlit/from", "phonology/display_xlit/to")

    @JvmStatic
    fun applyActive(text: String): String {
        if (text.isEmpty()) return text
        val schemaId = runCatching { Hkrime.getSchemaId() }.getOrNull() ?: return text
        return apply(schemaId, text)
    }
}

/** 直出左列策略的不可變輸入上下文（所有直出策略共用同一契約）。 */
internal data class DirectRailContext(
    val local: EngineLocalState,
    val rawFlat: List<CandidateItem>,
    val displayFlat: List<CandidateItem>,
    val effectivePreedit: String,
    val fallbackReading: String,
    val commentMode: DirectPreeditHelper.CommentMode,
    val nativeOptionsRaw: String?,
    val tableRailMode: TableRailMode = TableRailMode.AUTO,
)

/** 直出方案左列分組策略接口：每種方案範式獨立實現，互不耦合。 */
internal interface DirectRailStrategy {
    fun buildGroups(ctx: DirectRailContext): List<SyllableGroup>
}
