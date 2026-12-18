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
import android.os.StrictMode
import android.text.InputType
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.View
import android.view.WindowManager
import android.view.inputmethod.CursorAnchorInfo
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import com.hazukieq.hkrime.BuildConfig
import com.hazukieq.hkrime.core.Hkrime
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
import java.util.concurrent.CopyOnWriteArrayList
import timber.log.Timber

/**
 * [InputMethodService] 輸入法主服務協調器。
 * 窗口/導航欄/全屏/切法邏輯委託給 [TrimeWindowHelper]；首幀後預熱與佈局對齊委託給 [TrimeWarmupCoordinator]。
 */
open class Trime : LifecycleInputMethodService() {

    private val prefs: AppPrefs
        get() = AppPrefs.defaultInstance()

    /** 輸入視圖（鍵盤控件）是否已建好；背景維護後重綁鍵盤要等它。 */
    val isInputViewReady: Boolean
        get() = inputRootBinding != null || showingHardwareCanvas

    /** 输入法配置 */
    val imeConfig: Config
        get() = Config.get(this)

    private var darkMode: Boolean = false
    private var mainKeyboardView: KeyboardView? = null

    @JvmField
    var keyboardSwitcher: KeyboardSwitcher? = null

    private var mCandidate: Candidate? = null
    private var mCandidateRoot: View? = null

    @JvmField
    var inputRootBinding: InputRootBinding? = null

    private var touchPreeditPopupWindow: TouchPreeditPopupWindow? = null
    private val mainUiHandler = Handler(Looper.getMainLooper())
    private val warmupCoordinator = TrimeWarmupCoordinator(mainUiHandler)
    private val windowHelper = TrimeWindowHelper(this, mainUiHandler)

    @JvmField
    val eventListeners = CopyOnWriteArrayList<EventListener>()

    lateinit var imeManager: InputMethodManager

    @JvmField
    var inputFeedbackManager: InputFeedbackManager? = null

    private var isWindowShown: Boolean = false
    private var lastOrientation: Int = Configuration.ORIENTATION_UNDEFINED
    private var isAutoCaps: Boolean = false

    lateinit var activeEditorInstance: EditorInstance
    lateinit var textInputManager: TextInputManager

