package com.hazukieq.hkrime.ime.clipboard

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.graphics.ColorUtils
import androidx.core.widget.ImageViewCompat
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.hazukieq.hkrime.R
import com.hazukieq.hkrime.data.Config

/**
 * 原生剪切板面板（与快捷面板保持一致的 Apple 极简卡片美学）：
 * - 顶部 44dp 清爽导航栏 + 柔色胶囊操作按钮；
 * - 无生硬黑框的 12dp 圆角卡片；置顶项以左侧 3dp 强调竖条 + 柔色底提示；
 * - 右侧置顶/删除采用无框圆形触控按钮，告别沉重灰方块堆砌。
 */
class ClipboardPanelController(
    private val context: Context,
    private val store: ClipboardStore,
    private val keyboardView: View,
    private val inputArea: ViewGroup,
    private val panelRoot: View,
    private val btnBack: View,
    private val iconBack: ImageView,
    private val titleBack: TextView,
    private val btnClear: TextView,
    private val clearConfirmBar: View,
    private val clearConfirmLabel: TextView,
    private val btnClearCancel: TextView,
    private val btnClearOk: TextView,
    private val topDivider: View,
    private val listView: RecyclerView,
    private val emptyView: LinearLayout,
    private val emptyTitle: TextView,
    private val emptyHint: TextView,
) {
    var onCommitText: ((String) -> Unit)? = null
    var onDismissed: (() -> Unit)? = null

    val isShown: Boolean get() = panelRoot.visibility == View.VISIBLE

    private var entries: List<ClipboardStore.Entry> = emptyList()
    private val adapter = ClipboardAdapter()
    private var confirmingClear: Boolean = false

    private var panelBgColor: Int = 0xFFD2D5DC.toInt()
    private var cardBgColor: Int = 0xFFFFFFFF.toInt()
    private var textColor: Int = 0xFF141519.toInt()
    private var subTextColor: Int = 0xFF727680.toInt()
    private var accentColor: Int = 0xFF007AFF.toInt()
    private var softActionBg: Int = 0x1A000000
    private val dangerColor: Int = 0xFFFF3B30.toInt()

    init {
        listView.layoutManager = LinearLayoutManager(context)
        listView.adapter = adapter
        listView.itemAnimator = null

        btnBack.setOnClickListener { hide() }
        btnClear.setOnClickListener {
            if (!store.hasUnpinned()) return@setOnClickListener
            confirmingClear = true
            updateClearBarVisibility()
        }
        btnClearCancel.setOnClickListener {
            confirmingClear = false
            updateClearBarVisibility()
        }
        btnClearOk.setOnClickListener {
            confirmingClear = false
            store.clearUnpinned(context)
            refresh()
        }
        applyTheme()
    }

    fun applyTheme() {
        val cfg = runCatching { Config.get(context) }.getOrNull()
        panelBgColor = cfg?.getColor("keyboard_back_color") ?: 0xFFD2D5DC.toInt()
        cardBgColor = cfg?.getColor("key_back_color") ?: 0xFFFFFFFF.toInt()
        textColor = cfg?.getColor("key_text_color") ?: 0xFF141519.toInt()
        subTextColor = ColorUtils.setAlphaComponent(textColor, 140)
        accentColor = cfg?.getColor("hilited_key_back_color") ?: 0xFF007AFF.toInt()
        softActionBg = ColorUtils.setAlphaComponent(textColor, 20)

        panelRoot.setBackgroundColor(panelBgColor)
        titleBack.setTextColor(textColor)
        ImageViewCompat.setImageTintList(iconBack, ColorStateList.valueOf(textColor))
        topDivider.setBackgroundColor(ColorUtils.setAlphaComponent(textColor, 22))

        btnClear.setTextColor(subTextColor)
        btnClear.background = makeCardBackground(softActionBg, 0, dp(14).toFloat())

        clearConfirmLabel.setTextColor(subTextColor)
        btnClearCancel.setTextColor(textColor)
        btnClearCancel.background = makeCardBackground(softActionBg, 0, dp(14).toFloat())
        btnClearOk.setTextColor(Color.WHITE)
        btnClearOk.background = makeCardBackground(dangerColor, 0, dp(14).toFloat())

        emptyTitle.setTextColor(textColor)
        emptyHint.setTextColor(subTextColor)

        listView.recycledViewPool.clear()
        adapter.notifyDataSetChanged()
    }

    fun show() {
        confirmingClear = false
        store.syncFromSystem(context)
        applyTheme()
        refresh()

        val kbHeight = when {
            keyboardView.height > 0 -> keyboardView.height
            keyboardView.measuredHeight > 0 -> keyboardView.measuredHeight
            else -> dp(252)
        }
        inputArea.layoutParams?.let { lp ->
            lp.height = kbHeight
            inputArea.requestLayout()
        }
        panelRoot.layoutParams?.let { lp ->
            lp.height = FrameLayout.LayoutParams.MATCH_PARENT
            panelRoot.requestLayout()
        }

        keyboardView.visibility = View.GONE
        panelRoot.visibility = View.VISIBLE
        listView.scrollToPosition(0)
    }

    fun hide() {
        if (!isShown) return
        confirmingClear = false
        panelRoot.visibility = View.GONE
        keyboardView.visibility = View.VISIBLE
        inputArea.layoutParams?.let { lp ->
            lp.height = ViewGroup.LayoutParams.WRAP_CONTENT
            inputArea.requestLayout()
        }
        onDismissed?.invoke()
    }

    fun toggle() {
        if (isShown) hide() else show()
    }

    fun refresh() {
        entries = store.entries()
        adapter.notifyDataSetChanged()
        val isEmpty = entries.isEmpty()
        listView.visibility = if (isEmpty) View.GONE else View.VISIBLE
        emptyView.visibility = if (isEmpty) View.VISIBLE else View.GONE
        if (!store.hasUnpinned()) confirmingClear = false
        updateClearBarVisibility()
    }

    private fun updateClearBarVisibility() {
        val canClear = store.hasUnpinned()
        btnClear.visibility = if (canClear && !confirmingClear) View.VISIBLE else View.GONE
        clearConfirmBar.visibility = if (canClear && confirmingClear) View.VISIBLE else View.GONE
    }

    private inner class ClipboardAdapter : RecyclerView.Adapter<ClipboardAdapter.VH>() {

        inner class VH(
            val card: LinearLayout,
            val pinIndicator: View,
            val bodyText: TextView,
            val btnPin: ImageView,
            val btnDelete: ImageView,
        ) : RecyclerView.ViewHolder(card)

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
            val card = LinearLayout(parent.context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                layoutParams = RecyclerView.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ).apply {
                    bottomMargin = dp(8)
                }
                setPadding(dp(12), dp(11), dp(8), dp(11))
                isClickable = true
                isFocusable = true
            }

            // 置顶项左侧 3dp 柔圆强调竖条
            val pinIndicator = View(parent.context).apply {
                layoutParams = LinearLayout.LayoutParams(dp(3), dp(24)).apply {
                    marginEnd = dp(9)
                }
                visibility = View.GONE
            }

            val bodyText = TextView(parent.context).apply {
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginEnd = dp(6)
                }
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                maxLines = 3
                ellipsize = TextUtils.TruncateAt.END
                setLineSpacing(dp(2).toFloat(), 1f)
            }

            fun actionIcon(resId: Int, desc: String): ImageView = ImageView(parent.context).apply {
                layoutParams = LinearLayout.LayoutParams(dp(34), dp(34)).apply {
                    marginStart = dp(2)
                }
                scaleType = ImageView.ScaleType.CENTER_INSIDE
                setPadding(dp(8), dp(8), dp(8), dp(8))
                setImageResource(resId)
                contentDescription = desc
                isClickable = true
                isFocusable = true
            }

            val btnPin = actionIcon(R.drawable.ic_clip_pin, "置顶")
            val btnDelete = actionIcon(R.drawable.ic_clip_delete, "删除")

            card.addView(pinIndicator)
            card.addView(bodyText)
            card.addView(btnPin)
            card.addView(btnDelete)
            return VH(card, pinIndicator, bodyText, btnPin, btnDelete)
        }

        override fun getItemCount(): Int = entries.size

        override fun onBindViewHolder(holder: VH, position: Int) {
            val item = entries[position]
            val bg = if (item.pinned) {
                ColorUtils.blendARGB(cardBgColor, accentColor, 0.06f)
            } else {
                cardBgColor
            }
            holder.card.background = makeCardBackground(bg, 0, dp(12).toFloat())

            holder.bodyText.setTextColor(textColor)
            holder.bodyText.text = item.text.trim()

            if (item.pinned) {
                holder.pinIndicator.visibility = View.VISIBLE
                holder.pinIndicator.background = GradientDrawable().apply {
                    cornerRadius = dp(2).toFloat()
                    setColor(accentColor)
                }
            } else {
                holder.pinIndicator.visibility = View.GONE
            }

            val pinTint = if (item.pinned) accentColor else subTextColor
            val pinIdleBg = if (item.pinned) ColorUtils.setAlphaComponent(accentColor, 22) else Color.TRANSPARENT
            ImageViewCompat.setImageTintList(holder.btnPin, ColorStateList.valueOf(pinTint))
            holder.btnPin.background = makeCircleActionBackground(pinIdleBg)

            ImageViewCompat.setImageTintList(holder.btnDelete, ColorStateList.valueOf(subTextColor))
            holder.btnDelete.background = makeCircleActionBackground(Color.TRANSPARENT)

            holder.card.setOnClickListener {
                onCommitText?.invoke(item.text)
            }
            holder.btnPin.setOnClickListener {
                if (store.togglePin(item.id)) refresh()
            }
            holder.btnDelete.setOnClickListener {
                if (store.delete(item.id, context)) refresh()
            }
        }
    }

    private fun makeCircleActionBackground(normalColor: Int): StateListDrawable {
        val pressedColor = ColorUtils.setAlphaComponent(textColor, 26)
        fun shape(fill: Int) = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(fill)
        }
        return StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_pressed), shape(pressedColor))
            addState(IntArray(0), shape(normalColor))
        }
    }

    private fun makeCardBackground(normalColor: Int, strokeColor: Int, radiusPx: Float): StateListDrawable {
        val pressedColor = ColorUtils.blendARGB(normalColor, textColor, 0.10f)
        val strokePx = if (strokeColor != 0) dp(1).coerceAtLeast(1) else 0
        fun shape(fill: Int) = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = radiusPx
            setColor(fill)
            if (strokePx > 0) setStroke(strokePx, strokeColor)
        }
        return StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_pressed), shape(pressedColor))
            addState(IntArray(0), shape(normalColor))
        }
    }

    private fun dp(value: Int): Int =
        TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            value.toFloat(),
            context.resources.displayMetrics,
        ).toInt()

    companion object {
        fun isClipboardSelect(select: String?): Boolean {
            if (select.isNullOrBlank()) return false
            val s = select.trim().lowercase()
            return s == "clipboard" || s == "clipboard_panel"
        }
    }
}
