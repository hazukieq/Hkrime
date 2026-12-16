package com.hazukieq.hkrime.ime.core

import android.content.Context
import android.content.res.Configuration
import android.graphics.Color
import android.os.Build
import android.os.Handler
import android.os.SystemClock
import android.view.Display
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.widget.LinearLayout
import android.widget.Toast
import com.blankj.utilcode.util.BarUtils
import com.hazukieq.hkrime.core.multikey.CompositionInput
import com.hazukieq.hkrime.ime.text.TouchPreeditPopupWindow
import com.hazukieq.hkrime.util.ViewUtils
import timber.log.Timber

/**
 * 集中管理 [Trime] 的系統窗口、顯示器 WindowContext、導航欄配色、全屏參數、輸入法切換與編碼上限提示。
 */
internal class TrimeWindowHelper(
    private val service: Trime,
    private val mainUiHandler: Handler,
) {
    /**
     * Android 12+ 鍵盤視圖與懸浮窗複用的 window context（同一個 display 只建一次）。
     */
    private var windowContext: Context? = null
    private var windowContextDisplayId: Int = Display.INVALID_DISPLAY

    private val codeLimitNoticeGate =
        CompositionInput.LimitNoticeGate(CompositionInput.LIMIT_NOTICE_COOLDOWN_MS)
    private var codeLimitToast: Toast? = null

    fun obtainWindowContext(): Context {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return service
        val display = service.display ?: return service
        if (windowContext == null || windowContextDisplayId != display.displayId) {
            windowContext = service.createWindowContext(
                display,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                null,
            )
            windowContextDisplayId = display.displayId
        }
        return windowContext!!
    }

    fun setNavBarColor(onHardwareTransparent: () -> Unit) {
        try {
            if (service.isHardwareKeyboardModeActive) {
                onHardwareTransparent()
                return
            }
            val w = service.window?.window ?: return
            val keyboardBackColor = service.imeConfig.getCurrentColor_("back_color")
            if (keyboardBackColor != null) {
                BarUtils.setNavBarColor(w, keyboardBackColor)
            }
        } catch (e: Exception) {
            Timber.e(e)
        }
    }

    fun evaluateFullscreenMode(): Boolean {
        if (service.isHardwareKeyboardModeActive) return false
        val config = service.resources.configuration
        if (config != null && config.orientation == Configuration.ORIENTATION_LANDSCAPE) {
            val ei = service.currentInputEditorInfo
            return ei == null || (ei.imeOptions and EditorInfo.IME_FLAG_NO_FULLSCREEN) == 0
        }
        return false
    }

    fun updateSoftInputWindowLayoutParameters(inputRoot: LinearLayout?) {
        val w = service.window?.window ?: return
        if (service.isHardwareKeyboardModeActive) {
            w.findViewById<View?>(android.R.id.inputArea)?.setBackgroundColor(Color.TRANSPARENT)
            return
        }
        if (inputRoot != null) {
            val layoutHeight = if (service.isFullscreenMode) {
                WindowManager.LayoutParams.WRAP_CONTENT
            } else {
                WindowManager.LayoutParams.MATCH_PARENT
            }
            val inputArea = w.findViewById<View?>(android.R.id.inputArea) ?: return
            if (service.isFullscreenMode) {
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

    @Suppress("DEPRECATION")
    fun switchToPrevIme() {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                service.switchToPreviousInputMethod()
            } else {
                val w = service.window?.window
                if (w != null) {
                    service.imeManager.switchToLastInputMethod(w.attributes.token)
                }
            }
        } catch (e: Exception) {
            Timber.e(e, "Unable to switch to the previous IME.")
            service.imeManager.showInputMethodPicker()
        }
    }

    @Suppress("DEPRECATION")
    fun switchToNextIme() {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                service.switchToNextInputMethod(false)
            } else {
                val w = service.window?.window
                if (w != null) {
                    service.imeManager.switchToNextInputMethod(w.attributes.token, false)
                }
            }
        } catch (e: Exception) {
            Timber.e(e, "Unable to switch to the next IME.")
            service.imeManager.showInputMethodPicker()
        }
    }

    fun notifyTouchCodeLimitReached(touchPreeditPopupWindow: TouchPreeditPopupWindow?) {
        if (!codeLimitNoticeGate.tryAcquire(SystemClock.uptimeMillis())) return
        mainUiHandler.post {
            if (touchPreeditPopupWindow?.showLimitNotice(CompositionInput.MAX_CODE_LENGTH) == true) {
                return@post
            }
            codeLimitToast?.cancel()
            codeLimitToast = Toast.makeText(
                service.applicationContext,
                "已达 ${CompositionInput.MAX_CODE_LENGTH} 键编码上限",
                Toast.LENGTH_SHORT,
            ).also { it.show() }
        }
    }

    fun resetNoticeGate() {
        codeLimitNoticeGate.reset()
    }

    fun destroy() {
        codeLimitToast?.cancel()
        codeLimitToast = null
        windowContext = null
        windowContextDisplayId = Display.INVALID_DISPLAY
    }
}
