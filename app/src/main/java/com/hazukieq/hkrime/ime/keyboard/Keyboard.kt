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

import android.content.Context
import android.content.res.Configuration
import android.graphics.Rect
import android.graphics.drawable.Drawable
import android.view.KeyEvent
import com.hazukieq.hkrime.data.Config
import com.hazukieq.hkrime.ui.keyboard.KeyRole
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import timber.log.Timber

/** 鍵盤模型，由內置強類型 DSL 單遍直排構建，包含多個 [Key] 按鍵。 */
open class Keyboard(context: Context) {

    /** 按鍵默認水平間距 */
    protected var horizontalGap: Int
    /** 默認鍵寬 */
    private var defaultWidth: Int
    /** 默認鍵高 */
    private var defaultHeight: Int
    /** 默認行距 */
    protected var verticalGap: Int
    /** 默認按鍵圓角半徑 */
    var roundCorner: Float
        private set
    /** 鍵盤背景 */
    var background: Drawable?
        private set

    /** 鍵盤的修飾鍵 */
    private var shiftKey: Key? = null
    private var ctrlKey: Key? = null
    private var altKey: Key? = null
    private var metaKey: Key? = null
    private var symKey: Key? = null

    /** Total height of the keyboard, including the padding and keys */
    var height: Int = 0
        private set

    /**
     * Total width of the keyboard, including left side gaps and keys, but not any gaps on the right
     * side.
     */
    var minWidth: Int = 0
        private set

    /** List of keys in this keyboard */
    val keys: MutableList<Key> = ArrayList()
    val composingKeys: MutableList<Key> = ArrayList()

    private var modifierState: Int = 0

    /** Width of the screen available to fit the keyboard */
    private var displayWidth: Int

    /** Keyboard mode, or zero, if none. */
    private var rawAsciiMode: Int = 0
    var isResetAsciiMode: Boolean = false
        private set

    // Variables for pre-computing nearest keys.
    private var labelTransform: String = "none"
    private var cellWidth: Int = 0
    private var cellHeight: Int = 0
    private var gridNeighbors: Array<IntArray>? = null
    private var proximityThreshold: Int

    var isLock: Boolean = false
        private set
    var asciiKeyboard: String = ""
        private set
    var isSyllableSidebarEnabled: Boolean = false
        private set
    private var syllableSidebarStartRow: Int = 0
    private var syllableSidebarEndRow: Int = 2

    /** 返回佈局構建期預先緩存好的左側固定列邊界（O(1)，零運行時掃描）。 */
    var leftSidebarRect: Rect? = null
        private set

    private var keyboardHeight: Int

    init {
        val land =
            context.resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        val config = Config.get(context)
        val dm = context.resources.displayMetrics
        val keyboardPadding = config.keyboardPadding
        displayWidth = dm.widthPixels - keyboardPadding[0] - keyboardPadding[1]

        horizontalGap = config.getPixel("horizontal_gap")
        verticalGap = config.getPixel("vertical_gap")
        defaultWidth = (displayWidth * config.getDouble("key_width") / 100).toInt()
        defaultHeight = config.getPixel("key_height")

        val threshold = (defaultWidth * SEARCH_DISTANCE).toInt()
        proximityThreshold = threshold * threshold
        roundCorner = config.getFloat("round_corner")
        background = config.getColorDrawable("keyboard_back_color")

        var kbHeight = config.getPixel("keyboard_height")
        if (land) {
            val keyBoardHeightLand = config.getPixel("keyboard_height_land")
            if (keyBoardHeightLand > 0) kbHeight = keyBoardHeightLand
        }
        keyboardHeight = kbHeight
    }

