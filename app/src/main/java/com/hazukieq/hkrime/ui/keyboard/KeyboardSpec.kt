package com.hazukieq.hkrime.ui.keyboard

/**
 * 按键语义角色：将按键外观与底层色键名解耦，供纯 Canvas 渲染器直接查表。
 */
enum class KeyRole {
    /** 普通字符/音素/空格键帽（纯白 / 深灰） */
    PRIMARY,

    /** 功能键帽（退格、Shift、123、符号、标点列等） */
    FUNCTIONAL,

    /** 主强调动作键（回车 / 发送 / 搜索：iOS 系统蓝） */
    ACCENT,

    /** 透明无底色按键（仅显示文字或图标，不绘阴影） */
    GHOST,

    /** 纯横向留白占位（不响应点击） */
    SPACER,
    ;

    companion object {
        @JvmStatic
        fun fromName(raw: String?): KeyRole? = when (raw?.trim()?.lowercase()) {
            "primary" -> PRIMARY
            "functional", "func" -> FUNCTIONAL
            "accent" -> ACCENT
            "ghost", "transparent" -> GHOST
            "spacer" -> SPACER
            else -> null
        }
    }
}

/** 单个按键的强类型声明。 */
data class KeySpec(
    val label: String? = null,
    val atoms: List<String> = emptyList(),
    val click: String? = null,
    val longClick: String? = null,
    val composing: String? = null,
    val hint: String? = null,
    val weight: Float = 1f,
    val role: KeyRole = KeyRole.PRIMARY,
    val textSize: Int? = null,
    val sendBindings: Boolean = true,
) {
    fun toLegacyKeyMap(widthPercent: Double): Map<String, Any> {
        val m = linkedMapOf<String, Any>()
        m["width"] = widthPercent
        m["key_role"] = role.name.lowercase()
        if (role == KeyRole.SPACER) {
            return m
        }
        if (!label.isNullOrEmpty()) m["label"] = label
        if (atoms.isNotEmpty()) m["atoms"] = atoms
        if (!click.isNullOrEmpty()) m["click"] = click
        if (!longClick.isNullOrEmpty()) m["long_click"] = longClick
        if (!composing.isNullOrEmpty()) m["composing"] = composing
        if (!hint.isNullOrEmpty()) m["hint"] = hint
        if (textSize != null && textSize > 0) m["key_text_size"] = textSize
        if (!sendBindings) m["send_bindings"] = false
        when (role) {
            KeyRole.FUNCTIONAL -> {
                m["key_back_color"] = "off_key_back_color"
                m["key_text_color"] = "off_key_text_color"
            }
            KeyRole.ACCENT -> {
                m["key_back_color"] = "hilited_key_back_color"
                m["key_text_color"] = "hilited_key_text_color"
            }
            KeyRole.GHOST -> {
                m["key_back_color"] = 0
            }
            KeyRole.PRIMARY, KeyRole.SPACER -> Unit
        }
        return m
    }
}

/** 显式的一行按键（行内按键权重自动归一化为 100%，彻底告别手算百分比折行与假 spacer）。 */
data class KeyRowSpec(
    val keys: List<KeySpec>,
    val heightWeight: Float = 1f,
)

/**
 * 鍵盤左側系統保留列配置（僅非 26 鍵生效；不納入按鍵行佈局範圍）。
 * 開啟時系統自動在 `startRow..endRow` 行最左側保留固定寬度槽位並強制覆蓋為統一的側邊欄 UI：
 * 空閒態顯示固定可滾動標點列表，輸入態切換為音節/首拼推進列表。
 */
data class SyllableSidebarSpec(
    val enabled: Boolean = false,
    val startRow: Int = 0,
    val endRow: Int = 2,
    val widthPercent: Float = 14f,
)

/** 强类型键盘布局规格。 */
data class KeyboardSpec(
    val id: String,
    val name: String,
    val type: String,
    val asciiMode: Int = 0,
    val resetAsciiMode: Boolean = true,
    val asciiKeyboard: String? = "english",
    val fullShape: Int = 0,
    val horizontalGap: Int? = null,
    val verticalGap: Int? = null,
    val roundCorner: Float? = null,
    val syllableSidebar: SyllableSidebarSpec? = null,
    val rows: List<KeyRowSpec>,
) {
    /**
     * 导出为 [com.hazukieq.hkrime.ime.keyboard.Keyboard] 可直接消费的结构化 Map，
     * 每一行自动按权重精确归一化到 100%，并携带 `key_role` 供纯 Canvas 渲染器直接绘制。
     * 若開啟 `syllableSidebar`，會在 `startRow..endRow` 行首自動預留系統固定側邊欄槽位（不允許自定義）。
     */
    fun toLegacyKeyboardMap(): Map<String, Any> {
        val flatKeys = ArrayList<Map<String, Any>>()
        val sidebar = syllableSidebar?.takeIf { it.enabled }
        val sidebarWidth = sidebar?.widthPercent?.toDouble()?.coerceIn(10.0, 24.0) ?: 0.0
        for (rowIdx in rows.indices) {
            val row = rows[rowIdx]
            if (row.keys.isEmpty()) continue
            val reserveLeft = sidebar != null && rowIdx in sidebar.startRow..sidebar.endRow
            val availableWidth = if (reserveLeft) 100.0 - sidebarWidth else 100.0
            if (reserveLeft) {
                flatKeys.add(
                    linkedMapOf<String, Any>(
                        "width" to sidebarWidth,
                        "click" to "",
                        "key_role" to "sidebar_slot",
                    ),
                )
            }
            val totalWeight = row.keys.sumOf { it.weight.toDouble().coerceAtLeast(0.01) }
            var acc = 0.0
            for (i in row.keys.indices) {
                val spec = row.keys[i]
                val pct = if (i == row.keys.lastIndex) {
                    (availableWidth - acc).coerceAtLeast(1.0)
                } else {
                    val w = (spec.weight.toDouble().coerceAtLeast(0.01) / totalWeight) * availableWidth
                    acc += w
                    w
                }
                flatKeys.add(spec.toLegacyKeyMap(pct))
            }
        }
        val out = linkedMapOf<String, Any>(
            "name" to name,
            "type" to type,
            "ascii_mode" to asciiMode,
            "reset_ascii_mode" to resetAsciiMode,
            "full_shape" to fullShape,
            "height" to 57,
            "key_press_offset_x" to 0,
            "key_press_offset_y" to 0,
            "keys" to flatKeys,
        )
        if (!asciiKeyboard.isNullOrEmpty()) out["ascii_keyboard"] = asciiKeyboard
        if (horizontalGap != null) out["horizontal_gap"] = horizontalGap
        if (verticalGap != null) out["vertical_gap"] = verticalGap
        if (roundCorner != null) out["round_corner"] = roundCorner
        if (syllableSidebar != null && syllableSidebar.enabled) {
            out["syllable_sidebar_enabled"] = true
            out["syllable_sidebar_start_row"] = syllableSidebar.startRow
            out["syllable_sidebar_end_row"] = syllableSidebar.endRow
        }
        return out
    }
}

