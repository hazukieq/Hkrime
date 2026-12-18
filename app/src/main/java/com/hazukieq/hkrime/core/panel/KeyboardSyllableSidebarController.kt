package com.hazukieq.hkrime.core.panel

import android.content.Context
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.view.View
import android.widget.FrameLayout
import androidx.core.content.ContextCompat
import androidx.core.graphics.ColorUtils
import androidx.core.view.ViewCompat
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
    var onPressFeedback: (() -> Unit)? = null

    private val adapter = CandidateGroupAdapter(
        context = context,
        compact = true,
        onTouchDown = { onPressFeedback?.invoke() },
    ) { item -> onPick(item) }
    private var currentSnapshot: PanelSnapshot = PanelSnapshot.EMPTY
    private var currentRows: List<SyllableGroup> = emptyList()
    private var showingSyllables: Boolean = false
    private var lastBounds: Rect? = null
    private var lastInput: String = ""
    private var lastRemaining: String = ""
    private var lastDepth: Int = 0
    private var lastKeyboard: Keyboard? = null

    companion object {
        /** 非 26 鍵左側固定可滾動標點列表（不在自定義鍵盤佈局範圍內）。 */
        private val FIXED_IDLE_PUNCTS = listOf(
            "，", "。", "？", "！", "、", "：", "；", "……", "“", "”", "（", "）", "—", "~", "@", "#", "-",
        )
        private val FIXED_IDLE_ITEMS = FIXED_IDLE_PUNCTS.mapIndexed { idx, symbol ->
            CandidateGroupAdapter.GroupItem(
                index = idx,
                reading = symbol,
                selected = false,
                count = 0,
            )
        }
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

    private var lastCornerRadiusPx: Float = -1f

    fun applyTheme(cornerRadiusPx: Float? = null) {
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
        val isDark = ColorUtils.calculateLuminance(canvas) < 0.4
        val lipColor = if (isDark) {
            ColorUtils.setAlphaComponent(0xFF000000.toInt(), 110)
        } else {
            ColorUtils.setAlphaComponent(0xFF000000.toInt(), 42)
        }

        val density = context.resources.displayMetrics.density
        val lipPx = Math.max(1, Math.round(1.0f * density))
        // 與 KeyboardView 畫鍵帽使用完全同一像素單位的 round_corner（不再重複乘 density）
        val radius = (cornerRadiusPx ?: cfg?.getFloat("round_corner") ?: (5f * density)).coerceAtLeast(2f)
        lastCornerRadiusPx = radius

        val lipLayer = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = radius
            setColor(lipColor)
        }
        val surfaceLayer = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = radius
            setColor(bgColor)
        }
        val layered = LayerDrawable(arrayOf(lipLayer, surfaceLayer)).apply {
            setLayerInset(0, 0, lipPx, 0, 0)
            setLayerInset(1, 0, 0, 0, lipPx)
        }
        view.background = layered
        view.recycledViewPool.clear()
        adapter.applyTheme()
    }

    fun hide() {
        val view = sidebarView ?: return
        if (view.visibility != View.GONE) {
            view.visibility = View.GONE
        }
        if (currentRows.isNotEmpty() || lastKeyboard != null) {
            currentRows = emptyList()
            adapter.clear()
        }
        showingSyllables = false
        lastInput = ""
        lastRemaining = ""
        lastDepth = 0
        lastKeyboard = null
    }

    /**
     * 作為標準非 26 鍵鍵盤本體的原生左側固定列：
     * - 只要當前鍵盤具備左側固定列（`isSyllableSidebarEnabled`），始終與 `KeyboardView` 同生共死（由 Z-order 自然被上層全屏面板覆蓋，不再隨面板開合反覆 GONE/VISIBLE）；
     * - 非 26 鍵音碼輸入態顯示音節推進，其餘時刻顯示固定可滾動標點列表。
     */
    fun sync(
        snapshot: PanelSnapshot,
        keyboard: Keyboard?,
        isNon26Phonetic: Boolean,
    ) {
        val view = sidebarView ?: return
        if (keyboard == null || !keyboard.isSyllableSidebarEnabled) {
            hide()
            return
        }
        val rect = keyboard.leftSidebarRect
        if (rect == null || rect.width() <= 0 || rect.height() <= 0) {
            hide()
            return
        }

        val rows = if (isNon26Phonetic && snapshot.phoneticNavigation && !snapshot.isEmpty) {
            snapshot.sidebarGroups
        } else {
            emptyList()
        }

        // O(1) 空閒態熱路徑：鍵盤未變、本就在顯示固定標點列表且無新音節，直接跳過全部佈局與適配器工作。
        if (!showingSyllables && rows.isEmpty() && lastKeyboard === keyboard && view.visibility == View.VISIBLE) {
            return
        }

        val density = context.resources.displayMetrics.density
        val lipPx = Math.max(1, Math.round(1.0f * density))
        val padLeft = keyboardView?.paddingLeft ?: 0
        val padTop = keyboardView?.paddingTop ?: 0
        val targetRect = Rect(
            rect.left + padLeft,
            rect.top + padTop,
            rect.right + padLeft,
            rect.bottom + padTop + lipPx,
        )
        if (keyboard.roundCorner > 0f && keyboard.roundCorner != lastCornerRadiusPx) {
            applyTheme(keyboard.roundCorner)
        }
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
            val innerH = (rect.height() - view.paddingTop - view.paddingBottom).coerceAtLeast(0)
            if (innerH > 0) {
                // 遵循 Material Design 3 (48dp) / Apple HIG (44pt) 最小觸控目標高度規範：
                // 每行不低於 48dp，同時露出第 4 項微邊緣作為自然滾動視覺暗示。
                val minTargetPx = Math.round(48f * density)
                adapter.setCompactItemHeightPx(maxOf(minTargetPx, innerH / 4))
            }
            // 向 Android 10+ 系統聲明左側欄為返回手勢排除區，防止左緣點擊/滾動被系統返回攔截
            ViewCompat.setSystemGestureExclusionRects(
                view,
                listOf(Rect(0, 0, targetRect.width(), targetRect.height())),
            )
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

            val lastPhonetic = snapshot.phonetics.lastOrNull()
            val atTail = snapshot.remaining.trim { it == '\'' || it.isWhitespace() }.let { rem ->
                val confirmedLen = snapshot.phonetics.sumOf { sel ->
                    sel.code.count { c -> c != '\'' && !c.isWhitespace() }
                }
                lastPhonetic != null && rem.length == confirmedLen
            }
            val phoneticKey = CandidateSelection.phoneticContextKey(snapshot.remaining, snapshot.phonetics.size)
            val items = rows.mapIndexed { idx, group ->
                val isInitialRow = group.segment == INITIAL_LETTER_SEGMENT
                val selected = atTail && (
                    (lastPhonetic!!.initialOnly && isInitialRow && group.reading == lastPhonetic.reading) ||
                        (!lastPhonetic.initialOnly && !isInitialRow && group.reading == lastPhonetic.reading)
                    )
                CandidateGroupAdapter.GroupItem(
                    index = idx,
                    reading = PhoneticDisplayXlit.applyActive(group.reading),
                    selected = selected,
                    count = 0,
                    contextKey = phoneticKey,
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
            val shouldScrollTop = showingSyllables || lastKeyboard !== keyboard
            showingSyllables = false
            currentSnapshot = PanelSnapshot.EMPTY
            currentRows = emptyList()
            lastInput = ""
            lastRemaining = ""
            lastDepth = 0
            lastKeyboard = keyboard

            adapter.submit(FIXED_IDLE_ITEMS)
            if (view.visibility != View.VISIBLE) {
                view.visibility = View.VISIBLE
            }
            if (shouldScrollTop) {
                view.scrollToPosition(0)
            }
        }
    }

    private fun onPick(item: CandidateGroupAdapter.GroupItem) {
        if (!showingSyllables) {
            FIXED_IDLE_PUNCTS.getOrNull(item.index)?.let { onCommitPunctuation?.invoke(it) }
            return
        }
        val target = currentRows.getOrNull(item.index) ?: return
        val expectedKey = CandidateSelection.phoneticContextKey(
            currentSnapshot.remaining,
            currentSnapshot.phonetics.size,
        )
        if (!CandidateSelection.isCurrent(item.contextKey, expectedKey)) return
        when {
            target.segment == INITIAL_LETTER_SEGMENT -> onInitialLetter?.invoke(target.reading)
            target.reading.isNotBlank() && MultiKeyProfile.active.isKnownSyllable(target.reading) ->
                onConfirmPhonetic?.invoke(target.reading, false, item.contextKey)
        }
    }
}
