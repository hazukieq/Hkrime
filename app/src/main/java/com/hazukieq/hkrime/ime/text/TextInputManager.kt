package com.hazukieq.hkrime.ime.text

import android.text.InputType
import android.view.KeyEvent
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import com.hazukieq.hkrime.core.Rime
import com.hazukieq.hkrime.core.twelvekey.TwelveKeyPreedit
import com.hazukieq.hkrime.core.multikey.CandidateSelection
import com.hazukieq.hkrime.core.multikey.CompositionInput
import com.hazukieq.hkrime.core.multikey.CompositionSession
import com.hazukieq.hkrime.core.multikey.PreeditPresentation
import com.hazukieq.hkrime.core.panel.CandidateBarBinder
import com.hazukieq.hkrime.core.panel.CandidateItem
import com.hazukieq.hkrime.core.panel.Fallback
import com.hazukieq.hkrime.core.panel.CandidatePanelController
import com.hazukieq.hkrime.core.panel.KeyboardSyllableSidebarController
import com.hazukieq.hkrime.core.panel.DirectPanelSnapshotBuilder
import com.hazukieq.hkrime.core.panel.EngineLocalState
import com.hazukieq.hkrime.core.multikey.Hakka12KeyHooks
import com.hazukieq.hkrime.core.multikey.MultiKeyController
import com.hazukieq.hkrime.core.multikey.MultiKeyProfile
import com.hazukieq.hkrime.core.multikey.MultiKeySnapshotBuilder
import com.hazukieq.hkrime.core.multikey.MultiKeyTokenBindings
import com.hazukieq.hkrime.core.panel.PanelSnapshot
import com.hazukieq.hkrime.core.panel.PanelTuning
import com.hazukieq.hkrime.core.twelvekey.TwelveKeySnapshotBuilder
import com.hazukieq.hkrime.data.AppPrefs
import com.hazukieq.hkrime.util.DiagLog
import com.hazukieq.hkrime.data.Config
import com.hazukieq.hkrime.databinding.InputRootBinding
import com.hazukieq.hkrime.ime.broadcast.IntentReceiver
import com.hazukieq.hkrime.ime.core.EditorInstance
import com.hazukieq.hkrime.ime.core.Trime
import com.hazukieq.hkrime.ime.enums.Keycode
import com.hazukieq.hkrime.ime.keyboard.Event
import com.hazukieq.hkrime.ime.keyboard.Keyboard.printModifierKeyState
import com.hazukieq.hkrime.ime.keyboard.KeyboardSwitcher
import com.hazukieq.hkrime.ime.keyboard.KeyboardView
import android.content.ClipboardManager
import android.content.Context
import com.hazukieq.hkrime.ime.clipboard.ClipboardPanelController
import com.hazukieq.hkrime.ime.clipboard.ClipboardStore
import com.hazukieq.hkrime.ime.edit.EditPanelController
import com.hazukieq.hkrime.ime.symbol.SymbolPanelController
import com.hazukieq.hkrime.util.ShortcutUtils
import com.hazukieq.hkrime.util.startsWithAsciiChar
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import timber.log.Timber
import java.util.Locale

/**
 * TextInputManager is responsible for managing everything which is related to text input. All of
 * the following count as text input: character, numeric (+advanced), phone and symbol layouts.
 *
 * All of the UI for the different keyboard layouts are kept under the same container element and
 * are separated from media-related UI. The core [Trime] will pass any event defined in
 * [Trime.EventListener] through to this class.
 *
 * TextInputManager is also the hub in the communication between the system, the active editor
 * instance and the CandidateView.
 */
