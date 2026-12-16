/*
 * Copyright (C) 2015-present, osfans
 * waxaca@163.com https://github.com/osfans
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program.  If not, see <http://www.gnu.org/licenses/>.
 */

package com.hazukieq.hkrime.ime.core

import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Color
import android.inputmethodservice.InputMethodService
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.MessageQueue
import android.os.StrictMode
import android.os.SystemClock
import android.text.InputType
import android.view.Display
import android.view.Gravity
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.View
import android.view.WindowManager
import android.view.inputmethod.CursorAnchorInfo
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.Toast
import com.blankj.utilcode.util.BarUtils
import com.hazukieq.hkrime.BuildConfig
import com.hazukieq.hkrime.core.Rime
import com.hazukieq.hkrime.core.RimeEngineExecutor
import com.hazukieq.hkrime.core.multikey.CompositionInput
import com.hazukieq.hkrime.core.multikey.MultiKeyController
import com.hazukieq.hkrime.core.multikey.PhonologySpec
import com.hazukieq.hkrime.core.panel.NeuralLmReranker
import com.hazukieq.hkrime.core.twelvekey.TwelveKeyPreedit
import com.hazukieq.hkrime.data.AppPrefs
import com.hazukieq.hkrime.data.Config
import com.hazukieq.hkrime.databinding.InputRootBinding
import com.hazukieq.hkrime.ime.enums.Keycode
import com.hazukieq.hkrime.ime.hardware.HardwareKeyboardController
import com.hazukieq.hkrime.ime.keyboard.Event
import com.hazukieq.hkrime.ime.keyboard.InputFeedbackManager
import com.hazukieq.hkrime.ime.keyboard.Key
import com.hazukieq.hkrime.ime.keyboard.KeyboardSwitcher
import com.hazukieq.hkrime.ime.keyboard.KeyboardView
import com.hazukieq.hkrime.ime.lifecycle.LifecycleInputMethodService
import com.hazukieq.hkrime.ime.text.Candidate
import com.hazukieq.hkrime.ime.text.TextInputManager
import com.hazukieq.hkrime.ime.text.TouchPreeditPopupWindow
import com.hazukieq.hkrime.settings.PrefMainActivity
import com.hazukieq.hkrime.util.DiagLog
import com.hazukieq.hkrime.util.LogFileTree
import com.hazukieq.hkrime.util.NativeCrashGuard
import com.hazukieq.hkrime.util.SentenceCorpusRecorder
import com.hazukieq.hkrime.util.ShortcutUtils
import com.hazukieq.hkrime.util.ViewUtils
import java.util.concurrent.CopyOnWriteArrayList
import timber.log.Timber

/** [InputMethodService] 輸入法主程序 */
open class Trime : LifecycleInputMethodService() {

    private val prefs: AppPrefs
        get() = AppPrefs.defaultInstance()

    /** 輸入視圖（鍵盤控件）是否已建好；背景維護後重綁鍵盤要等它。 */
    val isInputViewReady: Boolean
        get() = inputRootBinding != null || showingHardwareCanvas

    /** 输入法配置 */
    val imeConfig: Config
        get() = Config.get(this)

    private var darkMode: Boolean = false // 当前键盘主题是否处于暗黑模式
    private var mainKeyboardView: KeyboardView? = null // 主軟鍵盤

    @JvmField
    var keyboardSwitcher: KeyboardSwitcher? = null // 键盘切换器

    private var mCandidate: Candidate? = null // 候選
    private var mCandidateRoot: View? = null

    @JvmField
    var inputRootBinding: InputRootBinding? = null

    private var touchPreeditPopupWindow: TouchPreeditPopupWindow? = null
    private val mainUiHandler = Handler(Looper.getMainLooper())
    private val codeLimitNoticeGate =
        CompositionInput.LimitNoticeGate(CompositionInput.LIMIT_NOTICE_COOLDOWN_MS)
    private var codeLimitToast: Toast? = null

    @JvmField
    val eventListeners = CopyOnWriteArrayList<EventListener>()

    lateinit var imeManager: InputMethodManager

    @JvmField
    var inputFeedbackManager: InputFeedbackManager? = null // 效果管理器

    private var pendingWarmupIdleHandler: MessageQueue.IdleHandler? = null
    private var isWindowShown: Boolean = false // 键盘窗口是否已显示

    /** 上次见到的屏幕方向；用来识别 onConfigurationChanged 里的旋转事件。 */
    private var lastOrientation: Int = Configuration.ORIENTATION_UNDEFINED

    private var isAutoCaps: Boolean = false // 句首自動大寫

    lateinit var activeEditorInstance: EditorInstance

    lateinit var textInputManager: TextInputManager // 文字输入管理器

