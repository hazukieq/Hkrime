package com.hazukieq.hkrime.ime.keyboard

import com.hazukieq.hkrime.data.KeyboardLayoutResolver
import com.hazukieq.hkrime.ui.keyboard.BuiltinKeyboardSpecs
import com.hazukieq.hkrime.ui.keyboard.KeyboardSpec

/**
 * App-side built-in keyboards (defined via strongly-typed Kotlin DSL in [BuiltinKeyboardSpecs]):
 *
 * 1) Standard typing keyboards (matched by schema `keyboard/type`):
 *    - `hakka_12key`  (`type: 12key`)    — 客语 · 十二键（原别名 `jiugong_simp`）
 *    - `letter`       (`type: qwerty`)   — 26键 · 标准拼音
 *    - `pinyin_9key`  (`type: 9key`)     — 9键 · 标准拼音
 *    - `wubi_qwerty`  (`type: wubi`)     — 五笔 · 26键
 *    - `stroke_9key`  (`type: stroke`)   — 笔画 · 五笔划
 *    - `bopomofo_kbd` (`type: bopomofo`) — 注音 · 大千键位
 *
 * 2) Built-in switchable utility keyboards:
 *    - `english` (legacy alias `qwerty_cn2en`) — 英文 26 键
 *    - `number`                                — 123 数字键盘
 */
object BuiltinKeyboards {

    private val typingCatalog: List<KeyboardLayoutResolver.LayoutInfo> = listOf(
        KeyboardLayoutResolver.LayoutInfo("hakka_12key", "客语 · 十二键", KeyboardLayoutResolver.TYPE_12KEY),
        KeyboardLayoutResolver.LayoutInfo("letter", "26键·标准拼音", KeyboardLayoutResolver.TYPE_QWERTY),
        KeyboardLayoutResolver.LayoutInfo("pinyin_9key", "9键·标准拼音", KeyboardLayoutResolver.TYPE_9KEY),
        KeyboardLayoutResolver.LayoutInfo("wubi_qwerty", "五笔·26键", KeyboardLayoutResolver.TYPE_WUBI),
        KeyboardLayoutResolver.LayoutInfo("stroke_9key", "笔画·五笔划", KeyboardLayoutResolver.TYPE_STROKE),
        KeyboardLayoutResolver.LayoutInfo("bopomofo_kbd", "注音·大千键位", KeyboardLayoutResolver.TYPE_BOPOMOFO),
    )

    private val typingIdSet: Set<String> = typingCatalog.map { it.id }.toSet()
    private val utilityIds: List<String> = listOf("english", "number")
    private val utilityIdSet: Set<String> = utilityIds.toSet()

    /** Lightweight metadata for all built-in typing keyboards (no key maps built). */
    @JvmStatic
    fun typingMetadata(): List<KeyboardLayoutResolver.LayoutInfo> = typingCatalog

    /** Built-in switchable utility keyboard IDs (`english`, `number`). */
    @JvmStatic
    fun utilityNames(): List<String> = utilityIds

    /** All built-in keyboard IDs (typing + utility). */
    @JvmStatic
    fun allNames(): List<String> = typingCatalog.map { it.id } + utilityIds

    @JvmStatic
    fun canonicalName(name: String?): String = when (name) {
        "jiugong_simp" -> "hakka_12key"
        "qwerty_cn2en" -> "english"
        "numberb" -> "edit"
        else -> name ?: "letter"
    }

    @JvmStatic
    fun isUtility(name: String?): Boolean {
        if (name.isNullOrEmpty()) return false
        return canonicalName(name) in utilityIdSet
    }

    @JvmStatic
    fun isBuiltin(name: String?): Boolean {
        if (name.isNullOrEmpty()) return false
        val canonical = canonicalName(name)
        return canonical in typingIdSet || canonical in utilityIdSet
    }