// -----------------------------------------------------------------------------
// Kotlin DSL Builder（用于简洁声明内置键盘）
// -----------------------------------------------------------------------------

@DslMarker
annotation class KeyboardDsl

@KeyboardDsl
class KeyRowBuilder {
    private val items = ArrayList<KeySpec>()

    /** 普通字符/预设键（PRIMARY）。 */
    fun key(
        click: String,
        long: String? = null,
        composing: String? = null,
        hint: String? = null,
        weight: Float = 1f,
        role: KeyRole = KeyRole.PRIMARY,
        textSize: Int? = null,
        sendBindings: Boolean = true,
    ) {
        items.add(
            KeySpec(
                click = click,
                longClick = long,
                composing = composing,
                hint = hint,
                weight = weight,
                role = role,
                textSize = textSize,
                sendBindings = sendBindings,
            ),
        )
    }

    /** 多键位 Token-Set 音素键（内联 atoms，符合原生规范）。 */
    fun atoms(
        label: String,
        atoms: String,
        long: String? = null,
        weight: Float = 1f,
        role: KeyRole = KeyRole.PRIMARY,
    ) {
        val list = atoms.split(',', ' ').map { it.trim() }.filter { it.isNotEmpty() }
        items.add(
            KeySpec(
                label = label,
                atoms = list,
                longClick = long,
                weight = weight,
                role = role,
            ),
        )
    }

    /** 功能灰键帽（FUNCTIONAL）。 */
    fun func(
        click: String,
        long: String? = null,
        composing: String? = null,
        hint: String? = null,
        weight: Float = 1f,
        sendBindings: Boolean = true,
    ) = key(
        click = click,
        long = long,
        composing = composing,
        hint = hint,
        weight = weight,
        role = KeyRole.FUNCTIONAL,
        sendBindings = sendBindings,
    )

    /** 主强调动作键（ACCENT，如蓝色回车/发送）。 */
    fun accent(
        click: String,
        long: String? = null,
        composing: String? = null,
        weight: Float = 1f,
    ) = key(
        click = click,
        long = long,
        composing = composing,
        weight = weight,
        role = KeyRole.ACCENT,
    )

    /** 透明无底色键（GHOST）。 */
    fun ghost(
        click: String,
        long: String? = null,
        weight: Float = 1f,
    ) = key(
        click = click,
        long = long,
        weight = weight,
        role = KeyRole.GHOST,
    )

    /** 空格键（PRIMARY）。 */
    fun space(weight: Float = 2f) = key(click = "space", weight = weight, role = KeyRole.PRIMARY)

    /** 横向缩进占位（SPACER）。 */
    fun spacer(weight: Float = 0.5f) {
        items.add(KeySpec(weight = weight, role = KeyRole.SPACER))
    }

    internal fun build(heightWeight: Float): KeyRowSpec = KeyRowSpec(items.toList(), heightWeight)
}

@KeyboardDsl
class KeyboardSpecBuilder(
    private val id: String,
    private val name: String,
    private val type: String,
) {
    var asciiMode: Int = 0
    var resetAsciiMode: Boolean = true
    var asciiKeyboard: String? = "english"
    var fullShape: Int = 0
    var horizontalGap: Int? = null
    var verticalGap: Int? = null
    var roundCorner: Float? = null
    var syllableSidebar: SyllableSidebarSpec? = null
    private val rows = ArrayList<KeyRowSpec>()

    fun row(heightWeight: Float = 1f, block: KeyRowBuilder.() -> Unit) {
        val builder = KeyRowBuilder().apply(block)
        rows.add(builder.build(heightWeight))
    }

    internal fun build(): KeyboardSpec = KeyboardSpec(
        id = id,
        name = name,
        type = type,
        asciiMode = asciiMode,
        resetAsciiMode = resetAsciiMode,
        asciiKeyboard = asciiKeyboard,
        fullShape = fullShape,
        horizontalGap = horizontalGap,
        verticalGap = verticalGap,
        roundCorner = roundCorner,
        syllableSidebar = syllableSidebar,
        rows = rows.toList(),
    )
}

fun keyboard(
    id: String,
    name: String,
    type: String,
    block: KeyboardSpecBuilder.() -> Unit,
): KeyboardSpec = KeyboardSpecBuilder(id, name, type).apply(block).build()