    /** 直接由工程內置強類型 DSL [com.hazukieq.hkrime.ui.keyboard.KeyboardSpec] 單遍直排鍵盤，零 Map 轉換與假 spacer 按鍵。 */
    constructor(context: Context, name: String) : this(context) {
        val config = Config.get(context)
        val spec = BuiltinKeyboards.specOf(name)
        val density = context.resources.displayMetrics.density

        labelTransform = "none"
        rawAsciiMode = spec.asciiMode
        asciiKeyboard = if (rawAsciiMode == 0 && spec.asciiKeyboard != null) spec.asciiKeyboard else ""
        isResetAsciiMode = spec.resetAsciiMode
        isLock = false

        val sidebar = spec.syllableSidebar
        isSyllableSidebarEnabled = sidebar != null && sidebar.enabled
        syllableSidebarStartRow = if (isSyllableSidebarEnabled) max(0, sidebar!!.startRow) else 0
        syllableSidebarEndRow =
            if (isSyllableSidebarEnabled) max(syllableSidebarStartRow, sidebar!!.endRow) else 0
        val sidebarWidthPct =
            if (isSyllableSidebarEnabled) max(10.0, min(24.0, sidebar!!.widthPercent.toDouble())) else 0.0

        val hGapDp = spec.horizontalGap?.toFloat() ?: config.getFloat("horizontal_gap", 3f)
        val vGapDp = spec.verticalGap?.toFloat() ?: config.getFloat("vertical_gap", 5f)
        horizontalGap = (hGapDp * density).roundToInt()
        verticalGap = (vGapDp * density).roundToInt()
        roundCorner = spec.roundCorner ?: config.getFloat("round_corner", 5f)

        val rows = spec.rows
        val rowCount = rows.size
        if (rowCount == 0) {
            minWidth = displayWidth
            height = if (keyboardHeight > 0) keyboardHeight else defaultHeight
            return
        }

        val baseRowHeight = (57f * density).roundToInt()
        val rowHeights = IntArray(rowCount)
        var rawSumHeight = 0
        for (r in 0 until rowCount) {
            val rh = max(1, (baseRowHeight * rows[r].heightWeight).roundToInt())
            rowHeights[r] = rh
            rawSumHeight += rh
        }

        if (keyboardHeight > 0 && rawSumHeight > 0) {
            val scale =
                keyboardHeight.toFloat() / (rawSumHeight + verticalGap * (rowCount + 1))
            verticalGap = ceil(verticalGap * scale).toInt()
            val autoHeight = max(rowCount, keyboardHeight - verticalGap * (rowCount + 1))
            val heightScale = autoHeight.toFloat() / rawSumHeight
            val absorbIdx = rowCount - 1
            var remaining = autoHeight
            for (r in 0 until rowCount) {
                if (r != absorbIdx) {
                    val h = max(1, (rowHeights[r] * heightScale).toInt())
                    rowHeights[r] = h
                    remaining -= h
                }
            }
            rowHeights[absorbIdx] = max(1, remaining)
        }

        val gap = horizontalGap
        var y = verticalGap
        minWidth = 0
        leftSidebarRect = null

        for (rowIdx in 0 until rowCount) {
            val rowSpec = rows[rowIdx]
            val rowKeys = rowSpec.keys
            val rowHeight = rowHeights[rowIdx]
            if (rowKeys.isEmpty()) {
                y += rowHeight + verticalGap
                continue
            }

            val reserveLeft =
                isSyllableSidebarEnabled && rowIdx in syllableSidebarStartRow..syllableSidebarEndRow
            val sidebarSlotPx =
                if (reserveLeft) (sidebarWidthPct * displayWidth / 100.0).roundToInt() else 0
            if (reserveLeft && sidebarSlotPx > gap) {
                // 遵循 Material Design 3 / Apple HIG 螢幕邊緣安全留白（6dp），避開手機殼凸邊與系統左側返回手勢死區
                val edgeInsetPx = (6f * density).roundToInt()
                val sLeft = max(gap / 2, edgeInsetPx)
                val sRight = max(sLeft + 1, sidebarSlotPx - gap / 2)
                val existing = leftSidebarRect
                if (existing == null) {
                    leftSidebarRect = Rect(sLeft, y, sRight, y + rowHeight)
                } else {
                    existing.union(sLeft, y, sRight, y + rowHeight)
                }
            }

            var totalWeight = 0.0
            for (ks in rowKeys) {
                totalWeight += max(0.01, ks.weight.toDouble())
            }
            val availPx = displayWidth - sidebarSlotPx
            var x = sidebarSlotPx + gap / 2
            var colIdx = 0
            var lastRowKey: Key? = null

            for (i in rowKeys.indices) {
                val ks = rowKeys[i]
                val slotPx = if (i == rowKeys.lastIndex) {
                    max(gap + 1, displayWidth - x + gap / 2)
                } else {
                    ((max(0.01, ks.weight.toDouble()) / totalWeight) * availPx).roundToInt()
                }
                val keyW = max(1, slotPx - gap)

                if (ks.role == KeyRole.SPACER) {
                    x += slotPx
                    continue
                }

                val key = Key(this, ks, density)
                key.x = x
                key.y = y
                key.width = if (i == rowKeys.lastIndex) max(1, displayWidth - x - gap / 2) else keyW
                key.height = rowHeight
                key.gap = gap
                key.row = rowIdx
                key.column = colIdx
                if (colIdx == 0 && !reserveLeft) key.edgeFlags = key.edgeFlags or EDGE_LEFT
                if (rowIdx == 0) key.edgeFlags = key.edgeFlags or EDGE_TOP
                if (rowIdx == rowCount - 1) key.edgeFlags = key.edgeFlags or EDGE_BOTTOM

                keys.add(key)
                lastRowKey = key
                colIdx++
                x += key.width + gap
                if (x > minWidth) {
                    minWidth = x
                }
            }
            if (lastRowKey != null) {
                lastRowKey.edgeFlags = lastRowKey.edgeFlags or EDGE_RIGHT
            }
            y += rowHeight + verticalGap
        }
        height = y
    }

