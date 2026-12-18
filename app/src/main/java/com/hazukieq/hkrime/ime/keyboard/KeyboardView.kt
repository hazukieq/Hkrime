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

package com.hazukieq.hkrime.ime.keyboard

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Paint.Align
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.drawable.Drawable
import android.os.Message
import android.text.TextPaint
import android.text.TextUtils
import android.util.AttributeSet
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.inputmethod.EditorInfo
import androidx.annotation.DrawableRes
import androidx.core.content.ContextCompat
import androidx.core.graphics.ColorUtils
import com.hazukieq.hkrime.R
import com.hazukieq.hkrime.core.Hkrime
import com.hazukieq.hkrime.data.AppPrefs
import com.hazukieq.hkrime.data.Config
import com.hazukieq.hkrime.ime.enums.KeyEventType
import com.hazukieq.hkrime.ui.keyboard.KeyRole
import com.hazukieq.hkrime.ui.theme.ThemeMetrics
import com.hazukieq.hkrime.ui.theme.ThemeTokens
import com.hazukieq.hkrime.util.LeakGuardHandlerWrapper
import java.util.Locale
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import timber.log.Timber

/** 顯示 [Keyboard] 及 [Key] 按鍵 */
class KeyboardView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : View(context, attrs) {

    /** 處理按鍵、觸摸等輸入事件 */
    interface OnKeyboardActionListener {
        fun onPress(primaryCode: Int)
        fun onRelease(primaryCode: Int)
        fun onEvent(event: Event?)
        fun onKey(primaryCode: Int, mask: Int)
        fun onText(text: CharSequence?)
    }

    private var mKeyboard: Keyboard? = null
    private var mCurrentKeyIndex: Int = NOT_A_KEY
    private var mLabelTextSize: Int = 0
    private var mKeyTextSize: Int = 0
    private var keySymbolColor: Int = 0
    private var mSymbolSize: Int = 0
    private val mPaintSymbol = Paint().apply {
        isAntiAlias = true
        textAlign = Align.CENTER
    }

    private var mKeys: Array<Key>? = null

    /** Listener for [OnKeyboardActionListener]. */
    private var mKeyboardActionListener: OnKeyboardActionListener? = null

    private var mVerticalCorrection: Int = 0
    private var mProximityThreshold: Int = 0

    private var mLastX: Int = 0
    private var mLastY: Int = 0
    private var mStartX: Int = 0
    private var mStartY: Int = 0

    private var mProximityCorrectOn: Boolean = false

    private val mPaint = Paint().apply {
        isAntiAlias = true
        textAlign = Align.CENTER
    }
    private val mPadding = Rect(0, 0, 0, 0)

    private var mDownTime: Long = 0L
    private var mLastMoveTime: Long = 0L
    private var mLastKey: Int = 0
    private var mLastCodeX: Int = 0
    private var mLastCodeY: Int = 0
    private var mCurrentKey: Int = NOT_A_KEY
    private var mLastKeyTime: Long = 0L
    private var mCurrentKeyTime: Long = 0L
    private var mRepeatKeyIndex: Int = NOT_A_KEY
    private var mAbortKey: Boolean = false
    private val mClipRegion = Rect(0, 0, 0, 0)

    // Variables for dealing with multiple pointers
    private var mOldPointerCount: Int = 1
    private val mComboCodes = IntArray(10)
    private var mComboCount: Int = 0
    private var mComboMode: Boolean = false

    private val mDistances = IntArray(MAX_NEARBY_KEYS)

    // For multi-tap
    private var mLastSentIndex: Int = NOT_A_KEY
    private var mLastTapTime: Long = -1L

    /** 複用 FontMetrics：官方文檔註明 `getFontMetrics()` 每次都 Allocates a new FontMetrics。 */
    private val mSymbolFontMetrics = Paint.FontMetrics()

    private var mShowHint: Boolean = true
    private var mShowSymbol: Boolean = true

    private var labelEnter: String = ""
    private var mEnterLabels: Map<String, String>? = null
    private var enterLabelMode: Int = 0

    // Pure Canvas Classic Apple renderer (reads immutable ThemeTokens directly, zero Drawable mutation)
    private var mDensity: Float = 1f
    private var mThemeTokens: ThemeTokens =
        ThemeTokens.compile(ThemeTokens.APPLE_LIGHT, ThemeMetrics())
    private val mKeySurfacePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val mKeyLipPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val mKeyRectF = RectF()
    private val mEllipsizePaint = TextPaint(Paint.ANTI_ALIAS_FLAG)
    private var mIconBackspace: Drawable? = null
    private var mIconReturn: Drawable? = null
    private var mIconShift: Drawable? = null
    private var mIconShiftFill: Drawable? = null
    private var mIconCapsLock: Drawable? = null
    private var mIconGlobe: Drawable? = null
    private var mIconSymbols: Drawable? = null

    private var mLastComposingForKeys: Boolean = false

    private val prefs: AppPrefs
        get() = AppPrefs.defaultInstance()

    private val mHandler = MyHandler(this)

