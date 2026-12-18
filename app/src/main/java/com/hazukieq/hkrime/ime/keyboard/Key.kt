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

import android.view.KeyCharacterMap
import android.view.KeyEvent
import com.hazukieq.hkrime.core.Hkrime
import com.hazukieq.hkrime.ime.enums.KeyEventType
import com.hazukieq.hkrime.ui.keyboard.KeyRole
import com.hazukieq.hkrime.ui.keyboard.KeySpec
import kotlin.math.roundToInt
import timber.log.Timber

/** [Keyboard] 中的各個按鍵，包含單擊、長按、滑動等多種 [Event] */
class Key(private val mKeyboard: Keyboard) {

    @JvmField
    val events: Array<Event?> = arrayOfNulls(EVENT_NUM)

    var edgeFlags: Int = 0
    private var sendBindings: Boolean = true
    var width: Int = 0
    var height: Int = 0
    var gap: Int = 0
    var row: Int = 0
    var column: Int = 0
    private var rawLabel: String = ""
    var hint: String? = null
        private set
    var role: KeyRole = KeyRole.PRIMARY
        private set
    var key_text_size: Int? = null
        private set
    var symbol_text_size: Int? = null
        private set
    var round_corner: Float? = null
        private set
    private var key_press_offset_x: Int = 0
    private var key_press_offset_y: Int = 0
    var x: Int = 0
    var y: Int = 0
    var isPressed: Boolean = false
        private set
    var isOn: Boolean = false
    private var labelSymbol: String = ""

    /**
     * 直接由強類型 DSL [KeySpec] 構造按鍵（零 Map / ConfigGetter / Drawable 開銷）。
     * 僅真正聲明 `composing` 覆蓋的按鍵才會加入 composingKeys，避免每次擊鍵觸發整盤重繪。
     */
    constructor(parent: Keyboard, spec: KeySpec, density: Float) : this(parent) {
        var hasComposingKey = false
        val composingStr = spec.composing
        if (!composingStr.isNullOrEmpty()) {
            events[KeyEventType.COMPOSING.ordinal] = Event(mKeyboard, composingStr)
            hasComposingKey = true
        }
        val clickStr = spec.click
        events[KeyEventType.CLICK.ordinal] = when {
            !clickStr.isNullOrEmpty() -> Event(mKeyboard, clickStr)
            spec.atoms.isNotEmpty() -> Event.fromAtoms(
                mKeyboard,
                spec.atoms,
                spec.label.orEmpty(),
                "",
                false,
            )
            else -> Event(mKeyboard, "")
        }
        val longStr = spec.longClick
        if (!longStr.isNullOrEmpty()) {
            events[KeyEventType.LONG_CLICK.ordinal] = Event(mKeyboard, longStr)
        }
        if (hasComposingKey) {
            mKeyboard.composingKeys.add(this)
        }

        rawLabel = spec.label.orEmpty()
        labelSymbol = ""
        hint = spec.hint.orEmpty()
        sendBindings = spec.sendBindings && hasComposingKey

        mKeyboard.setModiferKey(code, this)
        val ts = spec.textSize
        key_text_size = if (ts != null && ts > 0) (ts * density).roundToInt() else 0
        symbol_text_size = 0
        round_corner = 0f
        role = if (code == KeyEvent.KEYCODE_ENTER && spec.role == KeyRole.PRIMARY) {
            KeyRole.ACCENT
        } else {
            spec.role
        }
    }

    val key_text_offset_x: Int
        get() = key_offset_x

    val key_text_offset_y: Int
        get() = key_offset_y

    val key_symbol_offset_x: Int
        get() = key_offset_x

    val key_symbol_offset_y: Int
        get() = key_offset_y

    val key_hint_offset_x: Int
        get() = key_offset_x

    val key_hint_offset_y: Int
        get() = key_offset_y

    fun setKey_press_offset_x(keyPressOffsetX: Int) {
        this.key_press_offset_x = keyPressOffsetX
    }

    fun setKey_press_offset_y(keyPressOffsetY: Int) {
        this.key_press_offset_y = keyPressOffsetY
    }

    val key_offset_x: Int
        get() = if (isPressed) key_press_offset_x else 0

    val key_offset_y: Int
        get() = if (isPressed) key_press_offset_y else 0

