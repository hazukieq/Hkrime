package com.hazukieq.hkrime.ime.hardware

import android.content.DialogInterface
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Rect
import android.inputmethodservice.InputMethodService
import android.os.Build
import android.os.Handler
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.core.view.WindowCompat
import com.hazukieq.hkrime.ime.core.Trime

/**
 * 外設模式的 `InputMethod`（`type=2011`）全屏透明畫布宿主：
 * - 職責單一：只管理全屏透明 `FrameLayout` 畫布、窗口透明/無動畫樣式、1px 非空底邊 Insets 區域穿透與窗口按鍵監聽；
 * - 不包含任何 Hkrime 引擎調度、候選排序或工具浮窗業務邏輯。
 */
internal class HardwareHostWindow(
    private val service: Trime,
    private val handler: Handler,
    private val windowKeyListener: DialogInterface.OnKeyListener,
    private val onCanvasTouchDown: () -> Boolean,
    private val onCanvasReady: () -> Unit,
    private val collectTouchableRects: (out: Rect, union: (Rect) -> Unit) -> Unit,
) {
    var canvasView: FrameLayout? = null
        private set

    private val tmpRect = Rect()
    private var transparentWindowKey: Long = 0L
    private var recomputeInsetsScheduled: Boolean = false
    private val recomputeInsetsRunnable = Runnable {
        recomputeInsetsScheduled = false
        service.window?.window?.decorView?.requestLayout()
    }

    fun syncWindowKeyInterceptor() {
        runCatching { service.window?.setOnKeyListener(windowKeyListener) }
    }

    fun clearWindowKeyInterceptor() {
        runCatching { service.window?.setOnKeyListener(null) }
    }

    /**
     * 創建或複用物理鍵盤模式專屬的「全屏透明畫布」（掛載於 `InputMethod` type=2011 窗口內）：
     * - 覆寫 `onMeasure` 強制撐滿全屏（避開 `InputMethodService.setInputView` 覆蓋為 `WRAP_CONTENT` 導致高度為 0）；
     * - 零軟鍵盤視圖，不頂起宿主介面，非浮窗區域觸控全穿透。
     */
    fun createCanvasView(): FrameLayout {
        val existing = canvasView
        if (existing != null) {
            (existing.parent as? ViewGroup)?.removeView(existing)
            existing.requestLayout()
            syncWindowKeyInterceptor()
            return existing
        }
        return object : FrameLayout(service) {
            override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                val dm = resources.displayMetrics
                val targetW = if (MeasureSpec.getMode(widthMeasureSpec) != MeasureSpec.UNSPECIFIED &&
                    MeasureSpec.getSize(widthMeasureSpec) > 0
                ) {
                    MeasureSpec.getSize(widthMeasureSpec)
                } else {
                    dm.widthPixels
                }
                val targetH = if (MeasureSpec.getMode(heightMeasureSpec) != MeasureSpec.UNSPECIFIED &&
                    MeasureSpec.getSize(heightMeasureSpec) > 0
                ) {
                    MeasureSpec.getSize(heightMeasureSpec)
                } else {
                    dm.heightPixels
                }
                super.onMeasure(
                    MeasureSpec.makeMeasureSpec(targetW, MeasureSpec.EXACTLY),
                    MeasureSpec.makeMeasureSpec(targetH, MeasureSpec.EXACTLY),
                )
            }
        }.apply {
            setBackgroundColor(Color.TRANSPARENT)
            clipChildren = false
            clipToPadding = false
            isFocusable = false
            isFocusableInTouchMode = false
            descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
            setOnTouchListener { _, ev ->
                if (ev.action == MotionEvent.ACTION_DOWN) onCanvasTouchDown() else false
            }
            addOnLayoutChangeListener { v, _, _, _, _, _, _, _, _ ->
                if (v.isAttachedToWindow && v.isShown && v.width > 0 && v.height > 0) {
                    handler.post { onCanvasReady() }
                }
            }
        }.also {
            canvasView = it
            syncWindowKeyInterceptor()
        }
    }

    fun applyTransparentHostWindow() {
        val win = service.window?.window ?: return
        val night = (service.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES
        val key = (System.identityHashCode(win).toLong() shl 1) or (if (night) 1L else 0L)
        if (key == transparentWindowKey) return
        transparentWindowKey = key
        runCatching {
            win.setWindowAnimations(0)
            WindowCompat.setDecorFitsSystemWindows(win, false)
            win.navigationBarColor = Color.TRANSPARENT
            win.statusBarColor = Color.TRANSPARENT
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                win.isNavigationBarContrastEnforced = false
            }
            win.decorView.setBackgroundColor(Color.TRANSPARENT)
            win.findViewById<View>(android.R.id.inputArea)?.setBackgroundColor(Color.TRANSPARENT)
            win.decorView.findViewById<View>(android.R.id.navigationBarBackground)?.alpha = 0f
            WindowCompat.getInsetsController(win, win.decorView).isAppearanceLightNavigationBars = !night
        }
    }

    fun restoreTouchHostWindow() {
        clearWindowKeyInterceptor()
        cancelInsetsRecompute()
        transparentWindowKey = 0L
        val win = service.window?.window ?: return
        runCatching {
            win.setWindowAnimations(android.R.style.Animation_InputMethod)
            WindowCompat.setDecorFitsSystemWindows(win, true)
            win.decorView.findViewById<View>(android.R.id.navigationBarBackground)?.alpha = 1f
        }
    }

    fun resetWindowStyleCache() {
        transparentWindowKey = 0L
    }

    fun applyInsets(outInsets: InputMethodService.Insets) {
        val h = service.window?.window?.decorView?.height ?: 0
        // Android 12-16 的 ImeInsetsSourceProvider 用 (frame.bottom - contentTopInsets) 計算 mSourceFrame；
        // 保留 1px 非空底邊確保 mImeShowing=true 且不頂起宿主介面。
        val topInset = (h - 1).coerceAtLeast(0)
        outInsets.contentTopInsets = topInset
        outInsets.visibleTopInsets = topInset
        outInsets.touchableInsets = InputMethodService.Insets.TOUCHABLE_INSETS_REGION
        outInsets.touchableRegion.setEmpty()
        collectTouchableRects(tmpRect) { rect -> outInsets.touchableRegion.union(rect) }
    }

    fun requestRecomputeInsets(immediate: Boolean = true) {
        handler.removeCallbacks(recomputeInsetsRunnable)
        recomputeInsetsScheduled = true
        if (immediate) {
            handler.post(recomputeInsetsRunnable)
        } else {
            handler.postDelayed(recomputeInsetsRunnable, 140L)
        }
    }

    fun cancelInsetsRecompute() {
        handler.removeCallbacks(recomputeInsetsRunnable)
        recomputeInsetsScheduled = false
    }

    fun destroy() {
        clearWindowKeyInterceptor()
        cancelInsetsRecompute()
        transparentWindowKey = 0L
        canvasView = null
    }
}