class TextInputManager private constructor() :
    CoroutineScope by MainScope(),
    Trime.EventListener,
    KeyboardView.OnKeyboardActionListener,
    Candidate.EventListener {
    private val trime get() = Trime.getService()
    private val prefs get() = AppPrefs.defaultInstance()
    private val activeEditorInstance: EditorInstance
        get() = trime.activeEditorInstance
    private val keyboardSwitcher: KeyboardSwitcher
        get() = trime.ensureKeyboardSwitcher()
    private val imeManager: InputMethodManager
        get() = trime.imeManager
    private var intentReceiver: IntentReceiver? = null

    private var mainKeyboardView: KeyboardView? = null
    private var inputArea: android.widget.FrameLayout? = null
    private var candidatePanelRoot: android.view.View? = null

    /** 12 鍵：一次按鍵 = 一個不可變快照，候選條與面板都只讀它。 */
    private var multiKeyController: MultiKeyController? = null

    private val hakka12KeyHooks = object : Hakka12KeyHooks {
        override suspend fun awaitReady() {
            TwelveKeyPreedit.awaitCoreReady()
        }

        override fun assocGeneration(): Int = TwelveKeyPreedit.assocGeneration

        override fun syncTokenBindings(bindings: Map<Char, List<String>>) {
            TwelveKeyPreedit.updateTokenBindings(bindings)
        }

        override fun buildSnapshot(
            local: EngineLocalState,
            limit: Int,
            segmentAnchor: Char?,
            segmented: Boolean,
            wantGroups: Boolean,
            phonetics: List<com.hazukieq.hkrime.core.multikey.PhoneticSelection>,
            preFetchedSnapshot: List<Array<String>>?,
            preFetchedInlinePrefix: String?,
        ): PanelSnapshot = TwelveKeySnapshotBuilder.build(
            local = local,
            maxCandidates = limit,
            segmentAnchor = segmentAnchor,
            segmented = segmented,
            wantGroups = wantGroups,
            initial = null,
            phonetics = phonetics,
            preFetchedSnapshot = preFetchedSnapshot,
            preFetchedInlinePrefix = preFetchedInlinePrefix,
        )
    }

    private fun activePipelineLogTag(): String = when (MultiKeyProfile.active) {
        MultiKeyProfile.Hakka12Key -> "hakka12"
        MultiKeyProfile.Mandarin9Key -> "p9key"
        else -> "multikey"
    }
    private var stubCandidatePanel: android.view.ViewStub? = null
    private var stubSymbolPanel: android.view.ViewStub? = null
    private var stubEditPanel: android.view.ViewStub? = null
    private var stubClipboardPanel: android.view.ViewStub? = null
    private var stubQuickSheetPanel: android.view.ViewStub? = null
    private var candidatePanelController: CandidatePanelController? = null
    private var symbolPanelController: SymbolPanelController? = null
    private var editPanelController: EditPanelController? = null
    private var clipboardStore: ClipboardStore? = null
    private var clipboardPanelController: ClipboardPanelController? = null
    private var quickSheetPanelController: com.hazukieq.hkrime.ime.panel.QuickSheetPanelController? = null
    private var clipChangeListener: ClipboardManager.OnPrimaryClipChangedListener? = null
    private var directExpandJob: kotlinx.coroutines.Job? = null
    private var lastDirectContextKey: String = ""
    private var candidateBarBinder: CandidateBarBinder? = null
    private var directBarItems: List<com.hazukieq.hkrime.core.panel.CandidateItem> = emptyList()
    private var keyboardSyllableSidebarController: KeyboardSyllableSidebarController? = null


    var candidateRoot: android.view.View? = null
    var candidateView: Candidate? = null

    var needSendUpRimeKey: Boolean = false
    var shouldUpdateRimeOption: Boolean = true
    var performEnterAsLineBreak: Boolean = false
    var isComposable: Boolean = false
    var shouldResetAsciiMode: Boolean = false

    companion object {
        // 歷史兩段式（60→600）會導致形碼/拆字方案左列二次閃爍重排，改為後台單次完整快照。
        /** Delimiter regex for key property group, their format like `{property_1: value_1, property_2: value_2}` */
        private val DELIMITER_PROPERTY_GROUP = """^(\{[^{}]+\}).*$""".toRegex()
        /** Delimiter regex for property key tag, its format like `Escape: ` following a property group like above */
        private val DELIMITER_PROPERTY_KEY = """^((\{Escape\})?[^{}]+).*$""".toRegex()
        /** 逐字組詞接續時間窗（毫秒）：超過即視為新詞。 */
        private const val RUN_WINDOW_MS = 8_000L
        /** 接續組詞的最大字數，避免整句被併成一條詞。 */
        private const val MAX_RUN_LENGTH = 8

        private var instance: TextInputManager? = null

        @Synchronized
        fun getInstance(): TextInputManager {
            if (instance == null) {
                instance = TextInputManager()
            }
            return instance!!
        }
    }

    init {
        trime.addEventListener(this)
    }

    /**
     * Non-UI-related setup + preloading of all required computed layouts (asynchronous in the
     * background).
     */
    override fun onCreate() {
        super.onCreate()

        intentReceiver = IntentReceiver().also {
            it.registerReceiver(trime)
        }

        // preload all required parameters
        trime.loadConfig()
    }

    override fun onInitializeInputUi(uiBinding: InputRootBinding) {
        super.onInitializeInputUi(uiBinding)
        // 排查「引擎為什麼給不出某個詞」：/sdcard/hkrime/dbg_candidates.txt 裡寫一行碼串，
        // 下次輸入法起來就把引擎候選寫到 dbg_candidates.log 並把請求文件改名 .done。
        // 為什麼用文件而不是廣播：設置界面崩潰排查時 IME 進程還沒起來、動態廣播收不到。
        // Initialize main keyboard view
        mainKeyboardView = uiBinding.main.mainKeyboardView.also {
            it.setOnKeyboardActionListener(this)
            it.setShowHint(!Rime.getOption("_hide_key_hint"))
            it.setShowSymbol(!Rime.getOption("_hide_key_symbol"))
            it.reset(trime)
        }
        // Initialize candidate bar
        // 固定候選欄現在是普通容器：不滾動、不左右滑（避免左滑誤開展開面板）。
        candidateRoot = uiBinding.main.candidateView.candidateRoot.also {
            it.visibility = if (Rime.getOption("_hide_candidate")) View.GONE else View.VISIBLE
        }

        candidateView = uiBinding.main.candidateView.candidates.also {
            it.setCandidateListener(this)
            // 固定候選條關閉讀音提示，讀音僅用於面板分組。
            it.setShowComment(false)
            it.reset(trime)
        }

        // 5 個次級面板均改為 ViewStub 懶加載：首幀 onCreateInputView 僅保留 stub 引用，
        // 首次點開對應面板時再按需 inflate 與綁定 Controller，冷啟動零膨脹。
        inputArea = uiBinding.main.inputArea
        stubCandidatePanel = uiBinding.main.stubCandidatePanel
        stubSymbolPanel = uiBinding.main.stubSymbolPanel
        stubEditPanel = uiBinding.main.stubEditPanel
        stubClipboardPanel = uiBinding.main.stubClipboardPanel
        stubQuickSheetPanel = uiBinding.main.stubQuickSheetPanel
        candidatePanelRoot = null
        candidatePanelController = null
        symbolPanelController = null
        editPanelController = null
        clipboardPanelController = null
        quickSheetPanelController?.destroy()
        quickSheetPanelController = null
        keyboardSyllableSidebarController = KeyboardSyllableSidebarController(
            context = trime,
            keyboardView = mainKeyboardView,
            sidebarView = uiBinding.main.keyboardSyllableSidebar,
        ).also { sidebar ->
            sidebar.onConfirmPhonetic = { reading, initialOnly, key -> confirmTwelveKeyPhonetic(reading, initialOnly, key) }
            sidebar.onInitialLetter = { letter -> onInitialLetter(letter) }
            sidebar.onCommitPunctuation = { punct ->
                activeEditorInstance.commitText(punct, false)
            }
        }
        candidateBarBinder = CandidateBarBinder(candidateView)
        multiKeyController = MultiKeyController(
            scope = this,
            onSnapshot = { snapshot -> onMultiKeySnapshot(snapshot) },
            hakka12KeyHooks = hakka12KeyHooks,
        )
    }

    private fun ensureCandidatePanelController(): CandidatePanelController? {
        candidatePanelController?.let { return it }
        val stub = stubCandidatePanel ?: return null
        val inflated = stub.inflate()
        stubCandidatePanel = null
        val b = com.hazukieq.hkrime.databinding.CandidatePanelBinding.bind(inflated)
        candidatePanelRoot = b.candidatePanelRoot
        return CandidatePanelController(
            context = trime,
            keyboardView = mainKeyboardView,
            inputArea = inputArea,
            panelRoot = b.candidatePanelRoot,
            groupListView = b.candidateGroupList,
            grid = b.candidatePanel,
            backspaceView = b.panelBackspace,
            singleCharToggleView = b.panelSingleCharToggle,
            topDivider = b.panelTopDivider,
            railDivider = b.panelRailDivider,
        ).also { controller ->
            controller.onPickCandidate = { item -> onPickPanelCandidate(item) }
            controller.onConfirmPhonetic = { reading, initialOnly, key -> confirmTwelveKeyPhonetic(reading, initialOnly, key) }
            controller.onInitialLetter = { letter -> onInitialLetter(letter) }
            controller.onDirectRailFilter = { filter, reading -> applyDirectRailFilter(filter, reading) }
            controller.onLoadAll = { loadAllPanelCandidates() }
            controller.onHideKeyboard = { trime.requestHideSelf(0) }
            controller.onBackspace = { onKey(KeyEvent.KEYCODE_DEL, 0) }
            candidatePanelController = controller
        }
    }

    private fun ensureSymbolPanelController(): SymbolPanelController? {
        symbolPanelController?.let { return it }
        val stub = stubSymbolPanel ?: return null
        val kv = mainKeyboardView ?: return null
        val area = inputArea ?: return null
        val inflated = stub.inflate()
        stubSymbolPanel = null
        val symBinding = com.hazukieq.hkrime.databinding.SymbolPanelBinding.bind(inflated)
        return SymbolPanelController(
            context = trime,
            keyboardView = kv,
            inputArea = area,
            panelRoot = symBinding.symbolPanelRoot,
            gridView = symBinding.symbolGrid,
            tabsView = symBinding.symbolTabs,
            btnBack = symBinding.symbolBtnBack,
            btnUp = symBinding.symbolBtnUp,
            btnDown = symBinding.symbolBtnDown,
            btnLock = symBinding.symbolBtnLock,
            actionColumn = symBinding.symbolActionCol,
            dividerHorizontal = symBinding.symbolDividerH,
        ).also { controller ->
            controller.onCommitSymbol = { symbol ->
                activeEditorInstance.commitText(symbol, false)
            }
            symbolPanelController = controller
        }
    }

    private fun ensureEditPanelController(): EditPanelController? {
        editPanelController?.let { return it }
        val stub = stubEditPanel ?: return null
        val kv = mainKeyboardView ?: return null
        val area = inputArea ?: return null
        val inflated = stub.inflate()
        stubEditPanel = null
        val editBinding = com.hazukieq.hkrime.databinding.EditPanelBinding.bind(inflated)
        return EditPanelController(
            context = trime,
            keyboardView = kv,
            inputArea = area,
            panelRoot = editBinding.editPanelRoot,
            btnBack = editBinding.editBtnBack,
            iconBack = editBinding.editIconBack,
            titleBack = editBinding.editTitleBack,
            dpadWheel = editBinding.editDpadWheel,
            btnUp = editBinding.editBtnUp,
            btnDown = editBinding.editBtnDown,
            btnLeft = editBinding.editBtnLeft,
            btnRight = editBinding.editBtnRight,
            btnSelect = editBinding.editBtnSelect,
            btnHome = editBinding.editBtnHome,
            btnEnd = editBinding.editBtnEnd,
            btnSelectAll = editBinding.editBtnSelectAll,
            btnDelete = editBinding.editBtnDelete,
            btnCopy = editBinding.editBtnCopy,
            btnCut = editBinding.editBtnCut,
            btnPaste = editBinding.editBtnPaste,
            btnUndo = editBinding.editBtnUndo,
        ).also { controller ->
            controller.onAction = { action, selecting -> handleEditPanelAction(action, selecting) }
            controller.onSelectModeChanged = { resetEditSelectionAnchor() }
            editPanelController = controller
        }
    }

    private fun ensureClipboardPanelController(): ClipboardPanelController? {
        clipboardPanelController?.let { return it }
        val stub = stubClipboardPanel ?: return null
        val kv = mainKeyboardView ?: return null
        val area = inputArea ?: return null
        val inflated = stub.inflate()
        stubClipboardPanel = null
        val store = clipboardStore ?: ClipboardStore.create(trime).also { s ->
            clipboardStore = s
            s.syncFromSystem(trime)
            val cm = trime.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
            val listener = ClipboardManager.OnPrimaryClipChangedListener {
                s.syncFromSystem(trime)
                if (clipboardPanelController?.isShown == true) {
                    clipboardPanelController?.refresh()
                }
            }
            clipChangeListener = listener
            runCatching { cm?.addPrimaryClipChangedListener(listener) }
        }
        val clipBinding = com.hazukieq.hkrime.databinding.ClipboardPanelBinding.bind(inflated)
        return ClipboardPanelController(
            context = trime,
            store = store,
            keyboardView = kv,
            inputArea = area,
            panelRoot = clipBinding.clipboardPanelRoot,
            btnBack = clipBinding.clipboardBtnBack,
            iconBack = clipBinding.clipboardIconBack,
            titleBack = clipBinding.clipboardTitleBack,
            btnClear = clipBinding.clipboardBtnClear,
            clearConfirmBar = clipBinding.clipboardClearConfirmBar,
            clearConfirmLabel = clipBinding.clipboardClearConfirmLabel,
            btnClearCancel = clipBinding.clipboardBtnClearCancel,
            btnClearOk = clipBinding.clipboardBtnClearOk,
            topDivider = clipBinding.clipboardTopDivider,
            listView = clipBinding.clipboardList,
            emptyView = clipBinding.clipboardEmpty,
            emptyTitle = clipBinding.clipboardEmptyTitle,
            emptyHint = clipBinding.clipboardEmptyHint,
        ).also { controller ->
            controller.onCommitText = { text ->
                activeEditorInstance.commitText(text, false)
            }
            clipboardPanelController = controller
        }
    }

    private fun ensureQuickSheetPanelController(): com.hazukieq.hkrime.ime.panel.QuickSheetPanelController? {
        quickSheetPanelController?.let { return it }
        val stub = stubQuickSheetPanel ?: return null
        val kv = mainKeyboardView ?: return null
        val area = inputArea ?: return null
        val inflated = stub.inflate()
        stubQuickSheetPanel = null
        val quickBinding = com.hazukieq.hkrime.databinding.QuickSheetPanelBinding.bind(inflated)
        return com.hazukieq.hkrime.ime.panel.QuickSheetPanelController(
            context = trime,
            keyboardView = kv,
            inputArea = area,
            panelRoot = quickBinding.quickSheetPanelRoot,
            btnBack = quickBinding.quickSheetBtnBack,
            iconBack = quickBinding.quickSheetIconBack,
            titleView = quickBinding.quickSheetTitle,
            actionView = quickBinding.quickSheetAction,
            topDivider = quickBinding.quickSheetTopDivider,
            listView = quickBinding.quickSheetList,
            emptyView = quickBinding.quickSheetEmpty,
        ).also { quickSheetPanelController = it }
    }

    /**
     * librime session 非線程安全：與 [MultiKeyController] 的後台枚舉共用同一把鎖，
     * 保證「UI 線程 process_key」與「Default 線程 enumerate_candidates」不會並發。
     */
    private inline fun <T> withEngineLock(block: () -> T): T =
        synchronized(MultiKeyController.ENGINE_LOCK, block)

    // ---------- 候選展開面板 ----------

    /**
     * 解析當前鍵盤/方案對應的多鍵配置（優先級：內置預設 12 鍵 / 9 鍵 → 主題 YAML `atoms` 動態擴展 N 鍵 → null 走直出）。
     * 不再以方案默認 `keyboard/type` 鎖死，同一方案在 12 鍵 / 9 鍵 / 26 鍵 / 14 鍵間自由切換即時生效。
     */
    private fun activeMultiKeyProfile(): com.hazukieq.hkrime.core.multikey.MultiKeyProfile? = runCatching {
        // 外設物理鍵盤模式未構建觸屏 keyboardSwitcher，直接返回 null（走直出），絕不誤觸發觸屏鏈路初始化。
        val switcher = trime.keyboardSwitcher ?: return@runCatching null
        val keyboard = switcher.getCurrentKeyboardName()
        val cfg = Config.get(trime)
        // 1. 內置預設優先（開箱即用，按實際當前鍵盤類型判定）
        when {
            cfg.isKeyboardLayoutOfType(keyboard, com.hazukieq.hkrime.data.KeyboardLayoutResolver.TYPE_12KEY) ->
                return@runCatching com.hazukieq.hkrime.core.multikey.MultiKeyProfile.Hakka12Key
            cfg.isKeyboardLayoutOfType(keyboard, com.hazukieq.hkrime.data.KeyboardLayoutResolver.TYPE_9KEY) ->
                return@runCatching com.hazukieq.hkrime.core.multikey.MultiKeyProfile.Mandarin9Key
        }
        // 2. 主題 YAML 動態多鍵兜底（14 鍵 / 16 鍵 / 18 鍵等任意帶 `atoms` 的自定義布局）
        val atomSets = switcher.currentKeyboard.keys
            ?.mapNotNull { key -> key.click?.takeIf { it.hasAtoms() }?.atoms?.toList() }
            ?.filter { it.isNotEmpty() }
            .orEmpty()
        if (atomSets.isNotEmpty()) {
            val multigraphs = runCatching {
                com.hazukieq.hkrime.core.multikey.PhonologySpec.fromJson(Rime.getPhonologySpecJson()).multigraphs.toList()
            }.getOrDefault(emptyList())
            return@runCatching com.hazukieq.hkrime.core.multikey.MultiKeyProfile.forDynamicKeyboard(
                keyboardId = keyboard.ifEmpty { "dynamic" },
                atomSets = atomSets,
                multigraphInitials = multigraphs,
            )
        }
        null
    }.getOrNull()

    /**
     * 統一輸入管線解析（全應用單一真相來源）：
     * - `12key` → `HAKKA_12KEY`（內置客語 12 鍵）
     * - `9key` → `MULTI_KEY_9`（內置 9 鍵拼音）
     * - 任意帶 `atoms` 的主題 YAML 布局（如 14 鍵雙拼）→ `MULTI_KEY_DYNAMIC`
     * - 26 鍵 / 碼表直出 → 按方案 YAML 聲明顯式分發 `PHONETIC_QWERTY` / `DOUBLE_PINYIN` / `TABLE` / `GENERIC_DIRECT`
     */
    fun activeInputPipeline(): com.hazukieq.hkrime.core.panel.InputPipeline {
        val prevProfile = com.hazukieq.hkrime.core.multikey.MultiKeyProfile.active
        val profile = activeMultiKeyProfile()
        val pipeline = when (profile) {
            com.hazukieq.hkrime.core.multikey.MultiKeyProfile.Hakka12Key -> {
                com.hazukieq.hkrime.core.multikey.MultiKeyProfile.active = profile
                com.hazukieq.hkrime.core.panel.InputPipeline.HAKKA_12KEY
            }
            com.hazukieq.hkrime.core.multikey.MultiKeyProfile.Mandarin9Key -> {
                com.hazukieq.hkrime.core.multikey.MultiKeyProfile.active = profile
                com.hazukieq.hkrime.core.panel.InputPipeline.MULTI_KEY_9
            }
            is com.hazukieq.hkrime.core.multikey.MultiKeyProfile.Dynamic -> {
                com.hazukieq.hkrime.core.multikey.MultiKeyProfile.active = profile
                com.hazukieq.hkrime.core.panel.InputPipeline.MULTI_KEY_DYNAMIC
            }
            null -> {
                MultiKeyTokenBindings.update(emptyMap())
                if (prevProfile == MultiKeyProfile.Hakka12Key) {
                    TwelveKeyPreedit.updateTokenBindings(emptyMap())
                }
                com.hazukieq.hkrime.core.panel.InputPipeline.fromLoadedDirectSchema(Rime.getSchemaId())
            }
        }
        if (profile != null && profile != prevProfile) {
            val bindings = Rime.getTokenBindings()
            MultiKeyTokenBindings.update(bindings)
            if (profile == MultiKeyProfile.Hakka12Key) {
                TwelveKeyPreedit.updateTokenBindings(bindings)
            }
        }
        Rime.setActiveMultiKeyKeyboard(pipeline.isMultiKey)
        return pipeline
    }

    /** 當前是否處於多鍵（9 鍵 / 12 鍵 / 動態多鍵）組字管線。 */
    fun isMultiKeyMode(): Boolean =
        !trime.isHardwareKeyboardModeActive && activeInputPipeline().isMultiKey

    /**
     * 「用戶想要面板開著」的意圖。
     *
     * 只靠 [isCandidatePanelShown] 判斷會漏：選字/上屏那一瞬間 view 可能短暫不可見，
     * 於是 refresh(full=false) 建出一份「沒有分組」的快照，面板就只剩 `{we} … 本地原文`；
     * 再關一次再開一次才拿到分組。這裡用意圖兜住這一瞬。
     */
    private var panelWanted = false

    fun isCandidatePanelShown(): Boolean =
        candidatePanelController?.isShown == true ||
            candidatePanelRoot?.visibility == android.view.View.VISIBLE

    /**
     * 統一刷新：面板已顯示或要求顯示時傳 full=true，確保連續選字後仍有完整分組。
     */
    private fun refreshTwelveKey() {
        multiKeyController?.phonetics = composition.phonetics
        multiKeyController?.refresh(
            immediate = true,
            full = panelWanted || isCandidatePanelShown(),
        )
    }

    /** 主題/配色/深淺模式切換時即時同步展開面板、符號面板、編輯面板與剪切板面板。 */
    fun applyTheme() {
        candidatePanelController?.applyTheme()
        keyboardSyllableSidebarController?.applyTheme()
        symbolPanelController?.applyTheme()
        editPanelController?.applyTheme()
        clipboardPanelController?.applyTheme()
        quickSheetPanelController?.applyTheme()
    }

    private var editSelectionAnchor: Int = -1
    private var editSelectionFocus: Int = -1

    private fun resetEditSelectionAnchor() {
        editSelectionAnchor = -1
        editSelectionFocus = -1
    }

    private fun handleEditPanelAction(action: EditPanelController.EditAction, selecting: Boolean) {
        val ic = trime.currentInputConnection ?: return
        fun sendKey(keyCode: Int, meta: Int = 0) {
            val now = android.os.SystemClock.uptimeMillis()
            ic.sendKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_DOWN, keyCode, 0, meta))
            ic.sendKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_UP, keyCode, 0, meta))
        }
        fun sendShiftedKey(keyCode: Int) {
            val now = android.os.SystemClock.uptimeMillis()
            val shiftMeta = KeyEvent.META_SHIFT_ON or KeyEvent.META_SHIFT_LEFT_ON
            ic.sendKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_SHIFT_LEFT, 0, shiftMeta))
            ic.sendKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_DOWN, keyCode, 0, shiftMeta))
            ic.sendKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_UP, keyCode, 0, shiftMeta))
            ic.sendKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_UP, KeyEvent.KEYCODE_SHIFT_LEFT, 0, 0))
        }
        fun extendSelectionByExtractedText(dir: EditPanelController.EditAction): Boolean {
            val extracted = ic.getExtractedText(android.view.inputmethod.ExtractedTextRequest(), 0)
                ?: return false
            val text = extracted.text ?: return false
            val len = text.length
            val selStart = extracted.selectionStart.coerceIn(0, len)
            val selEnd = extracted.selectionEnd.coerceIn(0, len)
            if (editSelectionAnchor < 0 || editSelectionAnchor > len) {
                editSelectionAnchor = selStart
                editSelectionFocus = selEnd
            } else if (selStart != editSelectionAnchor && selEnd != editSelectionAnchor) {
                editSelectionAnchor = selStart
                editSelectionFocus = selEnd
            }
            val curFocus = editSelectionFocus.coerceIn(0, len)
            val nextFocus = when (dir) {
                EditPanelController.EditAction.LEFT -> (curFocus - 1).coerceAtLeast(0)
                EditPanelController.EditAction.RIGHT -> (curFocus + 1).coerceAtMost(len)
                EditPanelController.EditAction.HOME -> {
                    val nl = text.lastIndexOf('\n', (curFocus - 1).coerceAtLeast(0))
                    if (nl >= 0) nl + 1 else 0
                }
                EditPanelController.EditAction.END -> {
                    val nl = text.indexOf('\n', curFocus)
                    if (nl >= 0) nl else len
                }
                else -> return false
            }
            editSelectionFocus = nextFocus
            return ic.setSelection(editSelectionAnchor, nextFocus)
        }

        if (!selecting) resetEditSelectionAnchor()

        when (action) {
            EditPanelController.EditAction.UP -> {
                if (selecting) {
                    resetEditSelectionAnchor()
                    sendShiftedKey(KeyEvent.KEYCODE_DPAD_UP)
                } else {
                    sendKey(KeyEvent.KEYCODE_DPAD_UP)
                }
            }
            EditPanelController.EditAction.DOWN -> {
                if (selecting) {
                    resetEditSelectionAnchor()
                    sendShiftedKey(KeyEvent.KEYCODE_DPAD_DOWN)
                } else {
                    sendKey(KeyEvent.KEYCODE_DPAD_DOWN)
                }
            }
            EditPanelController.EditAction.LEFT -> {
                if (selecting) {
                    if (!extendSelectionByExtractedText(action)) sendShiftedKey(KeyEvent.KEYCODE_DPAD_LEFT)
                } else {
                    sendKey(KeyEvent.KEYCODE_DPAD_LEFT)
                }
            }
            EditPanelController.EditAction.RIGHT -> {
                if (selecting) {
                    if (!extendSelectionByExtractedText(action)) sendShiftedKey(KeyEvent.KEYCODE_DPAD_RIGHT)
                } else {
                    sendKey(KeyEvent.KEYCODE_DPAD_RIGHT)
                }
            }
            EditPanelController.EditAction.HOME -> {
                if (selecting) {
                    if (!extendSelectionByExtractedText(action)) sendShiftedKey(KeyEvent.KEYCODE_MOVE_HOME)
                } else {
                    sendKey(KeyEvent.KEYCODE_MOVE_HOME)
                }
            }
            EditPanelController.EditAction.END -> {
                if (selecting) {
                    if (!extendSelectionByExtractedText(action)) sendShiftedKey(KeyEvent.KEYCODE_MOVE_END)
                } else {
                    sendKey(KeyEvent.KEYCODE_MOVE_END)
                }
            }
            EditPanelController.EditAction.SELECT_ALL -> {
                resetEditSelectionAnchor()
                ic.performContextMenuAction(android.R.id.selectAll)
            }
            EditPanelController.EditAction.COPY -> ic.performContextMenuAction(android.R.id.copy)
            EditPanelController.EditAction.CUT -> {
                resetEditSelectionAnchor()
                val cutText = runCatching { ic.getSelectedText(0)?.toString() }.getOrNull().orEmpty()
                val ok = ic.performContextMenuAction(android.R.id.cut) ||
                    run { sendKey(KeyEvent.KEYCODE_X, KeyEvent.META_CTRL_ON or KeyEvent.META_CTRL_LEFT_ON); true }
                if (ok && cutText.isNotEmpty()) {
                    activeEditorInstance.recordUndoDelete(cutText)
                }
            }
            EditPanelController.EditAction.PASTE -> {
                resetEditSelectionAnchor()
                val clipText = runCatching {
                    val cm = trime.getSystemService(android.content.Context.CLIPBOARD_SERVICE)
                        as? android.content.ClipboardManager
                    cm?.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(trime)?.toString()
                }.getOrNull().orEmpty()
                if (ic.performContextMenuAction(android.R.id.paste) && clipText.isNotEmpty()) {
                    activeEditorInstance.recordUndoInsert(clipText)
                }
            }
            EditPanelController.EditAction.UNDO -> {
                resetEditSelectionAnchor()
                if (!activeEditorInstance.performImeUndo()) {
                    if (!ic.performContextMenuAction(android.R.id.undo)) {
                        sendKey(KeyEvent.KEYCODE_Z, KeyEvent.META_CTRL_ON or KeyEvent.META_CTRL_LEFT_ON)
                    }
                }
            }
            EditPanelController.EditAction.DELETE -> {
                resetEditSelectionAnchor()
                val deleted = runCatching {
                    ic.getSelectedText(0)?.toString()?.takeIf { it.isNotEmpty() }
                        ?: ic.getTextBeforeCursor(1, 0)?.toString()
                }.getOrNull().orEmpty()
                sendKey(KeyEvent.KEYCODE_DEL)
                if (deleted.isNotEmpty()) {
                    activeEditorInstance.recordUndoDelete(deleted)
                }
            }
        }
    }

    /**
     * 左列音節行：確認一段完整音節（消費實際匹配跨度）。
     * 字母行統一走 [onInitialLetter]：還有待確認碼就確認首拼，否則替換最後一段的首拼。
     */
    private fun confirmTwelveKeyPhonetic(reading: String, initialOnly: Boolean, contextKey: String) {
        withEngineLock {
            if (!isMultiKeyMode()) return@withEngineLock
            multiKeyController?.flushPendingRestoreLocked()
            val local = EngineLocalState.read()
            if (!CandidateSelection.isCurrent(contextKey, multiKeyController?.contextKey(local).orEmpty())) {
                refreshTwelveKey()
                return@withEngineLock
            }
            if (!composition.bindEditor(currentEditorIdentity())) return@withEngineLock
            composition.input(local.remaining)
            if (!composition.confirmPhonetic(reading, initialOnly)) return@withEngineLock
            applyPhoneticChange()
        }
    }

    /** 左列字母行：確認下一段首拼或細化最後一段（同一份原碼，不另消費）。 */
    private fun onInitialLetter(letter: String) {
        withEngineLock {
            if (!isMultiKeyMode()) return@withEngineLock
            multiKeyController?.flushPendingRestoreLocked()
            val local = EngineLocalState.read()
            if (!composition.bindEditor(currentEditorIdentity())) return@withEngineLock
            composition.input(local.remaining)
            if (!composition.onInitialLetter(letter)) return@withEngineLock
            applyPhoneticChange()
        }
    }

    /**
     * 拼音確認/細化後立刻用緩存或樂觀快照推進左列與預覽（<1ms），
     * 同時把引擎原碼重放與全量枚舉交給後台線程無縫補齊。
     */
    private fun applyPhoneticChange() {
        val rem = composition.remaining
        val confirmed = composition.phonetics
        val full = panelWanted || isCandidatePanelShown()
        multiKeyController?.scheduleRestore(rem, confirmed)
        PreeditPresentation.invalidate(composition.selectedText, confirmed)
        preservePanelReading = false
        val instant = multiKeyController?.lookupCached(rem, confirmed, full)
            ?: optimisticPhoneticForActiveProfile(rem, confirmed)
        if (instant != null) {
            onMultiKeySnapshot(instant)
        } else {
            trime.updateComposing()
        }
        refreshTwelveKey()
    }

    /** 按當前活躍多鍵方案嚴格分流樂觀快照，防止非客語 9 鍵誤入客語 12 鍵構建器。 */
    private fun optimisticPhoneticForActiveProfile(
        remaining: String,
        confirmed: List<com.hazukieq.hkrime.core.multikey.PhoneticSelection>,
    ): PanelSnapshot? = if (
        com.hazukieq.hkrime.core.multikey.MultiKeyProfile.active ==
        com.hazukieq.hkrime.core.multikey.MultiKeyProfile.Hakka12Key
    ) {
        TwelveKeySnapshotBuilder.optimisticPhonetic(
            previous = currentSnapshot,
            remaining = remaining,
            phonetics = confirmed,
        )
    } else {
        MultiKeySnapshotBuilder.optimisticPhonetic(
            previous = currentSnapshot,
            remaining = remaining,
            phonetics = confirmed,
        )
    }

    /** 切換展開面板；空候選時 ▼ 的語義是「收起鍵盤」。 */
    fun toggleCandidatePanel() {
        if (isMultiKeyMode()) {
            if (panelWanted || isCandidatePanelShown()) hideCandidatePanel() else showCandidatePanel()
            return
        }
        if (isCandidatePanelShown()) {
            hideCandidatePanel()
            return
        }
        if (!Rime.isComposing()) {
            Trime.getService().requestHideSelf(0)
            return
        }
        showCandidatePanel()
    }

    fun showCandidatePanel() {
        if (!Rime.isComposing()) return
        panelWanted = true
        if (isMultiKeyMode()) {
            // 保持鍵盤可見，完整快照到達才展示面板，不在主線程同步枚舉。
            refreshTwelveKey()
        } else {
            refreshDirectPanel(showIfHidden = true, preserveReading = false, reason = "show")
        }
        candidateView?.setPanelOpen(candidatePanelController?.isShown == true)
    }

    /**
     * 非多鍵方案（26 鍵音碼、雙拼、五筆、部件拆字等直出方案）展開面板單次異步刷新：
     * - 與多鍵方案對齊：保持鍵盤/當前內容可見，後台一次構建首屏完整快照（CONFIRM_RECOMMEND_LIMIT=120，
     *   底部「全部」按需懶加載至 CONFIRM_ALL_LIMIT=1000）後一次性提交並展示；
     * - 徹底消除兩段式刷新（60→600）引起的左列分組跳變與閃爍，同時避免 600 條生僻擴展漢字一次性湧入
     *   FlexboxLayoutManager 導致主線程掉幀卡死；
     * - 後續按鍵、點選或收起面板時立即取消在途後台任務。
     */
    private fun refreshDirectPanel(
        showIfHidden: Boolean,
        preserveReading: Boolean,
        reason: String = "refresh",
    ) {
        directExpandJob?.cancel()
        directExpandJob = launch(kotlinx.coroutines.Dispatchers.Default) {
            val t0 = System.nanoTime()
            val fullSnapshot = buildDirectSnapshot(PanelTuning.CONFIRM_RECOMMEND_LIMIT)
            val buildMs = (System.nanoTime() - t0) / 1_000_000L
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
                if (!panelWanted || !activeInputPipeline().isDirect) return@withContext
                if (fullSnapshot.isEmpty || !Rime.isComposing()) {
                    if (!showIfHidden) hideCandidatePanel()
                    return@withContext
                }
                if (!showIfHidden && !isCandidatePanelShown()) return@withContext
                lastDirectContextKey = fullSnapshot.contextKey
                val tUi = System.nanoTime()
                val panel = ensureCandidatePanelController()
                panel?.submit(fullSnapshot, preserveReading = preserveReading)
                if (showIfHidden && panel?.isShown != true) {
                    panel?.show()
                }
                candidateView?.setPanelOpen(panel?.isShown == true)
                val uiMs = (System.nanoTime() - tUi) / 1_000_000L
                com.hazukieq.hkrime.util.DiagLog.d(
                    "direct-panel",
                    "reason=$reason code=${fullSnapshot.input} groups=${fullSnapshot.groups.size} items=${fullSnapshot.recommend.size} hasMore=${fullSnapshot.hasMore} build=${buildMs}ms ui=${uiMs}ms",
                )
            }
        }
    }

    /** 展開面板滾動到底部點擊「全部」：後台按需枚舉至 CONFIRM_ALL_LIMIT（1000）。 */
    private fun loadAllPanelCandidates() {
        if (!panelWanted || !isCandidatePanelShown() || !Rime.isComposing()) return
        if (activeInputPipeline().isMultiKey) {
            multiKeyController?.refresh(immediate = true, full = true, loadAll = true)
            return
        }
        directExpandJob?.cancel()
        directExpandJob = launch(kotlinx.coroutines.Dispatchers.Default) {
            val fullSnapshot = buildDirectSnapshot(PanelTuning.CONFIRM_ALL_LIMIT)
            if (fullSnapshot.isEmpty) return@launch
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
                if (panelWanted && isCandidatePanelShown() && activeInputPipeline().isDirect) {
                    candidatePanelController?.submit(fullSnapshot, preserveReading = true)
                }
            }
        }
    }

    /**
     * 26 鍵音碼原生左列過濾：設置 librime `hkrime_first_syllable` 屬性（`""` / `"<len>"` / `"<len>:<syl>"`），
     * 由引擎建圖期 O(1) 原地重算活躍段並刷新面板，保留已選前綴與左列高亮。
     */
    private fun applyDirectRailFilter(filter: String, @Suppress("UNUSED_PARAMETER") reading: String) {
        if (activeInputPipeline().isMultiKey || !Rime.isComposing()) return
        directExpandJob?.cancel()
        withEngineLock {
            runCatching {
                Rime.setProperty("hkrime_first_syllable", filter)
                Rime.getContexts()
            }
        }
        lastDirectContextKey = ""
        refreshDirectPanel(showIfHidden = false, preserveReading = true, reason = "railFilter")
    }

    fun hideCandidatePanel() {
        panelWanted = false
        lastDirectContextKey = ""
        directExpandJob?.cancel()
        directExpandJob = null
        if (activeInputPipeline().isDirect) {
            withEngineLock {
                runCatching {
                    if (!Rime.getProperty("hkrime_first_syllable").isNullOrEmpty()) {
                        Rime.setProperty("hkrime_first_syllable", "")
                        Rime.getContexts()
                    }
                }
            }
        }
        candidatePanelController?.hide()
        symbolPanelController?.hide()
        editPanelController?.hide()
        clipboardPanelController?.hide()
        quickSheetPanelController?.hide()
        candidateView?.setPanelOpen(false)
        syncKeyboardSyllableSidebar()
        if (Rime.isComposing()) {
            runCatching { trime.updateComposing() }
                .onFailure { Timber.e(it, "%s: hide updateComposing failed", activePipelineLogTag()) }
        }
    }

    /** 12 鍵快照落地：條與面板同源，面板保持打開直到輸入清空。 */
    private fun onMultiKeySnapshot(snapshot: PanelSnapshot) {
        if (lastKeyAtNs != 0L) {
            // 量「按鍵 → 候選條落地」延遲：僅對非空快照計時（避免切輸入框清空組合產生假長耗時）
            if (!snapshot.isEmpty && com.hazukieq.hkrime.BuildConfig.DEBUG) {
                Timber.d(
                    "%s:latency %.1fms input=[%s] items=%d",
                    activePipelineLogTag(),
                    (System.nanoTime() - lastKeyAtNs) / 1e6,
                    snapshot.input,
                    snapshot.barItems.size,
                )
            }
            lastKeyAtNs = 0L
        }
        if (snapshot.isEmpty) {
            if (!composition.active) panelWanted = false
        }
        currentSnapshot = snapshot
        val preferredChanged = PreeditPresentation.publish(snapshot, composition.selectedText)
        candidateBarBinder?.bind(snapshot)
        if (panelWanted || candidatePanelController != null) {
            val panel = if (panelWanted) ensureCandidatePanelController() else candidatePanelController
            panel?.submit(snapshot, preserveReading = preservePanelReading)
            preservePanelReading = false
            if (panelWanted && snapshot.groups.isNotEmpty() && panel?.isShown != true) {
                panel?.show()
            }
        } else {
            preservePanelReading = false
        }
        if (snapshot.isEmpty || (!snapshot.hasCandidates && snapshot.fallback == null && snapshot.phonetics.isEmpty())) {
            if (candidatePanelController?.isShown == true) candidatePanelController?.hide()
        }
        // 面板可能被 submit() 自動收起（上屏後無剩餘碼），箭頭方向要跟著回到 ▼
        candidateView?.setPanelOpen(candidatePanelController?.isShown == true)
        syncKeyboardSyllableSidebar(snapshot)
        // 首選變化或上一幀未完成讀音渲染時補畫 preedit，使用已發布快照；
        // 同時同步嵌入式輸入框預覽（内部有等值去重，未變化時 0 開銷）。
        if (Rime.isComposing() || composition.active) {
            if (preferredChanged) {
                refreshPreeditAfterSnapshot()
            } else {
                activeEditorInstance.updateComposingText()
            }
        }
    }

    /** 同步標準非 26 鍵原生左側固定列（與 KeyboardView 同屬鍵盤層，不隨覆蓋面板開合反覆顯隱）。 */
    @JvmOverloads
    fun syncKeyboardSyllableSidebar(snapshot: PanelSnapshot = currentSnapshot) {
        val keyboard = runCatching { trime.keyboardSwitcher?.currentKeyboard }.getOrNull()
        keyboardSyllableSidebarController?.sync(
            snapshot = snapshot,
            keyboard = keyboard,
            isNon26Phonetic = isMultiKeyMode(),
        )
    }

    /**
     * 快照落地後重畫一次編碼區（preedit）：`getComposition()` 讀的正是上面剛發布的
     * 「候選條第一條」，而按鍵鏈路裡的 `updateComposing()` 在快照之前就跑了 —— 不補這一下，
     * preedit 會永遠落後一個按鍵（顯示上一條候選的讀音）。只在首條變化時做，避免每鍵重畫。
     *
     * `updateComposing()` 內部會再走 [onCandidatesRefreshed]；這裡抑制那一次，因為當前快照
     * 已經是最新的（再刷只是一次緩存命中 + 重複一次 bind）。
     */
    private fun refreshPreeditAfterSnapshot() {
        suppressSnapshotRefresh = true
        runCatching { trime.updateComposing() }
            .onFailure { Timber.e(it, "%s: preedit refresh failed", activePipelineLogTag()) }
        suppressSnapshotRefresh = false
    }

    private val composition = CompositionSession()
    private var preservePanelReading = false
    private var rawEngineCommitAllowed = false

    /** 所有 12 鍵來源先證實消費範圍，再寫同一份選擇日誌。 */
    private fun chooseTwelveKey(item: CandidateItem, contextKey: String, origin: CompositionSession.Origin) {
        withEngineLock {
            multiKeyController?.flushPendingRestoreLocked()
            if (!composition.bindEditor(currentEditorIdentity())) {
                cancelTwelveKeyComposition()
                refreshTwelveKey()
                return@withEngineLock
            }
            val local = EngineLocalState.read()
            val actualKey = multiKeyController?.contextKey(local).orEmpty()
            if (!CandidateSelection.isCurrent(contextKey, actualKey) || local.remaining.isEmpty()) {
                refreshTwelveKey()
                return@withEngineLock
            }
            // 標點/符號不是 12 鍵碼串，沒有可證實的碼位消費：交引擎選中並提交。
            if (!CompositionInput.isCodeString(local.input)) {
                selectEngineCandidate(item)
                return@withEngineLock
            }
            val consumed = CandidateSelection.consumedEnd(item, local.remaining, origin) ?: run {
                Timber.w("%s: unresolved selection text=%s reading=%s", activePipelineLogTag(), item.text, item.comment)
                refreshTwelveKey()
                return@withEngineLock
            }
            Timber.i(
                "%s: pick text=%s reading=%s nativeEnd=%s consumed=%d remaining=%s origin=%s",
                activePipelineLogTag(), item.text, item.inputSpan?.reading, item.engineSpan?.end, consumed, local.remaining, origin,
            )
            // 若同跨度下用戶跳過首候選點選了後位候選，上報在線自修復糾錯信號。
            val topBar = multiKeyController?.snapshot?.barEntries?.firstOrNull()
            if (topBar != null && topBar.text != item.text) {
                val topEnd = topBar.inputSpan?.end ?: topBar.engineSpan?.end
                com.hazukieq.hkrime.core.panel.NeuralLmReranker.onCandidatePicked(
                    pickedText = item.text,
                    topCandidateText = topBar.text,
                    sameSpan = (topEnd == consumed),
                    extraPrefix = composition.selectedText,
                )
            }
            // 原生部分選中不應與 App 日誌並存；保留原碼，退格仍可交引擎撤回。
            if (local.consumedEnd != 0) { refreshTwelveKey(); return@withEngineLock }
            composition.input(local.remaining)
            if (!composition.pick(item.text, item.inputSpan!!.reading, consumed, origin)) return@withEngineLock
            preservePanelReading = true
            multiKeyController?.invalidateForEngine()
            PreeditPresentation.invalidate(composition.selectedText, composition.phonetics)
            if (composition.remaining.isNotEmpty()) {
                restoreTwelveKeyCode(composition.remaining)
            } else {
                // 最後一次選擇才允許原生學習；其 buffer 在這裡消耗，不直接寫編輯器。
                if (item.index >= 0) {
                    // 快照 contextKey 已在同一引擎鎖內驗證；篩選後的 index 仍是原 menu 全局下標。
                    if (item.engineSpan != null) {
                        runCatching { Rime.select_candidate(item.index); Rime.getContexts(); Rime.getCommit() }
                    }
                }
                Rime.clearComposition()
                commitCompletedSelection()
            }
            setSegmentAnchor(composition.selectedText.lastOrNull())
            trime.updateComposing()
            refreshTwelveKey()
        }
    }

    /** 非碼串（標點/符號）候選：不記選擇日誌，交引擎選中並立即提交。 */
    private fun selectEngineCandidate(item: CandidateItem) {
        if (item.index < 0) {
            refreshTwelveKey()
            return
        }
        val ok = runCatching { Rime.select_candidate(item.index) }.getOrDefault(false)
        if (!ok) {
            Timber.w("%s: engine candidate %d not selectable", activePipelineLogTag(), item.index)
            refreshTwelveKey()
            return
        }
        runCatching { Rime.getContexts() }
        // 使用者明確點選的非碼串候選，允許本次引擎 commit buffer 直通編輯器。
        rawEngineCommitAllowed = true
        activeEditorInstance.commitRimeText()
        trime.updateComposing()
        refreshTwelveKey()
    }

    private fun commitCompletedSelection() {
        val completed = composition.completed() ?: return
        // false/例外保留完整 journal 與許可，使用者仍可退格重選或確認重試。
        runCatching { activeEditorInstance.commitText(completed.text, false) }
            .onSuccess {
                // 這輪已提交：清掉已確認序列的會話屬性，下一次按鍵建菜單不能沿用舊過濾/簡拼開關。
                Rime.setProperty(com.hazukieq.hkrime.core.multikey.InitialDisambiguation.PROPERTY, "")
                multiKeyController?.phonetics = emptyList()
            }
            .onFailure { Timber.e(it, "%s: editor commit failed", activePipelineLogTag()) }
    }

    /** 編輯器寫入前的最後守衛：生產與離線測試共用 commitThrough 交易。 */
    private fun currentEditorIdentity() = CompositionSession.EditorIdentity(
        activeEditorInstance.editorInfo, activeEditorInstance.inputConnection,
    )

    fun onEditorSessionChanged() {
        resetLearnedRunIfStale()
        withEngineLock {
            val editor = currentEditorIdentity()
            if (!composition.bindEditor(editor)) {
                cancelTwelveKeyComposition()
                composition.bindEditor(editor)
            }
        }
    }

    fun commitEditorText(text: String, editor: CompositionSession.EditorIdentity, write: () -> Boolean): Boolean = withEngineLock {
        if (!editor.same(currentEditorIdentity())) return@withEngineLock false
        if (!composition.belongsTo(editor)) {
            cancelTwelveKeyComposition()
            return@withEngineLock false
        }
        if (!composition.active) {
            return@withEngineLock if (isMultiKeyMode() && Rime.isComposing()) false else write()
        }
        val completed = composition.commitThrough(text, editor, write) ?: return@withEngineLock false
        PreeditPresentation.invalidate("")
        Rime.setProperty(com.hazukieq.hkrime.core.multikey.InitialDisambiguation.PROPERTY, "")
        multiKeyController?.phonetics = emptyList()
        learnCompletedSelection(completed)
        true
    }

    private fun learnCompletedSelection(completed: CompositionSession.Completion) {
        val text = completed.text
        runCatching {
            var learned = false
            completed.picks.forEach { pick ->
                if (pick.text.isNotEmpty() && pick.reading.isNotBlank()) {
                    if (Rime.learn_phrase(pick.text, pick.reading)) learned = true
                }
            }
            val bigramWords = completed.picks.mapNotNull { it.text.takeIf(String::isNotEmpty) }
            if (bigramWords.isNotEmpty()) {
                if (Rime.record_bigram_sequence(bigramWords.toTypedArray())) learned = true
            }
            // 多段選字中相鄰短詞對（2..4 字）在馬爾可夫轉移累計滿 2 次時，自動升格為 userdb 整詞，
            // 使 Poet 組句只需扣一次詞邊界懲罰，能正面壓過同碼普通話雙字詞（如「講分」vs「工分」）。
            for (i in 0 until completed.picks.size - 1) {
                val a = completed.picks[i]
                val b = completed.picks[i + 1]
                if (a.text.isEmpty() || b.text.isEmpty() || a.reading.isBlank() || b.reading.isBlank()) continue
                val pairText = a.text + b.text
                val cpCount = pairText.codePointCount(0, pairText.length)
                if (cpCount in 2..4 && Rime.query_bigram_count(a.text, b.text) >= 2) {
                    if (Rime.learn_phrase(pairText, "${a.reading.trim()} ${b.reading.trim()}")) {
                        learned = true
                    }
                }
            }
            val readings = completed.picks.joinToString(" ") { it.reading }
            val learnable = text.isNotEmpty() &&
                completed.picks.isNotEmpty() &&
                completed.picks.all { it.reading.isNotBlank() }
            if (learnable) {
                val now = System.currentTimeMillis()
                // 逐字上屏（每段一次提交）也要能攒成詞：同一編輯器、時間窗內接續的提交併進同一條碼串，直接寫入原生 userdb。
                val continues = completed.picks.size == 1 && runText.isNotEmpty() &&
                    now - runAt <= RUN_WINDOW_MS && runText.length + text.length <= MAX_RUN_LENGTH
                runCode = if (continues) runCode + completed.code else completed.code
                runText = if (continues) runText + text else text
                runReadings = if (continues) "$runReadings $readings" else readings
                runAt = now
                if (runText.length >= 2 && (text.length >= 2 || runText.length == 2 || completed.picks.size >= 2)) {
                    if (Rime.learn_phrase(runText, runReadings.trim())) learned = true
                }
            } else {
                resetLearnedRun()
            }
            if (learned) multiKeyController?.invalidateForEngine()
        }.onFailure { Timber.e(it, "%s: post-commit learning failed", activePipelineLogTag()) }
    }

    /** 逐字組詞的接續緩衝：跨提交累積碼串/文字/讀音，逾時或換編輯器即斷開。 */
    private var runCode = ""
    private var runText = ""
    private var runReadings = ""
    private var runAt = 0L

    /** 只有真的離開接續時間窗才斷開逐字組詞，避免提交後的收尾流程把緩衝清掉。 */
    private fun resetLearnedRunIfStale() {
        if (System.currentTimeMillis() - runAt > RUN_WINDOW_MS) resetLearnedRun()
    }

    private fun resetLearnedRun() {
        runCode = ""
        runText = ""
        runReadings = ""
        runAt = 0L
    }

    private fun restoreTwelveKeyCode(code: String) {
        multiKeyController?.phonetics = composition.phonetics
        Rime.setProperty(com.hazukieq.hkrime.core.multikey.InitialDisambiguation.PROPERTY,
            com.hazukieq.hkrime.core.multikey.PhoneticSelection.constraint(composition.phonetics))
        MultiKeyController.replayEngineCodeLocked(code, hakka12KeyHooks)
    }

    /** 原生 buffer 不等同於使用者完成選擇。拒絕意外提交並還原待選碼。 */
    fun consumeTwelveKeyEngineCommit(): Boolean = withEngineLock {
        val committed = Rime.getCommit()
        val allowRaw = rawEngineCommitAllowed
        rawEngineCommitAllowed = false
        if (committed && allowRaw && !composition.active) {
            activeEditorInstance.commitText(Rime.getCommitText(), false)
        } else if (committed) {
            Timber.w("%s: blocked unsolicited engine commit; remaining=%s", activePipelineLogTag(), composition.remaining)
            restoreTwelveKeyCode(composition.remaining)
        } else {
            val actual = Rime.RimeGetInput().orEmpty()
            when {
                actual.isEmpty() && composition.remaining.isNotEmpty() -> restoreTwelveKeyCode(composition.remaining)
                // 標點/符號不是碼串：不進 12 鍵選擇日誌，等用戶明確點選後直通提交。
                !CompositionInput.isCodeString(actual) -> composition.cancel()
                else -> composition.input(actual)
            }
        }
        PreeditPresentation.invalidate(composition.selectedText, composition.phonetics)
        trime.updateComposing()
        committed
    }

    fun hasTwelveKeySession(): Boolean = composition.active

    /** 在引擎處理按鍵前保存預期碼，防止 auto_commit 清空後無法恢復剛按的鍵。 */
    fun beforeTwelveKeyEngineKey(event: IntArray) {
        if (!isMultiKeyMode() || Rime.isAsciiMode() || event.isEmpty()) return
        if (event.size > 1 && event[1] and Rime.META_RELEASE_ON != 0) return
        onEditorSessionChanged()
        multiKeyController?.flushPendingRestoreLocked()
        if (Rime.RimeGetInput().isNullOrEmpty() && composition.remaining.isNotEmpty()) {
            restoreTwelveKeyCode(composition.remaining)
        }
        val code = Rime.RimeGetInput().orEmpty()
        val caret = runCatching { Rime.RimeGetCaretPos() }.getOrDefault(code.length)
        val intent = CompositionInput.beforeKey(code, caret, event[0], composition.canUndo)
        rawEngineCommitAllowed = intent.allowRawCommit
        composition.input(intent.code)
        multiKeyController?.phonetics = composition.phonetics
        PreeditPresentation.invalidate(composition.selectedText, composition.phonetics)
        multiKeyController?.invalidateForEngine()
    }

    /** 軟鍵盤與實體鍵盤共用；回車/空格只選一次，不強制提交尾碼。 */
    fun handleTwelveKeyKey(keyCode: Int): Boolean {
        if (!isMultiKeyMode() || (!composition.active && !Rime.isComposing())) return false
        if (keyCode == KeyEvent.KEYCODE_ESCAPE || keyCode == KeyEvent.KEYCODE_BACK) {
            cancelTwelveKeyComposition()
            trime.updateComposing()
            return true
        }
        if (keyCode == KeyEvent.KEYCODE_DEL) {
            // 快路徑：僅撤銷左列拼音確認時，不需先在主線程 flush 上一次後台重放（即將被新約束覆蓋），
            // 避免剛點完左列緊接著退格時主線程被上一次 80~100ms 後台枚舉阻塞。
            if (composition.phonetics.isNotEmpty() && composition.shouldUndoOnBackspace) {
                val prevRemaining = composition.remaining
                val restored = composition.undo()
                val rem = restored ?: composition.remaining
                if (rem == prevRemaining) {
                    val confirmed = composition.phonetics
                    val full = panelWanted || isCandidatePanelShown()
                    multiKeyController?.scheduleRestore(rem, confirmed)
                    PreeditPresentation.invalidate(composition.selectedText, confirmed)
                    preservePanelReading = true
                    val instant = multiKeyController?.lookupCached(rem, confirmed, full)
                        ?: optimisticPhoneticForActiveProfile(rem, confirmed)
                    if (instant != null) {
                        onMultiKeySnapshot(instant)
                    } else {
                        trime.updateComposing()
                    }
                    refreshTwelveKey()
                    return true
                }
                // 意外走到原碼變化分支（防禦性兜底）：同步還原引擎原碼
                withEngineLock {
                    restoreTwelveKeyCode(rem)
                    multiKeyController?.invalidateForEngine()
                    PreeditPresentation.invalidate(composition.selectedText, composition.phonetics)
                    preservePanelReading = true
                }
                trime.updateComposing()
                refreshTwelveKey()
                return true
            }
            var prevRemaining = ""
            var restoredCode: String? = null
            var shouldUndo = false
            withEngineLock {
                multiKeyController?.flushPendingRestoreLocked()
                prevRemaining = composition.remaining
                shouldUndo = composition.shouldUndoOnBackspace
                if (shouldUndo) {
                    restoredCode = composition.undo()
                    val rem = restoredCode ?: composition.remaining
                    if (rem != prevRemaining) {
                        // 撤銷了選字（剩餘原碼已變化）：同步還原引擎原碼並使舊緩存失效，
                        // 防止樂觀快照閃出舊尾碼候選，也避免連按退格或按鍵釋放時讀到過期輸入。
                        restoreTwelveKeyCode(rem)
                        multiKeyController?.invalidateForEngine()
                    } else {
                        // 僅撤銷拼音確認（原碼未變）：保留瞬時緩存/樂觀切換體驗，後台重放約束。
                        multiKeyController?.scheduleRestore(rem, composition.phonetics)
                    }
                    PreeditPresentation.invalidate(composition.selectedText, composition.phonetics)
                    preservePanelReading = true
                }
            }
            if (!shouldUndo) return false
            val rem = restoredCode ?: composition.remaining
            val confirmed = composition.phonetics
            val full = panelWanted || isCandidatePanelShown()
            if (rem != prevRemaining) {
                trime.updateComposing()
                refreshTwelveKey()
                return true
            }
            val instant = multiKeyController?.lookupCached(rem, confirmed, full)
                ?: optimisticPhoneticForActiveProfile(rem, confirmed)
            if (instant != null) {
                onMultiKeySnapshot(instant)
            } else {
                trime.updateComposing()
            }
            refreshTwelveKey()
            return true
        }
        if (keyCode != KeyEvent.KEYCODE_SPACE && keyCode != KeyEvent.KEYCODE_ENTER) return false
        if (composition.remaining.isEmpty() && composition.confirmSelected()) {
            commitCompletedSelection()
            trime.updateComposing()
            refreshTwelveKey()
            return true
        }
        val origin = if (keyCode == KeyEvent.KEYCODE_SPACE) CompositionSession.Origin.SPACE else CompositionSession.Origin.RETURN
        val item = currentSnapshot.barItems.firstOrNull()
        if (item != null) chooseTwelveKey(item, currentSnapshot.contextKey, origin) else refreshTwelveKey()
        return true
    }

    /**
     * 12 鍵與 26 鍵共用的組字期特殊鍵保護：
     * 1) 忽略開頭或連續重複的分詞符 `'`；
     * 2) 若光標前意外存在多個連續 `'`，單次退格一併刪除。
     */
    fun handleComposingSpecialKey(keyCode: Int, metaState: Int): Boolean {
        if (metaState != 0) return false
        if (keyCode == KeyEvent.KEYCODE_APOSTROPHE && (Rime.isComposing() || composition.active)) {
            return withEngineLock {
                if (isMultiKeyMode()) multiKeyController?.flushPendingRestoreLocked()
                val input = Rime.RimeGetInput().orEmpty()
                val caret = runCatching { Rime.RimeGetCaretPos() }.getOrDefault(input.length)
                CompositionInput.shouldIgnoreDelimiter(input, caret, allowWhenEmpty = false)
            }
        }
        if (keyCode == KeyEvent.KEYCODE_DEL && Rime.isComposing()) {
            return withEngineLock {
                if (isMultiKeyMode()) multiKeyController?.flushPendingRestoreLocked()
                val input = Rime.RimeGetInput().orEmpty()
                val caret = runCatching { Rime.RimeGetCaretPos() }.getOrDefault(input.length)
                val count = CompositionInput.backspaceCount(input, caret)
                if (count <= 1) return@withEngineLock false
                if (isMultiKeyMode() && !Rime.isAsciiMode()) {
                    onEditorSessionChanged()
                    rawEngineCommitAllowed = false
                    composition.input(CompositionInput.applyBackspace(input, caret))
                    multiKeyController?.phonetics = composition.phonetics
                    PreeditPresentation.invalidate(composition.selectedText, composition.phonetics)
                    multiKeyController?.invalidateForEngine()
                }
                val backEvent = Event.getRimeEvent(KeyEvent.KEYCODE_DEL, 0)
                repeat(count) {
                    if (!Rime.isComposing()) return@repeat
                    Rime.onKey(backEvent)
                }
                activeEditorInstance.commitRimeText()
                true
            }
        }
        // 3) 碼表方案（五筆/五筆畫/部件拆字）無匹配候選時按空格或回車：
        //    對齊搜狗等主流輸入法，清空無效編碼且不上屏原碼（直接為空）。
        if ((keyCode == KeyEvent.KEYCODE_SPACE || keyCode == KeyEvent.KEYCODE_ENTER) &&
            !isMultiKeyMode() &&
            !Rime.isAsciiMode() &&
            Rime.isComposing() &&
            activeInputPipeline() == com.hazukieq.hkrime.core.panel.InputPipeline.TABLE
        ) {
            val isEmptyTable = withEngineLock {
                val cands = Rime.getCandidates()
                cands == null || cands.isEmpty()
            }
            if (isEmptyTable) {
                withEngineLock { Rime.clearComposition() }
                hideCandidatePanel()
                trime.updateComposing()
                return true
            }
        }
        return false
    }

    fun cancelTwelveKeyComposition() {
        // 提交後的收尾也會走這裡；剛上屏 1 秒內的「接續組詞」緩衝要留著，只有真的取消才斷開。
        resetLearnedRunIfStale()
        withEngineLock {
            val hadSession = composition.active || isMultiKeyMode()
            composition.cancel()
            multiKeyController?.phonetics = emptyList()
            Rime.setProperty(com.hazukieq.hkrime.core.multikey.InitialDisambiguation.PROPERTY, "")
            rawEngineCommitAllowed = false
            PreeditPresentation.invalidate("")
            if (hadSession) Rime.clearComposition()
            multiKeyController?.invalidateForEngine()
        }
    }

    private fun onPickPanelCandidate(item: CandidatePanelAdapter.Item) {
        if (activeInputPipeline().isDirect) { pickDirectPanelCandidate(item); return }
        if (item.contextKey != currentSnapshot.contextKey) { refreshTwelveKey(); return }
        val fallback = currentSnapshot.fallback
        if (fallback != null && item.index < 0 && item.segment == -1 && item.text == fallback.letters) {
            chooseTwelveKey(CandidateSelection.fallback(item.text, currentSnapshot.remaining),
                item.contextKey, CompositionSession.Origin.FALLBACK)
            return
        }
        chooseTwelveKey(
            CandidateItem(
                item.text,
                item.comment,
                item.index,
                item.segment,
                item.restCode,
                item.inputSpan,
                item.engineSpan,
                openccModified = item.openccModified,
            ),
            item.contextKey,
            CompositionSession.Origin.PANEL,
        )
    }

    /** 更新「按段選字」的關聯度錨點（前一個上屏的字）；變化時讓快照緩存失效。 */
    private fun setSegmentAnchor(anchor: Char?) {
        val controller = multiKeyController ?: return
        if (controller.segmentAnchor == anchor) return
        controller.segmentAnchor = anchor
    }

    /**
     * 非 12 鍵面板點候選：走 librime 的全量下標（與 12 鍵同一套語義）。
     * index < 0 是「本地原文」兜底項：直接提交當前組合，不學習。
     */
    private fun pickDirectPanelCandidate(item: CandidatePanelAdapter.Item) {
        directExpandJob?.cancel()
        if (item.index < 0) {
            withEngineLock { runCatching { Rime.commitComposition() } }
            runCatching { activeEditorInstance.commitRimeText() }
                .onFailure { Timber.e(it, "direct panel: commitRimeText failed") }
            return
        }
        if (item.index > 0) {
            val topText = withEngineLock {
                runCatching { Rime.getCandidates()?.firstOrNull()?.text }.getOrNull()
            }
            if (topText != null && topText.length == item.text.length && topText != item.text) {
                com.hazukieq.hkrime.core.panel.NeuralLmReranker.onCandidatePicked(
                    pickedText = item.text,
                    topCandidateText = topText,
                    sameSpan = true,
                )
            }
        }
        val ok = withEngineLock {
            runCatching {
                val selected = Rime.select_candidate(item.index)
                if (selected) Rime.getContexts()
                selected
            }.getOrDefault(false)
        }
        if (!ok) {
            Timber.w("direct panel: select_candidate(%d) failed", item.index)
            return
        }
        runCatching { activeEditorInstance.commitRimeText() }
            .onFailure { Timber.e(it, "direct panel: commitRimeText failed") }
    }

    /** 除錯：只印出分段信息，不再移動 caret / 改引擎狀態。 */
    fun debugCaretScan() {
        val input = Rime.RimeGetInput() ?: return
        Timber.i(
            "caretScan input=[%s] caret=%s segs=%s",
            input,
            Rime.RimeGetCaretPos(),
            Rime.getRimeCompositionSegments().joinToString(","),
        )
    }

    /** 除錯：列印當前快照。 */
    fun debugCaretProbe() {
        val snapshot = multiKeyController?.snapshot
        Timber.i(
            "caretProbe snapshot input=[%s] consumedEnd=%s remaining=[%s] initial=[%s] groups=%s",
            snapshot?.input,
            snapshot?.consumedEnd,
            snapshot?.remaining,
            snapshot?.initial?.toString().orEmpty(),
            snapshot?.groups?.joinToString("|") { "${it.reading}:${it.size}" },
        )
    }

    /** 候選刷新後呼叫：12 鍵重建快照；其它方案只刷新展開面板。 */
    fun onCandidatesRefreshed() {
        val refreshT0 = System.nanoTime()
        try {
            doOnCandidatesRefreshed()
        } finally {
            val ms = (System.nanoTime() - refreshT0) / 1e6
            if (ms > 40.0) Timber.w("perf: onCandidatesRefreshed %.1fms", ms)
        }
    }

    private fun doOnCandidatesRefreshed() {
        if (!Rime.isComposing() && !composition.active) setSegmentAnchor(null)
        if (isMultiKeyMode()) {
            // 按鍵後立即重建快照（不 debounce）；面板關閉時固定枚舉 64 條，
            // 面板打開才全量枚舉（按鍵卡頓的另一半原因：每鍵 600 條枚舉）。
            if (suppressSnapshotRefresh) {
                // 這次刷新是「快照落地後重畫 preedit」帶來的，當前快照已是最新，不必重建。
                suppressSnapshotRefresh = false
                return
            }
            refreshTwelveKey()
            return
        }
        if (!Rime.isComposing()) {
            directBarItems = emptyList()
            candidateBarBinder?.clear()
            syncKeyboardSyllableSidebar(PanelSnapshot.EMPTY)
            if (isCandidatePanelShown() || panelWanted) hideCandidatePanel()
            return
        }
        val barSnap = buildDirectSnapshot(PanelTuning.BAR_CANDIDATES)
        if (barSnap.barItems.isNotEmpty() || barSnap.fallback != null) {
            directBarItems = barSnap.barItems
            candidateBarBinder?.bind(barSnap)
        } else {
            directBarItems = emptyList()
            candidateBarBinder?.clear()
        }
        syncKeyboardSyllableSidebar(PanelSnapshot.EMPTY)
        if (!isCandidatePanelShown() && !panelWanted) return
        // 宿主光標閃爍/重複 onUpdateSelection 等空刷新：若引擎編碼狀態未變且面板已展開，直接跳過，
        // 避免每隔 1 秒重複重繪面板與左列閃爍。
        if (isCandidatePanelShown() && lastDirectContextKey.isNotEmpty()) {
            val currentKey = withEngineLock {
                runCatching { EngineLocalState.read().contextKey }.getOrDefault("")
            }
            if (currentKey == lastDirectContextKey) return
        }
        refreshDirectPanel(showIfHidden = !isCandidatePanelShown(), preserveReading = false, reason = "composing")
    }

    // ---------- 展開面板：非 12 鍵方案（全字母 26 鍵等） ----------

    /**
     * 非客語 12 鍵方案（如 26 鍵 rime_ice、朙月拼音、五筆、筆畫、其它方言/語言）的展開面板快照：
     * - 絕不混入客語 12 鍵詞庫或客語音節分組；
     * - 始終保留左列：優先按引擎 comment 分組，無 comment 時按候選覆蓋的 preedit 音節/編碼跨度分組。
     */
    private fun buildDirectSnapshot(
        maxCandidates: Int = PanelTuning.MAX_CANDIDATES,
    ): com.hazukieq.hkrime.core.panel.PanelSnapshot = withEngineLock {
        runCatching {
            Rime.setProperty(com.hazukieq.hkrime.core.multikey.InitialDisambiguation.PROPERTY, "")
            val local = EngineLocalState.read()
            if (local.isEmpty) return@runCatching com.hazukieq.hkrime.core.panel.PanelSnapshot.EMPTY
            val schemaId = Rime.getSchemaId()
            val pipeline = com.hazukieq.hkrime.core.panel.InputPipeline.fromLoadedDirectSchema(schemaId)
            val tableRailMode = com.hazukieq.hkrime.core.panel.TableRailMode.fromLoadedSchema(schemaId)
            DirectPanelSnapshotBuilder.build(
                local = local,
                maxCandidates = maxCandidates,
                pipeline = pipeline,
                tableRailMode = tableRailMode,
            )
        }.getOrDefault(com.hazukieq.hkrime.core.panel.PanelSnapshot.EMPTY)
    }

    /**
     * Cancels all coroutines and cleans up.
     */
    override fun onDestroy() {
        cancelTwelveKeyComposition()
        clipChangeListener?.let { listener ->
            runCatching {
                val cm = trime.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                cm?.removePrimaryClipChangedListener(listener)
            }
        }
        clipChangeListener = null
        intentReceiver?.unregisterReceiver(trime)
        intentReceiver = null

        candidateView?.setCandidateListener(null)
        candidateView = null

        candidateRoot = null

        mainKeyboardView?.setOnKeyboardActionListener(null)
        mainKeyboardView = null

        quickSheetPanelController?.destroy()
        quickSheetPanelController = null

        cancel()
        instance = null
    }

    override fun onStartInputView(instance: EditorInstance, restarting: Boolean) {
        super.onStartInputView(instance, restarting)
        lastKeyAtNs = 0L
        // 新輸入框/新會話：面板狀態一律復位，否則會留下「鍵盤被 GONE、面板空的」灰塊
        if (!restarting) cancelTwelveKeyComposition()
        hideCandidatePanel()
        multiKeyController?.reset()
        candidatePanelRoot?.visibility = android.view.View.GONE
        isComposable = false
        performEnterAsLineBreak = false
        var tempAsciiMode = if (shouldResetAsciiMode) false else null
        var keyboardType =
            when (instance.editorInfo!!.imeOptions and EditorInfo.IME_FLAG_FORCE_ASCII) {
                EditorInfo.IME_FLAG_FORCE_ASCII -> {
                    tempAsciiMode = true
                    ".ascii"
                }
                else -> {
                    val inputAttrsRaw = instance.editorInfo!!.inputType
                    when (inputAttrsRaw and InputType.TYPE_MASK_CLASS) {
                        InputType.TYPE_CLASS_NUMBER,
                        InputType.TYPE_CLASS_PHONE,
                        InputType.TYPE_CLASS_DATETIME -> {
                            tempAsciiMode = true
                            "number"
                        }
                        InputType.TYPE_CLASS_TEXT -> {
                            when (inputAttrsRaw and InputType.TYPE_MASK_VARIATION) {
                                InputType.TYPE_TEXT_VARIATION_SHORT_MESSAGE -> {
                                    null.also { performEnterAsLineBreak = true }
                                }
                                InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS,
                                InputType.TYPE_TEXT_VARIATION_PASSWORD,
                                InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD,
                                InputType.TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS,
                                InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD -> {
                                    Timber.i(
                                        "EditorInfo: " +
                                            " inputAttrsRaw" + inputAttrsRaw +
                                            "; InputType" + (inputAttrsRaw and InputType.TYPE_MASK_VARIATION)
                                    )

                                    tempAsciiMode = true
                                    ".ascii"
                                }
                                else -> null.also { isComposable = true }
                            }
                        }
                        else -> {
                            if (inputAttrsRaw <= 0) return
                            null.also { isComposable = inputAttrsRaw > 0 }
                        }
                    }
                }
            }

        clipboardStore?.syncFromSystem(trime)
        keyboardSwitcher.let {
            it.resize(trime.maxWidth)
            // Select a keyboard based on the input type of the editing field.
            it.startKeyboard(keyboardType)
        }

        // style/reset_ascii_mode指定了弹出键盘时是否重置ASCII状态。
        // 键盘的reset_ascii_mode指定了重置时是否重置到keyboard的ascii_mode描述的状态；
        // 但输入框已明确要求强制 ASCII（数字/验证码/电话/密码）时，不得被重置回中文态。
        if (tempAsciiMode != true && shouldResetAsciiMode && keyboardSwitcher.currentKeyboard.isResetAsciiMode) {
            tempAsciiMode = keyboardSwitcher.currentKeyboard.asciiMode
        }
        val targetAscii = tempAsciiMode
        if (Rime.isInitialized()) {
            targetAscii?.let { Rime.setOption("ascii_mode", it) }
            isComposable = isComposable && !Rime.isEmpty()
        } else if (targetAscii != null) {
            // 僅延後同步 ascii_mode，不在首幀繪製前搶先啟動 Rime.get()
            trime.setPendingAsciiModeAfterWarmup(targetAscii)
        }
        if (!trime.onEvaluateInputViewShown()) {
            // Show candidate view when using physical keyboard
            trime.setCandidatesViewShown(isComposable)
        }
    }

    fun onOptionChanged(option: String, value: Boolean) {
        if (trime.isHardwareKeyboardModeActive) return
        when (option) {
            "ascii_mode" -> {
                if (value && composition.active) cancelTwelveKeyComposition()
            }
            "_hide_candidate" -> {
                candidateRoot?.visibility = if (!value) View.VISIBLE else View.GONE
                trime.setCandidatesViewShown(isComposable && !value)
            }
            "_hide_key_hint" -> if (mainKeyboardView != null) mainKeyboardView!!.setShowHint(!value)
            "_hide_key_symbol" -> if (mainKeyboardView != null) mainKeyboardView!!.setShowSymbol(!value)
            else -> if (option.startsWith("_keyboard_") &&
                option.length > 10 && value
            ) {
                val keyboard = option.substring(10)
                keyboardSwitcher.switchToKeyboard(keyboard)
                trime.bindKeyboardToInputView()
            } else if (option.startsWith("_key_") && option.length > 5 && value) {
                shouldUpdateRimeOption = false // 防止在 handleRimeNotification 中 setOption
                val key = option.substring(5)
                onEvent(Event(key))
                shouldUpdateRimeOption = true
            }
        }
        // 僅在真正影響鍵面標籤/狀態的選項變化時才重繪整張鍵盤，避免 soft_cursor/_horizontal/global_* 觸發全鍵盤重繪。
        val affectsKeyVisual = option == "ascii_mode" ||
            option == "full_shape" ||
            option == "ascii_punct" ||
            option == "_hide_key_hint" ||
            option == "_hide_key_symbol" ||
            option.startsWith("_keyboard_") ||
            option.startsWith("_key_")
        if (affectsKeyVisual) {
            mainKeyboardView?.invalidateAllKeys()
        }

        // 方案開關改變 filter 輸出，使快照緩存失效並刷新。
        multiKeyController?.invalidateForOptions()
        PreeditPresentation.invalidate(composition.selectedText, composition.phonetics)
        if (isMultiKeyMode()) {
            if (Rime.isComposing()) refreshTwelveKey()
        } else if (isCandidatePanelShown() || panelWanted) {
            lastDirectContextKey = ""
            refreshDirectPanel(showIfHidden = !isCandidatePanelShown(), preserveReading = true, reason = "option")
        }
    }

    override fun onPress(keyEventCode: Int) {
        trime.inputFeedbackManager?.let {
            it.keyPressVibrate()
            it.keyPressSound(keyEventCode)
        }
    }

    override fun onRelease(keyEventCode: Int) {
        Timber.d(
            "\t<TrimeInput>\tonRelease() needSendUpRimeKey=" + needSendUpRimeKey + ", keyEventcode=" + keyEventCode +
                ", Event.getRimeEvent=" + Event.getRimeEvent(keyEventCode, Rime.META_RELEASE_ON)
        )
        if (needSendUpRimeKey) {
            // 按鍵釋放也會處理引擎與上下文，必須和後台枚舉共用引擎鎖。
            withEngineLock {
                multiKeyController?.flushPendingRestoreLocked()
                if (shouldUpdateRimeOption) {
                    Rime.setOption("soft_cursors", true)
                    Rime.setOption("_horizontal", trime.imeConfig.getBoolean("horizontal"))
                    shouldUpdateRimeOption = false
                }
                // todo 释放按键可能不对
                val handled = Rime.onKey(Event.getRimeEvent(keyEventCode, Rime.META_RELEASE_ON))
                if (handled || !isMultiKeyMode()) {
                    activeEditorInstance.commitRimeText()
                }
            }
        }
        Timber.d("\t<TrimeInput>\tonRelease() finish")
    }

    // KeyboardEvent 处理软键盘事件
    /** 最近一次按鍵的時間戳（ns）：用來量「按鍵 → 候選條落地」的延遲。 */
    private var lastKeyAtNs = 0L


    /** 最近一次發佈的快照：候選條、面板、preedit 預覽、空格上屏全部只讀這一份。 */
    private var currentSnapshot: PanelSnapshot = PanelSnapshot.EMPTY

    /**
     * 抑制「下一次候選刷新」：快照落地後重畫 preedit 會走 `updateComposing()`，
     * 而它內部會調 [onCandidatesRefreshed] 再刷一次快照——那時快照已經是最新的，純屬重複。
     */
    private var suppressSnapshotRefresh = false

    override fun onEvent(event: Event?) {
        lastKeyAtNs = System.nanoTime()
        withEngineLock { onEventLocked(event) }
    }

    private fun onEventLocked(event: Event?) {
        event ?: return
        if (event.hasAtoms()) {
            onTokenKeyLocked(event.atoms)
            return
        }
        if (!event.commit.isNullOrEmpty()) {
            // Directly commit the text and don't dispatch to Rime
            activeEditorInstance.commitText(event.commit, false)
            return
        }
        if (!event.text.isNullOrEmpty()) {
            onText(event.text)
            return
        }
        when (event.code) {
            KeyEvent.KEYCODE_SWITCH_CHARSET -> { // Switch status
                if (event.toggle == "ascii_mode" && !Rime.isAsciiMode() && composition.active) {
                    cancelTwelveKeyComposition()
                }
                Rime.toggleOption(event.toggle)
                activeEditorInstance.commitRimeText()
            }
            KeyEvent.KEYCODE_EISU -> { // Switch keyboard
                if (ClipboardPanelController.isClipboardSelect(event.select)) {
                    toggleClipboardPanel()
                    return
                }
                if (EditPanelController.isEditSelect(event.select)) {
                    if (composition.active) cancelTwelveKeyComposition()
                    hideCandidatePanel()
                    ensureEditPanelController()?.show()
                    return
                }
                val symbolTab = SymbolPanelController.mapSelectToInitialTab(event.select)
                if (symbolTab != null) {
                    if (composition.active) cancelTwelveKeyComposition()
                    hideCandidatePanel()
                    ensureSymbolPanelController()?.show(symbolTab)
                    return
                }
                val targetSelect = if (event.isKeyboardToggle) {
                    event.resolveToggleTarget(
                        keyboardSwitcher.getCurrentKeyboardName(),
                        keyboardSwitcher.keyboardNames.firstOrNull().orEmpty(),
                    )
                } else {
                    event.select
                }
                symbolPanelController?.hide()
                editPanelController?.hide()
                clipboardPanelController?.hide()
                quickSheetPanelController?.hide()
                keyboardSwitcher.switchToKeyboard(targetSelect)
                if (!isMultiKeyMode() && composition.active) {
                    cancelTwelveKeyComposition()
                }
                /** Set ascii mode according to keyboard's settings, can not place into [Rime.handleRimeNotification] */
                Rime.setOption("ascii_mode", keyboardSwitcher.asciiMode)
                trime.bindKeyboardToInputView()
                trime.updateComposing()
            }
            KeyEvent.KEYCODE_LANGUAGE_SWITCH -> { // Switch IME
                when {
                    event.select!!.contentEquals(".next") -> {
                        trime.switchToNextIme()
                    }
                    event.select.isNotEmpty() -> {
                        trime.switchToPrevIme()
                    }
                    else -> {
                        imeManager.showInputMethodPicker()
                    }
                }
            }
            KeyEvent.KEYCODE_FUNCTION -> { // Command Express
                // Comments from trime.yaml:
                // %s或者%1$s爲當前字符
                // %2$s爲當前輸入的編碼
                // %3$s爲光標前字符
                // %4$s爲光標前所有字符
                val arg = String.format(
                    event.option,
                    activeEditorInstance.lastCommittedText,
                    Rime.RimeGetInput(),
                    activeEditorInstance.getTextBeforeCursor(1),
                    activeEditorInstance.getTextBeforeCursor(1024)
                )
                if (event.command == "paste_by_char") {
                    trime.pasteByChar()
                } else if (event.command == "candidate_panel") {
                    // 12 鍵 /、：在組字中切換候選面板，主題對應 Panel_toggle 事件。
                    toggleCandidatePanel()
                } else if (event.command == "symbol_panel") {
                    if (composition.active) cancelTwelveKeyComposition()
                    hideCandidatePanel()
                    ensureSymbolPanelController()?.show(event.option)
                } else {
                    val textFromCommand = ShortcutUtils
                        .call(trime, event.command, arg)
                    if (textFromCommand != null) {
                        activeEditorInstance.commitText(textFromCommand)
                        trime.updateComposing()
                    }
                }
            }
            KeyEvent.KEYCODE_SETTINGS -> { // Settings
                when (event.option) {
                    "theme" -> toggleQuickSheetPanel(com.hazukieq.hkrime.ime.panel.QuickSheetPanelController.Mode.THEME)
                    "color" -> toggleQuickSheetPanel(com.hazukieq.hkrime.ime.panel.QuickSheetPanelController.Mode.THEME)
                    "schema" -> toggleQuickSheetPanel(com.hazukieq.hkrime.ime.panel.QuickSheetPanelController.Mode.SCHEMA)
                    else -> trime.launchSettings()
                }
            }
            KeyEvent.KEYCODE_PROG_RED -> toggleQuickSheetPanel(com.hazukieq.hkrime.ime.panel.QuickSheetPanelController.Mode.THEME) // Color schemes
            // 長按 meta/Menu 顯示原生內嵌方案切換面板（與剪切板視覺一致）。
            KeyEvent.KEYCODE_MENU -> toggleQuickSheetPanel(com.hazukieq.hkrime.ime.panel.QuickSheetPanelController.Mode.SCHEMA)
            else -> onKey(event.code, event.mask or trime.keyboardSwitcher.currentKeyboard.modifer)
        }
    }

    private fun onTokenKeyLocked(atoms: Array<String>) {
        if (atoms.isEmpty()) return
        if (Rime.isAsciiMode()) {
            activeEditorInstance.commitText(atoms[0], false)
            return
        }
        if (isMultiKeyMode()) {
            onEditorSessionChanged()
            multiKeyController?.flushPendingRestoreLocked()
            if (Rime.RimeGetInput().isNullOrEmpty() && composition.remaining.isNotEmpty()) {
                restoreTwelveKeyCode(composition.remaining)
            }
            val currentLen = maxOf(
                Rime.RimeGetInput().orEmpty().length,
                composition.remaining.length,
            )
            if (currentLen >= com.hazukieq.hkrime.core.multikey.CompositionInput.MAX_CODE_LENGTH) {
                trime.notifyCodeLimitReached()
                return
            }
            val t0 = System.nanoTime()
            Rime.pushTokenKey(atoms)
            val t1 = System.nanoTime()
            val bindings = Rime.getTokenBindings()
            MultiKeyTokenBindings.update(bindings)
            if (MultiKeyProfile.active == MultiKeyProfile.Hakka12Key) {
                TwelveKeyPreedit.updateTokenBindings(bindings)
            }
            val actual = Rime.RimeGetInput().orEmpty()
            rawEngineCommitAllowed = false
            composition.input(actual)
            multiKeyController?.phonetics = composition.phonetics
            PreeditPresentation.invalidate(composition.selectedText, composition.phonetics)
            multiKeyController?.invalidateForEngine()
            val t2 = System.nanoTime()
            activeEditorInstance.commitRimeText()
            val t3 = System.nanoTime()
            if ((t3 - t0) > 30_000_000L) {
                Timber.i(
                    "%s:slow-token push=%.1fms prep=%.1fms commit=%.1fms total=%.1fms",
                    activePipelineLogTag(),
                    (t1 - t0) / 1e6, (t2 - t1) / 1e6, (t3 - t2) / 1e6, (t3 - t0) / 1e6,
                )
            }
            return
        }
        if (com.hazukieq.hkrime.core.multikey.CompositionInput.isCodeLimitReached(
                Rime.RimeGetInput(),
            )
        ) {
            trime.notifyCodeLimitReached()
            return
        }
        Rime.pushTokenKey(atoms)
        activeEditorInstance.commitRimeText()
    }

    override fun onKey(keyEventCode: Int, metaState: Int) {
        printModifierKeyState(metaState, "keyEventCode=" + keyEventCode)
        if (trime.handleKey(keyEventCode, metaState)) return
        if (metaState == 0 && keyEventCode in KeyEvent.KEYCODE_0..KeyEvent.KEYCODE_9) {
            needSendUpRimeKey = false
            activeEditorInstance.commitText(('0' + (keyEventCode - KeyEvent.KEYCODE_0)).toString(), false)
            return
        }
        if (Keycode.hasSymbolLabel(keyEventCode)) {
            needSendUpRimeKey = false
            activeEditorInstance.commitText(Keycode.getSymbolLabell(Keycode.valueOf(keyEventCode)))
            return
        }
        needSendUpRimeKey = false
        activeEditorInstance.sendDownUpKeyEvent(keyEventCode, metaState)
    }

    override fun onText(text: CharSequence?) {
        withEngineLock { onTextLocked(text) }
    }

    private fun onTextLocked(text: CharSequence?) {
        text ?: return
        if (isMultiKeyMode()) multiKeyController?.flushPendingRestoreLocked()
        if (!text.startsWithAsciiChar() && Rime.isComposing() && !(isMultiKeyMode() && !Rime.isAsciiMode())) {
            Rime.commitComposition()
            activeEditorInstance.commitRimeText()
        }
        var textToParse = text
        while (textToParse!!.isNotEmpty()) {
            var target: String
            val escapeTagMatcher = DELIMITER_PROPERTY_KEY.toPattern().matcher(textToParse)
            val propertyGroupMatcher = DELIMITER_PROPERTY_GROUP.toPattern().matcher(textToParse)
            when {
                escapeTagMatcher.matches() -> {
                    target = escapeTagMatcher.group(1) ?: ""
                    if (target.isNotEmpty() && target.all { it == '\'' } && (Rime.isComposing() || composition.active)) {
                        val input = Rime.RimeGetInput().orEmpty()
                        val caret = runCatching { Rime.RimeGetCaretPos() }.getOrDefault(input.length)
                        if (CompositionInput.shouldIgnoreDelimiter(input, caret, allowWhenEmpty = false)) {
                            textToParse = textToParse.substring(target.length)
                            continue
                        }
                        if (!isMultiKeyMode() && !Rime.isAsciiMode() &&
                            activeInputPipeline() == com.hazukieq.hkrime.core.panel.InputPipeline.TABLE
                        ) {
                            val sid = Rime.getSchemaId()
                            val alpha = Rime.getSchemaValueCached(sid, "table/alphabet")?.toString().orEmpty()
                            val tableDelim = Rime.getSchemaValueCached(sid, "table/delimiter")?.toString().orEmpty()
                            val sentenceRaw = Rime.getSchemaValueCached(sid, "lexicon/sentence")
                            val tableSentence = sentenceRaw == true ||
                                sentenceRaw?.toString().equals("true", ignoreCase = true)
                            val cands = Rime.getCandidates()
                            if ((!alpha.contains('\'') && !tableDelim.contains('\'') && !tableSentence) ||
                                cands == null || cands.isEmpty()
                            ) {
                                textToParse = textToParse.substring(target.length)
                                continue
                            }
                        }
                        if (CompositionInput.isCodeLimitReached(input)) {
                            trime.notifyCodeLimitReached()
                            textToParse = textToParse.substring(target.length)
                            continue
                        }
                        val consumedLen = target.length
                        target = "'"
                        if (isMultiKeyMode() && !Rime.isAsciiMode()) {
                            onEditorSessionChanged()
                            val intent = CompositionInput.beforeKey(input, caret, '\''.code, composition.canUndo)
                            rawEngineCommitAllowed = false
                            composition.input(intent.code)
                            multiKeyController?.phonetics = composition.phonetics
                            PreeditPresentation.invalidate(composition.selectedText, composition.phonetics)
                            multiKeyController?.invalidateForEngine()
                        }
                        Rime.onText(target)
                        if (!activeEditorInstance.commitRimeText() && !Rime.isComposing()) {
                            activeEditorInstance.commitText(target)
                        }
                        trime.updateComposing()
                        textToParse = textToParse.substring(consumedLen)
                        continue
                    }
                    Rime.onText(target)
                    if (!activeEditorInstance.commitRimeText() && !Rime.isComposing()) {
                        activeEditorInstance.commitText(target)
                    }
                    trime.updateComposing()
                }
                propertyGroupMatcher.matches() -> {
                    target = propertyGroupMatcher.group(1) ?: ""
                    onEvent(Event(target))
                }
                else -> {
                    target = textToParse.substring(0, 1)
                    onEvent(Event(target))
                }
            }
            textToParse = textToParse.substring(target.length)
        }
        needSendUpRimeKey = false
    }

    /**
     * Commits the pressed candidate and suggest the following words.
     */
    override fun onCandidatePressed(index: Int) {
        withEngineLock { onCandidatePressedLocked(index) }
    }

    private fun onCandidatePressedLocked(index: Int) {
        onPress(0)
        if (isMultiKeyMode() && (Rime.isComposing() || composition.active ||
                currentSnapshot.hasCandidates || currentSnapshot.fallback != null)) {
            onTwelveKeyCandidatePressed(index)
            return
        }
        if (isMultiKeyMode()) {
            // 未組字：候選條上的條目是方案開關
            if (index >= 0) {
                Rime.toggleOption(index)
                trime.updateComposing()
            }
            return
        }
        if (!Rime.isComposing()) {
            if (index >= 0) {
                Rime.toggleOption(index)
                trime.updateComposing()
            }
        } else if (true) {
            val barItem = directBarItems.getOrNull(index)
            if (barItem != null) {
                if (barItem.index < 0) {
                    Rime.commitComposition()
                    activeEditorInstance.commitRimeText()
                } else {
                    if (barItem.index > 0) {
                        val topText = directBarItems.firstOrNull()?.text
                        if (topText != null && topText.length == barItem.text.length && topText != barItem.text) {
                            com.hazukieq.hkrime.core.panel.NeuralLmReranker.onCandidatePicked(
                                pickedText = barItem.text,
                                topCandidateText = topText,
                                sameSpan = true,
                            )
                        }
                    }
                    if (Rime.select_candidate(barItem.index)) {
                        Rime.getContexts()
                        activeEditorInstance.commitRimeText()
                    }
                }
            } else if (Rime.selectCandidate(index)) {
                activeEditorInstance.commitRimeText()
            } else if (index == 0 && Rime.isComposing() && Rime.getCandidates().isNullOrEmpty()) {
                // 組字中無引擎候選（如五筆空碼 pphj）：點候選條上的編碼兜底項直接上屏原碼。
                Rime.commitComposition()
                activeEditorInstance.commitRimeText()
            }
        } else if (index == 9) {
            trime.handleKey(KeyEvent.KEYCODE_0, 0)
        } else {
            trime.handleKey(KeyEvent.KEYCODE_1 + index, 0)
        }
    }

    /** 12 鍵候選條：index 是條目下標；fallback 是條目列表末尾的本地原文項。 */
    private fun onTwelveKeyCandidatePressed(index: Int) {
        val snapshot = currentSnapshot
        val item = snapshot.barItems.getOrNull(index)
        if (item != null) {
            chooseTwelveKey(item, snapshot.contextKey, CompositionSession.Origin.BAR)
        } else if (index == snapshot.barItems.size && snapshot.fallback != null) {
            chooseTwelveKey(
                CandidateSelection.fallback(snapshot.fallback.letters, snapshot.remaining),
                snapshot.contextKey, CompositionSession.Origin.FALLBACK,
            )
        }
    }

    override fun onCandidateSymbolPressed(arrow: String) {
        withEngineLock { onCandidateSymbolPressedLocked(arrow) }
    }

    private fun onCandidateSymbolPressedLocked(arrow: String) {
        when (arrow) {
            Candidate.PAGE_UP_BUTTON -> onKey(KeyEvent.KEYCODE_PAGE_UP, 0)
            Candidate.PAGE_DOWN_BUTTON -> onKey(KeyEvent.KEYCODE_PAGE_DOWN, 0)
            Candidate.PAGE_EX_BUTTON -> toggleCandidatePanel()
            // 候選為空時，右側按鈕的行為是收起鍵盤
            Candidate.HIDE_KEYBOARD_BUTTON -> Trime.getService().requestHideSelf(0)
            // Gboard 式左側菜單：原生內嵌開關面板（與剪切板視覺一致）
            Candidate.MENU_BUTTON ->
                toggleQuickSheetPanel(com.hazukieq.hkrime.ime.panel.QuickSheetPanelController.Mode.SWITCH)
            // 原生剪切板面板
            Candidate.CLIPBOARD_BUTTON -> toggleClipboardPanel()
            // 剪切板右側：原生文字編輯面板
            Candidate.EDIT_BUTTON -> toggleEditPanel()
            // 剪切板右側：原生輸入方案切換面板
            Candidate.SCHEMA_BUTTON ->
                toggleQuickSheetPanel(com.hazukieq.hkrime.ime.panel.QuickSheetPanelController.Mode.SCHEMA)
            // 方案右側：原生快速切換鍵盤布局面板
            Candidate.LAYOUT_BUTTON ->
                toggleQuickSheetPanel(com.hazukieq.hkrime.ime.panel.QuickSheetPanelController.Mode.LAYOUT)
            // 展開箭頭左側：原生內嵌配色/主題面板
            Candidate.THEME_BUTTON ->
                toggleQuickSheetPanel(com.hazukieq.hkrime.ime.panel.QuickSheetPanelController.Mode.THEME)
        }
    }

    private fun toggleQuickSheetPanel(mode: com.hazukieq.hkrime.ime.panel.QuickSheetPanelController.Mode) {
        val controller = ensureQuickSheetPanelController() ?: return
        if (controller.isShown && controller.currentMode == mode) {
            controller.hide()
            return
        }
        if (composition.active) cancelTwelveKeyComposition()
        hideCandidatePanel()
        controller.show(mode)
    }

    private fun toggleClipboardPanel() {
        val controller = ensureClipboardPanelController() ?: return
        if (controller.isShown) {
            controller.hide()
            return
        }
        if (composition.active) cancelTwelveKeyComposition()
        hideCandidatePanel()
        controller.show()
    }

    private fun toggleEditPanel() {
        val controller = ensureEditPanelController() ?: return
        if (controller.isShown) {
            controller.hide()
            return
        }
        if (composition.active) cancelTwelveKeyComposition()
        hideCandidatePanel()
        controller.show()
    }

    override fun onCandidateLongClicked(index: Int) {
        // 12 鍵候選使用全局下標，當前禁用長按刪詞，避免以頁內位置誤刪。
        if (isMultiKeyMode()) return
        Rime.deleteCandidate(index)
        trime.updateComposing()
    }
}