    /**
     * Registers all built-in core keys, 12-key/9-key/stroke input keys, and keyboard
     * switching triggers into [target] without overwriting keys explicitly defined by the theme.
     */
    @JvmStatic
    fun registerPresetKeys(target: MutableMap<String, Map<String, String>>) {
        fun putIfAbsent(key: String, vararg pairs: Pair<String, String>) {
            if (!target.containsKey(key)) {
                target[key] = linkedMapOf(*pairs)
            }
        }

        fun putSwitch(key: String, label: String, select: String, textSize: String? = null) {
            if (target.containsKey(key)) return
            val map = linkedMapOf(
                "label" to label,
                "functional" to "false",
                "send" to "Eisu_toggle",
                "select" to select,
            )
            if (textSize != null) map["key_text_size"] = textSize
            target[key] = map
        }

        // 1) Hakka 12-key phonetic code keys (token-set native: zero surrogate encodings)
        putIfAbsent("letter_1", "label" to "ng", "atoms" to "ng", "functional" to "false")
        putIfAbsent("letter_3", "label" to "vur", "atoms" to "v,u,r", "functional" to "false")
        putIfAbsent("letter_4", "label" to "mno", "atoms" to "m,n,o", "functional" to "false")
        putIfAbsent("letter_5", "label" to "kl", "atoms" to "k,l", "functional" to "false")
        putIfAbsent("letter_7", "label" to "ps", "atoms" to "p,s", "functional" to "false")
        putIfAbsent("letter_8", "label" to "zj", "atoms" to "z,j", "functional" to "false")
        putIfAbsent("letter_9", "label" to "qt", "atoms" to "q,t", "functional" to "false")
        putIfAbsent("letter_a", "label" to "abc", "atoms" to "a,b,c", "functional" to "false")
        putIfAbsent("letter_e", "label" to "def", "atoms" to "d,e,f", "functional" to "false")
        putIfAbsent("letter_i", "label" to "ghi", "atoms" to "g,h,i", "functional" to "false")
        putIfAbsent("letter_w", "label" to "th", "atoms" to "th", "functional" to "false")
        putIfAbsent("letter_y", "label" to "nz", "atoms" to "nz", "functional" to "false")

        // 2) Standard T9 9-key Pinyin code keys (token-set native: zero digit encodings)
        putIfAbsent("t9_1", "label" to "@分词", "text" to "@", "functional" to "false")
        putIfAbsent("t9_2", "label" to "ABC", "atoms" to "a,b,c", "functional" to "false")
        putIfAbsent("t9_3", "label" to "DEF", "atoms" to "d,e,f", "functional" to "false")
        putIfAbsent("t9_4", "label" to "GHI", "atoms" to "g,h,i", "functional" to "false")
        putIfAbsent("t9_5", "label" to "JKL", "atoms" to "j,k,l", "functional" to "false")
        putIfAbsent("t9_6", "label" to "MNO", "atoms" to "m,n,o", "functional" to "false")
        putIfAbsent("t9_7", "label" to "PQRS", "atoms" to "p,q,r,s", "functional" to "false")
        putIfAbsent("t9_8", "label" to "TUV", "atoms" to "t,u,v", "functional" to "false")
        putIfAbsent("t9_9", "label" to "WXYZ", "atoms" to "w,x,y,z", "functional" to "false")

        // 3) Standard 5-stroke keys (h=横 s=竖 p=撇 n=捺/点 z=折)
        putIfAbsent("stroke_h", "label" to "一", "send" to "h", "functional" to "false")
        putIfAbsent("stroke_s", "label" to "丨", "send" to "s", "functional" to "false")
        putIfAbsent("stroke_p", "label" to "丿", "send" to "p", "functional" to "false")
        putIfAbsent("stroke_n", "label" to "丶", "send" to "n", "functional" to "false")
        putIfAbsent("stroke_z", "label" to "乙", "send" to "z", "functional" to "false")
        putIfAbsent("stroke_wild", "label" to "通配", "send" to "question", "functional" to "false")

        // 3b) Standard Daqian Bopomofo (大千注音) keys
        val bopoMap = listOf(
            "bopo_1" to ("ㄅ" to "1"), "bopo_2" to ("ㄉ" to "2"), "bopo_3" to ("ˇ" to "3"),
            "bopo_4" to ("ˋ" to "4"), "bopo_5" to ("ㄓ" to "5"), "bopo_6" to ("ˊ" to "6"),
            "bopo_7" to ("˙" to "7"), "bopo_8" to ("ㄚ" to "8"), "bopo_9" to ("ㄞ" to "9"),
            "bopo_0" to ("ㄢ" to "0"), "bopo_minus" to ("ㄦ" to "minus"),
            "bopo_q" to ("ㄆ" to "q"), "bopo_w" to ("ㄊ" to "w"), "bopo_e" to ("ㄍ" to "e"),
            "bopo_r" to ("ㄐ" to "r"), "bopo_t" to ("ㄔ" to "t"), "bopo_y" to ("ㄗ" to "y"),
            "bopo_u" to ("ㄧ" to "u"), "bopo_i" to ("ㄛ" to "i"), "bopo_o" to ("ㄟ" to "o"),
            "bopo_p" to ("ㄣ" to "p"),
            "bopo_a" to ("ㄇ" to "a"), "bopo_s" to ("ㄋ" to "s"), "bopo_d" to ("ㄎ" to "d"),
            "bopo_f" to ("ㄑ" to "f"), "bopo_g" to ("ㄕ" to "g"), "bopo_h" to ("ㄘ" to "h"),
            "bopo_j" to ("ㄨ" to "j"), "bopo_k" to ("ㄜ" to "k"), "bopo_l" to ("ㄠ" to "l"),
            "bopo_semi" to ("ㄤ" to "semicolon"),
            "bopo_z" to ("ㄈ" to "z"), "bopo_x" to ("ㄌ" to "x"), "bopo_c" to ("ㄏ" to "c"),
            "bopo_v" to ("ㄒ" to "v"), "bopo_b" to ("ㄖ" to "b"), "bopo_n" to ("ㄙ" to "n"),
            "bopo_m" to ("ㄩ" to "m"), "bopo_comma" to ("ㄝ" to "comma"),
            "bopo_period" to ("ㄡ" to "period"), "bopo_slash" to ("ㄥ" to "slash"),
        )
        for ((presetId, pair) in bopoMap) {
            putIfAbsent(presetId, "label" to pair.first, "send" to pair.second, "functional" to "false")
        }

        // 4) Core typing & navigation keys
        putIfAbsent("space", "label" to "空格", "preview" to " ", "send" to "space", "repeatable" to "false", "functional" to "false")
        putIfAbsent("BackSpace", "label" to "退格", "preview" to "⇦", "send" to "BackSpace", "repeatable" to "true", "functional" to "false")
        putIfAbsent("Return", "label" to "回车", "send" to "Return", "functional" to "false")
        putIfAbsent("Shift_L", "label" to "锁定", "preview" to "⇪", "send" to "Shift_L", "functional" to "false")
        putIfAbsent("Escape", "label" to "重输", "send" to "Escape", "functional" to "false")
        putIfAbsent("delimiter", "label" to "分词", "text" to "'")
        putIfAbsent("Page_Up", "label" to "上页", "send" to "Page_Up", "functional" to "false")
        putIfAbsent("Page_Down", "label" to "下页", "send" to "Page_Down", "functional" to "false")

        // 5) Cursor & clipboard actions
        putIfAbsent("Left", "label" to "←", "send" to "Left", "repeatable" to "true", "functional" to "false")
        putIfAbsent("Right", "label" to "→", "send" to "Right", "repeatable" to "true", "functional" to "false")
        putIfAbsent("Up", "label" to "↑", "send" to "Up", "functional" to "false")
        putIfAbsent("Down", "label" to "↓", "send" to "Down", "functional" to "false")
        putIfAbsent("Home", "label" to "行首", "send" to "Home", "functional" to "false")
        putIfAbsent("End", "label" to "行尾", "send" to "End", "functional" to "false")
        putIfAbsent("select_all", "label" to "全选", "send" to "Control+a", "functional" to "false")
        putIfAbsent("copy", "label" to "复制", "send" to "Control+c", "functional" to "false")
        putIfAbsent("cut", "label" to "剪切", "send" to "Control+x", "functional" to "false")
        putIfAbsent("paste", "label" to "粘贴", "send" to "Control+v", "functional" to "false")
        putIfAbsent("undo", "label" to "撤销", "send" to "Control+z", "functional" to "false")
        putIfAbsent("redo", "label" to "重做", "send" to "Control+y", "functional" to "false")

        // 6) Keyboard & mode switching keys
        fun putCnEnToggle(id: String, defaultLabel1: String, defaultLabel2: String) {
            val existing = target[id]
            val l1 = KeyboardLayoutResolver.clampToggleLabel(existing?.get("label1")?.takeIf { it.isNotBlank() } ?: defaultLabel1)
            val l2 = KeyboardLayoutResolver.clampToggleLabel(existing?.get("label2")?.takeIf { it.isNotBlank() } ?: defaultLabel2)
            val singleLabel = KeyboardLayoutResolver.clampToggleLabel(existing?.get("label"))
            val map = linkedMapOf(
                "send" to "Eisu_toggle",
                "keyboard1" to ".default",
                "keyboard2" to "english",
                "label1" to (if (id == "Keyboard_cn" && singleLabel.isNotEmpty()) singleLabel else l1),
                "label2" to (if (id == "Keyboard_en" && singleLabel.isNotEmpty()) singleLabel else l2),
                "functional" to "false",
            )
            target[id] = map
        }
        putSwitch("Keyboard_default", "返回", ".default")
        putSwitch("Keyboard_last", "后退", ".last")
        putCnEnToggle("Keyboard_cn_en", "中文", "英文")
        putCnEnToggle("Keyboard_en", "中文", "英文")
        putCnEnToggle("Keyboard_cn", "中文", "英文")
        putSwitch("Keyboard_number", "123", "number")
        putSwitch("Keyboard_edit", "编辑", "edit")
        putSwitch("Keyboard_clipboard", "剪贴板", "clipboard")
        putIfAbsent("Mode_switch", "toggle" to "ascii_mode", "send" to "Mode_switch", "states" to "[中文, 英文]", "functional" to "false")
        putIfAbsent("IME_switch", "label" to "ime", "send" to "LANGUAGE_SWITCH")
        putIfAbsent("Menu", "label" to "菜单", "send" to "Menu", "functional" to "false")
        putIfAbsent("Color_switch", "label" to "配色", "send" to "PROG_RED", "functional" to "false")

        // 7) Native SymbolPanel triggers (intercepted by TextInputManager → SymbolPanelController)
        putSwitch("Keyboard_bcfh", "符", "symbols")
        putSwitch("Keyboard_bqfh", "符", "symbols")
        putSwitch("Keyboard_symbols", "符", "symbols")
        putSwitch("Keyboard_symbolsnum", "符号", "symbols")
        putSwitch("Keyboard_emoji", "🙂", "emoji")
        putSwitch("Keyboard_kaomoji", "^_^", "kaomoji")
        putSwitch("Keyboard_bqrw", "符", "symbols")

        // 8) Numeric pad digits (0..9): use direct commit so digits always bypass Rime
        for (d in 0..9) {
            putIfAbsent("num_$d", "label" to d.toString(), "commit" to d.toString(), "functional" to "false")
        }
        putIfAbsent("Tab1", "label" to "Tab", "send" to "Tab", "functional" to "false")
    }