    @Suppress("DEPRECATION")
    private val dialogType: Int =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            WindowManager.LayoutParams.TYPE_APPLICATION_ATTACHED_DIALOG
        }

    private var hardwareKeyboardController: HardwareKeyboardController? = null
    private var showingHardwareCanvas: Boolean = false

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
                Hkrime.setOption("soft_cursor", true)
                Hkrime.setOption(
                    "_horizontal",
                    !isHardwareKeyboardModeActive && imeConfig.getBoolean("horizontal"),
                )
                textInputManager.shouldUpdateRimeOption = false
            }
            true
        } catch (e: Exception) {
            Timber.w(e, "updateRimeOption failed")
            false
        }
    }

    fun ensureKeyboardSwitcher(): KeyboardSwitcher =
        keyboardSwitcher ?: KeyboardSwitcher().also { keyboardSwitcher = it }

    override fun onCreate() {
        val hardwareLaunch = HardwareKeyboardController.isHardwareModeEnabled()
        if (BuildConfig.DEBUG) {
            StrictMode.setVmPolicy(
                StrictMode.VmPolicy.Builder(StrictMode.getVmPolicy())
                    .detectLeakedClosableObjects()
                    .build(),
            )
        }
        val methodName = "\t<TrimeInit>\tonCreate\t"
        Timber.d(methodName)
        try {
            try {
                Timber.i("onCreate...")
                activeEditorInstance = EditorInstance(this)
                imeManager = getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
                inputFeedbackManager = InputFeedbackManager(this)
                if (!hardwareLaunch) {
                    keyboardSwitcher = KeyboardSwitcher()
                }
            } catch (e: Exception) {
                Timber.e(e, "Trime.onCreate init failed")
                super.onCreate()
                return
            }
            super.onCreate()
            for (listener in eventListeners) {
                listener.onCreate()
            }
            NativeCrashGuard.checkAndRecover(this, prefs.conf.userDataDir)
        } catch (e: Exception) {
            e.fillInStackTrace()
        }
        Timber.d("%sfinish", methodName)
    }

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
        val text = clipData.getItemAt(0)?.coerceToText(this)
        if (!text.isNullOrEmpty()) {
            commitTextByChar(text.toString())
        }
    }

    fun invalidate() {
        if (!Hkrime.isInitialized()) {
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
            binding.inputRoot.setBackgroundColor(Color.BLACK)
        }
        textInputManager.applyTheme()
    }

    fun resetKeyboard() {
        mainKeyboardView?.let { kv ->
            kv.setShowHint(!Hkrime.getOption("_hide_key_hint"))
            kv.setShowSymbol(!Hkrime.getOption("_hide_key_symbol"))
            kv.reset(this)
        }
    }

    fun invalidateSyllableSort() {
        if (::textInputManager.isInitialized) {
            textInputManager.onSyllableSortChanged()
        }
    }

    fun resetCandidate() {
        mCandidateRoot?.let { root ->
            loadBackground()
            root.visibility = if (!Hkrime.getOption("_hide_candidate")) View.VISIBLE else View.GONE
            mCandidate?.reset(this)
            touchPreeditPopupWindow?.reset(imeConfig, prefs.keyboard.popupWindowEnabled)
        }
    }

    /** 重置鍵盤、候選條、狀態欄等 !!注意，如果其中調用 Hkrime.setOption，切換方案會卡住 */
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
        textInputManager.shouldUpdateRimeOption = true
        bindKeyboardToInputView()
        mainKeyboardView?.let { kv ->
            if (kv.visibility == View.INVISIBLE) kv.visibility = View.VISIBLE
        }
        hardwareKeyboardController?.applyTheme()
        updateComposing()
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
        windowHelper.notifyTouchCodeLimitReached(touchPreeditPopupWindow)
    }

    override fun onDestroy() {
        mainUiHandler.removeCallbacksAndMessages(null)
        warmupCoordinator.destroy()
        windowHelper.destroy()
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

        for (listener in eventListeners) {
            listener.onDestroy()
        }
        eventListeners.clear()
        if (prefs.other.destroyOnQuit) {
            Hkrime.destroy()
            imeConfig.destroy()
        }
        super.onDestroy()
        if (self === this) self = null
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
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

    private fun getHardwareController(): HardwareKeyboardController =
        hardwareKeyboardController
            ?: HardwareKeyboardController(this).also { hardwareKeyboardController = it }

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

    override fun onEvaluateInputViewShown(): Boolean =
        if (isHardwareKeyboardModeActive) true else super.onEvaluateInputViewShown()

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
            if (newSelEnd < candidatesEnd && newSelEnd >= candidatesStart) {
                val n = newSelEnd - candidatesStart
                if (!textInputManager.isMultiKeyMode()) Hkrime.setCaretPos(n)
                updateComposing()
            }
        }
        if (candidatesStart == -1 && candidatesEnd == -1 && newSelStart == 0 && newSelEnd == 0) {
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

    override fun onCreateInputView(): View {
        Timber.i("onCreateInputView()")
        super.onCreateInputView()
        if (isHardwareKeyboardModeActive) {
            if (!Hkrime.isInitialized()) schedulePostFirstFrameWarmup()
            showingHardwareCanvas = true
            return getHardwareController().createCanvasView()
        }
        return createTouchInputView()
    }

    private fun createTouchInputView(): View {
        showingHardwareCanvas = false
        if (Hkrime.isInitialized() && !Hkrime.isEmpty()) {
            TwelveKeyPreedit.updatePhonology(PhonologySpec.fromJson(Hkrime.getPhonologySpecJson()))
        }
        ensureKeyboardSwitcher()
        val mwcontext = windowHelper.obtainWindowContext()

        val binding = InputRootBinding.inflate(LayoutInflater.from(mwcontext))
        inputRootBinding = binding
        mainKeyboardView = binding.main.mainKeyboardView
        lastOrientation = resources.configuration.orientation
        mCandidateRoot = binding.main.candidateView.candidateRoot
        mCandidate = binding.main.candidateView.candidates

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
        if (Hkrime.consumeKeyboardRebindPending()) {
            imeConfig.reset()
            needKeyboardReset = true
            Timber.i("Trime: applied synchronous keyboard rebind before first frame")
        }

        keyboardSwitcher?.let { switcher ->
            if (needKeyboardReset || switcher.keyboardNames != imeConfig.keyboardNames) {
                switcher.newOrReset()
            }
        }
        val waitUnknownFirstSchema =
            Hkrime.isMaintenancePending() && prefs.general.lastActiveLayoutId.isEmpty()
        mainKeyboardView?.visibility = if (waitUnknownFirstSchema) View.INVISIBLE else View.VISIBLE
        Timber.i("onCreateInputView() finish")
        return binding.inputRoot
    }

    fun setPendingAsciiModeAfterWarmup(asciiMode: Boolean) {
        warmupCoordinator.setPendingAsciiModeAfterWarmup(asciiMode)
    }

    private fun schedulePostFirstFrameWarmup() {
        warmupCoordinator.schedulePostFirstFrameWarmup(applicationContext, mainKeyboardView) {
            onAsyncEngineReady()
        }
    }

    override fun onStartInputView(attribute: EditorInfo, restarting: Boolean) {
        super.onStartInputView(attribute, restarting)
        if (isHardwareKeyboardModeActive) {
            if (!Hkrime.isInitialized()) schedulePostFirstFrameWarmup()
            ensureHardwareCanvasIfActive()
            getHardwareController().onStartInputView(attribute, currentInputConnection, restarting)
            return
        }
        if (showingHardwareCanvas || inputRootBinding == null) {
            hardwareKeyboardController?.onExitHardwareMode()
            setInputView(createTouchInputView())
            updateFullscreenMode()
        }
        if (Hkrime.isInitialized()) {
            val liveSchema = Hkrime.getSchemaId()
            if (Hkrime.consumeKeyboardRebindPending() ||
                warmupCoordinator.hasSchemaLayoutMismatch(this, liveSchema)
            ) {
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
            }
        }

        for (listener in eventListeners) {
            listener.onStartInputView(activeEditorInstance, restarting)
        }
        bindKeyboardToInputView()
        if (!restarting) setNavBarColor()
        setCandidatesViewShown(!Hkrime.isInitialized() || !Hkrime.isEmpty())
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
            "EditorInfo: %s; packageName=%s; inputType=%d; ACTION=%d",
            if (isPrivate) "private" else "normal",
            attribute.packageName,
            attribute.inputType,
            attribute.imeOptions and EditorInfo.IME_MASK_ACTION,
        )
    }

    override fun onStartInput(info: EditorInfo?, restarting: Boolean) {
        super.onStartInput(info, restarting)
        SentenceCorpusRecorder.onEditorBoundary()
        NeuralLmReranker.onEditorBoundary()
        if (Hkrime.isInitialized()) {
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
        windowHelper.resetNoticeGate()
        SentenceCorpusRecorder.onEditorBoundary()
        NeuralLmReranker.onEditorBoundary()
        Hkrime.flushAsync()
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

    private fun dispatchCapsStateToInputView() {
        val kv = mainKeyboardView ?: return
        if (isAutoCaps && Hkrime.isAsciiMode() && !kv.isCapsOn) {
            kv.setShifted(false, activeEditorInstance.cursorCapsMode != 0)
        }
    }

    private fun isComposing(): Boolean = Hkrime.isComposing()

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
        synchronized(Hkrime.ENGINE_LOCK) {
            if (event != null &&
                event.size >= 2 &&
                !Hkrime.isAsciiMode() &&
                Hkrime.isComposing()
            ) {
                val allowAppend =
                    (event[1] and (Hkrime.META_RELEASE_ON or Hkrime.META_CTRL_ON or Hkrime.META_ALT_ON)) == 0
                if (CompositionInput.shouldBlockOverLimit(Hkrime.getInput(), event[0], allowAppend)) {
                    notifyCodeLimitReached()
                    return true
                }
            }
            if (event != null) textInputManager.beforeTwelveKeyEngineKey(event)
            ret = Hkrime.onKey(event)
        }
        activeEditorInstance.commitRimeText()
        return ret
    }

    private fun composeEvent(event: KeyEvent): Boolean {
        val keyCode = event.keyCode
        if (keyCode == KeyEvent.KEYCODE_MENU) return false
        if (Keycode.hasSymbolLabel(keyCode)) return false
        if (event.repeatCount == 0 && Key.isTrimeModifierKey(keyCode)) {
            return onRimeKey(
                Event.getRimeEvent(
                    keyCode,
                    if (event.action == KeyEvent.ACTION_DOWN) 0 else Hkrime.META_RELEASE_ON,
                ),
            )
        }
        return textInputManager.isComposable && !Hkrime.isVoidKeycode(keyCode)
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        if (isSystemPassThroughKey(keyCode)) return super.onKeyDown(keyCode, event)
        Timber.d("\t<TrimeInput>\tonKeyDown()\tkeycode=%d", keyCode)
        if (isHardwareKeyboardModeActive) {
            ensureHardwareCanvasIfActive()
            return getHardwareController().onKeyDown(event) || super.onKeyDown(keyCode, event)
        }
        if (keyCode == KeyEvent.KEYCODE_BACK && textInputManager.isCandidatePanelShown()) {
            textInputManager.hideCandidatePanel()
            return true
        }
        if (composeEvent(event) && onKeyEvent(event)) return true
        return super.onKeyDown(keyCode, event)
    }

    override fun onKeyUp(keyCode: Int, event: KeyEvent): Boolean {
        if (isSystemPassThroughKey(keyCode)) return super.onKeyUp(keyCode, event)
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

    private fun onKeyEvent(event: KeyEvent): Boolean {
        Timber.d("\t<TrimeInput>\tonKeyEvent()\tRealKeyboard keycode=%d", event.keyCode)
        var keyCode = event.keyCode
        textInputManager.needSendUpRimeKey = Hkrime.isComposing()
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
            keyCode = KeyEvent.KEYCODE_ESCAPE
        }
        val s = event.unicodeChar.toChar().toString()
        val i = Event.getClickCode(s)
        var mask = 0
        if (i > 0) keyCode = i else mask = event.metaState
        return handleKey(keyCode, mask)
    }

    fun switchToPrevIme() = windowHelper.switchToPrevIme()

    fun switchToNextIme() = windowHelper.switchToNextIme()

    fun handleKey(keyEventCode: Int, metaState: Int): Boolean {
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
        } else if (performEnter(keyEventCode) || handleBack(keyEventCode)) {
            Timber.d("\t<TrimeInput>\thandleKey()\tEnterOrHide, keycode=%d", keyEventCode)
        } else if (ShortcutUtils.openCategory(keyEventCode)) {
            Timber.d("\t<TrimeInput>\thandleKey()\topenCategory keycode=%d", keyEventCode)
        } else {
            textInputManager.needSendUpRimeKey = true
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
        mCandidateRoot?.let { root ->
            if (touchPreeditPopupWindow?.refreshPermissionState() == true) {
                touchPreeditPopupWindow?.update(root)
            }
            mCandidate?.let { cand ->
                if (!Hkrime.isTwelveKeySchema()) cand.setText(0)
                mainKeyboardView?.let { kv -> cand.setExpectWidth(kv.width) }
            }
            textInputManager.onCandidatesRefreshed()
        }
        mainKeyboardView?.invalidateComposingKeys()

        val perfMs = (System.nanoTime() - perfT0) / 1_000_000L
        if (perfMs >= 6) {
            DiagLog.d("perf", "compose=${perfMs}ms")
        }
        return 0
    }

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

    private fun performEnter(keyCode: Int): Boolean {
        if (keyCode == KeyEvent.KEYCODE_ENTER) {
            SentenceCorpusRecorder.onEditorBoundary()
            if (textInputManager.performEnterAsLineBreak) commitText("\n") else sendKeyChar('\n')
            return true
        }
        return false
    }

    private fun performEscape() {
        if (isComposing()) textInputManager.onKey(KeyEvent.KEYCODE_ESCAPE, 0)
    }

    private fun setNavBarColor() {
        windowHelper.setNavBarColor { getHardwareController().applyTransparentHostWindow() }
    }

    override fun onEvaluateFullscreenMode(): Boolean = windowHelper.evaluateFullscreenMode()

    override fun updateFullscreenMode() {
        super.updateFullscreenMode()
        windowHelper.updateSoftInputWindowLayoutParameters(inputRootBinding?.inputRoot)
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

        @JvmStatic
        fun onAsyncEngineReady() {
            val svc = self ?: return
            svc.warmupCoordinator.onAsyncEngineReady(
                trime = svc,
                onHardwareReady = {
                    svc.ensureHardwareCanvasIfActive()
                    svc.getHardwareController()
                        .refreshAfterEngineReady(svc.currentInputEditorInfo, svc.currentInputConnection)
                },
                onUpdateRimeOption = { svc.updateRimeOption() },
            )
        }
    }
}