    private class MyHandler(view: KeyboardView) : LeakGuardHandlerWrapper<KeyboardView>(view) {
        override fun handleMessage(msg: Message) {
            val view = getOwnerInstanceOrNull() ?: return
            when (msg.what) {
                MSG_REPEAT -> {
                    if (view.repeatKey()) {
                        val repeat = Message.obtain(this, MSG_REPEAT)
                        sendMessageDelayed(repeat, REPEAT_INTERVAL.toLong())
                    }
                }
                MSG_LONGPRESS -> {
                    view.openPopupIfRequired()
                }
            }
        }
    }

    init {
        resetMultiTap()
    }

    fun resetEnterLabel() {
        labelEnter = mEnterLabels?.get("default").orEmpty()
    }

    fun setEnterLabel(action: Int, actionLabel: CharSequence?) {
        // enter_label_mode 取值：
        // 0 不使用，1 只使用 actionlabel，2 优先使用，3 当其他方式没有获得 label 时才读取 actionlabel
        if (enterLabelMode == 1) {
            labelEnter = if (!actionLabel.isNullOrEmpty()) {
                actionLabel.toString()
            } else {
                mEnterLabels?.get("default").orEmpty()
            }
            return
        }

        if (enterLabelMode == 2 && !actionLabel.isNullOrEmpty()) {
            labelEnter = actionLabel.toString()
            return
        }

        labelEnter = when (action) {
            EditorInfo.IME_ACTION_DONE -> mEnterLabels?.get("done").orEmpty()
            EditorInfo.IME_ACTION_GO -> mEnterLabels?.get("go").orEmpty()
            EditorInfo.IME_ACTION_NEXT -> mEnterLabels?.get("next").orEmpty()
            EditorInfo.IME_ACTION_PREVIOUS -> mEnterLabels?.get("pre").orEmpty()
            EditorInfo.IME_ACTION_SEARCH -> mEnterLabels?.get("search").orEmpty()
            EditorInfo.IME_ACTION_SEND -> mEnterLabels?.get("send").orEmpty()
            else -> {
                if (enterLabelMode == 3 && !actionLabel.isNullOrEmpty()) {
                    actionLabel.toString()
                } else {
                    mEnterLabels?.get("default").orEmpty()
                }
            }
        }
    }

    fun setShowHint(value: Boolean) {
        mShowHint = value
    }

    fun setShowSymbol(value: Boolean) {
        mShowSymbol = value
    }

    fun reset(context: Context) {
        val config = Config.get(context)
        keySymbolColor = config.getColor("key_symbol_color") ?: Color.GRAY

        mSymbolSize = config.getPixel("symbol_text_size", 10)
        mKeyTextSize = config.getPixel("key_text_size", 22)
        mVerticalCorrection = config.getPixel("vertical_correction")
        setProximityCorrectionEnabled(config.getBoolean("proximity_correction"))
        mLabelTextSize = config.getPixel("key_long_text_size")
        if (mLabelTextSize == 0) mLabelTextSize = mKeyTextSize

        mPaint.typeface = config.getFont("key_font")
        mPaintSymbol.typeface = config.getFont("symbol_font")
        mPaintSymbol.color = keySymbolColor
        mPaintSymbol.textSize = mSymbolSize.toFloat()

        REPEAT_INTERVAL = config.repeatInterval
        REPEAT_START_DELAY = config.longTimeout + 1
        LONG_PRESS_TIMEOUT = config.longTimeout
        MULTI_TAP_INTERVAL = config.longTimeout

        mEnterLabels = config.getmEnterLabels()
        enterLabelMode = config.getInt("enter_label_mode")

        // Bind immutable ThemeTokens for pure Canvas rendering (zero per-key Drawable mutation)
        val density = context.resources.displayMetrics.density
        mDensity = if (density > 0f) density else 1f
        mThemeTokens = config.themeTokens
        mKeySurfacePaint.style = Paint.Style.FILL
        mKeyLipPaint.style = Paint.Style.FILL
        mKeyLipPaint.color = mThemeTokens.keyLipShadow
        mIconBackspace = loadKeyIcon(context, R.drawable.ic_sf_delete_left)
        mIconReturn = loadKeyIcon(context, R.drawable.ic_sf_return)
        mIconShift = loadKeyIcon(context, R.drawable.ic_sf_shift)
        mIconShiftFill = loadKeyIcon(context, R.drawable.ic_sf_shift_fill)
        mIconCapsLock = loadKeyIcon(context, R.drawable.ic_sf_capslock_fill)
        mIconGlobe = loadKeyIcon(context, R.drawable.ic_sf_globe)
        mIconSymbols = loadKeyIcon(context, R.drawable.ic_sf_emoji_symbols)

        mLastComposingForKeys = Hkrime.isComposing()
        invalidateAllKeys()
    }

    fun setOnKeyboardActionListener(listener: OnKeyboardActionListener?) {
        mKeyboardActionListener = listener
    }

    private fun setKeyboardBackground() {
        val kb = mKeyboard ?: return
        background = kb.background
    }