    /**
     * 為主題中用戶自建的每個鍵盤 `keyboards.<id>` 自動註冊 `Keyboard_<id>` 觸發鍵，
     * 讓用戶可以直接在按鍵裡寫 `click: Keyboard_<id>` 切換至自建鍵盤（不覆蓋已手動定義的同名 preset_keys）。
     */
    @JvmStatic
    fun registerCustomKeyboardTriggers(
        target: MutableMap<String, Map<String, String>>,
        customKeyboards: Map<String, Map<String, *>>?,
    ) {
        if (customKeyboards.isNullOrEmpty()) return
        for ((rawId, def) in customKeyboards) {
            val id = canonicalName(rawId)
            if (isUtility(id)) continue
            val triggerName = "Keyboard_$id"
            if (target.containsKey(triggerName)) continue
            val displayName = def["name"]?.toString()?.trim()?.takeIf { it.isNotEmpty() } ?: id
            target[triggerName] = linkedMapOf(
                "label" to KeyboardLayoutResolver.clampToggleLabel(displayName),
                "send" to "Eisu_toggle",
                "select" to id,
                "functional" to "false",
            )
        }
    }

    /** Returns the strongly-typed Kotlin DSL [KeyboardSpec] for any built-in keyboard ID. */
    @JvmStatic
    fun specOf(name: String): KeyboardSpec = BuiltinKeyboardSpecs.byId(canonicalName(name))

    /** Lazily builds the keyboard map definition for any built-in keyboard ID. */
    @JvmStatic
    fun build(name: String): Map<String, Any> = specOf(name).toLegacyKeyboardMap()
}
