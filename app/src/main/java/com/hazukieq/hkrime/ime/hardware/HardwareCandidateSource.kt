package com.hazukieq.hkrime.ime.hardware

import android.view.KeyEvent
import com.hazukieq.hkrime.core.Rime
import com.hazukieq.hkrime.core.panel.CandidateItem
import com.hazukieq.hkrime.core.panel.DirectPanelSnapshotBuilder
import com.hazukieq.hkrime.core.panel.EngineLocalState
import com.hazukieq.hkrime.core.panel.InputPipeline
import com.hazukieq.hkrime.core.panel.NeuralLmReranker
import com.hazukieq.hkrime.core.panel.PanelTuning
import com.hazukieq.hkrime.core.panel.TableRailMode

/**
 * 物理鍵盤候選浮窗的數據源基類：
 * 嚴格隔離「原生 Rime 分頁」與「統一抽象層（RecommendationLayer）編排」兩條路線。
 */
abstract class HardwareCandidateSource {

    /** 構建當前頁的浮窗候選模型（在引擎鎖外或由調用方保證執行緒安全）。 */
    abstract fun buildPage(): HardwareEnginePage

    /** 選中當前頁的第 [slotIndex] 槽位（0-based），回傳是否成功選詞。 */
    abstract fun selectSlot(slotIndex: Int): Boolean

    /**
     * 攔截組字態下的候選導航/選詞鍵（翻頁、上下移動高亮、數字鍵選詞、空格確認）。
     * @return `true` 表示已消費並需刷新浮窗/上屏；`false` 表示交還給原生 `Rime.onKey`。
     */
    open fun handleComposingKey(event: KeyEvent, vertical: Boolean = false): KeyAction = KeyAction.PASS_THROUGH

    /** 點擊浮窗「下一頁」按鈕。回傳 `true` 表示本源已處理並只需刷新 UI。 */
    open fun nextPage(): Boolean = false

    /** 退出組字或切換方案時清空內部緩存。 */
    open fun reset() {}

    enum class KeyAction {
        /** 未消費，交由 `Rime.onKey` 處理。 */
        PASS_THROUGH,
        /** 已更新頁碼或高亮，只需刷新浮窗，無需提交文本。 */
        REFRESH_ONLY,
        /** 已觸發選詞，需提交 Rime 文本並刷新組字態。 */
        COMMITTED,
    }

    companion object {
        /** 音碼 / 雙拼方案走統一抽象層；碼表 / 形碼 / 通用直出方案保持原生分頁隔離。 */
        fun shouldUseUnifiedLayer(pipeline: InputPipeline): Boolean =
            pipeline == InputPipeline.PHONETIC_QWERTY || pipeline == InputPipeline.DOUBLE_PINYIN
    }
}

/**
 * 原生 Rime 分頁候選源：
 * 直接讀取 `Rime.getCandidates()` 與 `Rime.selectCandidate(slotIndex)`，
 * 供碼表（五筆/倉頡/拆字）及非音碼直出方案使用，完全保留桌面 Rime 原生分頁行為。
 */
class NativePagedHardwareCandidateSource : HardwareCandidateSource() {

    override fun buildPage(): HardwareEnginePage {
        val cands = Rime.getCandidates() ?: return HardwareEnginePage.EMPTY
        val items = ArrayList<HardwareEnginePage.Item>(cands.size)
        for (c in cands) {
            if (c == null) continue
            items.add(
                HardwareEnginePage.Item(
                    text = c.text.orEmpty(),
                    comment = c.comment?.trim().orEmpty(),
                    openccModified = c.opencc_modified,
                ),
            )
        }
        val labels = Rime.getSelectLabels()?.toList().orEmpty()
        return HardwareEnginePage(
            items = items,
            highlightedIndex = Rime.getCandHighlightIndex(),
            pageNo = Rime.getMenuPageNo(),
            isLastPage = Rime.isMenuLastPage(),
            selectLabels = labels,
        )
    }

    override fun selectSlot(slotIndex: Int): Boolean = Rime.selectCandidate(slotIndex)