    /**
     * Attaches a keyboard to this view. The keyboard can be switched at any time and the view will
     * re-layout itself to accommodate the keyboard.
     */
    var keyboard: Keyboard?
        get() = mKeyboard
        set(value) {
            if (mKeyboard != null) {
                showPreview(NOT_A_KEY)
            }
            removeMessages()
            mRepeatKeyIndex = NOT_A_KEY
            mKeyboard = value
            mKeys = value?.keys?.toTypedArray()
            setKeyboardBackground()
            requestLayout()
            mLastComposingForKeys = Hkrime.isComposing()
            invalidateAllKeys()
            computeProximityThreshold(value)
            // Switching to a different keyboard should abort any pending keys so that the key up
            // doesn't get delivered to the old or new keyboard
            mAbortKey = true // Until the next ACTION_DOWN
        }

    /**
     * 设置键盘修饰键的状态
     *
     * @param key 按下的修饰键
     */
    fun setModifier(key: Key): Boolean {
        val kb = mKeyboard ?: return false
        if (kb.clikModifierKey(key.isShiftLock, key.modifierKeyOnMask)) {
            mLastComposingForKeys = Hkrime.isComposing()
            invalidateAllKeys()
            return true
        }
        return false
    }

    /**
     * 設定鍵盤的 Shift 鍵狀態
     *
     * @param on 是否保持 Shift 按下狀態
     * @param shifted 是否按下 Shift
     * @return Shift 鍵狀態是否改變
     */
    fun setShifted(on: Boolean, shifted: Boolean): Boolean {
        val kb = mKeyboard ?: return false
        if (kb.setShifted(on, shifted)) {
            mLastComposingForKeys = Hkrime.isComposing()
            invalidateAllKeys()
            return true
        }
        return false
    }

    // 重置全部修饰键的状态
    private fun resetModifer(): Boolean {
        val kb = mKeyboard ?: return false
        if (kb.resetModifer()) {
            mLastComposingForKeys = Hkrime.isComposing()
            invalidateAllKeys()
            return true
        }
        return false
    }

    // 重置全部修饰键的状态(如果有锁定则不重置）
    private fun refreshModifier() {
        val kb = mKeyboard ?: return
        if (kb.refreshModifier()) {
            mLastComposingForKeys = Hkrime.isComposing()
            invalidateAllKeys()
        }
    }

    fun hasModifier(): Boolean = mKeyboard?.hasModifier() == true

    /**
     * Returns the state of the shift key of the keyboard, if any.
     */
    val isShifted: Boolean
        get() = mKeyboard?.isShifted == true

    /**
     * 返回鍵盤是否爲大寫狀態
     */
    val isCapsOn: Boolean
        get() = mKeyboard?.getmShiftKey()?.isOn == true

    private fun setProximityCorrectionEnabled(enabled: Boolean) {
        mProximityCorrectOn = enabled
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val kb = mKeyboard
        if (kb == null) {
            setMeasuredDimension(paddingLeft + paddingRight, paddingTop + paddingBottom)
        } else {
            var width = kb.minWidth + paddingLeft + paddingRight
            if (MeasureSpec.getSize(widthMeasureSpec) < width + 10) {
                width = MeasureSpec.getSize(widthMeasureSpec)
            }
            setMeasuredDimension(width, kb.height + paddingTop + paddingBottom)
        }
    }

    /**
     * 計算水平和豎直方向的相鄰按鍵中心的平均距離的平方，這樣不需要做開方運算
     */
    private fun computeProximityThreshold(keyboard: Keyboard?) {
        if (keyboard == null) return
        val keys = mKeys ?: return
        val length = keys.size
        if (length == 0) return
        var dimensionSum = 0
        for (i in keys.indices) {
            val key = keys[i]
            dimensionSum += min(key.width, key.height) + key.gap
        }
        if (dimensionSum < 0) return
        val threshold = (dimensionSum * Keyboard.SEARCH_DISTANCE / length).toInt()
        mProximityThreshold = threshold * threshold
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        drawKeys(canvas)
    }