    fun getmShiftKey(): Key? = shiftKey
    fun getmAltKey(): Key? = altKey
    fun getmMetaKey(): Key? = metaKey
    fun getmSymKey(): Key? = symKey
    fun getmCtrlKey(): Key? = ctrlKey

    fun setModiferKey(c: Int, key: Key?) {
        when (c) {
            KeyEvent.KEYCODE_SHIFT_LEFT, KeyEvent.KEYCODE_SHIFT_RIGHT -> shiftKey = key
            KeyEvent.KEYCODE_CTRL_LEFT, KeyEvent.KEYCODE_CTRL_RIGHT -> ctrlKey = key
            KeyEvent.KEYCODE_META_LEFT, KeyEvent.KEYCODE_META_RIGHT -> metaKey = key
            KeyEvent.KEYCODE_ALT_LEFT, KeyEvent.KEYCODE_ALT_RIGHT -> altKey = key
            KeyEvent.KEYCODE_SYM -> symKey = key
        }
    }

    fun hasModifier(modifierMask: Int): Boolean = (modifierState and modifierMask) != 0

    fun hasModifier(): Boolean = modifierState != 0

    val modifer: Int
        get() = modifierState

    private fun setModifier(mask: Int, value: Boolean): Boolean {
        val current = hasModifier(mask)
        if (current == value) return false
        printModifierKeyState("")
        modifierState = if (value) modifierState or mask else modifierState and mask.inv()
        printModifierKeyState("->")
        return true
    }

    fun printModifierKeyState(tag: String) {
        Timber.d(
            "\t<TrimeInput>\tkeyState() ctrl=%s, alt=%s, shift=%s, sym=%s, meta=%s\t%s",
            hasModifier(KeyEvent.META_CTRL_ON),
            hasModifier(KeyEvent.META_ALT_ON),
            hasModifier(KeyEvent.META_SHIFT_ON),
            hasModifier(KeyEvent.META_SYM_ON),
            hasModifier(KeyEvent.META_META_ON),
            tag,
        )
    }

    val isShifted: Boolean
        get() = hasModifier(KeyEvent.META_SHIFT_ON)

    fun needUpCase(): Boolean {
        if (shiftKey?.isOn == true) return true
        return hasModifier(KeyEvent.META_SHIFT_ON)
    }

    /**
     * 設定鍵盤的 Shift 鍵狀態
     *
     * @param on 是否保持 Shift 按下狀態（鎖定）
     * @param shifted 是否按下 Shift
     * @return Shift 鍵狀態是否改變
     */
    fun setShifted(on: Boolean, shifted: Boolean): Boolean {
        val locked = on && shifted
        shiftKey?.isOn = locked
        return setModifier(KeyEvent.META_SHIFT_ON, locked || shifted)
    }

    /**
     * 设定修饰键的状态
     *
     * @param on 是否锁定修饰键
     * @param keycode 修饰键 on 的 keyevent mask code
     */
    fun clikModifierKey(on: Boolean, keycode: Int): Boolean {
        val keyDown = !hasModifier(keycode)
        val locked = on && keyDown
        shiftKey?.isOn = locked

        when (keycode) {
            KeyEvent.META_SHIFT_ON -> shiftKey?.isOn = locked
            KeyEvent.META_ALT_ON -> altKey?.isOn = locked
            KeyEvent.META_CTRL_ON -> ctrlKey?.isOn = locked
            KeyEvent.META_META_ON -> metaKey?.isOn = locked
            KeyEvent.KEYCODE_SYM -> symKey?.isOn = locked
        }
        return setModifier(keycode, locked || keyDown)
    }