    override fun handleComposingKey(event: KeyEvent, vertical: Boolean): KeyAction {
        if (!vertical || event.isCtrlPressed || event.isAltPressed || event.isMetaPressed || event.isShiftPressed) {
            return KeyAction.PASS_THROUGH
        }
        return when (event.keyCode) {
            KeyEvent.KEYCODE_DPAD_RIGHT -> {
                Rime.onKey(com.hazukieq.hkrime.ime.keyboard.Event.getRimeEvent(KeyEvent.KEYCODE_PAGE_DOWN, 0))
                KeyAction.REFRESH_ONLY
            }
            KeyEvent.KEYCODE_DPAD_LEFT -> {
                Rime.onKey(com.hazukieq.hkrime.ime.keyboard.Event.getRimeEvent(KeyEvent.KEYCODE_PAGE_UP, 0))
                KeyAction.REFRESH_ONLY
            }
            else -> KeyAction.PASS_THROUGH
        }
    }
}

/**
 * 接入統一抽象層（[DirectPanelSnapshotBuilder] + `RecommendationLayer.direct`）的物理鍵盤候選源：
 * - 複用 26 鍵全拼/雙拼同一套推薦編排（覆蓋全碼整句 ≤2、淘汰半截拼句、詞長配額、OpenCC 顏文字沉底）；
 * - 內部維護抽象層分頁與高亮槽位，翻頁至首屏末尾時按需懶加載至 [PanelTuning.CONFIRM_ALL_LIMIT]；
 * - 數字鍵 / 空格 / 鼠標點擊按真實全局下標 `Rime.select_candidate(item.index)` 選詞，
 *   並同步上報 [NeuralLmReranker.onCandidatePicked] 觸發端側上下文級糾錯學習。
 */
class UnifiedHardwareCandidateSource : HardwareCandidateSource() {

    private var cachedContextKey: String = ""
    private var cachedSchemaId: String = ""
    private var cachedItems: List<CandidateItem> = emptyList()
    private var hasMoreEngine: Boolean = false
    private var loadedAll: Boolean = false
    private var pageSize: Int = DEFAULT_PAGE_SIZE
    private var selectLabels: List<String> = DEFAULT_LABELS
    private var pageNo: Int = 0
    private var highlightedSlot: Int = 0

    override fun reset() {
        cachedContextKey = ""
        cachedSchemaId = ""
        cachedItems = emptyList()
        hasMoreEngine = false
        loadedAll = false
        pageNo = 0
        highlightedSlot = 0
    }

    override fun buildPage(): HardwareEnginePage {
        ensureSynced(forceLoadAll = false)
        if (cachedItems.isEmpty()) return HardwareEnginePage.EMPTY
        val slice = HardwareCandidatePagination.slice(
            totalCount = cachedItems.size,
            pageSize = pageSize,
            pageNo = pageNo,
            highlightedSlot = highlightedSlot,
            hasMoreEngine = hasMoreEngine,
        )
        pageNo = slice.pageNo
        highlightedSlot = slice.highlightedSlot
        val items = ArrayList<HardwareEnginePage.Item>(slice.endExclusive - slice.startIndex)
        for (i in slice.startIndex until slice.endExclusive) {
            val c = cachedItems[i]
            items.add(
                HardwareEnginePage.Item(
                    text = c.text,
                    comment = c.comment,
                    openccModified = c.openccModified,
                ),
            )
        }
        return HardwareEnginePage(
            items = items,
            highlightedIndex = slice.highlightedSlot,
            pageNo = slice.pageNo,
            isLastPage = slice.isLastPage,
            selectLabels = selectLabels,
        )
    }

    override fun selectSlot(slotIndex: Int): Boolean {
        ensureSynced(forceLoadAll = false)
        val globalPos = pageNo * pageSize + slotIndex
        val item = cachedItems.getOrNull(globalPos) ?: return false
        if (item.index < 0) {
            Rime.commitComposition()
            return true
        }
        if (item.index > 0) {
            val topText = cachedItems.firstOrNull()?.text
            if (topText != null && topText.length == item.text.length && topText != item.text) {
                NeuralLmReranker.onCandidatePicked(
                    pickedText = item.text,
                    topCandidateText = topText,
                    sameSpan = true,
                )
            }
        }
        val selected = Rime.select_candidate(item.index)
        if (selected) {
            Rime.getContexts()
        }
        return selected
    }

