package com.hazukieq.hkrime.ime.text

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.view.View
import androidx.core.graphics.ColorUtils

/**
 * 候選改寫（如 OpenCC 簡繁/表情/顏文字濾鏡）UI 標記的唯一收口裝飾器。
 *
 * 職責：
 * - 統一管理固定候選條、展開面板磁貼、物理鍵盤浮層與說明菜單中的標記樣式與色值；
 * - 若後續不再需要 OpenCC 或任何濾鏡角標，只需關閉 [enabled] 或移除本類及 4 處單行調用即可。
 */
object CandidateRewriteBadge {
    private const val COLOR_LIGHT_BG = 0xFFD97706.toInt()
    private const val COLOR_DARK_BG = 0xFFFBBF24.toInt()
    private const val DOT_ALPHA = 235

    /** 全局顯示開關；關閉後所有候選條/面板/浮層角標與說明圖例一併隱藏。 */
    @JvmField
    @Volatile
    var enabled: Boolean = true

    /** 僅在主線程 onDraw 複用的畫筆，避免繪製熱路徑分配對象。 */
    private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }

    @JvmStatic
    fun accentColorForDark(isDark: Boolean): Int =
        if (isDark) COLOR_DARK_BG else COLOR_LIGHT_BG

    @JvmStatic
    fun accentColorForInk(refInk: Int): Int =
        accentColorForDark(ColorUtils.calculateLuminance(refInk) > 0.5)

    @JvmStatic
    fun borderColorForDark(isDark: Boolean): Int {
        val base = accentColorForDark(isDark)
        val alpha = ((if (isDark) 0.78f else 0.72f) * 255f).toInt().coerceIn(0, 255)
        return ColorUtils.setAlphaComponent(base, alpha)
    }

    /** 固定候選條右上角微角標圓點（無橫向佔位）。 */
    @JvmStatic
    fun drawBarDot(
        canvas: Canvas,
        geom: Rect,
        wordTopY: Float,
        candidatePadding: Int,
        dp: Float,
        refInk: Int,
    ) {
        if (!enabled) return
        dotPaint.color = ColorUtils.setAlphaComponent(accentColorForInk(refInk), DOT_ALPHA)
        val dotR = 2.3f * dp
        val dotX = geom.right - maxOf(5.5f * dp, candidatePadding * 0.6f)
        val dotY = maxOf(geom.top + 5.5f * dp, wordTopY + 2.0f * dp)
        canvas.drawCircle(dotX, dotY, dotR, dotPaint)
    }

    /** 物理鍵盤懸浮候選條右上角微圓點。 */
    @JvmStatic
    fun drawOverlayDot(
        canvas: Canvas,
        slotRight: Float,
        slotTop: Float,
        textRightX: Float,
        textTopY: Float,
        dp: Float,
        refInk: Int,
    ) {
        if (!enabled) return
        dotPaint.color = ColorUtils.setAlphaComponent(accentColorForInk(refInk), DOT_ALPHA)
        val dotX = (textRightX + 3f * dp).coerceAtMost(slotRight - 4f * dp)
        val dotY = (textTopY + 2f * dp).coerceAtLeast(slotTop + 4f * dp)
        canvas.drawCircle(dotX, dotY, 2f * dp, dotPaint)
    }

    /** 展開候選面板磁貼：改寫候選使用虛線琥珀框 + 右上角圓點，普通候選恢復默認邊框。 */
    @JvmStatic
    fun applyPanelTile(
        shape: GradientDrawable,
        dotShape: GradientDrawable,
        dotView: View,
        isModified: Boolean,
        isDark: Boolean,
        borderWidth: Int,
        defaultBorderColor: Int,
        dashWidth: Float,
        dashGap: Float,
    ) {
        if (enabled && isModified) {
            shape.setStroke(borderWidth, borderColorForDark(isDark), dashWidth, dashGap)
            dotShape.setColor(accentColorForDark(isDark))
            dotView.visibility = View.VISIBLE
        } else {
            shape.setStroke(borderWidth, defaultBorderColor)
            dotView.visibility = View.GONE
        }
    }

    /** 物理鍵盤幫助菜單圖例條目；未啟用時返回 null 自動隱藏。 */
    @JvmStatic
    fun legendEntryOrNull(): Pair<String, String>? =
        if (enabled) "候选右上琥珀圆点＝滤镜转换词" to "圆点标记" else null
}