    /**
     * 直接在硬件加速的 Canvas 上逐鍵繪製。
     * 用 clip bounds 剔除區域外的鍵，僅繪製真正需要重繪的按鍵；鍵與鍵之間用
     * `canvas.save()/restoreToCount()` 保護位移，避免中途異常後矩陣錯位。
     */
    private fun drawKeys(canvas: Canvas) {
        val kb = mKeyboard ?: return
        val keys = mKeys ?: return

        val clipRegion = mClipRegion
        if (!canvas.getClipBounds(clipRegion)) return

        val paint = mPaint
        val padding = mPadding
        val kbdPaddingLeft = paddingLeft
        val kbdPaddingTop = paddingTop

        mPaintSymbol.getFontMetrics(mSymbolFontMetrics)
        val symbolBase = padding.top - mSymbolFontMetrics.top
        val hintBase = -padding.bottom - mSymbolFontMetrics.bottom

        val tokens = mThemeTokens
        val pal = tokens.palette
        val lipOffset = max(1f, 1.0f * mDensity)

        for (i in keys.indices) {
            val key = keys[i]
            val keyLeft = key.x + kbdPaddingLeft
            val keyTop = key.y + kbdPaddingTop
            // 只画与当前脏区相交的键（框架只会重绘损坏区域）
            if (keyLeft + key.width < clipRegion.left ||
                keyLeft > clipRegion.right ||
                keyTop + key.height < clipRegion.top ||
                keyTop > clipRegion.bottom
            ) {
                continue
            }

            val role = key.role
            if (role == KeyRole.SPACER) continue

            val keyCorner = key.round_corner
            val cornerRadius = if (keyCorner != null && keyCorner > 0f) keyCorner else kb.roundCorner
            val keyCode = key.code
            val isSpaceKey = keyCode == KeyEvent.KEYCODE_SPACE
            val isPressed = key.isPressed
            val isActiveSticky = key.isOn ||
                ((keyCode == KeyEvent.KEYCODE_SHIFT_LEFT || keyCode == KeyEvent.KEYCODE_SHIFT_RIGHT) && isShifted)

            // 语义角色直接映射到不可变 ThemeTokens（纯 Canvas 绘制，零 Drawable 状态机开销）
            val bgColor: Int
            val textColor: Int
            val hasVisibleBg: Boolean
            when (role) {
                KeyRole.GHOST -> {
                    hasVisibleBg = false
                    bgColor = if (isPressed) ColorUtils.setAlphaComponent(pal.ink, 28) else Color.TRANSPARENT
                    textColor = pal.ink
                }
                KeyRole.ACCENT -> {
                    hasVisibleBg = true
                    bgColor = if (isPressed) tokens.accentPressed else pal.accent
                    textColor = pal.accentInk
                }
                KeyRole.FUNCTIONAL -> {
                    hasVisibleBg = true
                    bgColor = when {
                        isActiveSticky -> if (tokens.isDark) pal.key else Color.WHITE
                        isPressed -> tokens.functionalPressed
                        else -> pal.functional
                    }
                    textColor = pal.ink
                }
                else -> {
                    hasVisibleBg = true
                    bgColor = if (isPressed) tokens.keyPressed else pal.key
                    textColor = pal.ink
                }
            }

            paint.color = textColor
            mPaintSymbol.color = if (role == KeyRole.ACCENT) {
                pal.accentInk
            } else {
                ColorUtils.setAlphaComponent(pal.secondaryInk, 165)
            }

            var label = key.label
            if (label == "enter_labels") label = labelEnter
            if (isSpaceKey) {
                label = resolveSpacebarLabel()
            } else if (role == KeyRole.PRIMARY) {
                label = applyIpaKeycapLabel(label)
            }
            val hint = key.hint
            val left = (key.width - padding.left - padding.right) / 2 + padding.left
            val top = padding.top

            val saveCount = canvas.save()
            canvas.translate(keyLeft.toFloat(), keyTop.toFloat())

            // 1) Classic Apple 柔和 1dp 底部键帽立体投影（按下时下沉收起，无顶部刺眼白边）
            val pressOffsetY = if (isPressed) 0.5f * mDensity else 0f
            if (hasVisibleBg && !isPressed) {
                mKeyRectF.set(0f, lipOffset, key.width.toFloat(), key.height + lipOffset)
                canvas.drawRoundRect(mKeyRectF, cornerRadius, cornerRadius, mKeyLipPaint)
            }
            // 2) 键帽本体填充（纯净平面，零描边杂讯）
            if (Color.alpha(bgColor) > 0) {
                mKeySurfacePaint.color = bgColor
                mKeyRectF.set(0f, pressOffsetY, key.width.toFloat(), key.height + pressOffsetY)
                canvas.drawRoundRect(mKeyRectF, cornerRadius, cornerRadius, mKeySurfacePaint)
            }

            val labelSymbol = if (mShowSymbol) key.symbolLabel else ""
            val hasTopSymbol = labelSymbol.isNotEmpty()
            val opticalOffsetY = if (hasTopSymbol) 2.0f * mDensity else 0f

            val sfIcon = resolveKeyIcon(key, keyCode, label)
            if (sfIcon != null) {
                drawKeyIcon(
                    canvas,
                    sfIcon,
                    key.width,
                    key.height,
                    padding,
                    textColor,
                    (pressOffsetY + if (hasTopSymbol) 2.5f * mDensity else 0f).roundToInt(),
                )
            } else if (label.isNotEmpty()) {
                // 多字標籤（如 2~4 字切換鍵、空格方案名）依按鍵可用寬度自適應縮放字號，過長截斷。
                val customSize = key.key_text_size
                val baseSize = when {
                    customSize != null && customSize > 0 -> customSize.toFloat()
                    isSpaceKey -> min(mLabelTextSize.toFloat(), 13.5f * mDensity)
                    label.length > 1 -> mLabelTextSize.toFloat()
                    else -> mKeyTextSize.toFloat()
                }
                paint.textSize = baseSize
                val availW = key.width - padding.left - padding.right -
                    if (isSpaceKey) 16f * mDensity else mSymbolSize * 0.4f
                var drawLabel = label
                if (availW > 0f) {
                    val measuredW = paint.measureText(drawLabel)
                    if (measuredW > availW) {
                        val minSize = max(if (isSpaceKey) 10.5f * mDensity else mSymbolSize * 0.85f, 10f)
                        val scaled = max(minSize, baseSize * (availW / measuredW))
                        paint.textSize = scaled
                        if (isSpaceKey && paint.measureText(drawLabel) > availW) {
                            mEllipsizePaint.set(paint)
                            drawLabel = TextUtils.ellipsize(
                                drawLabel,
                                mEllipsizePaint,
                                availW,
                                TextUtils.TruncateAt.END,
                            ).toString()
                        }
                    }
                }
                if (isSpaceKey) {
                    paint.color = ColorUtils.setAlphaComponent(textColor, 198)
                }
                canvas.drawText(
                    drawLabel,
                    (left + key.key_text_offset_x).toFloat(),
                    (key.height - padding.top - padding.bottom) / 2f +
                        (paint.textSize - paint.descent()) / 2f +
                        top +
                        pressOffsetY +
                        opticalOffsetY +
                        key.key_text_offset_y,
                    paint,
                )
                if (isSpaceKey) {
                    paint.color = textColor
                }
            }
            // 顶部辅助长按标注（如符号键上的「菜单」、音素键上的符号）：图标键与文字键统一绘制
            if (hasTopSymbol) {
                val customSymSize = key.symbol_text_size
                mPaintSymbol.textSize = if (customSymSize != null && customSymSize > 0) {
                    customSymSize.toFloat()
                } else {
                    mSymbolSize.toFloat()
                }
                canvas.drawText(
                    labelSymbol,
                    (left + key.key_symbol_offset_x).toFloat(),
                    symbolBase + pressOffsetY + 1.5f * mDensity + key.key_symbol_offset_y,
                    mPaintSymbol,
                )
            }
            if (mShowHint && !hint.isNullOrEmpty()) {
                canvas.drawText(
                    hint,
                    (left + key.key_hint_offset_x).toFloat(),
                    key.height + hintBase + pressOffsetY + key.key_hint_offset_y,
                    mPaintSymbol,
                )
            }
            canvas.restoreToCount(saveCount)
        }
    }