    override fun nextPage(): Boolean {
        ensureSynced(forceLoadAll = false)
        if (cachedItems.isEmpty()) return false
        val nextStart = (pageNo + 1) * pageSize
        if (nextStart >= cachedItems.size && hasMoreEngine && !loadedAll) {
            ensureSynced(forceLoadAll = true)
        }
        val next = HardwareCandidatePagination.nextPage(cachedItems.size, pageSize, pageNo)
        if (next == pageNo) return false
        pageNo = next
        highlightedSlot = 0
        return true
    }

    private fun prevPage(): Boolean {
        ensureSynced(forceLoadAll = false)
        val prev = HardwareCandidatePagination.prevPage(pageNo)
        if (prev == pageNo) return false
        pageNo = prev
        highlightedSlot = 0
        return true
    }

    private fun moveHighlight(delta: Int): Boolean {
        ensureSynced(forceLoadAll = false)
        if (cachedItems.isEmpty()) return false
        val currentGlobal = pageNo * pageSize + highlightedSlot
        val targetGlobal = currentGlobal + delta
        if (targetGlobal >= cachedItems.size && hasMoreEngine && !loadedAll) {
            ensureSynced(forceLoadAll = true)
        }
        val moved = HardwareCandidatePagination.moveHighlight(
            totalCount = cachedItems.size,
            pageSize = pageSize,
            pageNo = pageNo,
            highlightedSlot = highlightedSlot,
            delta = delta,
        )
        if (moved.first == pageNo && moved.second == highlightedSlot) return false
        pageNo = moved.first
        highlightedSlot = moved.second
        return true
    }

    override fun handleComposingKey(event: KeyEvent, vertical: Boolean): KeyAction {
        if (event.isCtrlPressed || event.isAltPressed || event.isMetaPressed) {
            return KeyAction.PASS_THROUGH
        }
        if (event.isShiftPressed) {
            return KeyAction.PASS_THROUGH
        }
        ensureSynced(forceLoadAll = false)
        if (cachedItems.isEmpty()) return KeyAction.PASS_THROUGH

        return when (val code = event.keyCode) {
            in KeyEvent.KEYCODE_1..KeyEvent.KEYCODE_9 -> {
                val slot = code - KeyEvent.KEYCODE_1
                if (slot < pageSize && pageNo * pageSize + slot < cachedItems.size) {
                    if (selectSlot(slot)) KeyAction.COMMITTED else KeyAction.PASS_THROUGH
                } else {
                    KeyAction.PASS_THROUGH
                }
            }
            KeyEvent.KEYCODE_SPACE -> {
                if (selectSlot(highlightedSlot)) KeyAction.COMMITTED else KeyAction.PASS_THROUGH
            }
            KeyEvent.KEYCODE_PAGE_DOWN,
            KeyEvent.KEYCODE_EQUALS,
            KeyEvent.KEYCODE_RIGHT_BRACKET,
            -> if (nextPage()) KeyAction.REFRESH_ONLY else KeyAction.PASS_THROUGH
            KeyEvent.KEYCODE_PAGE_UP,
            KeyEvent.KEYCODE_MINUS,
            KeyEvent.KEYCODE_LEFT_BRACKET,
            -> if (prevPage()) KeyAction.REFRESH_ONLY else KeyAction.PASS_THROUGH
            KeyEvent.KEYCODE_DPAD_DOWN -> {
                if (vertical) moveHighlight(+1) else nextPage()
                KeyAction.REFRESH_ONLY
            }
            KeyEvent.KEYCODE_DPAD_UP -> {
                if (vertical) moveHighlight(-1) else prevPage()
                KeyAction.REFRESH_ONLY
            }
            KeyEvent.KEYCODE_DPAD_RIGHT -> {
                if (vertical) nextPage() else moveHighlight(+1)
                KeyAction.REFRESH_ONLY
            }
            KeyEvent.KEYCODE_DPAD_LEFT -> {
                if (vertical) prevPage() else moveHighlight(-1)
                KeyAction.REFRESH_ONLY
            }
            else -> KeyAction.PASS_THROUGH
        }
    }

