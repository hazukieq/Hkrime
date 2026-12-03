package com.hazukieq.hkrime.ime.text

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.hazukieq.hkrime.core.Rime
import com.hazukieq.hkrime.core.panel.InputCodeSpan
import com.hazukieq.hkrime.data.Config

/**
 * 候選展開面板右側的高性能分檔網格（配合 GridLayoutManager(spanCount = 12) + O(1) SpanSizeLookup）：
 * - 僅綁定與測量當前視口可見卡片，徹底消除 FlexboxLayoutManager 首幀全量測量生僻字帶來的掉幀；
 * - 1~2 字短詞/單字佔 3 span（一行 4 列）、3~4 字詞佔 6 span（一行 2 列）、5+ 字長句與「全部」按鈕佔 12 span（獨佔一行）；
 * - 底色是比鍵盤淺一層的表面色，圓角 14dp，觸摸反饋用 ripple。
 *
 * 點擊攜帶原碼跨度與快照標識回調統一選擇入口，不在 Adapter 選詞或提交。
 */
class CandidatePanelAdapter(
    private val context: Context,
    private val onPick: (Item) -> Unit,
) : RecyclerView.Adapter<CandidatePanelAdapter.VH>() {

    private var items: List<Item> = emptyList()
    private var attachedRecyclerView: RecyclerView? = null
    private var isScrolling: Boolean = false

    private val scrollListener = object : RecyclerView.OnScrollListener() {
        override fun onScrollStateChanged(recyclerView: RecyclerView, newState: Int) {
            val scrollingNow = newState != RecyclerView.SCROLL_STATE_IDLE
            if (scrollingNow == isScrolling) return
            isScrolling = scrollingNow
            updateVisibleMarqueeState(recyclerView, !scrollingNow)
        }
    }

    override fun getItemCount(): Int = items.size

    override fun onAttachedToRecyclerView(recyclerView: RecyclerView) {
        super.onAttachedToRecyclerView(recyclerView)
        attachedRecyclerView = recyclerView
        recyclerView.addOnScrollListener(scrollListener)
    }

    override fun onDetachedFromRecyclerView(recyclerView: RecyclerView) {
        recyclerView.removeOnScrollListener(scrollListener)
        updateVisibleMarqueeState(recyclerView, active = false)
        if (attachedRecyclerView === recyclerView) attachedRecyclerView = null
        isScrolling = false
        super.onDetachedFromRecyclerView(recyclerView)
    }

    override fun onViewAttachedToWindow(holder: VH) {
        super.onViewAttachedToWindow(holder)
        val rv = attachedRecyclerView ?: return
        if (!isScrolling && (holder.wordOverflow || holder.commentOverflow)) {
            rv.post {
                val cur = attachedRecyclerView
                if (cur != null && !isScrolling) updateVisibleMarqueeState(cur, active = true)
            }
        }
    }

    override fun onViewDetachedFromWindow(holder: VH) {
        holder.word.isSelected = false
        holder.comment.isSelected = false
        super.onViewDetachedFromWindow(holder)
    }

    /**
     * 嚴格限流：僅在列表靜止且視口真正可見時啟用跑馬燈，同屏最多 [MAX_ACTIVE_MARQUEE] 張卡片同時滾動，
     * 離屏/預取/滾動中一律強制關閉，保證 120fps 零卡頓。
     */
    private fun updateVisibleMarqueeState(rv: RecyclerView, active: Boolean) {
        val visible = active && rv.isShown && rv.height > 0
        var activeCards = 0
        for (i in 0 until rv.childCount) {
            val child = rv.getChildAt(i)
            val vh = rv.getChildViewHolder(child) as? VH ?: continue
            val inViewport = visible && child.bottom > 0 && child.top < rv.height
            val allow = inViewport && (vh.wordOverflow || vh.commentOverflow) && activeCards < MAX_ACTIVE_MARQUEE
            vh.word.isSelected = allow && vh.wordOverflow
            vh.comment.isSelected = allow && vh.commentOverflow
            if (allow) activeCards++
        }
    }

    private fun resolveMaxTileWidth(): Int {
        val rv = attachedRecyclerView ?: return 0
        val w = rv.width - rv.paddingStart - rv.paddingEnd - gap
        return if (w > minTileWidth) w else 0
    }

    companion object {
        private const val MAX_ACTIVE_MARQUEE = 2
        const val SPAN_COUNT = 12

        /**
         * O(1) 網格跨度計算（零 Paint.measureText、零字體回退開銷，正確處理 CJK 擴展 B–G 代理對）：
         * - 1~2 寬字符且注腳 <= 10 → 3 span（一行 4 列）
         * - 3~4 寬字符（或較長注腳 <= 18）→ 6 span（一行 2 列）
         * - 5+ 寬字符 / 超長注腳 / 底部「全部」按鈕 → 12 span（獨佔一行）
         */
        internal fun computeSpanSize(text: String, comment: String, isLoadAll: Boolean): Int {
            if (isLoadAll) return SPAN_COUNT
            val units = visualUnits(text)
            val commentLen = comment.length
            return when {
                units <= 4 && commentLen <= 10 -> 3
                units <= 8 && commentLen <= 18 -> 6
                else -> SPAN_COUNT
            }
        }

        private fun visualUnits(text: String): Int {
            var units = 0
            var i = 0
            while (i < text.length) {
                val cp = text.codePointAt(i)
                i += Character.charCount(cp)
                units += if (cp <= 0x7F) 1 else 2
            }
            return units
        }
    }

    fun spanSizeFor(position: Int): Int {
        val item = items.getOrNull(position) ?: return 3
        val commentForSpan = if (showComment && !hideComment) item.comment else ""
        return computeSpanSize(item.text, commentForSpan, item.isLoadAll)
    }

    var onLoadAll: (() -> Unit)? = null

    data class Item(
        val text: String,
        val comment: String,
        /** librime menu 全局下標（不是頁內下標） */
        val index: Int,
        /** >=0 = 分詞段選字（字典候選，index=-1），值為段序號 */
        val segment: Int = -1,
        /** 選中後要重新餵回引擎的剩餘碼（按段選字用；空表示沒有剩餘）。 */
        val restCode: String = "",
        val contextKey: String = "",
        val inputSpan: InputCodeSpan? = null,
        val engineSpan: com.hazukieq.hkrime.core.panel.EngineCandidateSpan? = null,
        /** 末尾「全部」懶加載按鈕佔位項。 */
        val isLoadAll: Boolean = false,
        val isLoading: Boolean = false,
        /** 是否經 OpenCC 簡繁/聯想濾鏡改寫，面板磁貼以虛線框 + 右上角微圓點區分。 */
        val openccModified: Boolean = false,
    )

    private val density = context.resources.displayMetrics.density

    private val wordSize = sp(19f)
    private val actionSize = sp(15f)
    private val commentSize = sp(10.5f)
    private var ink: Int = 0xFF37474F.toInt()
    private var commentColor: Int = ink
    private var canvas: Int = 0xFFF2F0EC.toInt()

    private var wordColor: Int = ink
    private var subColor: Int = withAlpha(commentColor, 0.72f)
    private var tileColor: Int = surfaceOf(canvas, ink)
    private var tileBorderColor: Int = withAlpha(ink, 0.12f)
    private var openccMarkColor: Int = 0xFFD97706.toInt()
    private var openccBorderColor: Int = withAlpha(openccMarkColor, 0.72f)
    private var rippleColor: Int = withAlpha(ink, 0.12f)
    private var wordTypeface: Typeface = Typeface.DEFAULT

    private val padH = dp(11f)
    private val padV = dp(5f)
    private val radius = dp(8f)
    private val borderWidth = dp(1f).coerceAtLeast(1)
    private val openccDashWidth = dp(4f).toFloat().coerceAtLeast(2f)
    private val openccDashGap = dp(2.5f).toFloat().coerceAtLeast(1.5f)
    private val dotSize = dp(5f).coerceAtLeast(4)
    private val dotMargin = dp(4f)
    private val minTileWidth = dp(54f)

    /** 格子間距（FlexboxLayoutManager 沒有 gap 參數，用 item 的 margin 實現）。 */
    private val gap = dp(7f)

    private var hideComment: Boolean = false

    init {
        refreshThemeTokens()
    }

    private var showComment = true
    private var listHasAnyComment = false

    fun setShowComment(value: Boolean) {
        if (showComment == value) return
        showComment = value
        notifyItemRangeChanged(0, itemCount)
    }

    /** 切換配色/主題/深淺模式時重讀色值並刷新所有已見格子。 */
    fun applyTheme() {
        refreshThemeTokens()
        notifyDataSetChanged()
    }

    private fun refreshThemeTokens() {
        val cfg = runCatching { Config.get(context) }.getOrNull()
        ink = cfg?.getColor("candidate_text_color") ?: 0xFF37474F.toInt()
        commentColor = cfg?.getColor("comment_text_color") ?: ink
        canvas = cfg?.getColor("keyboard_back_color") ?: 0xFFF2F0EC.toInt()
        val keyBack = cfg?.getColor("key_back_color")
        val keyBorder = cfg?.getColor("key_border_color")

        wordColor = ink
        subColor = withAlpha(commentColor, 0.72f)
        tileColor = if (keyBack != null && keyBack != canvas) keyBack else surfaceOf(canvas, ink)
        // Material 3 表面層次靠底色對比承載，描邊僅保留極輕微輪廓（不搶主視覺）。
        val isDark = androidx.core.graphics.ColorUtils.calculateLuminance(canvas) < 0.4
        tileBorderColor = keyBorder?.let { withAlpha(it, if (isDark) 0.28f else 0.42f) }
            ?: withAlpha(ink, 0.08f)
        openccMarkColor = if (isDark) 0xFFFBBF24.toInt() else 0xFFD97706.toInt()
        openccBorderColor = withAlpha(openccMarkColor, if (isDark) 0.78f else 0.72f)
        rippleColor = withAlpha(ink, 0.12f)
        wordTypeface = cfg?.getFont("candidate_font") ?: Typeface.DEFAULT
        hideComment = runCatching { Rime.getOption("_hide_comment") }.getOrDefault(false)
    }

    class VH(
        val box: FrameLayout,
        val word: TextView,
        val comment: TextView,
        val dot: View,
        val dotShape: GradientDrawable,
        val shape: GradientDrawable,
        val ripple: RippleDrawable,
        var wordOverflow: Boolean = false,
        var commentOverflow: Boolean = false,
    ) : RecyclerView.ViewHolder(box)

    /**
     * 更新面板候選列表。
     * @return true 表示走了增量刷新（僅更新末尾按鈕或尾部追加，保留 FlexboxLayoutManager 換行緩存與滾動位置）；
     *         false 表示全量 notifyDataSetChanged。
     */
    fun submit(list: List<Item>): Boolean {
        val prev = items
        val prevHasComment = listHasAnyComment
        val nextHasComment = list.any { it.comment.isNotEmpty() }
        listHasAnyComment = nextHasComment
        items = list

        if (prevHasComment == nextHasComment && prev.isNotEmpty() && list.size >= prev.size) {
            // 情況 1：僅末尾「全部」按鈕切換為「加載中…」
            if (list.size == prev.size && prev.last().isLoadAll && list.last().isLoadAll &&
                samePrefix(prev, list, prev.size - 1)
            ) {
                notifyItemChanged(prev.lastIndex)
                return true
            }
            // 情況 2：「全部」加載完成，尾部追加新條目（替換舊末尾按鈕並插入後續項），
            // 避免 notifyDataSetChanged + scrollToPosition 觸發 FlexboxLayoutManager 從 0 同步重算全量換行。
            if (prev.last().isLoadAll && samePrefix(prev, list, prev.size - 1)) {
                val footerPos = prev.lastIndex
                notifyItemChanged(footerPos)
                val inserted = list.size - prev.size
                if (inserted > 0) {
                    notifyItemRangeInserted(footerPos + 1, inserted)
                }
                return true
            }
        }
        // 同步全量刷新：避免 ListAdapter 異步 DiffUtil 在首幀產生短暫空白閃爍
        notifyDataSetChanged()
        return false
    }

    private fun samePrefix(a: List<Item>, b: List<Item>, count: Int): Boolean {
        for (i in 0 until count) {
            val x = a[i]
            val y = b[i]
            if (x.text != y.text || x.comment != y.comment || x.index != y.index ||
                x.segment != y.segment || x.isLoadAll != y.isLoadAll ||
                x.openccModified != y.openccModified
            ) {
                return false
            }
        }
        return true
    }

    fun clear() {
        listHasAnyComment = false
        if (items.isEmpty()) return
        items = emptyList()
        notifyDataSetChanged()
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        val shape = GradientDrawable().apply {
            cornerRadius = radius.toFloat()
            setColor(tileColor)
            setStroke(borderWidth, tileBorderColor)
        }
        val ripple = RippleDrawable(
            ColorStateList.valueOf(rippleColor),
            shape,
            null,
        )
        val inner = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(padH, padV, padH, padV)
        }
        val word = TextView(context).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            )
            setTextSize(TypedValue.COMPLEX_UNIT_PX, wordSize)
            setTextColor(wordColor)
            gravity = Gravity.CENTER
            isSingleLine = true
            marqueeRepeatLimit = -1
            includeFontPadding = false
            typeface = wordTypeface
        }
        val comment = TextView(context).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            )
            setTextColor(subColor)
            gravity = Gravity.CENTER
            isSingleLine = true
            marqueeRepeatLimit = -1
            includeFontPadding = false
            setTextSize(TypedValue.COMPLEX_UNIT_PX, commentSize)
            setPadding(0, dp(2f), 0, 0)
        }
        inner.addView(word)
        inner.addView(comment)
        val dotShape = GradientDrawable().apply {
            this.shape = GradientDrawable.OVAL
            setColor(openccMarkColor)
        }
        val dot = View(context).apply {
            background = dotShape
            visibility = View.GONE
        }
        val box = FrameLayout(context).apply {
            background = ripple
            addView(
                inner,
                FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ),
            )
            addView(
                dot,
                FrameLayout.LayoutParams(dotSize, dotSize, Gravity.TOP or Gravity.END).apply {
                    topMargin = dotMargin
                    marginEnd = dotMargin
                },
            )
        }
        return VH(box, word, comment, dot, dotShape, shape, ripple)
    }

    override fun onBindViewHolder(holder: VH, position: Int) {
        val item = items[position]
        // 複用的 ViewHolder 也必須同步最新配色與狀態，避免切換主題色或按鈕複用殘留舊態。
        if (item.isLoadAll) {
            holder.dot.visibility = View.GONE
            holder.wordOverflow = false
            holder.commentOverflow = false
            holder.word.ellipsize = null
            holder.word.gravity = Gravity.CENTER
            holder.word.isSelected = false
            holder.comment.ellipsize = null
            holder.comment.isSelected = false
            // 與候選卡片保持完全一致的表面底色、細邊框與圓角，並隱藏占位注腳讓文字垂直居中。
            holder.shape.setColor(tileColor)
            holder.shape.setStroke(borderWidth, tileBorderColor)
            holder.ripple.setColor(ColorStateList.valueOf(rippleColor))
            holder.word.setTextSize(TypedValue.COMPLEX_UNIT_PX, actionSize)
            holder.word.setTextColor(if (item.isLoading) subColor else wordColor)
            holder.word.setTypeface(wordTypeface, Typeface.NORMAL)
            holder.word.text = item.text
            holder.box.isEnabled = !item.isLoading
            val lp = holder.box.layoutParams
            if (lp is GridLayoutManager.LayoutParams) {
                lp.width = ViewGroup.LayoutParams.MATCH_PARENT
                lp.height = ViewGroup.LayoutParams.WRAP_CONTENT
                lp.marginEnd = gap
                lp.bottomMargin = gap
            } else {
                holder.box.layoutParams = GridLayoutManager.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ).apply {
                    marginEnd = gap
                    bottomMargin = gap
                }
            }
            holder.comment.visibility = View.GONE
            holder.box.setOnClickListener {
                if (!item.isLoading) onLoadAll?.invoke()
            }
            return
        }
        holder.shape.setColor(tileColor)
        if (item.openccModified) {
            holder.shape.setStroke(borderWidth, openccBorderColor, openccDashWidth, openccDashGap)
            holder.dotShape.setColor(openccMarkColor)
            holder.dot.visibility = View.VISIBLE
        } else {
            holder.shape.setStroke(borderWidth, tileBorderColor)
            holder.dot.visibility = View.GONE
        }
        holder.ripple.setColor(ColorStateList.valueOf(rippleColor))
        holder.word.setTextSize(TypedValue.COMPLEX_UNIT_PX, wordSize)
        holder.word.setTextColor(wordColor)
        holder.word.setTypeface(wordTypeface, Typeface.NORMAL)
        holder.box.isEnabled = true
        holder.comment.setTextColor(subColor)
        holder.word.text = item.text
        val commentVisible = showComment && !hideComment && item.comment.isNotEmpty()
        val span = computeSpanSize(item.text, if (commentVisible) item.comment else "", false)
        val totalAvailW = resolveMaxTileWidth()
        val cellInnerAvailW = if (totalAvailW > 0) {
            (totalAvailW * span / SPAN_COUNT - gap - padH * 2).coerceAtLeast(1)
        } else {
            0
        }
        // 僅對可能溢出的長詞/長注腳按需測寬啟用跑馬燈，1~2 字短卡片零 measureText 開銷。
        val wordOverflow = if (cellInnerAvailW > 0 && item.text.length >= 4) {
            holder.word.paint.measureText(item.text) > cellInnerAvailW + 1f
        } else {
            false
        }
        holder.wordOverflow = wordOverflow
        holder.word.ellipsize = if (wordOverflow) TextUtils.TruncateAt.MARQUEE else null
        holder.word.gravity = if (wordOverflow) Gravity.START or Gravity.CENTER_VERTICAL else Gravity.CENTER
        // 綁定階段一律靜止，交由 onViewAttachedToWindow / SCROLL_STATE_IDLE 按視口可見與配額統一授權
        holder.word.isSelected = false

        val lp = holder.box.layoutParams
        if (lp is GridLayoutManager.LayoutParams) {
            lp.width = ViewGroup.LayoutParams.MATCH_PARENT
            lp.height = ViewGroup.LayoutParams.WRAP_CONTENT
            lp.marginEnd = gap
            lp.bottomMargin = gap
        } else {
            holder.box.layoutParams = GridLayoutManager.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply {
                marginEnd = gap
                bottomMargin = gap
            }
        }
        if (hideComment || !showComment || !listHasAnyComment) {
            holder.comment.visibility = View.GONE
            holder.commentOverflow = false
            holder.comment.ellipsize = null
            holder.comment.isSelected = false
        } else if (item.comment.isEmpty()) {
            // 同頁其它候選帶注腳時，無注腳項保留同等行高，避免同排卡片高低不齊
            holder.comment.visibility = View.INVISIBLE
            holder.comment.text = " "
            holder.commentOverflow = false
            holder.comment.ellipsize = null
            holder.comment.isSelected = false
        } else {
            holder.comment.visibility = View.VISIBLE
            holder.comment.text = item.comment
            val commentOverflow = if (cellInnerAvailW > 0 && item.comment.length >= 8) {
                holder.comment.paint.measureText(item.comment) > cellInnerAvailW + 1f
            } else {
                false
            }
            holder.commentOverflow = commentOverflow
            holder.comment.ellipsize = if (commentOverflow) TextUtils.TruncateAt.MARQUEE else null
            holder.comment.gravity = if (commentOverflow) Gravity.START or Gravity.CENTER_VERTICAL else Gravity.CENTER
            holder.comment.isSelected = false
        }
        holder.box.setOnClickListener { onPick(item) }
    }

    private fun dp(value: Float): Int = (value * density).toInt()

    private fun sp(value: Float): Float = TypedValue.applyDimension(
        TypedValue.COMPLEX_UNIT_SP,
        value,
        context.resources.displayMetrics,
    )

    private fun withAlpha(color: Int, alpha: Float): Int = Color.argb(
        (alpha * 255).toInt().coerceIn(0, 255),
        Color.red(color),
        Color.green(color),
        Color.blue(color),
    )

    /** 在鍵盤底色上抬一層的表面色：亮色主題往白走，暗色主題往白走一點點。 */
    private fun surfaceOf(canvas: Int, ink: Int): Int {
        val lum = (0.2126f * Color.red(canvas) + 0.7152f * Color.green(canvas) + 0.0722f * Color.blue(canvas)) / 255f
        val target = if (lum > 0.55f) 0xFFFFFFFF.toInt() else Color.WHITE
        val ratio = if (lum > 0.55f) 0.55f else 0.10f
        return Color.argb(
            255,
            blend(Color.red(canvas), Color.red(target), ratio),
            blend(Color.green(canvas), Color.green(target), ratio),
            blend(Color.blue(canvas), Color.blue(target), ratio),
        )
    }

    private fun blend(a: Int, b: Int, ratio: Float): Int =
        (a + (b - a) * ratio).toInt().coerceIn(0, 255)
}
