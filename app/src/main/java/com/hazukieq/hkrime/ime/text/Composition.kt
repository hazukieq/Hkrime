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

package com.hazukieq.hkrime.ime.text

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Typeface
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.TextUtils
import android.text.style.BackgroundColorSpan
import android.text.style.ForegroundColorSpan
import android.text.style.UnderlineSpan
import android.util.AttributeSet
import android.util.TypedValue
import android.view.MotionEvent
import androidx.appcompat.widget.AppCompatTextView

/**
 * 純 preedit 文本繪製視圖：只負責單行編碼顯示與高亮配色，
 * 不再讀取主題尺寸參數、不查詢引擎狀態、不管理 PopupWindow。
 * 寬度上限與橫向觸摸滾動由外層 [PreeditScrollView] 與 [TouchPreeditPopupWindow] 集中控制。
 */
class Composition @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : AppCompatTextView(context, attrs) {

    private var textColor: Int = 0
    private var hilitedTextColor: Int = 0
    private var hilitedBackColor: Int = 0
    private var backColor: Int = 0
    private var lastRenderedText: CharSequence = ""

    init {
        isSingleLine = true
        setHorizontallyScrolling(true)
        ellipsize = null
        minWidth = 0
        maxWidth = Int.MAX_VALUE
        minHeight = 0
        maxHeight = Int.MAX_VALUE
    }

    /** 由 [TouchPreeditPopupWindow] 注入系統固定的字號、字距與內邊距。 */
    fun applyFixedMetrics(textSizePx: Int, letterSpacing: Float, paddingH: Int, paddingV: Int) {
        setTextSize(TypedValue.COMPLEX_UNIT_PX, textSizePx.toFloat())
        this.letterSpacing = letterSpacing
        setPadding(paddingH, paddingV, paddingH, paddingV)
    }

    /** 由 [TouchPreeditPopupWindow] 注入主題配色與字體。 */
    fun applyThemeStyle(
        textColor: Int,
        hilitedTextColor: Int,
        hilitedBackColor: Int,
        backColor: Int,
        typeface: Typeface?,
    ) {
        this.textColor = textColor
        this.hilitedTextColor = hilitedTextColor
        this.hilitedBackColor = hilitedBackColor
        this.backColor = backColor
        setTextColor(textColor)
        if (typeface != null) {
            setTypeface(typeface)
        }
    }

    /** 僅渲染已算好的 [TouchPreeditDisplayState]；僅在文本變更時滾至尾端。 */
    fun render(state: TouchPreeditDisplayState) {
        val text = state.text
        if (text.isEmpty()) {
            resetScrollState()
            setText("")
            return
        }
        val textChanged = !TextUtils.equals(lastRenderedText, text)
        if (textChanged) {
            lastRenderedText = text
        }
        val len = text.length
        val hiStart = state.highlightStart.coerceIn(0, len)
        val hiEnd = state.highlightEnd.coerceIn(hiStart, len)

        val ss = SpannableStringBuilder(text)
        ss.setSpan(ForegroundColorSpan(textColor), 0, len, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        if (backColor != 0) {
            ss.setSpan(BackgroundColorSpan(backColor), 0, len, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        if (hiEnd > hiStart) {
            ss.setSpan(
                ForegroundColorSpan(hilitedTextColor),
                hiStart,
                hiEnd,
                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
            )
            if (hilitedBackColor != 0) {
                ss.setSpan(
                    BackgroundColorSpan(hilitedBackColor),
                    hiStart,
                    hiEnd,
                    Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
                )
            }
        }
        val ulStart = state.underlineStart.coerceIn(0, len)
        val ulEnd = state.underlineEnd.coerceIn(ulStart, len)
        if (ulEnd > ulStart) {
            ss.setSpan(UnderlineSpan(), ulStart, ulEnd, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        setText(ss)
        val scroller = parent as? PreeditScrollView
        if (textChanged && scroller != null) {
            post { scroller.scrollToTail() }
        }
    }

    fun resetScrollState() {
        lastRenderedText = ""
        (parent as? PreeditScrollView)?.resetScroll()
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        // 禁用點按跳光標，將觸摸事件完整讓給外層 PreeditScrollView 處理左右滑動查看。
        return false
    }
}