    /**
     * Informs the key that it has been pressed, in case it needs to change its appearance or state.
     *
     * @see onReleased
     */
    fun onPressed() {
        isPressed = !isPressed
    }

    /**
     * Changes the pressed state of the key. If it is a sticky key, it will also change the toggled
     * state of the key if the finger was release inside.
     *
     * @param inside whether the finger was released inside the key
     * @see onPressed
     */
    fun onReleased(inside: Boolean) {
        isPressed = !isPressed
        if (click?.isSticky == true) isOn = !isOn
    }

    /**
     * Detects if a point falls inside this key.
     */
    fun isInside(x: Int, y: Int): Boolean {
        val leftEdge = (edgeFlags and Keyboard.EDGE_LEFT) > 0
        val rightEdge = (edgeFlags and Keyboard.EDGE_RIGHT) > 0
        val topEdge = (edgeFlags and Keyboard.EDGE_TOP) > 0
        val bottomEdge = (edgeFlags and Keyboard.EDGE_BOTTOM) > 0
        return (x >= this.x || (leftEdge && x <= this.x + this.width)) &&
            (x < this.x + this.width || (rightEdge && x >= this.x)) &&
            (y >= this.y || (topEdge && y <= this.y + this.height)) &&
            (y < this.y + this.height || (bottomEdge && y >= this.y))
    }

    /**
     * Returns the square of the distance between the center of the key and the given point.
     */
    fun squaredDistanceFrom(x: Int, y: Int): Int {
        val xDist = this.x + width / 2 - x
        val yDist = this.y + height / 2 - y
        return xDist * xDist + yDist * yDist
    }

    // Trime 把 function 键消费掉了，因此键盘只处理 function 键以外的修饰键
    val isTrimeModifierKey: Boolean
        get() = isTrimeModifierKey(code)

    fun printModifierKeyState(invalidKey: String) {
        if (isTrimeModifierKey) {
            Timber.d(
                "\t<TrimeInput>\tkeyState() key=%s, isShifted=%s, on=%s, invalidKey=%s",
                label,
                mKeyboard.hasModifier(modifierKeyOnMask),
                isOn,
                invalidKey,
            )
        }
    }

    fun printModifierKeyState() {
        if (isTrimeModifierKey) {
            Timber.d(
                "\t<TrimeInput>\tkeyState() key=%s, isShifted=%s, on=%s",
                label,
                mKeyboard.hasModifier(modifierKeyOnMask),
                isOn,
            )
        }
    }

    val modifierKeyOnMask: Int
        get() = getModifierKeyOnMask(code)

    fun getModifierKeyOnMask(keycode: Int): Int = when (keycode) {
        KeyEvent.KEYCODE_SHIFT_LEFT, KeyEvent.KEYCODE_SHIFT_RIGHT -> KeyEvent.META_SHIFT_ON
        KeyEvent.KEYCODE_CTRL_LEFT, KeyEvent.KEYCODE_CTRL_RIGHT -> KeyEvent.META_CTRL_ON
        KeyEvent.KEYCODE_META_LEFT, KeyEvent.KEYCODE_META_RIGHT -> KeyEvent.META_META_ON
        KeyEvent.KEYCODE_ALT_LEFT, KeyEvent.KEYCODE_ALT_RIGHT -> KeyEvent.META_ALT_ON
        KeyEvent.KEYCODE_SYM -> KeyEvent.META_SYM_ON
        else -> 0
    }

    val isShift: Boolean
        get() = code == KeyEvent.KEYCODE_SHIFT_LEFT || code == KeyEvent.KEYCODE_SHIFT_RIGHT

    val isCtrl: Boolean
        get() = code == KeyEvent.KEYCODE_CTRL_LEFT || code == KeyEvent.KEYCODE_CTRL_RIGHT

    val isMeta: Boolean
        get() = code == KeyEvent.KEYCODE_META_LEFT || code == KeyEvent.KEYCODE_META_RIGHT

    val isAlt: Boolean
        get() = code == KeyEvent.KEYCODE_ALT_LEFT || code == KeyEvent.KEYCODE_ALT_RIGHT

    // shift 键在点击时是否触发锁定
    val isShiftLock: Boolean
        get() {
            return when (click?.shiftLock) {
                "long" -> false
                "click" -> true
                else -> !Hkrime.isAsciiMode()
            }
        }