    private fun applyIpaKeycapLabel(label: String): String {
        if (label.isEmpty() || !prefs.keyboard.ipaKeycapLabelsEnabled) return label
        return when (label.lowercase(Locale.ROOT)) {
            "nz" -> "ȵ"
            "ng" -> "ŋ"
            "th" -> "θ"
            else -> label
        }
    }

    private fun resolveSpacebarLabel(): String {
        if (!prefs.keyboard.spaceSchemaLabelEnabled) return ""
        if (mKeyboard?.asciiMode == true) return "English"
        try {
            val schemaName = Hkrime.getSchemaName()
            if (!schemaName.isNullOrEmpty()) {
                return schemaName.trim()
            }
        } catch (_: Throwable) {
            // Fallback when Hkrime is not initialized yet (e.g. preview/unit test)
        }
        return "空格"
    }

    private fun resolveKeyIcon(key: Key, keyCode: Int, label: String?): Drawable? {
        if (keyCode == KeyEvent.KEYCODE_DEL) return mIconBackspace
        if (keyCode == KeyEvent.KEYCODE_SHIFT_LEFT || keyCode == KeyEvent.KEYCODE_SHIFT_RIGHT) {
            return when {
                key.isOn -> mIconCapsLock
                isShifted -> mIconShiftFill
                else -> mIconShift
            }
        }
        if (keyCode == KeyEvent.KEYCODE_ENTER) {
            return if (label.isNullOrEmpty() || label == "回车" || label.equals("Enter", ignoreCase = true)) {
                mIconReturn
            } else {
                null
            }
        }
        val select = key.click?.select
        if (select == "symbols" && (label == "符" || label == "符号" || label == "🙂")) {
            return mIconSymbols
        }
        if ((select == "english" || select == ".last") && (label == "英文" || label == "中" || label == "英")) {
            return mIconGlobe
        }
        return null
    }

    private fun drawKeyIcon(
        canvas: Canvas,
        icon: Drawable,
        keyW: Int,
        keyH: Int,
        padding: Rect,
        tintColor: Int,
        offsetY: Int,
    ) {
        val availW = max(1, keyW - padding.left - padding.right)
        val availH = max(1, keyH - padding.top - padding.bottom)
        val targetSize = min((20f * mDensity).roundToInt(), min(availW, availH) - (6f * mDensity).roundToInt())
        val size = max((14f * mDensity).roundToInt(), targetSize)
        val left = padding.left + (availW - size) / 2
        val top = padding.top + (availH - size) / 2 + offsetY
        icon.setTint(tintColor)
        icon.setBounds(left, top, left + size, top + size)
        icon.draw(canvas)
    }

