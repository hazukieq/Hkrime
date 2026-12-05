package com.hazukieq.hkrime.ui.keyboard

import com.hazukieq.hkrime.data.KeyboardLayoutResolver

/**
 * 全部 8 套内置键盘的强类型 Kotlin DSL 定义（行式声明，自动归一化行内权重）。
 *
 * - 主打 12 键：`hakka_12key`（客语 · 十二键，Apple Classic 方案 B：对称全实体键帽 + 右列高频 `！`/`、` + 蓝色回车）
 * - 其余 7 套：`letter`、`pinyin_9key`、`wubi_qwerty`、`stroke_9key`、`bopomofo_kbd`、`english`、`number`
 */
object BuiltinKeyboardSpecs {

    /** 1. 客语 · 十二键（对称美学重构版：保留 4×3 客语核心 12 键，14-18×4-14 黄金对称外框） */
    val hakka12Key: KeyboardSpec by lazy {
        keyboard(id = "hakka_12key", name = "客语 · 十二键", type = KeyboardLayoutResolver.TYPE_12KEY) {
            horizontalGap = 5
            verticalGap = 8
            syllableSidebar = SyllableSidebarSpec(enabled = true, startRow = 0, endRow = 2)
            row {
                func("，", long = "-", weight = 14f)
                atoms("nz", "nz", long = "@", weight = 18f)
                atoms("qt", "q,t", long = "`", weight = 18f)
                atoms("abc", "a,b,c", long = "Keyboard_edit", weight = 18f)
                atoms("def", "d,e,f", long = "~", weight = 18f)
                func("BackSpace", weight = 14f)
            }
            row {
                func("。", long = "#", weight = 14f)
                atoms("ng", "ng", long = "'", weight = 18f)
                atoms("ghi", "g,h,i", long = "=", weight = 18f)
                atoms("kl", "k,l", long = "_", weight = 18f)
                atoms("mno", "m,n,o", long = "*", weight = 18f)
                func("！", long = "/", weight = 14f)
            }
            row {
                func("？", long = "：", weight = 14f)
                atoms("th", "th", long = "copy", weight = 18f)
                atoms("ps", "p,s", long = "paste", weight = 18f)
                atoms("vur", "v,u,r", long = "cut", weight = 18f)
                atoms("zj", "z,j", long = "[]{Left}", weight = 18f)
                func("、", long = "Escape", weight = 14f)
            }
            row {
                func("Keyboard_bqrw", long = "Menu", weight = 14f)
                func("Keyboard_number", weight = 16f)
                space(weight = 36f)
                func("Keyboard_en", composing = "delimiter", long = "IME_switch", weight = 16f)
                accent("Return", weight = 18f)
            }
        }
    }

    /** 2. 26 键 · 标准拼音（保持原 6 键底行布局） */
    val qwertyPinyin: KeyboardSpec by lazy {
        buildQwertySpec(
            id = "letter",
            name = "26键·标准拼音",
            type = KeyboardLayoutResolver.TYPE_QWERTY,
            asciiMode = 0,
            langSwitchClick = "Keyboard_en",
        )
    }

    /** 3. 9 键 · 标准拼音 */
    val pinyin9Key: KeyboardSpec by lazy {
        keyboard(id = "pinyin_9key", name = "9键·标准拼音", type = KeyboardLayoutResolver.TYPE_9KEY) {
            horizontalGap = 5
            verticalGap = 7
            syllableSidebar = SyllableSidebarSpec(enabled = true, startRow = 0, endRow = 2)
            row {
                func("，", long = "-", weight = 15f)
                key("t9_1", composing = "delimiter", long = "1", weight = 23f)
                key("t9_2", long = "2", weight = 23f)
                key("t9_3", long = "3", weight = 23f)
                func("BackSpace", weight = 16f)
            }
            row {
                func("。", long = "#", weight = 15f)
                key("t9_4", long = "4", weight = 23f)
                key("t9_5", long = "Keyboard_edit", weight = 23f)
                key("t9_6", long = "6", weight = 23f)
                func("Escape", weight = 16f)
            }
            row {
                func("？", long = "！", weight = 15f)
                key("t9_7", long = "7", weight = 23f)
                key("t9_8", long = "8", weight = 23f)
                key("t9_9", long = "9", weight = 23f)
                func("、", weight = 16f)
            }
            row {
                func("Keyboard_symbols", long = "Menu", weight = 15f)
                func("Keyboard_number", weight = 17f)
                space(weight = 35f)
                func("Keyboard_en", long = "IME_switch", weight = 17f)
                accent("Return", weight = 16f)
            }
        }
    }

