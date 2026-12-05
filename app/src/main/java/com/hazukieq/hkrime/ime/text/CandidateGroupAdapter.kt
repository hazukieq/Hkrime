package com.hazukieq.hkrime.ime.text

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.graphics.ColorUtils
import androidx.recyclerview.widget.RecyclerView
import com.hazukieq.hkrime.data.Config

/**
 * 展開面板左側的音節索引（Material 3 Navigation Rail 風格）。
 *
 * 設計原則：
 * - 所有未選中項（音節與單字母同等地位）樣式完全一致：無框、無底色、同字色；
 * - 僅當前選中項使用單一無描邊 tonal active indicator 膠囊 + 主題強調色粗體。
 */
class CandidateGroupAdapter(
    private val context: Context,
    private val compact: Boolean = false,
    private val onPick: (GroupItem) -> Unit,
) : RecyclerView.Adapter<CandidateGroupAdapter.VH>() {

    private var items: List<GroupItem> = emptyList()

    override fun getItemCount(): Int = items.size

    data class GroupItem(
        val index: Int,
        val reading: String,
        val selected: Boolean,
        val count: Int = 0,
        /** 兼容非 12 鍵的舊分段左列：已轉換前綴置灰 */
        val converted: Boolean = false,
        val incomplete: Boolean = false,
        val contextKey: String = "",
        val targetEnd: Int = -1,
    )

    private val density = context.resources.displayMetrics.density

    private val textSize = sp(if (compact) 13.5f else 14.5f)
    private val minCompactTextSize = sp(8.5f)
    private var compactContentWidthPx: Int = 0
    private val measurePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private var ink: Int = 0xFF37474F.toInt()
    private var accent: Int = 0xFF1A73E8.toInt()
    private var canvas: Int = 0xFFF2F0EC.toInt()

    private var selectedText: Int = accent
    private var normalText: Int = withAlpha(ink, 0.86f)
    private var selectedBg: Int = withAlpha(accent, 0.14f)
    private var rippleColor: Int = withAlpha(ink, 0.10f)
    private val typeface: Typeface = Typeface.DEFAULT

    private val pillMarginH = dp(if (compact) 2f else 6f)
    private val pillMarginV = dp(2f)
    private var pillHeight = dp(if (compact) 32f else 34f)
    private val pillRadius = dp(if (compact) 6f else 8f).toFloat()

    private var columnWidth = dp(78f)

    /** 窄側邊欄模式傳入容器寬度（px），用於長音節精確按需微縮字號，確保 6 字母音節（如 ngiong/zhuang）絕不出現省略號。 */
    fun setCompactWidthPx(widthPx: Int) {
        val inner = (widthPx - pillMarginH * 2 - dp(4f)).coerceAtLeast(0)
        if (compactContentWidthPx == inner) return
        compactContentWidthPx = inner
        if (compact && items.isNotEmpty()) notifyDataSetChanged()
    }

    /** 窄側邊欄模式按列高整除設定每行高度，確保視覺上均勻鋪滿 4 行、底行不被半截裁切。 */
    fun setCompactItemHeightPx(totalRowHeightPx: Int) {
        if (!compact || totalRowHeightPx <= 0) return
        val targetPillH = (totalRowHeightPx - pillMarginV * 2).coerceAtLeast(dp(28f))
        if (pillHeight == targetPillH) return
        pillHeight = targetPillH
        if (items.isNotEmpty()) notifyDataSetChanged()
    }

    init {
        refreshThemeTokens()
    }

    /** 切換配色/主題/深淺模式時重讀色值並刷新左列全部行。 */
    fun applyTheme() {
        refreshThemeTokens()
        notifyDataSetChanged()
    }

    private fun refreshThemeTokens() {
        val cfg = runCatching { Config.get(context) }.getOrNull()
        ink = cfg?.getColor("candidate_text_color") ?: 0xFF37474F.toInt()
        canvas = cfg?.getColor("keyboard_back_color") ?: 0xFFF2F0EC.toInt()
        val hilitedCand = cfg?.getColor("hilited_candidate_text_color")
        val hilitedKey = cfg?.getColor("hilited_key_back_color")
        accent = when {
            hilitedCand != null && hilitedCand != ink -> hilitedCand
            hilitedKey != null && hilitedKey != canvas && hilitedKey != ink -> hilitedKey
            else -> hilitedCand ?: ink
        }
        val isDark = ColorUtils.calculateLuminance(canvas) < 0.4
        val keyBack = cfg?.getColor("key_back_color")
        selectedText = accent
        normalText = withAlpha(ink, 0.86f)
        selectedBg = when {
            isDark -> 0xFF3A3A3C.toInt()
            keyBack != null && keyBack != canvas -> keyBack
            else -> Color.WHITE
        }
        rippleColor = withAlpha(ink, if (isDark) 0.14f else 0.08f)
    }

    class VH(
        val pill: LinearLayout,
        val text: TextView,
        val bgShape: GradientDrawable,
        val ripple: RippleDrawable,
    ) : RecyclerView.ViewHolder(pill)

    fun submit(list: List<GroupItem>) {
        if (list == items) return
        columnWidth = measureColumnWidth(list)
        items = list
        notifyDataSetChanged()
    }

    fun clear() {
        if (items.isEmpty()) return
        items = emptyList()
        notifyDataSetChanged()
    }

    private fun measureColumnWidth(list: List<GroupItem>): Int {
        if (list.isEmpty()) return dp(78f)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = this@CandidateGroupAdapter.textSize
            typeface = this@CandidateGroupAdapter.typeface
        }
        var widest = 0f
        list.forEach { widest = maxOf(widest, paint.measureText(it.reading)) }
        val wanted = widest + pillMarginH * 2 + dp(16f)
        return wanted.toInt().coerceIn(dp(74f), dp(148f))
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        val bgShape = GradientDrawable().apply {
            cornerRadius = pillRadius
            setColor(Color.TRANSPARENT)
        }
        val ripple = RippleDrawable(
            ColorStateList.valueOf(rippleColor),
            bgShape,
            GradientDrawable().apply {
                cornerRadius = pillRadius
                setColor(Color.WHITE)
            },
        )
        val pill = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            layoutParams = RecyclerView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                pillHeight,
            ).apply {
                marginStart = pillMarginH
                marginEnd = pillMarginH
                topMargin = pillMarginV
                bottomMargin = pillMarginV
            }
            background = ripple
        }
        val tv = TextView(context).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            )
            gravity = Gravity.CENTER
            setTextSize(TypedValue.COMPLEX_UNIT_PX, textSize)
            val padH = dp(if (compact) 2f else 4f)
            setPadding(padH, 0, padH, 0)
            maxLines = 1
            ellipsize = if (compact) null else TextUtils.TruncateAt.END
            setSingleLine(true)
            marqueeRepeatLimit = 0
            isFocusable = false
            isFocusableInTouchMode = false
            includeFontPadding = false
            setTextColor(normalText)
            typeface = this@CandidateGroupAdapter.typeface
        }
        pill.addView(tv)
        return VH(pill, tv, bgShape, ripple)
    }

    override fun onBindViewHolder(holder: VH, position: Int) {
        val lp = holder.pill.layoutParams as? RecyclerView.LayoutParams
        if (lp != null && lp.height != pillHeight) {
            lp.height = pillHeight
            holder.pill.layoutParams = lp
        }
        val item = items[position]
        val label = if (item.reading.isBlank()) "推荐" else item.reading
        val multiSyllable = item.reading.count { it == ' ' } >= 1
        holder.text.isSelected = false
        holder.text.ellipsize = if (compact) null else TextUtils.TruncateAt.END
        holder.text.marqueeRepeatLimit = 0
        var targetSize = if (multiSyllable) textSize * 0.85f else textSize
        if (compact && compactContentWidthPx > 0) {
            measurePaint.textSize = targetSize
            measurePaint.typeface = typeface
            val w = measurePaint.measureText(label)
            if (w > compactContentWidthPx) {
                targetSize = (targetSize * (compactContentWidthPx / w) * 0.96f)
                    .coerceAtLeast(minCompactTextSize)
            }
        }
        holder.text.setTextSize(TypedValue.COMPLEX_UNIT_PX, targetSize)
        holder.ripple.setColor(ColorStateList.valueOf(rippleColor))
        // 僅選中項有 Material 3 tonal active indicator，其餘項一律乾淨無框無底色。
        // 立刻結束殘留 ripple 動畫並主動 invalidate，避免退格取消選中時膠囊底色滯後一拍才消失。
        holder.bgShape.setColor(if (item.selected) selectedBg else Color.TRANSPARENT)
        holder.bgShape.invalidateSelf()
        holder.ripple.jumpToCurrentState()
        holder.pill.invalidate()

        holder.text.text = label
        holder.text.setTextColor(
            when {
                item.converted -> withAlpha(ink, 0.38f)
                item.selected -> selectedText
                item.incomplete -> withAlpha(ink, 0.58f)
                else -> normalText
            },
        )
        holder.text.setTypeface(
            typeface,
            if (item.selected) Typeface.BOLD else Typeface.NORMAL,
        )
        holder.pill.setOnClickListener { onPick(item) }
        holder.pill.isClickable = !item.converted
        holder.pill.contentDescription =
            if (item.count > 0) "$label ${item.count}" else label
    }

    private fun dp(value: Float): Int = (value * density).toInt()

    private fun sp(value: Float): Float = TypedValue.applyDimension(
        TypedValue.COMPLEX_UNIT_SP,
        value,
        context.resources.displayMetrics,
    )

    private fun withAlpha(color: Int, alpha: Float): Int =
        Color.argb(
            (alpha * 255).toInt().coerceIn(0, 255),
            Color.red(color),
            Color.green(color),
            Color.blue(color),
        )
}