    private fun getKeyIndices(x: Int, y: Int): Int {
        val kb = mKeyboard ?: return NOT_A_KEY
        val keys = mKeys ?: return NOT_A_KEY
        var primaryIndex = NOT_A_KEY
        var closestKey = NOT_A_KEY
        var closestKeyDist = mProximityThreshold + 1
        mDistances.fill(Int.MAX_VALUE)
        val nearestKeyIndices = kb.getNearestKeys(x, y)
        for (i in nearestKeyIndices.indices) {
            val nearestKeyIndex = nearestKeyIndices[i]
            val key = keys[nearestKeyIndex]
            var dist = 0
            val isInside = key.isInside(x, y)
            if (isInside) {
                primaryIndex = nearestKeyIndex
            }
            if ((mProximityCorrectOn && key.squaredDistanceFrom(x, y).also { dist = it } < mProximityThreshold) ||
                isInside
            ) {
                if (dist < closestKeyDist) {
                    closestKeyDist = dist
                    closestKey = nearestKeyIndex
                }
            }
        }
        if (primaryIndex == NOT_A_KEY) {
            primaryIndex = closestKey
        }
        return primaryIndex
    }

    private fun releaseKey(code: Int) {
        Timber.d("\t<TrimeInput>\treleaseKey() key=%d, mComboCount=%d, mComboMode=%s", code, mComboCount, mComboMode)
        if (mComboMode) {
            if (mComboCount > 9) mComboCount = 9
            mComboCodes[mComboCount++] = code
        } else {
            mKeyboardActionListener?.onRelease(code)
            if (mComboCount > 0) {
                for (i in 0 until mComboCount) {
                    mKeyboardActionListener?.onRelease(mComboCodes[i])
                }
                mComboCount = 0
            }
        }
        Timber.d("\t<TrimeInput>\treleaseKey() finish")
    }

    private fun detectAndSendKey(
        index: Int,
        x: Int,
        y: Int,
        eventTime: Long,
        type: KeyEventType = KeyEventType.CLICK,
    ) {
        val keys = mKeys ?: return
        Timber.d(
            "\t<TrimeInput>\tdetectAndSendKey()\tindex=%d, x=%d, y=%d, type=%d, mKeys.length=%d",
            index,
            x,
            y,
            type.ordinal,
            keys.size,
        )

        if (index != NOT_A_KEY && index < keys.size) {
            val key = keys[index]
            if (Key.isTrimeModifierKey(key.code) && !key.sendBindings(type.ordinal)) {
                Timber.d("\t<TrimeInput>\tdetectAndSendKey()\tModifierKey, KeyLabel=%s", key.label)
                setModifier(key)
            } else {
                if (key.click?.isRepeatable == true) {
                    if (type.ordinal > KeyEventType.CLICK.ordinal) mAbortKey = true
                    if (!key.hasEvent(type.ordinal)) return
                }
                val code = key.getCode(type.ordinal)
                Timber.d("\t<TrimeInput>\tdetectAndSendKey()\tonEvent, code=%d", code)
                mKeyboardActionListener?.onEvent(key.getEvent(type.ordinal))
                releaseKey(code)
                Timber.d("\t<TrimeInput>\tdetectAndSendKey()\trefreshModifier")
                refreshModifier()
            }
            mLastSentIndex = index
            mLastTapTime = eventTime
            Timber.d("\t<TrimeInput>\tdetectAndSendKey()\tfinish")
        }
    }

    private fun showPreview(keyIndex: Int) {
        val oldKeyIndex = mCurrentKeyIndex
        mCurrentKeyIndex = keyIndex
        val keys = mKeys ?: return
        if (oldKeyIndex != mCurrentKeyIndex) {
            if (oldKeyIndex != NOT_A_KEY && keys.size > oldKeyIndex) {
                val oldKey = keys[oldKeyIndex]
                oldKey.onReleased(mCurrentKeyIndex == NOT_A_KEY)
                invalidateKey(oldKeyIndex)
            }
            if (mCurrentKeyIndex != NOT_A_KEY && keys.size > mCurrentKeyIndex) {
                val newKey = keys[mCurrentKeyIndex]
                newKey.onPressed()
                invalidateKey(mCurrentKeyIndex)
            }
        }
    }

    /**
     * Requests a redraw of the entire keyboard.
     */
    fun invalidateAllKeys() {
        Timber.d("\t<TrimeInput>\tinvalidateAllKeys()")
        invalidate()
    }

    private fun invalidateKey(keyIndex: Int) {
        val keys = mKeys ?: return
        if (keyIndex !in keys.indices) return
        invalidate()
    }

    private fun invalidateKeys(keys: List<Key>?) {
        if (keys.isNullOrEmpty()) return
        invalidate()
    }

    fun invalidateComposingKeys() {
        val kb = mKeyboard ?: return
        val keys = kb.composingKeys
        if (keys.isEmpty()) return
        val composingNow = Hkrime.isComposing()
        if (composingNow == mLastComposingForKeys) return
        mLastComposingForKeys = composingNow
        if (keys.size > 5) invalidateAllKeys() else invalidateKeys(keys)
    }

