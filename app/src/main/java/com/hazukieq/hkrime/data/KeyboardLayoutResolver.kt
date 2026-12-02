package com.hazukieq.hkrime.data

import com.hazukieq.hkrime.ime.keyboard.BuiltinKeyboards

/**
 * 方案與鍵盤布局的強類型解析器（Theme v5.0，無舊版無類型主題兼容包袱）。
 *
 * 設計契約：
 * - 內置 5 種標準鍵盤類型：`qwerty`、`12key`、`9key`、`wubi`、`stroke`（布局由 [BuiltinKeyboards] 按需懶構建）。
 * - 主題可選在 `keyboards:` 中覆蓋已有布局（同 ID 或同 type）或新建自定義 `type` 並設計布局；
 *   任何未聲明 `type` 的雜亂鍵盤（除非覆蓋內置工具鍵盤 `english` / `number`）一律拒絕。
 * - 解析鏈每一步均強制校驗 `layout.type == schemaType`，嚴禁跨類型混選。
 */
object KeyboardLayoutResolver {

    const val TYPE_QWERTY = "qwerty"
    const val TYPE_12KEY = "12key"
    const val TYPE_9KEY = "9key"
    const val TYPE_WUBI = "wubi"
    const val TYPE_STROKE = "stroke"
    const val TYPE_BOPOMOFO = "bopomofo"
    const val TYPE_ENGLISH = "english"
    const val TYPE_NUMBER = "number"

    private val UTILITY_TYPES = setOf(TYPE_ENGLISH, TYPE_NUMBER)

    /** 單個可選主鍵盤布局的輕量描述。 */
    data class LayoutInfo(
        val id: String,
        val name: String,
        val type: String,
    )

    /**
     * 鍵盤類型統一能力模型：將「非 26 鍵 preedit 具體化、12 鍵確認態會話、後台預熱探針鍵」
     * 全部收口到單一真源，消除業務層散落的 `TYPE_9KEY / TYPE_STROKE` 特判。
     */
    data class KeyboardTypeCapabilities(
        val materializePreeditFromCandidate: Boolean,
        val useTwelveKeySession: Boolean,
        val warmupProbeChar: Char,
    )

    /** 根據鍵盤類型返回統一能力配置（任意非 26 鍵類型均自動遵循一致的 preedit 具體化範式）。 */
    @JvmStatic
    fun capabilitiesOf(schemaType: String?): KeyboardTypeCapabilities {
        val type = normalizeType(schemaType)
        return when (type) {
            TYPE_QWERTY, TYPE_WUBI -> KeyboardTypeCapabilities(
                materializePreeditFromCandidate = false,
                useTwelveKeySession = false,
                warmupProbeChar = 'a',
            )
            TYPE_12KEY -> KeyboardTypeCapabilities(
                materializePreeditFromCandidate = true,
                useTwelveKeySession = true,
                warmupProbeChar = 'a',
            )
            TYPE_9KEY -> KeyboardTypeCapabilities(
                materializePreeditFromCandidate = true,
                useTwelveKeySession = true,
                warmupProbeChar = '2',
            )
            TYPE_STROKE -> KeyboardTypeCapabilities(
                materializePreeditFromCandidate = true,
                useTwelveKeySession = false,
                warmupProbeChar = 'h',
            )
            TYPE_BOPOMOFO -> KeyboardTypeCapabilities(
                materializePreeditFromCandidate = false,
                useTwelveKeySession = false,
                warmupProbeChar = '1',
            )
            else -> KeyboardTypeCapabilities(
                // 未來自定義的非 26 鍵類型默認統一走 preedit 具體化範式
                materializePreeditFromCandidate = true,
                useTwelveKeySession = false,
                warmupProbeChar = 'a',
            )
        }
    }

    /** 規範化類型名：去空白、小寫；空串時按缺省 `qwerty` 處理。 */
    @JvmStatic
    fun normalizeType(raw: String?): String {
        val clean = raw?.trim()?.lowercase().orEmpty()
        return clean.ifEmpty { TYPE_QWERTY }
    }

