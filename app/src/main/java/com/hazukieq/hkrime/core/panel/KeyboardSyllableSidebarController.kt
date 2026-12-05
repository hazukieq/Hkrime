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
 * 鍵盤左側「拼音推進 / 標點」常駐強制覆蓋列控制器（複用展開面板左列 [CandidateGroupAdapter] 與點擊語義）。
 *
 * 設計原則：
 * 1. 只要當前鍵盤主動開啟 `syllableSidebar` 且未打開全屏覆蓋面板，該列**始終強制覆蓋**指定行區域，
 *    空閒態（標點列表）與輸入態（音節推進列表）使用完全同一套容器與行項 UI，零跳變、零視覺差異；
 * 2. 僅在非 26 鍵音碼且有 composing 音節推進項時切換為音節列表，其餘時刻平滑顯示可滾動常用標點列表。
 */
class KeyboardSyllableSidebarController(
    private val context: Context,
    private val keyboardView: KeyboardView?,
    private val sidebarView: RecyclerView?,
) {
    var onConfirmPhonetic: ((String, Boolean, String) -> Unit)? = null
    var onInitialLetter: ((String) -> Unit)? = null
    var onCommitPunctuation: ((String) -> Unit)? = null

    private val adapter = CandidateGroupAdapter(context, compact = true) { item -> onPick(item) }
    private var currentSnapshot: PanelSnapshot = PanelSnapshot.EMPTY
    private var currentRows: List<SyllableGroup> = emptyList()
    private var currentIdlePuncts: List<String> = emptyList()
    private var showingSyllables: Boolean = false
    private var lastBounds: Rect? = null
    private var lastInput: String = ""
    private var lastRemaining: String = ""
    private var lastDepth: Int = 0
    private var lastKeyboard: Keyboard? = null

    companion object {
        private val DEFAULT_IDLE_PUNCTS = listOf(
            "，", "。", "？", "！", "、", "：", "；", "……", "“", "”", "（", "）", "—", "~", "@", "#", "-",
        )
    }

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
        if (currentRows.isNotEmpty() || currentIdlePuncts.isNotEmpty()) {
            currentRows = emptyList()
            currentIdlePuncts = emptyList()
            adapter.clear()
        }
        showingSyllables = false
        lastInput = ""
        lastRemaining = ""
        lastDepth = 0
        lastKeyboard = null
    }

    /**
     * 按當前鍵盤與快照刷新左側常駐強制覆蓋列：
     * - 鍵盤開啟 `syllableSidebar` 且無全屏面板遮擋時始終顯示同一套 UI；
     * - 非 26 鍵音碼輸入態顯示音節推進，空閒態顯示可滾動標點列表。
     */
    fun sync(
        snapshot: PanelSnapshot,
        keyboard: Keyboard?,
        isNon26Phonetic: Boolean,
        panelShown: Boolean,
    ) {
        val view = sidebarView ?: return
        if (panelShown || keyboard == null || !keyboard.isSyllableSidebarEnabled) {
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

        val rows = if (isNon26Phonetic && snapshot.phoneticNavigation && !snapshot.isEmpty) {
            snapshot.sidebarGroups
        } else {
            emptyList()
        }

        if (rows.isNotEmpty()) {
            val shouldScrollTop =
                !showingSyllables ||
                    snapshot.input != lastInput ||
                    snapshot.remaining != lastRemaining ||
                    snapshot.phonetics.size != lastDepth
            showingSyllables = true
            currentSnapshot = snapshot
            currentRows = rows
            lastInput = snapshot.input
            lastRemaining = snapshot.remaining
            lastDepth = snapshot.phonetics.size
            lastKeyboard = keyboard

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
        } else {
            val puncts = buildIdlePuncts(keyboard)
            val shouldScrollTop = showingSyllables || lastKeyboard !== keyboard || currentIdlePuncts != puncts
            showingSyllables = false
            currentSnapshot = PanelSnapshot.EMPTY
            currentRows = emptyList()
            currentIdlePuncts = puncts
            lastInput = ""
            lastRemaining = ""
            lastDepth = 0
            lastKeyboard = keyboard

            val items = puncts.mapIndexed { idx, symbol ->
                CandidateGroupAdapter.GroupItem(
                    index = idx,
                    reading = symbol,
                    selected = false,
                    count = 0,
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
    }

    private fun buildIdlePuncts(keyboard: Keyboard): List<String> {
        val out = LinkedHashSet<String>(DEFAULT_IDLE_PUNCTS.size + 4)
        keyboard.leftSidebarIdleLabels.forEach { label ->
            if (label.isNotBlank()) out.add(label)
        }
        out.addAll(DEFAULT_IDLE_PUNCTS)
        return out.toList()
    }

    private fun onPick(item: CandidateGroupAdapter.GroupItem) {
        if (!showingSyllables) {
            currentIdlePuncts.getOrNull(item.index)?.let { onCommitPunctuation?.invoke(it) }
            return
        }
        val target = currentRows.getOrNull(item.index) ?: return
        if (!CandidateSelection.isCurrent(item.contextKey, currentSnapshot.contextKey)) return
        when {
            target.segment == INITIAL_LETTER_SEGMENT -> onInitialLetter?.invoke(target.reading)
            target.reading.isNotBlank() && MultiKeyProfile.active.isKnownSyllable(target.reading) ->
                onConfirmPhonetic?.invoke(target.reading, false, item.contextKey)
        }
    }
}