    /** 4. 五笔 · 26 键 */
    val wubiQwerty: KeyboardSpec by lazy {
        buildQwertySpec(
            id = "wubi_qwerty",
            name = "五笔·26键",
            type = KeyboardLayoutResolver.TYPE_WUBI,
            asciiMode = 0,
            langSwitchClick = "Keyboard_en",
        )
    }

    /** 5. 笔画 · 五笔划 */
    val stroke9Key: KeyboardSpec by lazy {
        keyboard(id = "stroke_9key", name = "笔画·五笔划", type = KeyboardLayoutResolver.TYPE_STROKE) {
            horizontalGap = 5
            verticalGap = 7
            row {
                func("，", long = "-", weight = 15f)
                key("stroke_h", long = "1", weight = 23f)
                key("stroke_s", long = "2", weight = 23f)
                key("stroke_p", long = "3", weight = 23f)
                func("BackSpace", weight = 16f)
            }
            row {
                func("。", long = "#", weight = 15f)
                key("stroke_n", long = "4", weight = 23f)
                key("stroke_z", long = "5", weight = 23f)
                key("stroke_wild", long = "Keyboard_edit", weight = 23f)
                func("Escape", weight = 16f)
            }
            row {
                func("？", long = "！", weight = 15f)
                key("delimiter", weight = 23f)
                key("：", weight = 23f)
                key("！", weight = 23f)
                func("、", weight = 16f)
            }
            row {
                func("Keyboard_symbols", long = "Menu", weight = 15f)
                func("Keyboard_number", weight = 17f)
                space(weight = 35f)
                func("Keyboard_en", long = "IME_switch", weight = 17f)
                accent("Return", weight = 16f)
            }
        }
    }

    /** 6. 注音 · 大千键位 */
    val bopomofoKbd: KeyboardSpec by lazy {
        keyboard(id = "bopomofo_kbd", name = "注音·大千键位", type = KeyboardLayoutResolver.TYPE_BOPOMOFO) {
            horizontalGap = 3
            verticalGap = 6
            row {
                key("bopo_1"); key("bopo_2"); func("bopo_3"); func("bopo_4"); key("bopo_5")
                func("bopo_6"); func("bopo_7"); key("bopo_8"); key("bopo_9"); key("bopo_0"); key("bopo_minus")
            }
            row {
                key("bopo_q"); key("bopo_w"); key("bopo_e"); key("bopo_r"); key("bopo_t")
                key("bopo_y"); key("bopo_u"); key("bopo_i"); key("bopo_o"); key("bopo_p")
            }
            row {
                key("bopo_a"); key("bopo_s"); key("bopo_d"); key("bopo_f"); key("bopo_g")
                key("bopo_h"); key("bopo_j"); key("bopo_k"); key("bopo_l"); key("bopo_semi")
            }
            row {
                key("bopo_z", weight = 8.8f); key("bopo_x", weight = 8.8f); key("bopo_c", weight = 8.8f)
                key("bopo_v", weight = 8.8f); key("bopo_b", weight = 8.8f); key("bopo_n", weight = 8.8f)
                key("bopo_m", weight = 8.8f); key("bopo_comma", weight = 8.8f)
                key("bopo_period", weight = 8.8f); key("bopo_slash", weight = 8.8f)
                func("BackSpace", weight = 12f)
            }
            row {
                func("Keyboard_number", long = "Keyboard_symbols", weight = 14f)
                key("，", long = "Keyboard_edit", weight = 11f)
                space(weight = 34f)
                key("。", long = "？", weight = 11f)
                func("Keyboard_en", long = "Menu", weight = 14f)
                accent("Return", weight = 16f)
            }
        }
    }

