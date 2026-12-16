package com.hazukieq.hkrime.ime.text

import android.content.Context
import android.util.AttributeSet
import android.widget.HorizontalScrollView
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * 固定最大寬度的橫向滾動 preedit 容器：
 * 短編碼隨內容收緊，過長編碼鎖死在系統固定寬度內並裁切溢出部分，支持用戶觸摸左右滑動查看。
 * 寬度上限由系統統一鎖定，不對主題配置開放。
 */
class PreeditScrollView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : HorizontalScrollView(context, attrs, defStyleAttr) {

    init {
        isHorizontalScrollBarEnabled = false
        overScrollMode = OVER_SCROLL_NEVER
        isFillViewport = false
        clipChildren = true
        clipToPadding = true
        isFocusable = false
        isFocusableInTouchMode = false
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val cap = resolveFixedMaxWidthPx(context)
        val specMode = MeasureSpec.getMode(widthMeasureSpec)
        val specSize = MeasureSpec.getSize(widthMeasureSpec)
        val effectiveCap =
            if (specMode == MeasureSpec.UNSPECIFIED) cap else min(cap, max(0, specSize))
        super.onMeasure(
            MeasureSpec.makeMeasureSpec(effectiveCap, MeasureSpec.AT_MOST),
            heightMeasureSpec,
        )
        if (measuredWidth > effectiveCap) {
            setMeasuredDimension(effectiveCap, measuredHeight)
        }
    }

    /** 將可視窗口滾動至編碼尾端（不搶焦點）。 */
    fun scrollToTail() {
        if (childCount == 0) return
        val child = getChildAt(0)
        val contentWidth = child.width
        val visibleWidth = max(0, width - paddingLeft - paddingRight)
        val maxScrollX = max(0, contentWidth - visibleWidth)
        scrollTo(maxScrollX, 0)
    }

    /** 復位至最左側，供隱藏或重新輸入時調用。 */
    fun resetScroll() {
        scrollTo(0, 0)
    }

    companion object {
        /** 系統鎖定的 preedit 區域最大寬度（dp），不再對主題開放配置。 */
        const val FIXED_MAX_WIDTH_DP = 280

        private const val MIN_AVAILABLE_WIDTH_DP = 160
        private const val EDGE_MARGIN_DP = 12

        /** 計算系統固定的 preedit 最大像素寬度（不讀取主題 layout/max_width）。 */
        @JvmStatic
        fun resolveFixedMaxWidthPx(context: Context): Int {
            val dm = context.resources.displayMetrics
            val density = if (dm.density > 0f) dm.density else 1f
            val fixedCapPx = (FIXED_MAX_WIDTH_DP * density).roundToInt()
            val marginPx = (EDGE_MARGIN_DP * density).roundToInt()
            val minAvailPx = (MIN_AVAILABLE_WIDTH_DP * density).roundToInt()
            val screenAvailPx = max(minAvailPx, dm.widthPixels - marginPx * 2)
            return min(fixedCapPx, screenAvailPx)
        }
    }
}
