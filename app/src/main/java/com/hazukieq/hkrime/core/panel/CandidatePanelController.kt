package com.hazukieq.hkrime.core.panel

import android.content.Context
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.view.View
import android.widget.FrameLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.core.graphics.ColorUtils
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.hazukieq.hkrime.R
import com.hazukieq.hkrime.core.multikey.CandidateSelection
import com.hazukieq.hkrime.core.multikey.MultiKeyProfile
import com.hazukieq.hkrime.core.multikey.PhoneticSelection
import com.hazukieq.hkrime.core.panel.PanelTuning
import com.hazukieq.hkrime.data.Config
import com.hazukieq.hkrime.ime.keyboard.KeyboardView
import com.hazukieq.hkrime.ime.text.CandidateGroupAdapter
import com.hazukieq.hkrime.ime.text.CandidatePanelAdapter

/**
 * 通用展開面板 UI 控制器：僅控制展示、活躍組與開合，候選點擊回調 TextInputManager，不訪問引擎。
 * 三路方案（26 鍵直出 / 非客語多鍵 / 客語 12 鍵）共用此 UI，分組與點擊語義由 [TwelveKeySnapshot.mode] 嚴格分流。
 */
class CandidatePanelController(
    private val context: Context,
    private val keyboardView: KeyboardView?,
    private val inputArea: FrameLayout?,
    private val panelRoot: View?,
    groupListView: RecyclerView?,
    private val grid: RecyclerView?,
    private val backspaceView: View? = null,
    private val singleCharToggleView: TextView? = null,
    private val topDivider: View? = null,
    private val railDivider: View? = null,
) {

    val groupAdapter = CandidateGroupAdapter(context) { group -> pickGroup(group) }
    val gridAdapter = CandidatePanelAdapter(context) { item -> onPickCandidate?.invoke(item) }

    /** 點右格候選（index = 全局下標；fallback 時為 -1）。 */
    var onPickCandidate: ((CandidatePanelAdapter.Item) -> Unit)? = null

    /** 沒有任何候選時點 ▼：收起鍵盤。 */
    var onHideKeyboard: (() -> Unit)? = null

    /** 面板右下角的退格鍵（面板展開時鍵盤被蓋住，不收起面板也能刪）。 */
    var onBackspace: (() -> Unit)? = null

    var onConfirmPhonetic: ((String, Boolean, String) -> Unit)? = null

    /** 左列字母行：確認下一段首拼或細化最後一段（同一鍵的另一個字母）。 */
    var onInitialLetter: ((String) -> Unit)? = null

    /** 26 鍵音碼原生左列過濾（設置 librime `hkrime_first_syllable` 並原地重算活躍段）。 */
    var onDirectRailFilter: ((filter: String, reading: String) -> Unit)? = null

    /** 右格滾動到底部後點擊「全部」按鈕：按需懶加載至 [PanelTuning.CONFIRM_ALL_LIMIT]。 */
    var onLoadAll: (() -> Unit)? = null

    private val groupList = groupListView
    private var snapshot: PanelSnapshot = PanelSnapshot.EMPTY
    private val navigation = PanelNavigation()
    private var loadingAll = false
    private var singleCharOnly = false
    private var autoLoadAllKey: String? = null
    private var toggleNormalBg: Int = 0
    private var togglePressedBg: Int = 0
    private var toggleBorder: Int = 0
    private var toggleNormalInk: Int = 0
    private var toggleActiveBg: Int = 0
    private var toggleActiveInk: Int = 0

    init {
        this.groupList?.apply {
            setHasFixedSize(true)
            layoutManager = LinearLayoutManager(context)
            adapter = groupAdapter
            itemAnimator = null
        }
        grid?.apply {
            setHasFixedSize(true)
            // 原生 GridLayoutManager(12) + O(1) SpanSizeLookup：僅測量視口可見卡片，
            // 徹底消除 FlexboxLayoutManager 首幀全量測量生僻字導致的 150~850ms 掉幀。
            layoutManager = GridLayoutManager(context, CandidatePanelAdapter.SPAN_COUNT).apply {
                spanSizeLookup = object : GridLayoutManager.SpanSizeLookup() {
                    override fun getSpanSize(position: Int): Int = gridAdapter.spanSizeFor(position)
                }.apply {
                    isSpanIndexCacheEnabled = true
                }
            }
            adapter = gridAdapter
            itemAnimator = null
        }
        gridAdapter.onLoadAll = { triggerLoadAll() }
        // 退格鍵改為 ACTION_DOWN 即時觸發（並支援長按連刪），消除 OnClickListener 等抬手才響應的 80~150ms 延遲感。
        backspaceView?.setOnTouchListener(object : View.OnTouchListener {
            private var repeating = false
            private val repeatRunnable = object : Runnable {
                override fun run() {
                    if (!repeating) return
                    onBackspace?.invoke()
                    backspaceView.postDelayed(this, 80L)
                }
            }

            override fun onTouch(v: View, event: android.view.MotionEvent): Boolean {
                when (event.actionMasked) {
                    android.view.MotionEvent.ACTION_DOWN -> {
                        v.isPressed = true
                        repeating = true
                        onBackspace?.invoke()
                        v.removeCallbacks(repeatRunnable)
                        v.postDelayed(repeatRunnable, 380L)
                        return true
                    }
                    android.view.MotionEvent.ACTION_UP -> {
                        repeating = false
                        v.removeCallbacks(repeatRunnable)
                        v.isPressed = false
                        v.performClick()
                        return true
                    }
                    android.view.MotionEvent.ACTION_CANCEL -> {
                        repeating = false
                        v.removeCallbacks(repeatRunnable)
                        v.isPressed = false
                        return true
                    }
                }
                return false
            }
        })
        singleCharToggleView?.setOnClickListener {
            singleCharOnly = !singleCharOnly
            if (!singleCharOnly) autoLoadAllKey = null
            updateSingleCharToggleAppearance()
            render(scrollGrid = true, scrollGroups = false)
            maybeAutoLoadAllForSingleChar()
        }
        applyTheme()
    }

    /** 切換配色/主題/深淺模式時即時同步展開面板全部區塊（底色、左列、右格、退格鍵）。 */
    fun applyTheme() {
        val cfg = runCatching { Config.get(context) }.getOrNull()
        val fallbackSurface = ContextCompat.getColor(context, R.color.panel_surface_fallback)
        val fallbackGroup = ContextCompat.getColor(context, R.color.panel_group_bg_fallback)
        val fallbackInk = ContextCompat.getColor(context, R.color.panel_backspace_ink_fallback)

        val canvas = cfg?.getColor("keyboard_back_color") ?: fallbackSurface
        val ink = cfg?.getColor("candidate_text_color")
            ?: cfg?.getColor("key_text_color")
            ?: fallbackInk
        val offKey = cfg?.getColor("off_key_back_color")
        val actionBg = cfg?.getColor("bbs") ?: cfg?.getColor("benter")
        val railBg = when {
            offKey != null && offKey != canvas -> offKey
            actionBg != null && actionBg != canvas -> actionBg
            cfg != null -> ColorUtils.blendARGB(canvas, ink, 0.05f)
            else -> fallbackGroup
        }

        val dividerColor = cfg?.getColor("key_border_color")
            ?.let { ColorUtils.setAlphaComponent(it, 175) }
            ?: ColorUtils.setAlphaComponent(ink, 28)

        panelRoot?.setBackgroundColor(canvas)
        groupList?.setBackgroundColor(railBg)
        topDivider?.setBackgroundColor(dividerColor)
        railDivider?.setBackgroundColor(dividerColor)

        backspaceView?.let { bs ->
            val bsBg = cfg?.getColor("bbs")
                ?: cfg?.getColor("benter")
                ?: cfg?.getColor("off_key_back_color")
                ?: cfg?.getColor("key_back_color")
                ?: railBg
            val bsPressed = ColorUtils.blendARGB(bsBg, ink, 0.14f)
            val bsBorder = cfg?.getColor("key_border_color")
                ?: ColorUtils.setAlphaComponent(ink, 40)
            val bsInk = cfg?.getColor("tbs")
                ?: cfg?.getColor("key_text_color")
                ?: fallbackInk
            bs.background = makeBackspaceBackground(bsBg, bsPressed, bsBorder)
            (bs as? TextView)?.setTextColor(bsInk)
            (bs as? android.widget.ImageView)?.imageTintList =
                android.content.res.ColorStateList.valueOf(bsInk)
            toggleNormalBg = bsBg
            togglePressedBg = bsPressed
            toggleBorder = bsBorder
            toggleNormalInk = bsInk
            val accentBg = cfg?.getColor("hilited_candidate_back_color")
                ?: cfg?.getColor("hilited_key_back_color")
                ?: ColorUtils.blendARGB(bsBg, ink, 0.22f)
            val accentInk = cfg?.getColor("hilited_candidate_text_color")
                ?: cfg?.getColor("hilited_key_text_color")
                ?: if (ColorUtils.calculateLuminance(accentBg) < 0.45) 0xFFFFFFFF.toInt() else 0xFF1A1A1A.toInt()
            toggleActiveBg = accentBg
            toggleActiveInk = accentInk
            updateSingleCharToggleAppearance()
        }

        groupList?.recycledViewPool?.clear()
        grid?.recycledViewPool?.clear()
        groupAdapter.applyTheme()
        gridAdapter.applyTheme()
    }

    private fun updateSingleCharToggleAppearance() {
        val btn = singleCharToggleView ?: return
        if (singleCharOnly) {
            val pressed = ColorUtils.blendARGB(toggleActiveBg, toggleActiveInk, 0.14f)
            btn.background = makeBackspaceBackground(toggleActiveBg, pressed, toggleActiveBg)
            btn.setTextColor(toggleActiveInk)
        } else {
            btn.background = makeBackspaceBackground(toggleNormalBg, togglePressedBg, toggleBorder)
            btn.setTextColor(toggleNormalInk)
        }
    }

    private fun makeBackspaceBackground(normalColor: Int, pressedColor: Int, borderColor: Int): StateListDrawable {
        val density = context.resources.displayMetrics.density
        val corner = 7f * density
        val stroke = (1f * density).toInt().coerceAtLeast(1)
        fun shape(fill: Int) = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = corner
            setColor(fill)
            setStroke(stroke, borderColor)
        }
        return StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_pressed), shape(pressedColor))
            addState(IntArray(0), shape(normalColor))
        }
    }

    val isShown: Boolean get() = panelRoot?.visibility == View.VISIBLE

    fun toggle() {
        if (isShown) {
            hide()
            return
        }
        val hasSomething = snapshot.hasCandidates || snapshot.fallback != null || snapshot.phonetics.isNotEmpty()
        if (!hasSomething) {
            onHideKeyboard?.invoke()
            return
        }
        navigation.resetSelection()
        show()
    }

    fun show() {
        if (snapshot.isEmpty) return
        val height = keyboardView?.let { if (it.height > 0) it.height else it.measuredHeight } ?: 0
        if (height > 0) {
            inputArea?.layoutParams?.let {
                it.height = height
                inputArea.requestLayout()
            }
        }
        keyboardView?.visibility = View.GONE
        panelRoot?.visibility = View.VISIBLE
        render(scrollGrid = true, scrollGroups = true)
    }

    fun hide() {
        panelRoot?.visibility = View.GONE
        keyboardView?.visibility = View.VISIBLE
        inputArea?.layoutParams?.let {
            it.height = FrameLayout.LayoutParams.WRAP_CONTENT
            inputArea.requestLayout()
        }
        groupAdapter.clear()
        gridAdapter.clear()
        navigation.resetSelection()
        loadingAll = false
        autoLoadAllKey = null
        if (singleCharOnly) {
            singleCharOnly = false
            updateSingleCharToggleAppearance()
        }
    }

    private fun triggerLoadAll() {
        if (loadingAll || !snapshot.hasMore) return
        loadingAll = true
        render(scrollGrid = false, scrollGroups = false)
        onLoadAll?.invoke()
    }

    private fun currentLoadAllKey(s: PanelSnapshot): String =
        "${s.contextKey}|${s.phonetics.joinToString(",") { "${it.reading}:${it.initialOnly}" }}|${s.activeRailFilter}"

    /** 單字模式下若引擎仍有更多候選（首屏僅拉前 120 條，可能夾雜大量詞組），自動後台補齊至全量。 */
    private fun maybeAutoLoadAllForSingleChar() {
        if (!singleCharOnly || !isShown || loadingAll || !snapshot.hasMore) return
        val key = currentLoadAllKey(snapshot)
        if (autoLoadAllKey == key) return
        autoLoadAllKey = key
        triggerLoadAll()
    }

    /** 每次按鍵/上屏後由上層調用：整個面板只讀這一份快照。 */
    fun submit(next: PanelSnapshot, preserveReading: Boolean = false) {
        if (isShown && next == snapshot) return
        val prevInput = snapshot.input
        val prevRemaining = snapshot.remaining
        val prevDepth = snapshot.phonetics.size
        val remainingChanged = next.remaining != prevRemaining
        val advanced = next.phonetics != snapshot.phonetics || remainingChanged
        loadingAll = false
        if (remainingChanged && singleCharOnly) {
            singleCharOnly = false
            autoLoadAllKey = null
            updateSingleCharToggleAppearance()
        }
        navigation.submit(next, preserveReading)
        snapshot = next
        if (!next.hasCandidates && next.fallback == null && next.phonetics.isEmpty()) {
            if (isShown) hide()
            return
        }
        if (!isShown) return
        // 右列內容變了（含 26 鍵部分選詞推進音節）就回頂；左列在原碼、剩餘碼或確認層級變化時回頂。
        render(
            scrollGrid = advanced,
            scrollGroups = next.input != prevInput || remainingChanged || next.phonetics.size != prevDepth,
        )
        maybeAutoLoadAllForSingleChar()
    }

    private fun pickGroup(group: CandidateGroupAdapter.GroupItem) {
        val target = navigation.groups.getOrNull(group.index) ?: return
        if (!CandidateSelection.isCurrent(group.contextKey, snapshot.contextKey)) {
            navigation.select(group.index, group.reading, group.contextKey)
            return
        }
        if (snapshot.phoneticNavigation) {
            // 多鍵確認模式（客語 12 鍵 / 非客語 9 鍵）：左列負責把模糊碼確認成確切音節/首字母，
            // 右列內容由快照的推薦組決定，不隨左列點擊切組。
            when {
                target.segment == INITIAL_LETTER_SEGMENT -> onInitialLetter?.invoke(target.reading)
                target.segment == RECOMMEND_SEGMENT -> Unit
                target.reading.isNotBlank() &&
                    MultiKeyProfile.active.isKnownSyllable(target.reading) ->
                    onConfirmPhonetic?.invoke(
                        target.reading,
                        false,
                        CandidateSelection.phoneticContextKey(snapshot.remaining, snapshot.phonetics.size),
                    )
            }
            return
        }
        if (!navigation.select(group.index, group.reading, group.contextKey)) return
        val filter = target.railFilter
        if (filter != null && filter != snapshot.activeRailFilter) {
            // 26 鍵音碼原生左列過濾：先即時高亮左列並交由引擎原地 O(1) 重算活躍段。
            render(scrollGrid = true, scrollGroups = false)
            onDirectRailFilter?.invoke(filter, target.reading)
            return
        }
        // 直出方案切組：只把右格滾到頂，左列保持當前滾動位置。
        render(scrollGrid = true, scrollGroups = false)
    }

    private fun render(scrollGrid: Boolean, scrollGroups: Boolean) {
        val groups = snapshot.groups
        if (groups.isEmpty()) {
            val fallback = snapshot.fallback ?: run {
                groupAdapter.clear()
                gridAdapter.clear()
                return
            }
            groupAdapter.submit(
                listOf(CandidateGroupAdapter.GroupItem(0, "〔${fallback.rawCode}〕…", true)),
            )
            gridAdapter.submit(
                listOf(CandidatePanelAdapter.Item(fallback.letters, "本地原文", -1, contextKey = snapshot.contextKey)),
            )
            groupList?.scrollToPosition(0)
            grid?.scrollToPosition(0)
            return
        }
        val display = navigation.groups
        if (display.isEmpty()) return
        val recommendIndex = display.indexOfFirst { it.segment == RECOMMEND_SEGMENT }
        // 多鍵確認模式右列固定是「當前確認序列的候選」，左列不再顯示冗餘的「推荐」行。
        val gridIndex = if (snapshot.phoneticNavigation && recommendIndex >= 0) recommendIndex
        else navigation.activeIndex
        val lastPhonetic = snapshot.phonetics.lastOrNull()
        val atTail = lastPhonetic != null &&
            PhoneticSelection.pending(snapshot.remaining, snapshot.phonetics).isEmpty()
        val leftItems = display.mapIndexedNotNull { index, group ->
            if (group.segment == RECOMMEND_SEGMENT || group.reading.isBlank()) return@mapIndexedNotNull null
            val isInitialRow = group.segment == INITIAL_LETTER_SEGMENT
            val isSelected = if (snapshot.phoneticNavigation) {
                atTail && (
                    (lastPhonetic!!.initialOnly && isInitialRow && group.reading == lastPhonetic.reading) ||
                        (!lastPhonetic.initialOnly && !isInitialRow && group.reading == lastPhonetic.reading)
                    )
            } else {
                index == navigation.activeIndex
            }
            CandidateGroupAdapter.GroupItem(
                index = index,
                reading = PhoneticDisplayXlit.applyActive(group.reading),
                selected = isSelected,
                count = group.items.size,
                contextKey = snapshot.contextKey,
                targetEnd = group.targetEnd,
            )
        }
        val showRail = leftItems.isNotEmpty()
        groupList?.visibility = if (showRail) View.VISIBLE else View.GONE
        railDivider?.visibility = if (showRail) View.VISIBLE else View.GONE
        groupAdapter.submit(leftItems)
        gridAdapter.setShowComment(true)
        val savedGridAnchor = if (!scrollGrid) {
            (grid?.layoutManager as? GridLayoutManager)?.findFirstVisibleItemPosition()
                ?: RecyclerView.NO_POSITION
        } else {
            RecyclerView.NO_POSITION
        }
        val rawItems = display[gridIndex].items
        val currentItems = if (singleCharOnly) {
            val filtered = rawItems.filter { CandidateRanking.isSingleCjkChar(it.text) }
            if (filtered.isNotEmpty()) filtered else rawItems
        } else {
            rawItems
        }
        val showLoadAll = snapshot.hasMore &&
            (gridIndex == recommendIndex || !snapshot.phoneticNavigation)
        val gridItems = ArrayList<CandidatePanelAdapter.Item>(
            currentItems.size + (if (showLoadAll) 1 else 0),
        )
        currentItems.forEach {
            val displayComment = it.comment.ifEmpty {
                it.inputSpan?.reading?.takeIf { r -> r.isNotBlank() }
                    ?: it.engineSpan?.sourceComment?.let(PanelSnapshotCommon::cleanComment).orEmpty()
            }
            gridItems.add(
                CandidatePanelAdapter.Item(
                    text = it.text,
                    comment = displayComment,
                    index = it.index,
                    segment = it.segment,
                    restCode = it.restCode,
                    contextKey = snapshot.contextKey,
                    inputSpan = it.inputSpan,
                    engineSpan = it.engineSpan,
                    openccModified = it.openccModified,
                ),
            )
        }
        if (showLoadAll) {
            gridItems.add(
                CandidatePanelAdapter.Item(
                    text = if (loadingAll) "加载中…" else "全部",
                    comment = "",
                    index = -1,
                    contextKey = snapshot.contextKey,
                    isLoadAll = true,
                    isLoading = loadingAll,
                ),
            )
        }
        val incremental = gridAdapter.submit(gridItems)
        if (scrollGroups) groupList?.scrollToPosition(0)
        if (scrollGrid) {
            grid?.scrollToPosition(0)
        } else if (!incremental && savedGridAnchor > 0 && savedGridAnchor < gridItems.size) {
            grid?.scrollToPosition(savedGridAnchor)
        }
    }
}