    private fun openPopupIfRequired(): Boolean {
        val keys = mKeys ?: return false
        if (mCurrentKey !in keys.indices) return false
        showPreview(NOT_A_KEY)
        showPreview(mCurrentKey)
        val popupKey = keys[mCurrentKey]
        val result = onLongPress(popupKey)
        if (result) {
            mAbortKey = true
            showPreview(NOT_A_KEY)
        }
        return result
    }

    private fun onLongPress(popupKey: Key): Boolean {
        val longClick = popupKey.longClick
        if (longClick != null) {
            removeMessages()
            mAbortKey = true
            mKeyboardActionListener?.onEvent(longClick)
            releaseKey(longClick.code)
            resetModifer()
            return true
        }

        Timber.w("only set isShifted, no others modifierkey")
        if (popupKey.isShift && !popupKey.sendBindings(KeyEventType.LONG_CLICK.ordinal)) {
            setShifted(!popupKey.isOn, !popupKey.isOn)
            return true
        }
        return false
    }

    override fun performClick(): Boolean = super.performClick()

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(me: MotionEvent): Boolean {
        // Convert multi-pointer up/down events to single up/down events to
        // deal with the typical multi-pointer behavior of two-thumb typing
        val index = me.actionIndex
        val pointerCount = me.pointerCount
        val action = me.actionMasked
        val now = me.eventTime

        mComboMode = false
        if (action == MotionEvent.ACTION_DOWN || action == MotionEvent.ACTION_CANCEL) {
            mComboCount = 0
        } else if (pointerCount > 1 ||
            action == MotionEvent.ACTION_POINTER_DOWN ||
            action == MotionEvent.ACTION_POINTER_UP
        ) {
            mComboMode = true
        }

        if (action == MotionEvent.ACTION_POINTER_UP ||
            (mOldPointerCount > 1 && action == MotionEvent.ACTION_UP)
        ) {
            // 並擊鬆開前的虛擬按鍵事件
            val ev = MotionEvent.obtain(
                now,
                now,
                MotionEvent.ACTION_POINTER_DOWN,
                me.getX(index),
                me.getY(index),
                me.metaState,
            )
            onModifiedTouchEvent(ev)
            ev.recycle()
            Timber.d("\t<TrimeInput>\tonTouchEvent()\tactionUp done")
        }

        val result = if (action == MotionEvent.ACTION_POINTER_DOWN) {
            // 並擊中的按鍵事件，需要按鍵提示
            val ev = MotionEvent.obtain(
                now,
                now,
                MotionEvent.ACTION_DOWN,
                me.getX(index),
                me.getY(index),
                me.metaState,
            )
            val r = onModifiedTouchEvent(ev)
            ev.recycle()
            Timber.d("\t<TrimeInput>\tonModifiedTouchEvent()\tactionDown done")
            r
        } else {
            onModifiedTouchEvent(me)
        }

        if (action != MotionEvent.ACTION_MOVE) mOldPointerCount = pointerCount
        if (action == MotionEvent.ACTION_UP) performClick()
        return result
    }

