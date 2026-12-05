package com.hazukieq.hkrime.core.panel

import android.content.Context
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.view.View
import android.widget.FrameLayout
import androidx.core.content.ContextCompat
import androidx.core.graphics.ColorUtils
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.hazukieq.hkrime.R
import com.hazukieq.hkrime.core.multikey.CandidateSelection
import com.hazukieq.hkrime.core.multikey.MultiKeyProfile
import com.hazukieq.hkrime.data.Config
import com.hazukieq.hkrime.ime.keyboard.Keyboard
import com.hazukieq.hkrime.ime.keyboard.KeyboardView
import com.hazukieq.hkrime.ime.text.CandidateGroupAdapter

/**
 * 鍵盤左側動態「拼音推進」列控制器（複用展開面板左列 [CandidateGroupAdapter] 與點擊語義）。
 *
 * 嚴格雙閘門：
 * 1. 僅面向**音碼非 26 鍵**（多鍵 `phoneticNavigation == true` 且非直出方案）；
 * 2. 僅在當前鍵盤配置主動開啟 `syllableSidebar` 時啟用；
 * 3. 無 composing 時自動 `GONE` 露出鍵盤原本左列標點鍵，composing 時動態覆蓋指定行區域並支援上下滾動。
 */
class KeyboardSyllableSidebarController(
    private val context: Context,
    private val keyboardView: KeyboardView?,
    private val sidebarView: RecyclerView?,
) {
    var onConfirmPhonetic: ((String, Boolean, String) -> Unit)? = null
    var onInitialLetter: ((String) -> Unit)? = null

    private val adapter = CandidateGroupAdapter(context, compact = true) { item -> onPick(item) }
    private var currentSnapshot: PanelSnapshot = PanelSnapshot.EMPTY
    private var currentRows: List<SyllableGroup> = emptyList()
    private var lastBounds: Rect? = null
    private var lastInput: String = ""
    private var lastRemaining: String = ""
    private var lastDepth: Int = 0

    init {
        sidebarView?.apply {
            setHasFixedSize(true)
            layoutManager = LinearLayoutManager(context)
            adapter = this@KeyboardSyllableSidebarController.adapter
            itemAnimator = null
            // 防止列表空白處點擊穿透到底下被遮擋的標點鍵
            isClickable = true
        }
        applyTheme()
    }

    fun applyTheme() {
        val view = sidebarView ?: return
        val cfg = runCatching { Config.get(context) }.getOrNull()
        val fallbackSurface = ContextCompat.getColor(context, R.color.panel_surface_fallback)
        val fallbackGroup = ContextCompat.getColor(context, R.color.panel_group_bg_fallback)
        val fallbackInk = ContextCompat.getColor(context, R.color.panel_backspace_ink_fallback)

        val canvas = cfg?.getColor("keyboard_back_color") ?: fallbackSurface
        val ink = cfg?.getColor("candidate_text_color")
            ?: cfg?.getColor("key_text_color")
            ?: fallbackInk
        val offKey = cfg?.getColor("off_key_back_color")
        val bgColor = when {
            offKey != null && offKey != canvas -> offKey
            cfg != null -> ColorUtils.blendARGB(canvas, ink, 0.06f)
            else -> fallbackGroup
        }
        val borderColor = cfg?.getColor("key_border_color")
            ?.let { ColorUtils.setAlphaComponent(it, 160) }
            ?: ColorUtils.setAlphaComponent(ink, 28)

        val density = context.resources.displayMetrics.density
        val radius = (cfg?.getFloat("round_corner") ?: 6f).coerceAtLeast(4f) * density
        view.background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = radius
            setColor(bgColor)
            setStroke((1f * density).toInt().coerceAtLeast(1), borderColor)
        }
        view.recycledViewPool.clear()
        adapter.applyTheme()
    }

    fun hide() {
        val view = sidebarView ?: return
        if (view.visibility != View.GONE) {
            view.visibility = View.GONE
        }
        if (currentRows.isNotEmpty()) {
            currentRows = emptyList()
            adapter.clear()
        }
        lastInput = ""
        lastRemaining = ""
        lastDepth = 0
    }

    /**
     * 按雙閘門與當前快照刷新左側動態推進列。
     */
    fun sync(
        snapshot: PanelSnapshot,
        keyboard: Keyboard?,
        isNon26Phonetic: Boolean,
        panelShown: Boolean,
    ) {
        val view = sidebarView ?: return
        if (panelShown || !isNon26Phonetic || !snapshot.phoneticNavigation || snapshot.isEmpty) {
            hide()
            return
        }
        if (keyboard == null || !keyboard.isSyllableSidebarEnabled) {
            hide()
            return
        }
        val rows = snapshot.sidebarGroups
        if (rows.isEmpty()) {
            hide()
            return
        }
        val rect = keyboard.computeLeftSidebarRect()
        if (rect == null || rect.width() <= 0 || rect.height() <= 0) {
            hide()
            return
        }

        val padLeft = keyboardView?.paddingLeft ?: 0
        val padTop = keyboardView?.paddingTop ?: 0
        val targetRect = Rect(
            rect.left + padLeft,
            rect.top + padTop,
            rect.right + padLeft,
            rect.bottom + padTop,
        )
        if (lastBounds != targetRect) {
            lastBounds = targetRect
            val lp = (view.layoutParams as? FrameLayout.LayoutParams)
                ?: FrameLayout.LayoutParams(targetRect.width(), targetRect.height())
            lp.width = targetRect.width()
            lp.height = targetRect.height()
            lp.leftMargin = targetRect.left
            lp.topMargin = targetRect.top
            view.layoutParams = lp
            adapter.setCompactWidthPx(targetRect.width())
        }

        val shouldScrollTop =
            snapshot.input != lastInput ||
                snapshot.remaining != lastRemaining ||
                snapshot.phonetics.size != lastDepth
        currentSnapshot = snapshot
        currentRows = rows
        lastInput = snapshot.input
        lastRemaining = snapshot.remaining
        lastDepth = snapshot.phonetics.size

        val selectedInitial = snapshot.initial
        val items = rows.mapIndexed { idx, group ->
            val selected =
                group.segment == INITIAL_LETTER_SEGMENT &&
                    selectedInitial != null &&
                    group.reading == selectedInitial
            CandidateGroupAdapter.GroupItem(
                index = idx,
                reading = group.reading,
                selected = selected,
                count = 0,
                contextKey = snapshot.contextKey,
            )
        }
        adapter.submit(items)
        if (view.visibility != View.VISIBLE) {
            view.visibility = View.VISIBLE
        }
        if (shouldScrollTop) {
            view.scrollToPosition(0)
        }
    }

    private fun onPick(item: CandidateGroupAdapter.GroupItem) {
        val target = currentRows.getOrNull(item.index) ?: return
        if (!CandidateSelection.isCurrent(item.contextKey, currentSnapshot.contextKey)) return
        when {
            target.segment == INITIAL_LETTER_SEGMENT -> onInitialLetter?.invoke(target.reading)
            target.reading.isNotBlank() && MultiKeyProfile.active.isKnownSyllable(target.reading) ->
                onConfirmPhonetic?.invoke(target.reading, false, item.contextKey)
        }
    }
}