    /**
     * 解析方案對應的鍵盤類型：
     * 1) 優先使用方案顯式聲明的 `keyboard/type`；
     * 2) 未聲明時，自動識別常見第三方方案 ID（如霧凇拼音 `t9` → `9key`、五筆 `wubi*` → `wubi`、
     *    筆畫 `stroke` / `bihua*` → `stroke`、`hakka_jiugong` → `12key`）；
     * 3) 其餘（`rime_ice`、`radical_pinyin`、`melt_eng`、`luna_pinyin`、`ipa_yunlong` 等）默認 `qwerty`。
     */
    @JvmStatic
    fun inferSchemaType(schemaId: String?, declaredType: String?): String {
        val explicit = declaredType?.trim()?.lowercase().orEmpty()
        if (explicit.isNotEmpty()) return explicit
        val id = schemaId?.trim()?.lowercase().orEmpty()
        if (id.isEmpty() || id == ".default") return TYPE_QWERTY
        return when {
            id == "hakka" || id == "hakka_jiugong" -> TYPE_12KEY
            id == "t9" || id.startsWith("t9_") || id.endsWith("_t9") ||
                id.contains("9key") -> TYPE_9KEY
            id == "wubi" || id.startsWith("wubi") || id.contains("_wubi") -> TYPE_WUBI
            id == "stroke" || id.startsWith("stroke_") || id.endsWith("_stroke") ||
                id.startsWith("bihua") -> TYPE_STROKE
            id == "bopomofo" || id.startsWith("bopomofo_") || id.contains("zhuyin") -> TYPE_BOPOMOFO
            else -> TYPE_QWERTY
        }
    }

    /** 解析某個鍵盤配置顯式聲明的 type（未聲明返回 null）。 */
    @JvmStatic
    fun declaredTypeOf(keyboardMap: Map<*, *>?): String? {
        val raw = keyboardMap?.get("type")?.toString()?.trim()?.lowercase()
        return raw?.takeIf { it.isNotEmpty() }
    }

    private val MULTI_KEY_TYPES = setOf(TYPE_12KEY, TYPE_9KEY)
    private val CN_EN_TOGGLE_KEYS = setOf("Keyboard_en", "Keyboard_cn", "Keyboard_cn_en")
    const val TOGGLE_LABEL_MAX_CHARS = 4

    /** 將切換鍵標籤按 Unicode 字元（code point）安全截斷至最多 4 個字元。 */
    @JvmStatic
    @JvmOverloads
    fun clampToggleLabel(raw: String?, maxChars: Int = TOGGLE_LABEL_MAX_CHARS): String {
        val trimmed = raw?.trim().orEmpty()
        if (trimmed.isEmpty() || maxChars <= 0) return ""
        val count = trimmed.codePointCount(0, trimmed.length)
        if (count <= maxChars) return trimmed
        val endOffset = trimmed.offsetByCodePoints(0, maxChars)
        return trimmed.substring(0, endOffset)
    }

    /** 主題多鍵布局與 preset_keys 校驗結果。 */
    data class ThemeValidationResult(
        val keyboards: Map<String, Map<String, *>>,
        val presetKeys: Map<String, Map<String, *>>,
        val rejectedReasons: List<String>,
    )

    /**
     * 校驗並過濾主題自定義的 `keyboards:` 與 `preset_keys:`：
     * - 內置英文（`english` / `qwerty_cn2en`）與數字（`number`）鍵盤不接受布局覆寫
     *   （僅允許 `preset_keys` 按鍵重置與主題色覆蓋；自定義需新建獨立鍵盤並用 `Keyboard_xxx` 調用）；
     * - 其他自定義鍵盤必須顯式聲明 `type`；
     * - 中英切換鍵（`Keyboard_en` / `Keyboard_cn` / `Keyboard_cn_en`）僅允許修改 label（最多 4 字），
     *   不得竄改其切換目標；
     * - 多鍵方案按鍵（`letter_*` / `t9_2..9` 覆蓋，以及 `12key`/`9key` 布局內編碼鍵）
     *   必須使用原生 `atoms`，拒絕舊版 `send: "2"` / 裸數字 / `';'` 佔位寫法。
     */
    @JvmStatic
    fun validateAndFilterTheme(
        rawKeyboards: Map<String, Map<String, *>>?,
        rawPresetKeys: Map<String, Map<String, *>>?,
    ): ThemeValidationResult {
        val rejected = ArrayList<String>()
        val validPresets = LinkedHashMap<String, Map<String, *>>()
        if (!rawPresetKeys.isNullOrEmpty()) {
            for ((keyId, def) in rawPresetKeys) {
                if (isLegacyMultiKeyPresetOverride(keyId, def)) {
                    rejected.add("preset_keys.$keyId 禁止旧版 send 占位写法，必须使用 atoms")
                    continue
                }
                if (keyId in CN_EN_TOGGLE_KEYS) {
                    // 中英切換鍵為雙態切換鍵的特殊形式：只接受修改 label（最多 4 字），禁止篡改目標
                    val sanitized = LinkedHashMap<String, Any>()
                    def["label"]?.toString()?.let {
                        val c = clampToggleLabel(it)
                        if (c.isNotEmpty()) sanitized["label"] = c
                    }
                    def["label1"]?.toString()?.let {
                        val c = clampToggleLabel(it)
                        if (c.isNotEmpty()) sanitized["label1"] = c
                    }
                    def["label2"]?.toString()?.let {
                        val c = clampToggleLabel(it)
                        if (c.isNotEmpty()) sanitized["label2"] = c
                    }
                    validPresets[keyId] = sanitized
                    continue
                }
                val hasK1 = !def["keyboard1"]?.toString()?.trim().isNullOrEmpty()
                val hasK2 = !def["keyboard2"]?.toString()?.trim().isNullOrEmpty()
                if (hasK1 || hasK2) {
                    if (!hasK1 || !hasK2) {
                        rejected.add("preset_keys.$keyId 双态切换键必须同时指定 keyboard1 与 keyboard2")
                        continue
                    }
                }
                validPresets[keyId] = def
            }
        }

        val validKeyboards = LinkedHashMap<String, Map<String, *>>()
        if (!rawKeyboards.isNullOrEmpty()) {
            for ((rawId, def) in rawKeyboards) {
                val id = BuiltinKeyboards.canonicalName(rawId)
                val isUtilityOverride = BuiltinKeyboards.isUtility(id)
                if (isUtilityOverride) {
                    rejected.add("keyboards.$rawId 内置英文/数字键盘不接受布局更改（请新建独立键盘名并用 Keyboard_xxx 调用）")
                    continue
                }
                val declaredType = declaredTypeOf(def)
                if (declaredType == null) {
                    rejected.add("keyboards.$rawId 缺少显式 type 声明")
                    continue
                }
                if (declaredType in MULTI_KEY_TYPES) {
                    val violation = findMultiKeyLayoutViolation(def, validPresets)
                    if (violation != null) {
                        rejected.add("keyboards.$rawId($declaredType) $violation")
                        continue
                    }
                }
                if (declaredType in UTILITY_TYPES) {
                    // 自建英文/數字鍵盤強制鎖定 ascii_mode=1、reset_ascii_mode=true，防止誤觸發 Rime 引擎組字
                    val enforced = LinkedHashMap<String, Any?>(def)
                    enforced["ascii_mode"] = 1
                    enforced["reset_ascii_mode"] = true
                    validKeyboards[id] = enforced
                } else {
                    validKeyboards[id] = def
                }
            }
        }
        return ThemeValidationResult(validKeyboards, validPresets, rejected)
    }