    private fun onModifiedTouchEvent(me: MotionEvent): Boolean {
        val index = me.actionIndex
        var touchX = me.getX(index).toInt() - paddingLeft
        var touchY = me.getY(index).toInt() - paddingTop
        if (touchY >= -mVerticalCorrection) touchY += mVerticalCorrection
        val action = me.actionMasked
        val eventTime = me.eventTime
        val keyIndex = getKeyIndices(touchX, touchY)

        // Ignore all motion events until a DOWN.
        if (mAbortKey && action != MotionEvent.ACTION_DOWN && action != MotionEvent.ACTION_CANCEL) {
            return true
        }

        when (action) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> {
                mAbortKey = false
                mStartX = touchX
                mStartY = touchY
                mLastCodeX = touchX
                mLastCodeY = touchY
                mLastKeyTime = 0
                mCurrentKeyTime = 0
                mLastKey = NOT_A_KEY
                mCurrentKey = keyIndex
                mDownTime = me.eventTime
                mLastMoveTime = mDownTime
                if (action != MotionEvent.ACTION_POINTER_DOWN) {
                    checkMultiTap(eventTime, keyIndex)
                    val keys = mKeys
                    val pressCode = if (keyIndex != NOT_A_KEY && keys != null && keyIndex < keys.size) {
                        keys[keyIndex].code
                    } else {
                        0
                    }
                    mKeyboardActionListener?.onPress(pressCode)
                    if (mCurrentKey >= 0 && keys != null && mCurrentKey < keys.size &&
                        keys[mCurrentKey].click?.isRepeatable == true
                    ) {
                        mRepeatKeyIndex = mCurrentKey
                        val msg = mHandler.obtainMessage(MSG_REPEAT)
                        mHandler.sendMessageDelayed(msg, REPEAT_START_DELAY.toLong())
                        if (mAbortKey) {
                            mRepeatKeyIndex = NOT_A_KEY
                            mLastX = touchX
                            mLastY = touchY
                            return true
                        }
                    }
                    if (mCurrentKey != NOT_A_KEY) {
                        val msg = mHandler.obtainMessage(MSG_LONGPRESS, me)
                        mHandler.sendMessageDelayed(msg, LONG_PRESS_TIMEOUT.toLong())
                    }
                    showPreview(keyIndex)
                }
            }

            MotionEvent.ACTION_MOVE -> {
                var continueLongPress = false
                if (keyIndex != NOT_A_KEY) {
                    if (mCurrentKey == NOT_A_KEY) {
                        mCurrentKey = keyIndex
                        mCurrentKeyTime = eventTime - mDownTime
                    } else if (keyIndex == mCurrentKey) {
                        mCurrentKeyTime += eventTime - mLastMoveTime
                        continueLongPress = true
                    } else if (mRepeatKeyIndex == NOT_A_KEY) {
                        resetMultiTap()
                        mLastKey = mCurrentKey
                        mLastCodeX = mLastX
                        mLastCodeY = mLastY
                        mLastKeyTime = mCurrentKeyTime + eventTime - mLastMoveTime
                        mCurrentKey = keyIndex
                        mCurrentKeyTime = 0
                    }
                }
                if (!mComboMode && !continueLongPress) {
                    mHandler.removeMessages(MSG_LONGPRESS)
                    if (keyIndex != NOT_A_KEY) {
                        val msg = mHandler.obtainMessage(MSG_LONGPRESS, me)
                        mHandler.sendMessageDelayed(msg, LONG_PRESS_TIMEOUT.toLong())
                    }
                }
                showPreview(mCurrentKey)
                mLastMoveTime = eventTime
            }

            MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP -> {
                removeMessages()
                if (keyIndex == mCurrentKey) {
                    mCurrentKeyTime += eventTime - mLastMoveTime
                } else {
                    resetMultiTap()
                    mLastKey = mCurrentKey
                    mLastKeyTime = mCurrentKeyTime + eventTime - mLastMoveTime
                    mCurrentKey = keyIndex
                    mCurrentKeyTime = 0
                }

                if (mCurrentKeyTime < mLastKeyTime &&
                    mCurrentKeyTime < DEBOUNCE_TIME &&
                    mLastKey != NOT_A_KEY
                ) {
                    mCurrentKey = mLastKey
                    touchX = mLastCodeX
                    touchY = mLastCodeY
                }
                showPreview(NOT_A_KEY)
                if (mRepeatKeyIndex != NOT_A_KEY && !mAbortKey) repeatKey()
                if (mRepeatKeyIndex == NOT_A_KEY && !mAbortKey) {
                    Timber.d("\t<TrimeInput>\tonModifiedTouchEvent()\tdetectAndSendKey")
                    detectAndSendKey(
                        mCurrentKey,
                        touchX,
                        touchY,
                        eventTime,
                        if (mOldPointerCount > 1 || mComboMode) KeyEventType.COMBO else KeyEventType.CLICK,
                    )
                }
                invalidateKey(keyIndex)
                mRepeatKeyIndex = NOT_A_KEY
            }

            MotionEvent.ACTION_CANCEL -> {
                removeMessages()
                mAbortKey = true
                showPreview(NOT_A_KEY)
                invalidateKey(mCurrentKey)
            }
        }
        mLastX = touchX
        mLastY = touchY
        return true
    }

    private fun repeatKey(): Boolean {
        val keys = mKeys ?: return false
        if (mRepeatKeyIndex !in keys.indices) return false
        Timber.d("\t<TrimeInput>\trepeatKey()")
        val key = keys[mRepeatKeyIndex]
        detectAndSendKey(mCurrentKey, key.x, key.y, mLastTapTime)
        return true
    }

    fun closing() {
        removeMessages()
    }

    private fun removeMessages() {
        mHandler.removeMessages(MSG_REPEAT)
        mHandler.removeMessages(MSG_LONGPRESS)
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        closing()
    }

    private fun resetMultiTap() {
        mLastSentIndex = NOT_A_KEY
        mLastTapTime = -1
    }

    private fun checkMultiTap(eventTime: Long, keyIndex: Int) {
        if (keyIndex == NOT_A_KEY) return
        if (eventTime > mLastTapTime + MULTI_TAP_INTERVAL || keyIndex != mLastSentIndex) {
            resetMultiTap()
        }
    }

    companion object {
        private const val NOT_A_KEY = -1
        private const val MSG_REPEAT = 3
        private const val MSG_LONGPRESS = 4
        private const val DEBOUNCE_TIME = 70
        private const val MAX_NEARBY_KEYS = 12

        private var REPEAT_INTERVAL = 50 // ~20 keys per second
        private var REPEAT_START_DELAY = 400
        private var LONG_PRESS_TIMEOUT = ViewConfiguration.getLongPressTimeout()
        private var MULTI_TAP_INTERVAL = 800 // milliseconds

        private fun loadKeyIcon(context: Context, @DrawableRes resId: Int): Drawable? =
            ContextCompat.getDrawable(context, resId)?.mutate()
    }
}