    /**
     * @param type 同文按键模式（点击/长按/滑动）
     */
    fun sendBindings(type: Int): Boolean {
        val e = if (type != KeyEventType.CLICK.ordinal && type in 0 until EVENT_NUM) events[type] else null
        if (e != null) return true
        if (events[KeyEventType.ASCII.ordinal] != null && Hkrime.isAsciiMode()) return false
        if (sendBindings) {
            if (events[KeyEventType.PAGING.ordinal] != null && Hkrime.isPaging()) return true
            if (events[KeyEventType.HAS_MENU.ordinal] != null && Hkrime.hasMenu()) return true
            if (events[KeyEventType.COMPOSING.ordinal] != null && Hkrime.isComposing()) return true
        }
        return false
    }

    private fun resolveEvent(): Event? {
        if (events[KeyEventType.ASCII.ordinal] != null && Hkrime.isAsciiMode()) {
            return events[KeyEventType.ASCII.ordinal]
        }
        if (events[KeyEventType.PAGING.ordinal] != null && Hkrime.isPaging()) {
            return events[KeyEventType.PAGING.ordinal]
        }
        if (events[KeyEventType.HAS_MENU.ordinal] != null && Hkrime.hasMenu()) {
            return events[KeyEventType.HAS_MENU.ordinal]
        }
        if (events[KeyEventType.COMPOSING.ordinal] != null && Hkrime.isComposing()) {
            return events[KeyEventType.COMPOSING.ordinal]
        }
        return click
    }

    val click: Event?
        get() = events[KeyEventType.CLICK.ordinal]

    val longClick: Event?
        get() = events[KeyEventType.LONG_CLICK.ordinal]

    fun hasEvent(i: Int): Boolean = i in events.indices && events[i] != null

    fun getEvent(i: Int): Event? {
        val e = if (i != KeyEventType.CLICK.ordinal && i in 0 until EVENT_NUM) events[i] else null
        if (e != null) return e
        if (events[KeyEventType.ASCII.ordinal] != null && Hkrime.isAsciiMode()) {
            return events[KeyEventType.ASCII.ordinal]
        }
        if (sendBindings) {
            if (events[KeyEventType.PAGING.ordinal] != null && Hkrime.isPaging()) {
                return events[KeyEventType.PAGING.ordinal]
            }
            if (events[KeyEventType.HAS_MENU.ordinal] != null && Hkrime.hasMenu()) {
                return events[KeyEventType.HAS_MENU.ordinal]
            }
            if (events[KeyEventType.COMPOSING.ordinal] != null && Hkrime.isComposing()) {
                return events[KeyEventType.COMPOSING.ordinal]
            }
        }
        return click
    }

    val code: Int
        get() = click?.code ?: 0

    fun getCode(type: Int): Int = getEvent(type)?.code ?: 0

    val label: String
        get() {
            val event = resolveEvent()
            if (rawLabel.isNotEmpty() &&
                event === click &&
                events[KeyEventType.ASCII.ordinal] == null &&
                !Hkrime.isAsciiMode()
            ) {
                return rawLabel // 中文狀態顯示標籤
            }
            return event?.label.orEmpty()
        }

    fun getPreviewText(type: Int): String {
        val event = if (type == KeyEventType.CLICK.ordinal) resolveEvent() else getEvent(type)
        return event?.previewText.orEmpty()
    }

    val symbolLabel: String
        get() {
            if (labelSymbol.isEmpty()) {
                val lc = longClick
                if (lc != null) return lc.label
            }
            return labelSymbol
        }

    companion object {
        @JvmField
        var presetKeys: Map<String, Map<String, String>>? = null

        private val EVENT_NUM: Int = KeyEventType.values().size

        @JvmStatic
        val kcm: KeyCharacterMap = KeyCharacterMap.load(KeyCharacterMap.VIRTUAL_KEYBOARD)

        @JvmStatic
        fun getPresetKeys(): Map<String, Map<String, String>>? = presetKeys

        @JvmStatic
        fun isTrimeModifierKey(keycode: Int): Boolean {
            if (keycode == KeyEvent.KEYCODE_FUNCTION) return false
            return KeyEvent.isModifierKey(keycode)
        }
    }
}