    private fun isBuiltinMultiKeyCodePreset(keyId: String): Boolean =
        keyId.startsWith("letter_") || (keyId.startsWith("t9_") && keyId != "t9_1")

    private fun isLegacyMultiKeyPresetOverride(keyId: String, def: Map<String, *>): Boolean {
        if (!isBuiltinMultiKeyCodePreset(keyId)) return false
        return !hasNonEmptyAtoms(def["atoms"])
    }

    private fun hasNonEmptyAtoms(raw: Any?): Boolean = when (raw) {
        null -> false
        is Collection<*> -> raw.any { it?.toString()?.trim()?.isNotEmpty() == true }
        else -> raw.toString().split(',', ' ').any { it.trim().isNotEmpty() }
    }

    private fun isLegacyDigitOrSurrogateSend(send: String): Boolean {
        val s = send.trim()
        return s.length == 1 && (s[0] in '0'..'9' || s[0] == ';')
    }

    private fun findMultiKeyLayoutViolation(
        layoutDef: Map<String, *>,
        themePresets: Map<String, Map<String, *>>,
    ): String? {
        val rawKeys = layoutDef["keys"] as? List<*> ?: return null
        for (item in rawKeys) {
            val km = item as? Map<*, *> ?: continue
            val click = km["click"]?.toString()?.trim().orEmpty()
            if (click.isEmpty()) continue
            if (isLegacyDigitOrSurrogateSend(click)) {
                return "禁止直接使用数字/占位键 click: \"$click\"，请改用 atoms"
            }
            if (hasNonEmptyAtoms(km["atoms"])) continue
            val preset = themePresets[click] ?: continue
            val hasCommit = !preset["commit"]?.toString()?.trim().isNullOrEmpty()
            val send = preset["send"]?.toString()?.trim().orEmpty()
            if (!hasCommit && !hasNonEmptyAtoms(preset["atoms"]) && isLegacyDigitOrSurrogateSend(send)) {
                return "引用了旧版占位按键 $click (send: \"$send\")，多键必须改用 atoms"
            }
        }
        return null
    }

    /**
     * 過濾主題自定義的 `keyboards:` 條目：
     * - 必須顯式聲明 `type`（允許覆蓋已有類型或新建自定義類型），或是覆蓋內置工具鍵盤（`english` / `number`）；
     * - 拒絕無 `type` 的雜亂鍵盤。
     */
    @JvmStatic
    fun filterCustomKeyboards(
        rawKeyboards: Map<String, Map<String, *>>?,
    ): Map<String, Map<String, *>> = validateAndFilterTheme(rawKeyboards, null).keyboards