    /** 7. 英文 26 键（工具键盘） */
    val english: KeyboardSpec by lazy {
        buildQwertySpec(
            id = "english",
            name = "英文26键",
            type = KeyboardLayoutResolver.TYPE_ENGLISH,
            asciiMode = 1,
            langSwitchClick = "Keyboard_cn",
        )
    }

    /** 8. 数字键盘（工具键盘） */
    val number: KeyboardSpec by lazy {
        keyboard(id = "number", name = "数字", type = KeyboardLayoutResolver.TYPE_NUMBER) {
            asciiMode = 1
            horizontalGap = 5
            verticalGap = 7
            row {
                func("{}{Left}", long = "【】{Left}")
                func("+")
                key("num_1")
                key("num_2")
                key("num_3")
                func("BackSpace")
            }
            row {
                func("_", long = "[]{Left}")
                func("-", long = "%")
                key("num_4")
                key("num_5")
                key("num_6")
                func("=", long = "≠")
            }
            row {
                func("(){Left}{Keyboard_default}", long = "@")
                func("*", long = "±")
                key("num_7", long = "select_all")
                key("num_8", long = "copy")
                key("num_9", long = "paste")
                func("space")
            }
            row {
                func("#", long = ":")
                func("Keyboard_default")
                key(".")
                key("num_0", long = "cut")
                key("/", long = "\\")
                accent("Return")
            }
        }
    }

    private fun buildQwertySpec(
        id: String,
        name: String,
        type: String,
        asciiMode: Int,
        langSwitchClick: String,
    ): KeyboardSpec = keyboard(id = id, name = name, type = type) {
        this.asciiMode = asciiMode
        if (asciiMode != 0) asciiKeyboard = null
        horizontalGap = 4
        verticalGap = 7
        row {
            key("q", long = "`"); key("w", long = "@"); key("e", long = "#")
            key("r", long = "$"); key("t", long = "%"); key("y", long = "^")
            key("u", long = "&"); key("i", long = "*"); key("o", long = "(){Left}")
            key("p", long = "|")
        }
        row {
            spacer(0.5f)
            key("a", long = "!"); key("s", long = "~"); key("d", long = "-")
            key("f", long = "_"); key("g", long = "\\"); key("h", long = "[]{Left}")
            key("j", long = "{}{Left}"); key("k", long = ":"); key("l", long = ";")
            spacer(0.5f)
        }
        row {
            func("Shift_L", weight = 13f, sendBindings = false)
            key("z", long = "?", weight = 10f); key("x", long = "cut", weight = 10f)
            key("c", long = "copy", weight = 10f); key("v", long = "paste", weight = 10f)
            key("b", long = "/", weight = 10f); key("n", long = "\"", weight = 10f)
            key("m", long = "'", weight = 10f)
            func("BackSpace", weight = 17f)
        }
        row {
            func("Keyboard_number", long = "Keyboard_symbols", weight = 14f)
            key(",", long = "Keyboard_edit", weight = 10f)
            space(weight = 35f)
            key(".", long = ">", weight = 10f)
            func(langSwitchClick, long = "Menu", weight = 14f)
            accent("Return", weight = 17f)
        }
    }

    @JvmStatic
    fun byId(canonicalId: String): KeyboardSpec = when (canonicalId) {
        "hakka_12key" -> hakka12Key
        "letter" -> qwertyPinyin
        "pinyin_9key" -> pinyin9Key
        "wubi_qwerty" -> wubiQwerty
        "stroke_9key" -> stroke9Key
        "bopomofo_kbd" -> bopomofoKbd
        "english" -> english
        "number" -> number
        else -> qwertyPinyin
    }
}