    @Suppress("DEPRECATION")
    private val dialogType: Int =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            WindowManager.LayoutParams.TYPE_APPLICATION_ATTACHED_DIALOG
        }

    /**
     * Android 12+ 鍵盤視圖與懸浮窗使用的 window context（同一個 display 只建一次並複用）。
     */
    private var windowContext: Context? = null
    private var windowContextDisplayId: Int = Display.INVALID_DISPLAY

    private var hardwareKeyboardController: HardwareKeyboardController? = null
    private var showingHardwareCanvas: Boolean = false
    private var postFirstFrameWarmupScheduled: Boolean = false
    private var pendingAsciiModeAfterWarmup: Boolean? = null

    init {
        try {
            self = this
            textInputManager = TextInputManager.getInstance()
        } catch (e: Exception) {
            Timber.e(e, "Trime constructor init failed")
        }
    }

    override fun onWindowShown() {
        super.onWindowShown()
        if (isWindowShown) {
            Timber.d("Ignoring (is already shown)")
            return
        }
        Timber.d("onWindowShown...")
        isWindowShown = true
        MultiKeyController.warmupAfterIdle()
        if (isHardwareKeyboardModeActive) {
            getHardwareController().onHostWindowShown()
        }
        updateComposing()
    }

    override fun onWindowHidden() {
        super.onWindowHidden()
        if (!isWindowShown) {
            Timber.d("Ignoring (is already hidden)")
            return
        }
        Timber.d("onWindowHidden...")
        isWindowShown = false
        MultiKeyController.noteWindowHidden()
        hardwareKeyboardController?.onHostWindowHidden()
    }

    fun loadConfig() {
        val config = imeConfig
        textInputManager.shouldResetAsciiMode = config.getBoolean("reset_ascii_mode")
        isAutoCaps = config.getBoolean("auto_caps")
        touchPreeditPopupWindow?.reset(config, prefs.keyboard.popupWindowEnabled)
        textInputManager.shouldUpdateRimeOption = true
    }

    private fun updateRimeOption(): Boolean {
        return try {
            if (textInputManager.shouldUpdateRimeOption) {
                Rime.setOption("soft_cursor", true) // 軟光標
                Rime.setOption(
                    "_horizontal",
                    !isHardwareKeyboardModeActive && imeConfig.getBoolean("horizontal"),
                ) // 水平模式（外設模式固定關閉）
                textInputManager.shouldUpdateRimeOption = false
            }
            true
        } catch (e: Exception) {
            Timber.w(e, "updateRimeOption failed")
            false
        }
    }

    fun ensureKeyboardSwitcher(): KeyboardSwitcher {
        return keyboardSwitcher ?: KeyboardSwitcher().also { keyboardSwitcher = it }
    }

    override fun onCreate() {
        val hardwareLaunch = HardwareKeyboardController.isHardwareModeEnabled()
        // UI 先行：任何模式（含外設物理鍵盤與觸屏）都不在 onCreate 提前啟動 TwelveKeyPreedit / Rime / NeuralLM，
        // 讓首幀繪製獨佔 CPU 與磁盤帶寬，首幀落地後再由 schedulePostFirstFrameWarmup() 統一預熱。
        if (BuildConfig.DEBUG) {
            StrictMode.setVmPolicy(
                StrictMode.VmPolicy.Builder(StrictMode.getVmPolicy())
                    .detectLeakedClosableObjects()
                    .build(),
            )
        }
        val methodName = "\t<TrimeInit>\tonCreate\t"
        Timber.d(methodName)
        // MUST WRAP all code within Service onCreate() in try..catch to prevent any crash loops
        try {
            try {
                Timber.i("onCreate...")
                activeEditorInstance = EditorInstance(this)
                imeManager = getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
                Timber.d("%sInputFeedbackManager", methodName)
                inputFeedbackManager = InputFeedbackManager(this)

                if (!hardwareLaunch) {
                    Timber.d("%skeyboardSwitcher", methodName)
                    keyboardSwitcher = KeyboardSwitcher()
                }
            } catch (e: Exception) {
                Timber.e(e, "Trime.onCreate init failed")
                super.onCreate()
                return
            }
            Timber.d("%ssuper.onCreate()", methodName)
            super.onCreate()
            Timber.d("%screate listener", methodName)
            for (listener in eventListeners) {
                listener.onCreate()
            }
            NativeCrashGuard.checkAndRecover(this, prefs.conf.userDataDir)
        } catch (e: Exception) {
            e.fillInStackTrace()
        }
        Timber.d("%sfinish", methodName)
    }

    /**
     * 变更配置的暗黑模式开关
     *
     * @param darkMode 设置为暗黑模式
     * @return 模式实际上是否有发生变更
     */
    fun setDarkMode(darkMode: Boolean): Boolean {
        if (darkMode != this.darkMode) {
            Timber.i("setDarkMode %s", darkMode)
            this.darkMode = darkMode
            return true
        }
        return false
    }

    fun pasteByChar() {
        val clipBoard = getSystemService(CLIPBOARD_SERVICE) as? ClipboardManager ?: return
        val clipData = clipBoard.primaryClip
        if (clipData == null || clipData.itemCount <= 0) return
        val item = clipData.getItemAt(0) ?: return
        val text = item.coerceToText(this)
        if (!text.isNullOrEmpty()) {
            commitTextByChar(text.toString())
        }
    }

    fun invalidate() {
        if (!Rime.isInitialized()) {
            schedulePostFirstFrameWarmup()
        }
        imeConfig.destroy()
        reset()
        textInputManager.shouldUpdateRimeOption = true
    }

    private fun hideCompositionView() {
        touchPreeditPopupWindow?.hide()
    }

    fun loadBackground() {
        val mConfig = imeConfig
        val orientation = resources.configuration.orientation

        touchPreeditPopupWindow?.applyTheme(mConfig)

        mCandidateRoot?.let { root ->
            val candidateBackground = mConfig.getDrawable(
                "candidate_background",
                "candidate_border",
                "candidate_border_color",
                "candidate_border_round",
                null,
            )
            if (candidateBackground != null) root.background = candidateBackground
        }

        val binding = inputRootBinding ?: return

        val padding = mConfig.getKeyboardPadding(0, orientation == Configuration.ORIENTATION_LANDSCAPE)
        Timber.i(
            "update KeyboardPadding: Trime.loadBackground, padding= %s %s %s, orientation=%s",
            padding[0],
            padding[1],
            padding[2],
            orientation,
        )
        mainKeyboardView?.setPadding(padding[0], 0, padding[1], padding[2])

        val inputRootBackground = mConfig.getDrawable_("root_background")
        if (inputRootBackground != null) {
            binding.inputRoot.background = inputRootBackground
        } else {
            // 避免因为键盘整体透明而造成的异常
            binding.inputRoot.setBackgroundColor(Color.BLACK)
        }

        textInputManager.applyTheme()
    }

    fun resetKeyboard() {
        mainKeyboardView?.let { kv ->
            kv.setShowHint(!Rime.getOption("_hide_key_hint"))
            kv.setShowSymbol(!Rime.getOption("_hide_key_symbol"))
            kv.reset(this) // 實體鍵盤無軟鍵盤
        }
    }

    fun resetCandidate() {
        mCandidateRoot?.let { root ->
            loadBackground()
            root.visibility = if (!Rime.getOption("_hide_candidate")) View.VISIBLE else View.GONE
            mCandidate?.reset(this)
            touchPreeditPopupWindow?.reset(imeConfig, prefs.keyboard.popupWindowEnabled)
        }
    }

    /** 重置鍵盤、候選條、狀態欄等 !!注意，如果其中調用 Rime.setOption，切換方案會卡住 */
    private fun reset() {
        if (inputRootBinding == null) return
        imeConfig.reset()
        loadConfig()
        imeConfig.initCurrentColors()
        keyboardSwitcher?.newOrReset()
        resetCandidate()
        hideCompositionView()
        resetKeyboard()
    }

    /** Must be called on the UI thread */
    fun initKeyboard() {
        if (isHardwareKeyboardModeActive) {
            ensureHardwareCanvasIfActive()
            getHardwareController().applyTheme()
            getHardwareController().refreshAfterEngineReady(currentInputEditorInfo, currentInputConnection)
            updateComposing()
            return
        }
        reset()
        setNavBarColor()
        textInputManager.shouldUpdateRimeOption = true // 不能在 Rime.onMessage 中調用 set_option，會卡死
        bindKeyboardToInputView()
        mainKeyboardView?.let { kv ->
            if (kv.visibility == View.INVISIBLE) {
                kv.visibility = View.VISIBLE
            }
        }
        hardwareKeyboardController?.applyTheme()
        updateComposing() // 切換主題時刷新候選
    }

    fun initKeyboardDarkMode(darkMode: Boolean) {
        if (imeConfig.hasDarkLight()) {
            imeConfig.reset()
            loadConfig()
            imeConfig.initCurrentColors(darkMode)
            keyboardSwitcher?.newOrReset()
            resetCandidate()
            hideCompositionView()
            resetKeyboard()

            setNavBarColor()
            textInputManager.shouldUpdateRimeOption = true
            bindKeyboardToInputView()
            hardwareKeyboardController?.applyTheme()
            updateComposing()
        }
    }

    fun notifyCodeLimitReached() {
        if (isHardwareKeyboardModeActive) {
            getHardwareController().notifyCodeLimitReached()
            return
        }
        if (!codeLimitNoticeGate.tryAcquire(SystemClock.uptimeMillis())) return
        mainUiHandler.post {
            if (touchPreeditPopupWindow?.showLimitNotice(CompositionInput.MAX_CODE_LENGTH) == true) {
                return@post
            }
            codeLimitToast?.cancel()
            codeLimitToast = Toast.makeText(
                applicationContext,
                "已达 ${CompositionInput.MAX_CODE_LENGTH} 键编码上限",
                Toast.LENGTH_SHORT,
            ).also { it.show() }
        }
    }

    override fun onDestroy() {
        mainUiHandler.removeCallbacksAndMessages(null)
        pendingWarmupIdleHandler?.let {
            Looper.myQueue().removeIdleHandler(it)
            pendingWarmupIdleHandler = null
        }
        codeLimitToast?.cancel()
        codeLimitToast = null
        inputFeedbackManager?.destroy()
        inputFeedbackManager = null
        inputRootBinding = null
        mainKeyboardView = null
        mCandidate = null
        mCandidateRoot = null
        keyboardSwitcher = null
        touchPreeditPopupWindow?.destroy()
        touchPreeditPopupWindow = null
        hardwareKeyboardController?.destroy()
        hardwareKeyboardController = null
        // 釋放 window context：清掉引用後由 WindowContext.finalize() 解綁 DisplayArea 上的 token。
        windowContext = null
        windowContextDisplayId = Display.INVALID_DISPLAY

        for (listener in eventListeners) {
            listener.onDestroy()
        }
        eventListeners.clear()
        if (prefs.other.destroyOnQuit) {
            Rime.destroy()
            imeConfig.destroy()
        }
        super.onDestroy()

        if (self === this) {
            self = null
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        // 注意：不能拿 getResources().getConfiguration() 和 newConfig 比较——这时 Resources
        // 已经同步成新配置，两者永远相等。这里记住上一次见到的方向。
        val orientationChanged =
            lastOrientation != Configuration.ORIENTATION_UNDEFINED &&
                lastOrientation != newConfig.orientation
        lastOrientation = newConfig.orientation
        if (orientationChanged) {
            performEscape()
            hideCompositionView()
            hardwareKeyboardController?.onConfigurationChanged()
        }
        super.onConfigurationChanged(newConfig)
        syncInputMode()
    }

    private fun getHardwareController(): HardwareKeyboardController {
        return hardwareKeyboardController
            ?: HardwareKeyboardController(this).also { hardwareKeyboardController = it }
    }

    /** 是否處於「外設模式」：以用戶開關為唯一事實源，開啟即強制透明畫布、絕不彈出軟鍵盤。 */
    val isHardwareKeyboardModeActive: Boolean
        get() = HardwareKeyboardController.isHardwareModeEnabled()

    /** 設置頁切換「外設模式」開關時實時同步運行中的 IME 視圖與窗口狀態，無需重啟輸入法。 */
    fun onHardwareModePrefChanged(enabled: Boolean) {
        mainUiHandler.post {
            if (enabled) {
                textInputManager.cancelTwelveKeyComposition()
                hideCompositionView()
            }
            syncInputMode()
            updateInputViewShown()
        }
    }

    /** 物理鍵盤模式下引擎選項變更通知（徹底與觸屏 TextInputManager 隔離）。 */
    fun onHardwareOptionChanged(option: String?, value: Boolean) {
        if (!isHardwareKeyboardModeActive) return
        if (option == "ascii_mode") {
            getHardwareController().onAsciiModeChanged(value)
        }
    }

    /** 單一模式狀態機同步入口：按當前開關在透明畫布與觸屏軟鍵盤之間原子切換。 */
    private fun syncInputMode() {
        if (isHardwareKeyboardModeActive) {
            ensureHardwareCanvasIfActive()
        } else if (showingHardwareCanvas) {
            hardwareKeyboardController?.onExitHardwareMode()
            showingHardwareCanvas = false
            setInputView(createTouchInputView())
            updateFullscreenMode()
        }
    }

    private fun ensureHardwareCanvasIfActive() {
        if (!isHardwareKeyboardModeActive) return
        hideCompositionView()
        setCandidatesViewShown(false)
        if (!showingHardwareCanvas) {
            showingHardwareCanvas = true
            setInputView(getHardwareController().createCanvasView())
        }
        getHardwareController().applyTransparentHostWindow()
    }

    override fun onEvaluateInputViewShown(): Boolean {
        if (isHardwareKeyboardModeActive) {
            // 物理鍵盤接手模式：返回 true 讓系統合法拉起 InputMethod(type=2011) 透明畫布窗口，
            // 徹底適配 Android 12-15 及各國產 ROM（OriginOS / HyperOS / ColorOS）在系統設定頁與 QQ 中的顯示。
            return true
        }
        return super.onEvaluateInputViewShown()
    }

    override fun onUpdateCursorAnchorInfo(cursorAnchorInfo: CursorAnchorInfo?) {
        if (isHardwareKeyboardModeActive && cursorAnchorInfo != null) {
            getHardwareController().onUpdateCursorAnchorInfo(cursorAnchorInfo)
        }
    }

    override fun onUpdateSelection(
        oldSelStart: Int,
        oldSelEnd: Int,
        newSelStart: Int,
        newSelEnd: Int,
        candidatesStart: Int,
        candidatesEnd: Int,
    ) {
        super.onUpdateSelection(
            oldSelStart,
            oldSelEnd,
            newSelStart,
            newSelEnd,
            candidatesStart,
            candidatesEnd,
        )
        if (isHardwareKeyboardModeActive) {
            getHardwareController().onSelectionChanged(oldSelStart, oldSelEnd, newSelStart, newSelEnd)
        }
        if (candidatesEnd != -1 && (newSelStart != candidatesEnd || newSelEnd != candidatesEnd)) {
            // 移動光標時，更新候選區
            if (newSelEnd < candidatesEnd && newSelEnd >= candidatesStart) {
                val n = newSelEnd - candidatesStart
                // 顯示拼音與暫存文字的偏移不是原碼偏移，12 鍵不由顯示游標猜測引擎位置。
                if (!textInputManager.isMultiKeyMode()) Rime.RimeSetCaretPos(n)
                updateComposing()
            }
        }
        if (candidatesStart == -1 && candidatesEnd == -1 && newSelStart == 0 && newSelEnd == 0) {
            // 上屏後，清除候選區
            performEscape()
        }
        dispatchCapsStateToInputView()
    }

    override fun onComputeInsets(outInsets: Insets) {
        super.onComputeInsets(outInsets)
        if (isHardwareKeyboardModeActive) {
            getHardwareController().applyInsets(outInsets)
            return
        }
        outInsets.contentTopInsets = outInsets.visibleTopInsets
    }

    /**
     * 取得（必要時創建）當前 display 的 window context。Android 12 以下直接用 Service 自己。
     */
    private fun obtainWindowContext(): Context {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return this
        val display = display ?: return this
        if (windowContext == null || windowContextDisplayId != display.displayId) {
            windowContext =
                createWindowContext(display, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY, null)
            windowContextDisplayId = display.displayId
        }
        return windowContext!!
    }

    override fun onCreateInputView(): View {
        Timber.i("onCreateInputView()")
        super.onCreateInputView()
        if (isHardwareKeyboardModeActive) {
            if (!Rime.isInitialized()) {
                schedulePostFirstFrameWarmup()
            }
            showingHardwareCanvas = true
            return getHardwareController().createCanvasView()
        }
        return createTouchInputView()
    }

    private fun createTouchInputView(): View {
        showingHardwareCanvas = false
        if (Rime.isInitialized() && !Rime.isEmpty()) {
            TwelveKeyPreedit.updatePhonology(PhonologySpec.fromJson(Rime.getPhonologySpecJson()))
        }
        ensureKeyboardSwitcher()
        val mwcontext = obtainWindowContext()

        val binding = InputRootBinding.inflate(LayoutInflater.from(mwcontext))
        inputRootBinding = binding
        mainKeyboardView = binding.main.mainKeyboardView
        lastOrientation = resources.configuration.orientation

        // 初始化候选栏
        mCandidateRoot = binding.main.candidateView.candidateRoot
        mCandidate = binding.main.candidateView.candidates

        // 集中管理觸屏 preedit 懸浮編碼窗（PopupWindow）
        val popup = touchPreeditPopupWindow ?: TouchPreeditPopupWindow(this).also {
            touchPreeditPopupWindow = it
        }
        popup.create(mwcontext, dialogType)
        popup.reset(imeConfig, prefs.keyboard.popupWindowEnabled)

        for (listener in eventListeners) {
            listener.onInitializeInputUi(binding)
        }
        imeConfig.initCurrentColors()
        loadBackground()
        var needKeyboardReset = false
        if (Rime.consumeKeyboardRebindPending()) {
            // 背景維護在控件建好之前結束：同步重算配置，確保首幀就綁定真實方案鍵盤，絕不閃渲染 26 鍵。
            imeConfig.reset()
            needKeyboardReset = true
            Timber.i("Trime: applied synchronous keyboard rebind before first frame")
        }

        keyboardSwitcher?.let { switcher ->
            if (needKeyboardReset || switcher.keyboardNames != imeConfig.keyboardNames) {
                switcher.newOrReset()
            }
        }
        // 僅在「首次全新安裝尚未持久化上次方案 且 後台維護仍在跑」時先隱藏鍵盤內容（保留高度不跳動），
        // 待維護完成 initKeyboard() 拿到真實方案後再顯示，絕不先閃出錯誤的 QWERTY 鍵盤。
        val waitUnknownFirstSchema =
            Rime.isMaintenancePending() && prefs.general.lastActiveLayoutId.isEmpty()
        mainKeyboardView?.visibility = if (waitUnknownFirstSchema) View.INVISIBLE else View.VISIBLE
        Timber.i("onCreateInputView() finish")

        return binding.inputRoot
    }

    fun setPendingAsciiModeAfterWarmup(asciiMode: Boolean) {
        pendingAsciiModeAfterWarmup = asciiMode
    }

    /**
     * UI 先行（First-Frame-First）：等鍵盤首幀真正繪製提交後，才啟動 Rime 引擎初始化、
     * .klm mmap、NeuralLM 與 TwelveKeyPreedit 詞典預熱，絕不在首幀繪製期間搶佔大核與磁盤 I/O。
     */
    private fun schedulePostFirstFrameWarmup() {
        if (postFirstFrameWarmupScheduled) return
        postFirstFrameWarmupScheduled = true
        val appCtx = applicationContext
        val startWarmup = Runnable {
            RimeEngineExecutor.post {
                Rime.get(appCtx, false)
                NeuralLmReranker.ensureLoadedAsync(null)
                mainUiHandler.post { onAsyncEngineReady() }
            }
            TwelveKeyPreedit.initAsync(appCtx)
        }
        val anchor = mainKeyboardView
        if (anchor != null) {
            // 等首幀 layout + draw 提交到 Choreographer 之後，主線程首個 idle 再觸發
            anchor.post {
                val handler = MessageQueue.IdleHandler {
                    pendingWarmupIdleHandler = null
                    startWarmup.run()
                    false
                }
                pendingWarmupIdleHandler = handler
                Looper.myQueue().addIdleHandler(handler)
            }
        } else {
            startWarmup.run()
        }
    }

    override fun onStartInputView(attribute: EditorInfo, restarting: Boolean) {
        super.onStartInputView(attribute, restarting)
        if (isHardwareKeyboardModeActive) {
            if (!Rime.isInitialized()) {
                schedulePostFirstFrameWarmup()
            }
            ensureHardwareCanvasIfActive()
            getHardwareController().onStartInputView(attribute, currentInputConnection, restarting)
            return
        }
        if (showingHardwareCanvas || inputRootBinding == null) {
            hardwareKeyboardController?.onExitHardwareMode()
            setInputView(createTouchInputView())
            updateFullscreenMode()
        }
        if (Rime.isInitialized()) {
            val liveSchema = Rime.getSchemaId()
            val hasRealSchema = !liveSchema.isNullOrEmpty() && liveSchema != ".default"
            val switcher = keyboardSwitcher
            val layoutMismatch = hasRealSchema && (
                liveSchema != imeConfig.schemaId ||
                    (switcher != null &&
                        switcher.keyboardNames.isNotEmpty() &&
                        switcher.keyboardNames[0] != imeConfig.resolvedDefaultLayoutId)
                )
            if (Rime.consumeKeyboardRebindPending() || layoutMismatch) {
                Timber.i(
                    "onStartInputView: rebind keyboard for schema=%s (configSchema=%s)",
                    liveSchema,
                    imeConfig.schemaId,
                )
                initKeyboard()
            }
        }
        if (prefs.looks.autoDark) {
            val nightModeFlags = resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK
            if (setDarkMode(nightModeFlags == Configuration.UI_MODE_NIGHT_YES)) {
                Timber.d("dark mode changed")
                initKeyboardDarkMode(darkMode)
            } else {
                Timber.d("dark mode not changed")
            }
        } else {
            Timber.d("auto dark off")
        }

        for (listener in eventListeners) {
            listener.onStartInputView(activeEditorInstance, restarting)
        }
        bindKeyboardToInputView()
        if (!restarting) setNavBarColor()
        setCandidatesViewShown(!Rime.isInitialized() || !Rime.isEmpty())
        schedulePostFirstFrameWarmup()

        if ((attribute.imeOptions and EditorInfo.IME_FLAG_NO_ENTER_ACTION) ==
            EditorInfo.IME_FLAG_NO_ENTER_ACTION
        ) {
            mainKeyboardView?.resetEnterLabel()
        } else {
            mainKeyboardView?.setEnterLabel(
                attribute.imeOptions and EditorInfo.IME_MASK_ACTION,
                attribute.actionLabel,
            )
        }

        val variation = attribute.inputType and InputType.TYPE_MASK_VARIATION
        val isPrivate = variation == InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS ||
            variation == InputType.TYPE_TEXT_VARIATION_PASSWORD ||
            variation == InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD ||
            variation == InputType.TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS ||
            variation == InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD
        Timber.d(
            "EditorInfo: %s; packageName=%s; fieldName=%s; actionLabel=%s; inputType=%d; VARIATION=%d; CLASS=%d; ACTION=%d",
            if (isPrivate) "private" else "normal",
            attribute.packageName,
            attribute.fieldName,
            attribute.actionLabel,
            attribute.inputType,
            variation,
            attribute.inputType and InputType.TYPE_MASK_CLASS,
            attribute.imeOptions and EditorInfo.IME_MASK_ACTION,
        )
        if (!isPrivate &&
            (attribute.imeOptions and EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING) ==
            EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
        ) {
            Timber.d("EditorInfo: normal -> private, IME_FLAG_NO_PERSONALIZED_LEARNING")
        }
    }

    override fun onStartInput(info: EditorInfo?, restarting: Boolean) {
        super.onStartInput(info, restarting)
        SentenceCorpusRecorder.onEditorBoundary()
        NeuralLmReranker.onEditorBoundary()
        if (Rime.isInitialized()) {
            NeuralLmReranker.ensureLoadedAsync(null)
        }
        textInputManager.onEditorSessionChanged()
        if (isHardwareKeyboardModeActive) {
            getHardwareController().onStartInput(info, currentInputConnection)
        }
    }

    override fun onFinishInput() {
        SentenceCorpusRecorder.onEditorBoundary()
        NeuralLmReranker.onEditorBoundary()
        hardwareKeyboardController?.onFinishInput()
        textInputManager.cancelTwelveKeyComposition()
        super.onFinishInput()
    }

    override fun onFinishInputView(finishingInput: Boolean) {
        codeLimitNoticeGate.reset()
        // 鍵盤收起時把內存裡的日誌與個人語句緩衝刷盤。
        SentenceCorpusRecorder.onEditorBoundary()
        NeuralLmReranker.onEditorBoundary()
        LogFileTree.flushNow()
        if (isHardwareKeyboardModeActive) {
            super.onFinishInputView(finishingInput)
            performEscape()
            hardwareKeyboardController?.dismissOverlaysOnly()
            return
        }
        textInputManager.cancelTwelveKeyComposition()
        super.onFinishInputView(finishingInput)
        mainKeyboardView?.closing()
        performEscape()
        try {
            hideCompositionView()
        } catch (e: Exception) {
            Timber.e(e, "Failed to dismiss TouchPreeditPopupWindow.")
        }
    }

    fun bindKeyboardToInputView() {
        val kv = mainKeyboardView ?: return
        val sk = keyboardSwitcher?.currentKeyboard ?: return
        kv.keyboard = sk
        textInputManager.syncKeyboardSyllableSidebar()
        dispatchCapsStateToInputView()
    }

    /**
     * Dispatches cursor caps info to input view in order to implement auto caps lock at the start of
     * a sentence.
     */
    private fun dispatchCapsStateToInputView() {
        val kv = mainKeyboardView ?: return
        if (isAutoCaps && Rime.isAsciiMode() && !kv.isCapsOn) {
            kv.setShifted(false, activeEditorInstance.cursorCapsMode != 0)
        }
    }

    private fun isComposing(): Boolean = Rime.isComposing()

    fun commitText(text: String) {
        activeEditorInstance.commitText(text, true)
    }

    fun commitTextByChar(text: String) {
        for (i in text.indices) {
            if (!activeEditorInstance.commitText(text.substring(i, i + 1))) break
        }
    }

    private fun handleBack(keyCode: Int): Boolean {
        if (keyCode == KeyEvent.KEYCODE_BACK || keyCode == KeyEvent.KEYCODE_ESCAPE) {
            requestHideSelf(0)
            return true
        }
        return false
    }

    fun onRimeKey(event: IntArray?): Boolean {
        updateRimeOption()
        val ret: Boolean
        synchronized(Rime.ENGINE_LOCK) {
            if (event != null &&
                event.size >= 2 &&
                !Rime.isAsciiMode() &&
                Rime.isComposing()
            ) {
                val allowAppend =
                    (event[1] and (Rime.META_RELEASE_ON or Rime.META_CTRL_ON or Rime.META_ALT_ON)) == 0
                if (CompositionInput.shouldBlockOverLimit(Rime.RimeGetInput(), event[0], allowAppend)) {
                    notifyCodeLimitReached()
                    return true
                }
            }
            if (event != null) textInputManager.beforeTwelveKeyEngineKey(event)
            ret = Rime.onKey(event)
        }
        // InputConnection Binder IPC 與 UI 刷新必須在 ENGINE_LOCK 外執行，避免宿主編輯器卡頓鎖死後台引擎線程。
        activeEditorInstance.commitRimeText()
        return ret
    }

    private fun composeEvent(event: KeyEvent): Boolean {
        val keyCode = event.keyCode
        if (keyCode == KeyEvent.KEYCODE_MENU) return false // 不處理 Menu 鍵
        if (Keycode.hasSymbolLabel(keyCode)) return false // 只處理安卓標準按鍵
        if (event.repeatCount == 0 && Key.isTrimeModifierKey(keyCode)) {
            return onRimeKey(
                Event.getRimeEvent(
                    keyCode,
                    if (event.action == KeyEvent.ACTION_DOWN) 0 else Rime.META_RELEASE_ON,
                ),
            )
        }
        return textInputManager.isComposable && !Rime.isVoidKeycode(keyCode)
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        if (isSystemPassThroughKey(keyCode)) {
            return super.onKeyDown(keyCode, event)
        }
        Timber.d("\t<TrimeInput>\tonKeyDown()\tkeycode=%d", keyCode)
        // 物理鍵盤接手模式：完全由獨立控制器直連 librime 引擎處理，徹底隔離軟鍵盤邏輯
        if (isHardwareKeyboardModeActive) {
            ensureHardwareCanvasIfActive()
            return getHardwareController().onKeyDown(event) || super.onKeyDown(keyCode, event)
        }
        // 候選展開面板打開時，返回鍵先收起面板而不是直接收起鍵盤
        if (keyCode == KeyEvent.KEYCODE_BACK && textInputManager.isCandidatePanelShown()) {
            textInputManager.hideCandidatePanel()
            return true
        }
        if (composeEvent(event) && onKeyEvent(event)) return true
        return super.onKeyDown(keyCode, event)
    }

    override fun onKeyUp(keyCode: Int, event: KeyEvent): Boolean {
        if (isSystemPassThroughKey(keyCode)) {
            return super.onKeyUp(keyCode, event)
        }
        Timber.d("\t<TrimeInput>\tonKeyUp()\tkeycode=%d", keyCode)
        if (isHardwareKeyboardModeActive) {
            return getHardwareController().onKeyUp(event) || super.onKeyUp(keyCode, event)
        }
        if (composeEvent(event) && textInputManager.needSendUpRimeKey) {
            textInputManager.onRelease(keyCode)
            return true
        }
        return super.onKeyUp(keyCode, event)
    }

    /**
     * 處理實體鍵盤事件
     */
    private fun onKeyEvent(event: KeyEvent): Boolean {
        Timber.d("\t<TrimeInput>\tonKeyEvent()\tRealKeyboard keycode=%d", event.keyCode)
        var keyCode = event.keyCode
        textInputManager.needSendUpRimeKey = Rime.isComposing()
        if (!isComposing() && !textInputManager.hasTwelveKeySession()) {
            if (keyCode == KeyEvent.KEYCODE_DEL ||
                keyCode == KeyEvent.KEYCODE_ENTER ||
                keyCode == KeyEvent.KEYCODE_ESCAPE ||
                keyCode == KeyEvent.KEYCODE_BACK
            ) {
                if (event.action == KeyEvent.ACTION_DOWN) {
                    if (keyCode == KeyEvent.KEYCODE_DEL) {
                        SentenceCorpusRecorder.onBackspace()
                        NeuralLmReranker.onBackspace()
                    } else if (keyCode == KeyEvent.KEYCODE_ENTER) {
                        SentenceCorpusRecorder.onEditorBoundary()
                        NeuralLmReranker.onEditorBoundary()
                    }
                }
                return false
            }
        } else if (keyCode == KeyEvent.KEYCODE_BACK) {
            keyCode = KeyEvent.KEYCODE_ESCAPE // 返回鍵清屏
        }
        val unicodeChar = event.unicodeChar
        val s = unicodeChar.toChar().toString()
        val i = Event.getClickCode(s)
        var mask = 0
        if (i > 0) {
            keyCode = i
        } else { // 空格、回車等
            mask = event.metaState
        }
        return handleKey(keyCode, mask)
    }

    @Suppress("DEPRECATION")
    fun switchToPrevIme() {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                switchToPreviousInputMethod()
            } else {
                val window = window?.window
                if (window != null) {
                    imeManager.switchToLastInputMethod(window.attributes.token)
                }
            }
        } catch (e: Exception) {
            Timber.e(e, "Unable to switch to the previous IME.")
            imeManager.showInputMethodPicker()
        }
    }

    @Suppress("DEPRECATION")
    fun switchToNextIme() {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                switchToNextInputMethod(false)
            } else {
                val window = window?.window
                if (window != null) {
                    imeManager.switchToNextInputMethod(window.attributes.token, false)
                }
            }
        } catch (e: Exception) {
            Timber.e(e, "Unable to switch to the next IME.")
            imeManager.showInputMethodPicker()
        }
    }

    // 处理键盘事件(Android keycode)
    fun handleKey(keyEventCode: Int, metaState: Int): Boolean { // 軟鍵盤
        // 12 鍵：空格上屏候選條第一條（學習重排後引擎高亮不等於用戶看到的第一個）
        if (textInputManager.handleTwelveKeyKey(keyEventCode)) {
            textInputManager.needSendUpRimeKey = false
            return true
        }
        if (textInputManager.handleComposingSpecialKey(keyEventCode, metaState)) {
            textInputManager.needSendUpRimeKey = false
            return true
        }
        textInputManager.needSendUpRimeKey = false
        if (onRimeKey(Event.getRimeEvent(keyEventCode, metaState))) {
            textInputManager.needSendUpRimeKey = true
            Timber.d(
                "\t<TrimeInput>\thandleKey()\trimeProcess, keycode=%d, metaState=%d",
                keyEventCode,
                metaState,
            )
        } else if (performEnter(keyEventCode) || handleBack(keyEventCode)) {
            Timber.d("\t<TrimeInput>\thandleKey()\tEnterOrHide, keycode=%d", keyEventCode)
        } else if (ShortcutUtils.openCategory(keyEventCode)) {
            Timber.d("\t<TrimeInput>\thandleKey()\topenCategory keycode=%d", keyEventCode)
        } else {
            textInputManager.needSendUpRimeKey = true
            Timber.d(
                "\t<TrimeInput>\thandleKey()\treturn FALSE, keycode=%d, metaState=%d",
                keyEventCode,
                metaState,
            )
            return false
        }
        return true
    }

    fun shareText(): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            val ic = currentInputConnection ?: return false
            val cs = ic.getSelectedText(0)
            if (cs == null) ic.performContextMenuAction(android.R.id.selectAll)
            return ic.performContextMenuAction(android.R.id.shareText)
        }
        return false
    }

    private fun isTwelveKeySchema(): Boolean = Rime.isTwelveKeySchema()

    /** 更新 Rime 的中西文狀態、編輯區文本 */
    fun updateComposing(): Int {
        val perfT0 = System.nanoTime()
        val ic = currentInputConnection
        activeEditorInstance.updateComposingText()
        if (isHardwareKeyboardModeActive) {
            hideCompositionView()
            getHardwareController().refreshComposing(ic)
            return 0
        }
        hardwareKeyboardController?.dismissOverlaysOnly()
        val startNum = 0
        mCandidateRoot?.let { root ->
            if (touchPreeditPopupWindow?.refreshPermissionState() == true) {
                touchPreeditPopupWindow?.update(root)
            }
            mCandidate?.let { cand ->
                if (!isTwelveKeySchema()) {
                    cand.setText(0)
                }
                mainKeyboardView?.let { kv ->
                    cand.setExpectWidth(kv.width)
                }
            }
            textInputManager.onCandidatesRefreshed()
        }
        mainKeyboardView?.invalidateComposingKeys()

        val perfMs = (System.nanoTime() - perfT0) / 1_000_000L
        if (perfMs >= 6) {
            DiagLog.d("perf", "compose=${perfMs}ms")
        }
        return startNum
    }

    /** Hides the IME and launches [PrefMainActivity]. */
    fun launchSettings() {
        requestHideSelf(0)
        val i = Intent(this, PrefMainActivity::class.java).apply {
            addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED or
                    Intent.FLAG_ACTIVITY_CLEAR_TOP,
            )
        }
        applicationContext.startActivity(i)
    }

    private fun performEnter(keyCode: Int): Boolean { // 回車
        if (keyCode == KeyEvent.KEYCODE_ENTER) {
            SentenceCorpusRecorder.onEditorBoundary()
            if (textInputManager.performEnterAsLineBreak) {
                commitText("\n")
            } else {
                sendKeyChar('\n')
            }
            return true
        }
        return false
    }

    /** 模擬 PC 鍵盤中 Esc 鍵的功能：清除輸入的編碼和候選項 */
    private fun performEscape() {
        if (isComposing()) textInputManager.onKey(KeyEvent.KEYCODE_ESCAPE, 0)
    }

    private fun setNavBarColor() {
        try {
            if (isHardwareKeyboardModeActive) {
                getHardwareController().applyTransparentHostWindow()
                return
            }
            val w = window?.window ?: return
            val keyboardBackColor = imeConfig.getCurrentColor_("back_color")
            if (keyboardBackColor != null) {
                BarUtils.setNavBarColor(w, keyboardBackColor)
            }
        } catch (e: Exception) {
            Timber.e(e)
        }
    }

    override fun onEvaluateFullscreenMode(): Boolean {
        if (isHardwareKeyboardModeActive) return false
        val config = resources.configuration
        if (config != null && config.orientation == Configuration.ORIENTATION_LANDSCAPE) {
            val ei = currentInputEditorInfo
            return ei == null || (ei.imeOptions and EditorInfo.IME_FLAG_NO_FULLSCREEN) == 0
        }
        return false
    }

    override fun updateFullscreenMode() {
        super.updateFullscreenMode()
        updateSoftInputWindowLayoutParameters()
    }

    /** Updates the layout params of the window and input view. */
    private fun updateSoftInputWindowLayoutParameters() {
        val w = window?.window ?: return
        val inputRoot = inputRootBinding?.inputRoot
        if (isHardwareKeyboardModeActive) {
            w.findViewById<View?>(android.R.id.inputArea)?.setBackgroundColor(Color.TRANSPARENT)
            return
        }
        if (inputRoot != null) {
            val layoutHeight = if (isFullscreenMode) {
                WindowManager.LayoutParams.WRAP_CONTENT
            } else {
                WindowManager.LayoutParams.MATCH_PARENT
            }
            val inputArea = w.findViewById<View?>(android.R.id.inputArea) ?: return
            if (isFullscreenMode) {
                Timber.d("isFullscreenMode")
                inputArea.setBackgroundColor(Color.parseColor("#ff660000"))
            } else {
                Timber.d("NotFullscreenMode")
                inputArea.setBackgroundColor(Color.parseColor("#dddddddd"))
            }
            ViewUtils.updateLayoutHeightOf(inputArea, layoutHeight)
            ViewUtils.updateLayoutGravityOf(inputArea, Gravity.BOTTOM)
            ViewUtils.updateLayoutHeightOf(inputRoot, layoutHeight)
        }
    }

    fun addEventListener(listener: EventListener): Boolean = eventListeners.add(listener)

    fun removeEventListener(listener: EventListener): Boolean = eventListeners.remove(listener)

    interface EventListener {
        fun onCreate() {}
        fun onInitializeInputUi(uiBinding: InputRootBinding) {}
        fun onDestroy() {}
        fun onStartInputView(instance: EditorInstance, restarting: Boolean) {}
    }

    companion object {
        @Volatile
        private var self: Trime? = null

        @JvmStatic
        fun getService(): Trime {
            val svc = self
            checkNotNull(svc) { "Trime service is not active" }
            return svc
        }

        @JvmStatic
        fun getServiceOrNull(): Trime? = self

        private fun isSystemPassThroughKey(keyCode: Int): Boolean =
            keyCode == KeyEvent.KEYCODE_VOLUME_UP ||
                keyCode == KeyEvent.KEYCODE_VOLUME_DOWN ||
                keyCode == KeyEvent.KEYCODE_VOLUME_MUTE ||
                keyCode == KeyEvent.KEYCODE_POWER ||
                keyCode == KeyEvent.KEYCODE_CAMERA ||
                keyCode == KeyEvent.KEYCODE_HEADSETHOOK

        /** 後台引擎線程完成 Rime.get() 後在主線程觸發：同步音位表、Rime 選項，若與快取布局不一致再重綁鍵盤。 */
        @JvmStatic
        fun onAsyncEngineReady() {
            val svc = self ?: return
            if (!Rime.isInitialized()) return
            if (!Rime.isEmpty()) {
                TwelveKeyPreedit.updatePhonology(PhonologySpec.fromJson(Rime.getPhonologySpecJson()))
            }
            if (svc.isHardwareKeyboardModeActive) {
                svc.ensureHardwareCanvasIfActive()
                svc.getHardwareController()
                    .refreshAfterEngineReady(svc.currentInputEditorInfo, svc.currentInputConnection)
                return
            }
            val liveSchema = Rime.getSchemaId()
            val hasRealSchema = !liveSchema.isNullOrEmpty() && liveSchema != ".default"
            val switcher = svc.keyboardSwitcher
            val layoutMismatch = hasRealSchema && (
                liveSchema != svc.imeConfig.schemaId ||
                    (switcher != null &&
                        switcher.keyboardNames.isNotEmpty() &&
                        switcher.keyboardNames[0] != svc.imeConfig.resolvedDefaultLayoutId)
                )
            if (Rime.consumeKeyboardRebindPending() || layoutMismatch) {
                Timber.i(
                    "onAsyncEngineReady: rebind keyboard for schema=%s (configSchema=%s)",
                    liveSchema,
                    svc.imeConfig.schemaId,
                )
                svc.initKeyboard()
            }
            svc.updateRimeOption()
            val pendingAscii = svc.pendingAsciiModeAfterWarmup
            if (pendingAscii != null) {
                svc.pendingAsciiModeAfterWarmup = null
                Rime.setOption("ascii_mode", pendingAscii)
            }
        }
    }
}