    private fun ensureSynced(forceLoadAll: Boolean) {
        val local = runCatching { EngineLocalState.read() }.getOrNull()
        if (local == null || local.isEmpty) {
            reset()
            return
        }
        val schemaId = runCatching { Rime.getSchemaId() }.getOrNull().orEmpty()
        val sameContext = local.contextKey == cachedContextKey && schemaId == cachedSchemaId
        if (sameContext && (!forceLoadAll || loadedAll)) {
            return
        }
        val labels = runCatching { Rime.getSelectLabels()?.toList() }.getOrNull()
            ?.takeIf { it.isNotEmpty() }
            ?: DEFAULT_LABELS
        selectLabels = labels
        pageSize = labels.size.coerceIn(1, 9)

        val limit = if (forceLoadAll) PanelTuning.CONFIRM_ALL_LIMIT else PanelTuning.CONFIRM_RECOMMEND_LIMIT
        val pipeline = InputPipeline.fromLoadedDirectSchema(schemaId)
        val tableRailMode = TableRailMode.fromLoadedSchema(schemaId)
        val snap = DirectPanelSnapshotBuilder.build(
            local = local,
            maxCandidates = limit,
            pipeline = pipeline,
            tableRailMode = tableRailMode,
        )
        cachedContextKey = local.contextKey
        cachedSchemaId = schemaId
        cachedItems = snap.recommend
        hasMoreEngine = snap.hasMore
        loadedAll = forceLoadAll || !snap.hasMore
        if (!sameContext) {
            pageNo = 0
            highlightedSlot = 0
        }
    }

    companion object {
        private const val DEFAULT_PAGE_SIZE = 5
        private val DEFAULT_LABELS = listOf("1", "2", "3", "4", "5")
    }
}

/** 物理鍵盤統一抽象層分頁純邏輯（無 Android/Rime 依賴，便於 JVM 單測）。 */
internal object HardwareCandidatePagination {

    data class PageSlice(
        val pageNo: Int,
        val startIndex: Int,
        val endExclusive: Int,
        val highlightedSlot: Int,
        val isLastPage: Boolean,
    )

    fun slice(
        totalCount: Int,
        pageSize: Int,
        pageNo: Int,
        highlightedSlot: Int,
        hasMoreEngine: Boolean,
    ): PageSlice {
        val safePageSize = pageSize.coerceAtLeast(1)
        if (totalCount <= 0) {
            return PageSlice(0, 0, 0, 0, true)
        }
        val maxPage = (totalCount - 1) / safePageSize
        val clampedPage = pageNo.coerceIn(0, maxPage)
        val start = clampedPage * safePageSize
        val end = minOf(totalCount, start + safePageSize)
        val countOnPage = (end - start).coerceAtLeast(1)
        val clampedSlot = highlightedSlot.coerceIn(0, countOnPage - 1)
        val isLast = clampedPage >= maxPage && !hasMoreEngine
        return PageSlice(
            pageNo = clampedPage,
            startIndex = start,
            endExclusive = end,
            highlightedSlot = clampedSlot,
            isLastPage = isLast,
        )
    }

    fun nextPage(totalCount: Int, pageSize: Int, pageNo: Int): Int {
        val safePageSize = pageSize.coerceAtLeast(1)
        if (totalCount <= 0) return 0
        val maxPage = (totalCount - 1) / safePageSize
        return (pageNo + 1).coerceAtMost(maxPage)
    }

    fun prevPage(pageNo: Int): Int = (pageNo - 1).coerceAtLeast(0)

    fun moveHighlight(
        totalCount: Int,
        pageSize: Int,
        pageNo: Int,
        highlightedSlot: Int,
        delta: Int,
    ): Pair<Int, Int> {
        val safePageSize = pageSize.coerceAtLeast(1)
        if (totalCount <= 0) return 0 to 0
        val current = (pageNo * safePageSize + highlightedSlot).coerceIn(0, totalCount - 1)
        val target = (current + delta).coerceIn(0, totalCount - 1)
        return (target / safePageSize) to (target % safePageSize)
    }
}
