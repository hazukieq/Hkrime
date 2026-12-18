/*
 * Copyright (C) 2015-present, osfans
 * waxaca@163.com https://github.com/osfans
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program.  If not, see <http://www.gnu.org/licenses/>.
 */

package com.hazukieq.hkrime.ime.keyboard

import android.view.KeyEvent
import com.hazukieq.hkrime.core.Hkrime
import com.hazukieq.hkrime.data.Config
import com.hazukieq.hkrime.data.KeyboardLayoutResolver
import com.hazukieq.hkrime.ime.core.Trime
import com.hazukieq.hkrime.ime.enums.Keycode
import com.hazukieq.hkrime.util.ConfigGetter.getBoolean
import com.hazukieq.hkrime.util.ConfigGetter.getString
import java.util.Locale
import java.util.regex.Pattern
import timber.log.Timber

/** [Key] 的各種事件（單擊、長按、滑動等） */
class Event(
    private val mKeyboard: Keyboard?,
    s: String,
) {
    var code: Int = 0
        private set
    var mask: Int = 0
        private set
    private var rawText: String? = null
    private var rawLabel: String? = null
    private var rawPreview: String? = null
    private var states: List<*>? = null
    var command: String = ""
        private set
    var option: String = ""
        private set
    var select: String = ""
        private set
    private var keyboard1: String = ""
    private var keyboard2: String = ""
    private var toggleLabel1: String = ""
    private var toggleLabel2: String = ""
    private var rawToggle: String = ""
    var commit: String = ""
        private set
    private var atomList: List<String>? = null

    var shiftLock: String = ""
        private set
    var isFunctional: Boolean = false
        private set
    var isRepeatable: Boolean = false
        private set
    var isSticky: Boolean = false
        private set

    constructor(s: String) : this(null, s)

    init {
        initFromSpec(s)
    }

    private fun initFromSpec(input: String) {
        var s = input
        if (sendPattern.matcher(s).matches()) {
            rawLabel = s.substring(1, s.length - 1)
            val sends = Keycode.parseSend(rawLabel!!)
            code = sends[0]
            mask = sends[1]
            if (code > 0 || mask > 0) return
            if (parseAction(rawLabel!!)) return
            s = rawLabel!!
            rawLabel = null
        }

        val presetKeys = Key.presetKeys
        if (presetKeys != null && presetKeys.containsKey(s)) {
            // todo 把 presetKeys 缓存为 presetKeyEvents，减少重新载入
            @Suppress("UNCHECKED_CAST")
            val presetKey = presetKeys[s] as? Map<String, Any?> ?: emptyMap()
            command = presetKey.getString("command", "")
            option = presetKey.getString("option", "")
            select = presetKey.getString("select", "")
            keyboard1 = presetKey.getString("keyboard1", "").trim()
            keyboard2 = presetKey.getString("keyboard2", "").trim()
            rawToggle = presetKey.getString("toggle", "")
            rawLabel = presetKey.getString("label", "")
            rawPreview = presetKey.getString("preview", "")
            shiftLock = presetKey.getString("shift_lock", "")
            commit = presetKey.getString("commit", "")
            var send = presetKey.getString("send", "")
            if (isKeyboardToggle) {
                if (send.isEmpty()) send = "Eisu_toggle"
                var rawL1 = presetKey.getString("label1", "")
                var rawL2 = presetKey.getString("label2", "")
                val rawLabels = if (presetKey.containsKey("labels")) presetKey["labels"] else presetKey["states"]
                if ((rawL1.isEmpty() || rawL2.isEmpty()) && rawLabels is List<*>) {
                    if (rawL1.isEmpty() && rawLabels.isNotEmpty() && rawLabels[0] != null) {
                        rawL1 = rawLabels[0].toString()
                    }
                    if (rawL2.isEmpty() && rawLabels.size >= 2 && rawLabels[1] != null) {
                        rawL2 = rawLabels[1].toString()
                    }
                }
                toggleLabel1 = KeyboardLayoutResolver.clampToggleLabel(
                    rawL1.ifEmpty { keyboard1 },
                )
                toggleLabel2 = KeyboardLayoutResolver.clampToggleLabel(
                    rawL2.ifEmpty { keyboard2 },
                )
            }
            if (presetKey.containsKey("atoms")) {
                atomList = parseAtoms(presetKey["atoms"])
            }
            if (!atomList.isNullOrEmpty()) {
                code = 0
                mask = 0
                rawText = ""
            } else {
                if (send.isEmpty() && command.isNotEmpty()) {
                    send = "function" // command 默認發 function
                }
                val sends = Keycode.parseSend(send)
                code = sends[0]
                mask = sends[1]
                parseLabel()
                rawText = Config.getString(presetKey, "text")
                if (code < 0 && rawText.isNullOrEmpty()) rawText = s
            }
            if (presetKey.containsKey("states")) {
                states = presetKey["states"] as? List<*>
            }
            isSticky = presetKey.getBoolean("sticky", false)
            isRepeatable = presetKey.getBoolean("repeatable", false)
            isFunctional = presetKey.getBoolean("functional", true)
        } else {
            val clickCode = getClickCode(s)
            if (clickCode >= 0) {
                code = clickCode
                parseLabel()
            } else {
                code = 0
                rawText = s
                rawLabel = labelPattern.matcher(s).replaceAll("")
            }
        }
    }

    // 快速把字符串解析为 event, 暂时只处理了 comment 类型 不能完全正确处理 =
    private fun parseAction(s: String): Boolean {
        var result = false
        for (str in s.split(",")) {
            val set = str.split("=", limit = 2)
            if (set.size != 2) continue
            when (set[0]) {
                "commit" -> {
                    commit = set[1]
                    result = true
                }
                "label" -> {
                    rawLabel = set[1]
                    result = true
                }
                "text" -> {
                    rawText = set[1]
                    result = true
                }
            }
        }
        Timber.d("<Event> text=%s, commit=%s, label=%s, s=%s", rawText, commit, rawLabel, s)
        return result
    }

    // TODO 进一步解耦，在 Event 中去除 mKeyboard
    private fun adjustCase(s: String?): String {
        if (s.isNullOrEmpty()) return ""
        return if (s.length == 1 && mKeyboard != null && mKeyboard.needUpCase()) {
            s.uppercase(Locale.getDefault())
        } else if (s.length == 1 && mKeyboard != null && !Hkrime.isAsciiMode() && mKeyboard.isLabelUppercase) {
            s.uppercase(Locale.getDefault())
        } else {
            s
        }
    }

    val isKeyboardToggle: Boolean
        get() = !keyboard1.isNullOrEmpty() && !keyboard2.isNullOrEmpty()

    /** 雙態切換鍵：根據當前鍵盤名決定下一次切換目標（僅在 keyboard1 與 keyboard2 之間來回切換）。 */
    fun resolveToggleTarget(currentKeyboardName: String?, defaultKeyboardName: String?): String {
        if (!isKeyboardToggle) return select.orEmpty()
        val cur = normalizeToggleId(currentKeyboardName, defaultKeyboardName)
        val k1 = normalizeToggleId(keyboard1, defaultKeyboardName)
        val k2 = normalizeToggleId(keyboard2, defaultKeyboardName)
        return when {
            cur.isNotEmpty() && cur == k1 -> keyboard2.orEmpty()
            cur.isNotEmpty() && cur == k2 -> keyboard1.orEmpty()
            else -> keyboard1.orEmpty()
        }
    }

    /** 雙態切換鍵：切換完鍵盤布局後自動顯示「另一個鍵盤」對應的 label（最多 4 字）。 */
    fun resolveToggleLabel(currentKeyboardName: String?, defaultKeyboardName: String?): String {
        if (!isKeyboardToggle) return rawLabel.orEmpty()
        val cur = normalizeToggleId(currentKeyboardName, defaultKeyboardName)
        val k1 = normalizeToggleId(keyboard1, defaultKeyboardName)
        val k2 = normalizeToggleId(keyboard2, defaultKeyboardName)
        return when {
            cur.isNotEmpty() && cur == k1 -> toggleLabel2.orEmpty()
            cur.isNotEmpty() && cur == k2 -> toggleLabel1.orEmpty()
            else -> toggleLabel1.orEmpty()
        }
    }

    val label: String
        get() {
            if (isKeyboardToggle) {
                val trime = Trime.getServiceOrNull()
                val switcher = trime?.keyboardSwitcher
                if (switcher != null && switcher.keyboardNames.isNotEmpty()) {
                    val cur = switcher.getCurrentKeyboardName()
                    val def = switcher.keyboardNames[0]
                    return resolveToggleLabel(cur, def)
                }
                return toggleLabel2.orEmpty()
            }
            val t = rawToggle
            if (!t.isNullOrEmpty()) {
                val st = states
                val idx = if (Hkrime.getOption(t)) 1 else 0
                if (st != null && idx < st.size) {
                    return st[idx]?.toString().orEmpty()
                }
            }
            return adjustCase(rawLabel)
        }

    val text: String
        get() {
            val s = when {
                !rawText.isNullOrEmpty() -> rawText
                mKeyboard != null &&
                    mKeyboard.needUpCase() &&
                    mask == 0 &&
                    code in KeyEvent.KEYCODE_A..KeyEvent.KEYCODE_Z -> rawLabel
                else -> ""
            }
            return adjustCase(s)
        }

    val previewText: String
        get() = if (!rawPreview.isNullOrEmpty()) rawPreview!! else label

    val toggle: String
        get() = rawToggle.ifEmpty { "ascii_mode" }

    fun hasAtoms(): Boolean = !atomList.isNullOrEmpty()

    val atoms: Array<String>
        get() = atomList?.toTypedArray() ?: emptyArray()

    private fun parseLabel() {
        if (!rawLabel.isNullOrEmpty()) return
        val c = code
        if (c == KeyEvent.KEYCODE_SPACE) {
            rawLabel = Hkrime.getSchemaName()
        } else if (c > 0) {
            rawLabel = getDisplayLabel(c)
        }
    }

    val isMeta: Boolean
        get() = code == KeyEvent.KEYCODE_META_LEFT || code == KeyEvent.KEYCODE_META_RIGHT

    val isAlt: Boolean
        get() = code == KeyEvent.KEYCODE_ALT_LEFT || code == KeyEvent.KEYCODE_ALT_RIGHT

    companion object {
        // {send|key}
        private val sendPattern: Pattern = Pattern.compile("\\{[^\\{\\}]+\\}")
        private val labelPattern: Pattern = Pattern.compile("\\{[^\\{\\}]+?\\}")

        private val symbolAliases: Map<String, Int> = mapOf(
            "#" to KeyEvent.KEYCODE_POUND,
            "'" to KeyEvent.KEYCODE_APOSTROPHE,
            "(" to KeyEvent.KEYCODE_NUMPAD_LEFT_PAREN,
            ")" to KeyEvent.KEYCODE_NUMPAD_RIGHT_PAREN,
            "*" to KeyEvent.KEYCODE_STAR,
            "+" to KeyEvent.KEYCODE_PLUS,
            "," to KeyEvent.KEYCODE_COMMA,
            "-" to KeyEvent.KEYCODE_MINUS,
            "." to KeyEvent.KEYCODE_PERIOD,
            "/" to KeyEvent.KEYCODE_SLASH,
            ";" to KeyEvent.KEYCODE_SEMICOLON,
            "=" to KeyEvent.KEYCODE_EQUALS,
            "@" to KeyEvent.KEYCODE_AT,
            "\\" to KeyEvent.KEYCODE_BACKSLASH,
            "[" to KeyEvent.KEYCODE_LEFT_BRACKET,
            "`" to KeyEvent.KEYCODE_GRAVE,
            "]" to KeyEvent.KEYCODE_RIGHT_BRACKET,
        )

        /** 從主題按鍵條目的內聯 `atoms` 屬性直接構建多鍵 Token-Set 事件。 */
        @JvmStatic
        fun fromAtoms(
            keyboard: Keyboard?,
            rawAtoms: Any,
            label: String?,
            preview: String?,
            functional: Boolean,
        ): Event {
            val e = Event(keyboard, "")
            val parsed = parseAtoms(rawAtoms)
            if (!parsed.isNullOrEmpty()) {
                e.atomList = parsed
                e.code = 0
                e.mask = 0
                e.rawText = ""
            }
            if (!label.isNullOrEmpty()) e.rawLabel = label
            if (!preview.isNullOrEmpty()) e.rawPreview = preview
            e.isFunctional = functional
            return e
        }

        private fun normalizeToggleId(raw: String?, defaultKeyboardName: String?): String {
            if (raw.isNullOrEmpty()) return ""
            if (raw == ".default") {
                return if (defaultKeyboardName.isNullOrEmpty()) {
                    ""
                } else {
                    BuiltinKeyboards.canonicalName(defaultKeyboardName)
                }
            }
            return BuiltinKeyboards.canonicalName(raw)
        }

        private fun parseAtoms(raw: Any?): List<String>? {
            if (raw == null) return null
            val out = ArrayList<String>()
            if (raw is List<*>) {
                for (item in raw) {
                    val t = item?.toString()?.trim().orEmpty()
                    if (t.isNotEmpty() && !out.contains(t)) out.add(t)
                }
            } else {
                val s = raw.toString().trim()
                if (s.isNotEmpty()) {
                    for (part in s.split(Regex("[,\\s]+"))) {
                        val t = part.trim()
                        if (t.isNotEmpty() && !out.contains(t)) out.add(t)
                    }
                }
            }
            return if (out.isEmpty()) null else out.toList()
        }

        @JvmStatic
        fun getDisplayLabel(keyCode: Int): String {
            return when {
                Keycode.isStdKey(keyCode) -> { // 字母數字
                    if (Key.kcm.isPrintingKey(keyCode)) {
                        var c = Key.kcm.getDisplayLabel(keyCode)
                        if (c.isUpperCase()) c = c.lowercaseChar()
                        c.toString()
                    } else {
                        Keycode.keyNameOf(keyCode)
                    }
                }
                Keycode.hasSymbolLabel(keyCode) -> { // 可見符號
                    Keycode.getSymbolLabell(Keycode.valueOf(keyCode))
                }
                else -> ""
            }
        }

        @JvmStatic
        fun getClickCode(s: String?): Int {
            return when {
                s.isNullOrEmpty() -> 0 // 空鍵
                Keycode.fromString(s) != Keycode.VoidSymbol -> Keycode.keyCodeOf(s) // 字母數字
                symbolAliases.containsKey(s) -> symbolAliases[s] ?: -1
                else -> -1
            }
        }

        @JvmStatic
        fun hasModifier(mask: Int, modifier: Int): Boolean = (mask and modifier) > 0

        // KeyboardEvent 从软键盘的按键 keycode（可能含有 mask）和 mask，分离出 rimekeycode 和 mask 构成的数组
        @JvmStatic
        fun getRimeEvent(code: Int, mask: Int): IntArray {
            val i = HkrimeKeycode.get().getRimeCode(code)
            var m = 0
            if (hasModifier(mask, KeyEvent.META_SHIFT_ON)) m = m or Hkrime.META_SHIFT_ON
            if (hasModifier(mask, KeyEvent.META_CTRL_ON)) m = m or Hkrime.META_CTRL_ON
            if (hasModifier(mask, KeyEvent.META_ALT_ON)) m = m or Hkrime.META_ALT_ON
            if (hasModifier(mask, KeyEvent.META_SYM_ON)) m = m or Hkrime.META_SYM_ON
            if (hasModifier(mask, KeyEvent.META_META_ON)) m = m or Hkrime.META_META_ON
            if (mask == Hkrime.META_RELEASE_ON) m = m or Hkrime.META_RELEASE_ON
            if (i != 0xffffff) {
                Timber.d(
                    "<Event> getRimeEvent()\tcode=%d, mask=%d, name=%s\toutput key=%d, meta=%d",
                    code,
                    mask,
                    Keycode.keyNameOf(code),
                    i,
                    m,
                )
            }
            return intArrayOf(i, m)
        }
    }
}