    /**
     * 合併內置主打字布局與主題自定義打字布局（排除 `english` / `number` 工具鍵盤）。
     * 同 ID 時以主題自定義覆蓋內置描述。
     */
    @JvmStatic
    fun mergedTypingCatalog(
        customKeyboards: Map<String, Map<String, *>>?,
    ): List<LayoutInfo> {
        val byId = LinkedHashMap<String, LayoutInfo>()
        for (info in BuiltinKeyboards.typingMetadata()) {
            byId[info.id] = info
        }
        if (!customKeyboards.isNullOrEmpty()) {
            for ((rawId, def) in customKeyboards) {
                val id = BuiltinKeyboards.canonicalName(rawId)
                if (BuiltinKeyboards.isUtility(id)) continue
                val type = declaredTypeOf(def) ?: continue
                if (type == "english" || type == "number") continue
                val displayName = def["name"]?.toString()?.trim()?.takeIf { it.isNotEmpty() }
                    ?: byId[id]?.name
                    ?: id
                byId[id] = LayoutInfo(id = id, name = displayName, type = type)
            }
        }
        return byId.values.toList()
    }

    /**
     * 列出與 [schemaType] 嚴格匹配的所有可選主鍵盤布局（內置 + 主題自定義）。
     */
    @JvmStatic
    fun availableLayouts(
        schemaType: String?,
        customKeyboards: Map<String, Map<String, *>>?,
    ): List<LayoutInfo> = availableLayouts(listOf(normalizeType(schemaType)), customKeyboards)

    /**
     * 列出與 [compatibleTypes] 集合中任一類型匹配的所有可選主鍵盤布局（按聲明順序去重）。
     * 支持「一語言一方案」同時適配多鍵盤（如 `hakka` 同時支持 `[12key, qwerty]`、`rime_ice` 同時支持 `[qwerty, 9key]`）。
     */
    @JvmStatic
    fun availableLayouts(
        compatibleTypes: Collection<String>,
        customKeyboards: Map<String, Map<String, *>>?,
    ): List<LayoutInfo> {
        val wantTypes = compatibleTypes.map { normalizeType(it) }.distinct()
        if (wantTypes.isEmpty()) return emptyList()
        val catalog = mergedTypingCatalog(customKeyboards)
        val out = ArrayList<LayoutInfo>()
        val seen = HashSet<String>()
        for (t in wantTypes) {
            for (info in catalog) {
                if (info.type == t && seen.add(info.id)) out.add(info)
            }
        }
        return out
    }

    /** 檢查指定布局 ID 是否與 [schemaType] 嚴格匹配。 */
    @JvmStatic
    fun isCompatible(
        layoutId: String?,
        schemaType: String?,
        customKeyboards: Map<String, Map<String, *>>?,
    ): Boolean {
        if (layoutId.isNullOrBlank()) return false
        val canonical = BuiltinKeyboards.canonicalName(layoutId.trim())
        val wantType = normalizeType(schemaType)
        return mergedTypingCatalog(customKeyboards).any { it.id == canonical && it.type == wantType }
    }

    /**
     * 為當前方案解析 `.default` 應使用的主鍵盤布局 ID（兼容多鍵盤類型集合 [compatibleTypes]）。
     */
    @JvmStatic
    @JvmOverloads
    fun resolveDefaultLayout(
        schemaType: String?,
        schemaDefaultLayout: String?,
        userSelectedLayout: String?,
        themeDefaults: Map<*, *>?,
        customKeyboards: Map<String, Map<String, *>>?,
        compatibleTypes: Collection<String>? = null,
    ): String {
        val wantType = normalizeType(schemaType)
        val allowedTypes = buildList {
            add(wantType)
            compatibleTypes?.forEach { add(normalizeType(it)) }
        }.distinct()
        val allCandidates = availableLayouts(allowedTypes, customKeyboards)
        val allValidIds = allCandidates.map { it.id }.toSet()
        val primaryCandidates = allCandidates.filter { it.type == wantType }
        val primaryValidIds = primaryCandidates.map { it.id }.toSet()

        fun pickIn(raw: String?, validIds: Set<String>): String? {
            if (raw.isNullOrBlank()) return null
            val canonical = BuiltinKeyboards.canonicalName(raw.trim())
            return canonical.takeIf { it in validIds }
        }

        // 用戶顯式選擇的布局允許屬於 compatibleTypes 中任意類型；默認回退優先取主類型 wantType
        pickIn(userSelectedLayout, allValidIds)?.let { return it }
        pickIn(schemaDefaultLayout, allValidIds)?.let { return it }
        pickIn(themeDefaults?.get(wantType)?.toString(), primaryValidIds)?.let { return it }
        primaryCandidates.firstOrNull()?.let { return it.id }
        allCandidates.firstOrNull()?.let { return it.id }
        return "letter"
    }
}