    fun resetShifted(): Boolean {
        if (shiftKey?.isOn == false) return setModifier(KeyEvent.META_SHIFT_ON, false)
        return false
    }

    fun resetModifer(): Boolean {
        modifierState = 0
        return true
    }

    fun refreshModifier(): Boolean {
        var result = false
        if (shiftKey?.isOn == false) {
            result = result || setModifier(KeyEvent.META_SHIFT_ON, false)
        }
        if (altKey?.isOn == false) {
            result = result || setModifier(KeyEvent.META_ALT_ON, false)
        }
        if (ctrlKey?.isOn == false) {
            result = result || setModifier(KeyEvent.META_CTRL_ON, false)
        }
        if (metaKey?.isOn == false) {
            result = result || setModifier(KeyEvent.META_META_ON, false)
        }
        if (symKey?.isOn == false) {
            result = result || setModifier(KeyEvent.KEYCODE_SYM, false)
        }
        return result
    }

    private fun computeNearestNeighbors() {
        // Round-up so we don't have any pixels outside the grid
        cellWidth = (minWidth + GRID_WIDTH - 1) / GRID_WIDTH
        cellHeight = (height + GRID_HEIGHT - 1) / GRID_HEIGHT
        val neighbors = Array(GRID_SIZE) { IntArray(0) }
        val indices = IntArray(keys.size)
        val gridWidth = GRID_WIDTH * cellWidth
        val gridHeight = GRID_HEIGHT * cellHeight
        var x = 0
        while (x < gridWidth) {
            var y = 0
            while (y < gridHeight) {
                var count = 0
                for (i in keys.indices) {
                    val key = keys[i]
                    if (key.squaredDistanceFrom(x, y) < proximityThreshold ||
                        key.squaredDistanceFrom(x + cellWidth - 1, y) < proximityThreshold ||
                        key.squaredDistanceFrom(x + cellWidth - 1, y + cellHeight - 1) < proximityThreshold ||
                        key.squaredDistanceFrom(x, y + cellHeight - 1) < proximityThreshold ||
                        key.isInside(x, y) ||
                        key.isInside(x + cellWidth - 1, y) ||
                        key.isInside(x + cellWidth - 1, y + cellHeight - 1) ||
                        key.isInside(x, y + cellHeight - 1)
                    ) {
                        indices[count++] = i
                    }
                }
                neighbors[(y / cellHeight) * GRID_WIDTH + (x / cellWidth)] = indices.copyOf(count)
                y += cellHeight
            }
            x += cellWidth
        }
        gridNeighbors = neighbors
    }

    /**
     * Returns the indices of the keys that are closest to the given point.
     */
    fun getNearestKeys(x: Int, y: Int): IntArray {
        if (gridNeighbors == null) computeNearestNeighbors()
        val neighbors = gridNeighbors ?: return IntArray(0)
        if (x in 0 until minWidth && y in 0 until height) {
            val index = (y / cellHeight) * GRID_WIDTH + (x / cellWidth)
            if (index < GRID_SIZE) {
                return neighbors[index]
            }
        }
        return IntArray(0)
    }

    val asciiMode: Boolean
        get() = rawAsciiMode != 0

    val isLabelUppercase: Boolean
        get() = labelTransform.contentEquals("uppercase")

    companion object {
        const val EDGE_LEFT = 0x01
        const val EDGE_RIGHT = 0x02
        const val EDGE_TOP = 0x04
        const val EDGE_BOTTOM = 0x08
        private const val GRID_WIDTH = 10
        private const val GRID_HEIGHT = 5
        private const val GRID_SIZE = GRID_WIDTH * GRID_HEIGHT

        /** Number of key widths from current touch point to search for nearest keys. */
        @JvmField
        var SEARCH_DISTANCE: Float = 1.4f

        @JvmStatic
        fun hasModifier(modifierMask: Int, modifierState: Int): Boolean =
            (modifierState and modifierMask) != 0

        @JvmStatic
        fun printModifierKeyState(state: Int, tag: String) {
            Timber.d(
                "\t<TrimeInput>\tkeyState() ctrl=%s, alt=%s, shift=%s, sym=%s, meta=%s, state=%d\t%s",
                hasModifier(KeyEvent.META_CTRL_ON, state),
                hasModifier(KeyEvent.META_ALT_ON, state),
                hasModifier(KeyEvent.META_SHIFT_ON, state),
                hasModifier(KeyEvent.META_SYM_ON, state),
                hasModifier(KeyEvent.META_META_ON, state),
                state,
                tag,
            )
        }
    }
}
