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

package com.hazukieq.hkrime.ime.text

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.PaintDrawable
import android.text.TextPaint
import android.text.TextUtils
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.animation.DecelerateInterpolator
import android.widget.OverScroller
import androidx.annotation.DrawableRes
import androidx.core.content.ContextCompat
import com.hazukieq.hkrime.R
import com.hazukieq.hkrime.core.Hkrime
import com.hazukieq.hkrime.core.panel.InputPipeline
import com.hazukieq.hkrime.core.panel.TableDisplayXlit
import com.hazukieq.hkrime.data.Config
import com.hazukieq.hkrime.util.GraphicUtils
import java.lang.ref.WeakReference
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** 顯示候選字詞 */
class Candidate @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : View(context, attrs) {

    /**
     * 候選條的一項（12 鍵路徑由 App 的快照直接餵入，不再回讀 Hkrime.getCandidates()）。
     */
    class BarEntry @JvmOverloads constructor(
        @JvmField val text: String,
        @JvmField val comment: String?,
        @JvmField val openccModified: Boolean = false,
    )

    /** 處理候選條選字事件 */
    interface EventListener {
        fun onCandidatePressed(index: Int)
        fun onCandidateSymbolPressed(arrow: String)
        fun onCandidateLongClicked(index: Int)
    }

    private var expectWidth: Int = 0

    private var listener = WeakReference<EventListener?>(null)
    private val graphicUtils = GraphicUtils(context)
    private var highlightIndex: Int = -1
    private val touchSlop: Int = ViewConfiguration.get(context).scaledTouchSlop
    private val scroller = OverScroller(context, DecelerateInterpolator(1.6f))
    private var touchDownX: Float = 0f
    private var touchDownY: Float = 0f
    private var lastTouchX: Float = 0f
    private var dragStartScrollX: Int = 0
    private var dragStartTimeMs: Long = 0L
    private var dragged: Boolean = false
    private var scrolling: Boolean = false
    private var touchStartedOnSymbol: Boolean = false

    /** 候選詞區域水平滾動偏移與上限（不影響右側固定按鈕）。 */
    private var contentScrollX: Int = 0
    private var maxContentScrollX: Int = 0

    /** 候選詞可見視口右邊界（右側展開按鈕之前）。 */
    private var viewportRight: Int = 0
    private val edgeFadePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private var edgeFadeBgColor: Int = Color.TRANSPARENT
    private var cachedFadeLeft: Int = -1
    private var cachedFadeRight: Int = -1
    private var cachedFadeColor: Int = 0

    /** 展開面板是否處於打開狀態（影響 ▼ 的繪製方向）。 */
    private var panelOpen: Boolean = false
    private var symbolBoxSize: Int = 0
    private var candidates: Array<BarEntry>? = null

    /** 非 null 時候選條只讀這份外部快照（12 鍵路徑），不再回讀 Hkrime。 */
    private var externalCandidates: Array<BarEntry>? = null
    private var useExternalCandidates: Boolean = false
    private val computedCandidates = ArrayList<ComputedCandidate>(MAX_CANDIDATE_COUNT)
    private var numCandidates: Int = 0
    private var startNum: Int = 0

    private var candidateHighlight: PaintDrawable? = null
    private val separatorPaint = Paint().apply { color = Color.BLACK }
    private val candidatePaint = Paint().apply {
        isAntiAlias = true
        strokeWidth = 0f
    }
    private val ellipsizePaint = TextPaint()
    private val symbolPaint = Paint().apply {
        isAntiAlias = true
        strokeWidth = 0f
    }
    private val commentPaint = Paint().apply {
        isAntiAlias = true
        strokeWidth = 0f
    }
    private var candidateFont: Typeface = Typeface.DEFAULT
    private var symbolFont: Typeface = Typeface.DEFAULT
    private var commentFont: Typeface = Typeface.DEFAULT
    private var candidateTextColor: Int = 0
    private var hilitedCandidateTextColor: Int = 0
    private var commentTextColor: Int = 0
    private var hilitedCommentTextColor: Int = 0
    private var candidateViewHeight: Int = 0
    private var commentHeight: Int = 0
    private var candidateSpacing: Int = 0
    private var candidatePadding: Int = 0
    private var shouldShowComment: Boolean = true
    private var isCommentOnTop: Boolean = false
    private var candidateUseCursor: Boolean = false

    /**
     * 只在當前候選確實含 comment 時預留註釋行，避免空註釋增加候選條高度。
     */
    private var showCommentRow: Boolean = false
    private var iconSliders: Drawable? = null
    private var iconClipboard: Drawable? = null
    private var iconEdit: Drawable? = null
    private var iconSchema: Drawable? = null
    private var iconKeyboard: Drawable? = null
    private var iconContrast: Drawable? = null
    private var iconChevronDown: Drawable? = null
    private var iconChevronUp: Drawable? = null

    init {
        setWillNotDraw(false)
    }

    fun reset(context: Context) {
        val config = Config.get(context)
        iconSliders = loadIcon(context, R.drawable.ic_sf_sliders)
        iconClipboard = loadIcon(context, R.drawable.ic_sf_clipboard)
        iconEdit = loadIcon(context, R.drawable.ic_sf_edit)
        iconSchema = loadIcon(context, R.drawable.ic_sf_schema)
        iconKeyboard = loadIcon(context, R.drawable.ic_sf_keyboard)
        iconContrast = loadIcon(context, R.drawable.ic_sf_contrast)
        iconChevronDown = loadIcon(context, R.drawable.ic_sf_chevron_down)
        iconChevronUp = loadIcon(context, R.drawable.ic_sf_chevron_up)
        candidateHighlight = PaintDrawable(config.getColor("hilited_candidate_back_color") ?: Color.TRANSPARENT).apply {
            setCornerRadius(8f * dp())
        }
        val sepColor = config.getColor("candidate_separator_color") ?: Color.TRANSPARENT
        separatorPaint.color = Color.argb(
            min(110, Color.alpha(sepColor)),
            Color.red(sepColor),
            Color.green(sepColor),
            Color.blue(sepColor),
        )
        candidateSpacing = config.getPixel("candidate_spacing")
        candidatePadding = config.getPixel("candidate_padding")

        candidateTextColor = config.getColor("candidate_text_color") ?: Color.BLACK
        commentTextColor = config.getColor("comment_text_color") ?: Color.GRAY
        hilitedCandidateTextColor = config.getColor("hilited_candidate_text_color") ?: candidateTextColor
        hilitedCommentTextColor = config.getColor("hilited_comment_text_color") ?: commentTextColor
        edgeFadeBgColor = resolveBarBackgroundColor(config)
        cachedFadeLeft = -1

        val candidateTextSize = config.getPixel("candidate_text_size")
        val commentTextSize = config.getPixel("comment_text_size")
        candidateViewHeight = config.getPixel("candidate_view_height")
        commentHeight = config.getPixel("comment_height")

        candidateFont = config.getFont("candidate_font")
        commentFont = config.getFont("comment_font")
        symbolFont = config.getFont("symbol_font")
        symbolBoxSize = (44f * resources.displayMetrics.density).roundToInt()

        candidatePaint.textSize = candidateTextSize.toFloat()
        candidatePaint.typeface = candidateFont
        ellipsizePaint.set(candidatePaint)
        ellipsizePaint.typeface = candidateFont
        symbolPaint.textSize = candidateTextSize.toFloat()
        symbolPaint.typeface = symbolFont
        commentPaint.textSize = commentTextSize.toFloat()
        commentPaint.typeface = commentFont

        isCommentOnTop = config.getBoolean("comment_on_top")
        candidateUseCursor = config.getBoolean("candidate_use_cursor")
        // 主題可能改了 candidate_view_height / comment_height：讓 onMeasure 重新算高度。
        requestLayout()
        invalidate()
    }

    fun setShowComment(value: Boolean) {
        shouldShowComment = value
    }

    fun setCandidateListener(listener: EventListener?) {
        this.listener = WeakReference(listener)
    }

    /**
     * 12 鍵路徑：候選條只讀 App 快照（與展開面板同源），不調 Hkrime.getCandidates()。
     *
     * 空列表時會顯示右側「⌄」收起鍵盤按鈕，行為與舊的空候選一致。
     */
    fun setCandidates(entries: List<BarEntry>?) {
        externalCandidates = if (entries.isNullOrEmpty()) emptyArray() else entries.toTypedArray()
        useExternalCandidates = true
        setText(0)
    }

    /** 離開 12 鍵路徑：恢復「候選條自己回讀 Hkrime.getCandidates()」的舊行為。 */
    fun clearExternalCandidates() {
        useExternalCandidates = false
        externalCandidates = null
        setText(0)
    }

    /** 展開面板開/關：讓右側箭頭在 ▼ / ▲ 之間切換（尺寸不變）。 */
    fun setPanelOpen(open: Boolean) {
        if (panelOpen == open) return
        panelOpen = open
        invalidate()
    }

    /**
     * 刷新候選列表
     *
     * @param start 候選的起始編號
     */
    fun setText(start: Int) {
        startNum = start
        removeHighlight()
        updateCandidateWidth()
        // 候選為空時也要重繪，否則「收起鍵盤」按鈕不會出現（舊狀態會殘留在 Canvas 上）
        invalidate()
    }

    fun setExpectWidth(expectWidth: Int) {
        if (this.expectWidth == expectWidth) return
        this.expectWidth = expectWidth
        requestLayout()
    }

    /** 候選條高度：只有「真的有註釋且註釋在上方」時才多留一行。 */
    private fun desiredBarHeight(): Int =
        if (showCommentRow && isCommentOnTop) candidateViewHeight + commentHeight else candidateViewHeight

    /**
     * 官方對自定義 View 的契約：寬高必須在 onMeasure() 內自行算出並呼叫 setMeasuredDimension()，
     * 而不是由外部反覆改寫 LayoutParams —— 後者每次都會觸發父容器 requestLayout，連帶整棵
     * 視圖樹重新測量。這裡寬度尊重父容器給的 MeasureSpec，高度由內容（是否顯示註釋行）決定。
     */
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val specSize = MeasureSpec.getSize(widthMeasureSpec)
        val available = if (MeasureSpec.getMode(widthMeasureSpec) == MeasureSpec.UNSPECIFIED) {
            if (expectWidth > 0) expectWidth else resources.displayMetrics.widthPixels
        } else {
            specSize
        }
        val desiredWidth = if (expectWidth > 0) min(expectWidth, available) else available
        val width = resolveSize(desiredWidth, widthMeasureSpec)
        val height = resolveSize(max(desiredBarHeight(), suggestedMinimumHeight), heightMeasureSpec)
        setMeasuredDimension(width, height)
    }

    /**
     * 選取候選項
     *
     * @param index 候選項序號（從0開始），`-1` 表示選擇當前高亮候選項
     */
    private fun onCandidateClick(index: Int) {
        if (index !in computedCandidates.indices) return
        when (val candidate = computedCandidates[index]) {
            is ComputedCandidate.Word -> listener.get()?.onCandidatePressed(index + startNum)
            is ComputedCandidate.Symbol -> listener.get()?.onCandidateSymbolPressed(candidate.arrow)
        }
    }

    private fun removeHighlight() {
        // 每次刷新都 requestLayout 會讓候選條整條重新 measure/layout；沒有高亮時沒必要。
        if (highlightIndex == -1) return
        highlightIndex = -1
        invalidate()
        requestLayout()
    }

    private fun isHighlighted(i: Int): Boolean = candidateUseCursor && i == highlightIndex

    private fun resolveBarBackgroundColor(config: Config): Int {
        val bg = background
        if (bg is ColorDrawable) {
            val c = bg.color
            if (Color.alpha(c) > 0) return c
        }
        val c = config.getColor("back_color")
        if (c != null && Color.alpha(c) > 0) return c
        return config.getColor("keyboard_back_color") ?: Color.TRANSPARENT
    }

    private fun ensureEdgeFadeShader(fadeLeft: Int, fadeRight: Int, bgColor: Int) {
        if (cachedFadeLeft == fadeLeft && cachedFadeRight == fadeRight && cachedFadeColor == bgColor) {
            return
        }
        cachedFadeLeft = fadeLeft
        cachedFadeRight = fadeRight
        cachedFadeColor = bgColor
        val transparent = Color.argb(0, Color.red(bgColor), Color.green(bgColor), Color.blue(bgColor))
        val opaque = Color.argb(255, Color.red(bgColor), Color.green(bgColor), Color.blue(bgColor))
        edgeFadePaint.shader = LinearGradient(
            fadeLeft.toFloat(),
            0f,
            fadeRight.toFloat(),
            0f,
            transparent,
            opaque,
            Shader.TileMode.CLAMP,
        )
    }

    override fun computeScroll() {
        if (scroller.computeScrollOffset()) {
            val nextX = scroller.currX.coerceIn(0, maxContentScrollX)
            if (nextX != contentScrollX) {
                contentScrollX = nextX
                invalidate()
            }
            if (!scroller.isFinished) {
                postInvalidateOnAnimation()
            }
        }
    }

    /** 單次翻頁目標計算：無論滑動力度多大，每次只翻 1 屏並對齊到完整候選詞左邊界。 */
    private fun computeNextPageScrollX(startScrollX: Int, forward: Boolean): Int {
        val pageW = if (viewportRight > 0) viewportRight else width
        if (pageW <= 0 || maxContentScrollX <= 0) return contentScrollX
        val leftInset = (4f * dp()).roundToInt()
        if (forward) {
            val rightEdge = startScrollX + pageW
            var aligned = -1
            for (i in 0 until computedCandidates.size) {
                val c = computedCandidates[i]
                if (c !is ComputedCandidate.Word) continue
                val r = c.geometry
                if (r.right > rightEdge) {
                    aligned = max(0, r.left - leftInset)
                    break
                }
            }
            val target = if (aligned > startScrollX) aligned else startScrollX + (pageW * 0.85f).roundToInt()
            return target.coerceIn(0, maxContentScrollX)
        } else {
            val rawTarget = max(0, startScrollX - pageW)
            if (rawTarget == 0) return 0
            var aligned = rawTarget
            for (i in 0 until computedCandidates.size) {
                val c = computedCandidates[i]
                if (c !is ComputedCandidate.Word) continue
                val r = c.geometry
                if (r.right > rawTarget) {
                    aligned = max(0, r.left - leftInset)
                    break
                }
            }
            if (aligned >= startScrollX) {
                aligned = max(0, startScrollX - (pageW * 0.85f).roundToInt())
            }
            return aligned.coerceIn(0, maxContentScrollX)
        }
    }

    override fun onDraw(canvas: Canvas) {
        // 先画背景：候選為空時也要擦掉舊像素，並畫出「收起鍵盤」按鈕
        super.onDraw(canvas)
        if (computedCandidates.isEmpty()) return

        val h = height
        val clipRight = if (viewportRight > 0) viewportRight else width
        val highlightDrawable = candidateHighlight

        // 1. 裁剪並平移繪製可見區間內的候選詞（O(可見項)，零額外繪製開銷）
        canvas.save()
        canvas.clipRect(0, 0, clipRight, h)
        canvas.translate(-contentScrollX.toFloat(), 0f)
        val visibleLeft = contentScrollX
        val visibleRight = contentScrollX + clipRight
        val count = computedCandidates.size
        for (i in 0 until count) {
            val computedCandidate = computedCandidates[i]
            if (computedCandidate !is ComputedCandidate.Word) continue
            val geom = computedCandidate.geometry
            if (geom.right <= visibleLeft) continue
            if (geom.left >= visibleRight) break

            if (candidateUseCursor && i == highlightIndex && highlightDrawable != null) {
                highlightDrawable.bounds = geom
                highlightDrawable.draw(canvas)
            }
            canvas.save()
            canvas.clipRect(geom)
            val wordX = geom.centerX().toFloat()
            var wordY = geom.centerY() - (candidatePaint.ascent() + candidatePaint.descent()) / 2f
            // 有 comment 時整排候選共同預留註釋高度，保持文字基線一致。
            if (showCommentRow) {
                wordY += if (isCommentOnTop) commentHeight / 2.0f else -commentHeight / 2.0f
            }
            // 候選區：只有第一個候選標拼音（其餘候選共用同一讀音，重複標註很難看）
            if (showCommentRow && i == 0) {
                val comment = computedCandidate.comment
                if (!comment.isNullOrEmpty()) {
                    val commentX = geom.centerX().toFloat()
                    var commentY =
                        commentHeight / 2.0f - (commentPaint.ascent() + commentPaint.descent()) / 2f
                    if (!isCommentOnTop) {
                        commentY += geom.bottom - commentHeight
                    }
                    commentPaint.color = if (isHighlighted(i)) hilitedCommentTextColor else commentTextColor
                    with(graphicUtils) {
                        canvas.drawText(comment, commentX, commentY, commentPaint, commentFont)
                    }
                }
            }
            var word = computedCandidate.word
            val openccModified = computedCandidate.openccModified
            val maxWordW = max(1f, geom.width() - 2f * candidatePadding)
            val measuredWordW = with(graphicUtils) { candidatePaint.measureText(word, candidateFont) }
            if (measuredWordW > maxWordW) {
                word = TextUtils.ellipsize(word, ellipsizePaint, maxWordW, TextUtils.TruncateAt.END).toString()
            }
            val highlighted = isHighlighted(i)
            candidatePaint.color = if (highlighted) hilitedCandidateTextColor else candidateTextColor
            with(graphicUtils) {
                canvas.drawText(word, wordX, wordY, candidatePaint, candidateFont)
            }
            if (openccModified) {
                CandidateRewriteBadge.drawBarDot(
                    canvas,
                    geom,
                    wordY + candidatePaint.ascent(),
                    candidatePadding,
                    dp(),
                    if (highlighted) hilitedCandidateTextColor else candidateTextColor,
                )
            }
            canvas.restore()

            // Draw separators (only between candidate words; keep idle toolbar clean)
            if (i + 1 < count && computedCandidates[i + 1] is ComputedCandidate.Word) {
                canvas.drawRect(
                    (geom.right - candidateSpacing).toFloat(),
                    geom.height() * 0.30f,
                    (geom.right + candidateSpacing).toFloat(),
                    geom.height() * 0.70f,
                    separatorPaint,
                )
            }
        }
        canvas.restore()

        // 2. 右側極淡漸變遮罩（僅當右側仍有未露出的候選時顯示，不遮擋展開按鈕）
        if (maxContentScrollX > 0 && contentScrollX < maxContentScrollX && clipRight > 0) {
            var bg = edgeFadeBgColor
            if (Color.alpha(bg) == 0 && background is ColorDrawable) {
                bg = (background as ColorDrawable).color
            }
            if (Color.alpha(bg) > 0) {
                val fadeW = min(clipRight / 3, (24f * dp()).roundToInt())
                val fadeLeft = clipRight - fadeW
                ensureEdgeFadeShader(fadeLeft, clipRight, bg)
                canvas.drawRect(fadeLeft.toFloat(), 0f, clipRight.toFloat(), h.toFloat(), edgeFadePaint)
            }
        }

        // 3. 繪製固定不動的右側展開按鈕 / 空閒工具欄圖標
        for (i in 0 until count) {
            val computedCandidate = computedCandidates[i]
            if (computedCandidate !is ComputedCandidate.Symbol) continue
            val geom = computedCandidate.geometry
            if (candidateUseCursor && i == highlightIndex && highlightDrawable != null) {
                highlightDrawable.bounds = geom
                highlightDrawable.draw(canvas)
            }
            val arrow = computedCandidate.arrow
            symbolPaint.color = if (isHighlighted(i)) hilitedCandidateTextColor else candidateTextColor
            when (arrow) {
                PAGE_EX_BUTTON, HIDE_KEYBOARD_BUTTON -> {
                    val up = arrow == PAGE_EX_BUTTON && panelOpen
                    drawChevron(canvas, geom, up)
                }
                MENU_BUTTON -> drawMenuIcon(canvas, geom)
                CLIPBOARD_BUTTON -> drawClipboardIcon(canvas, geom)
                EDIT_BUTTON -> drawEditIcon(canvas, geom)
                SCHEMA_BUTTON -> drawSchemaIcon(canvas, geom)
                LAYOUT_BUTTON -> drawLayoutIcon(canvas, geom)
                THEME_BUTTON -> drawPaletteIcon(canvas, geom)
                else -> {
                    val arrowW = with(graphicUtils) { symbolPaint.measureText(arrow, symbolFont) }
                    val arrowX = geom.centerX() - arrowW / 2f
                    val arrowY = geom.centerY() - (candidatePaint.ascent() + candidatePaint.descent()) / 2f
                    canvas.drawText(arrow, arrowX, arrowY, symbolPaint)
                }
            }
        }

        // 底部 1px 精致分割线，清晰区分候选栏与键盘区
        canvas.drawRect(0f, h - max(1f, 0.5f * dp()), width.toFloat(), h.toFloat(), separatorPaint)
    }

    /**
     * 圖標的點擊/繪製區域：只覆蓋「候選詞那一行」，
     * 這樣 comment_on_top 時候選上方有拼音注釋時，圖標仍與漢字對齊（而不是在整條中間）。
     */
    private fun symbolRect(left: Int, width: Int): Rect =
        // 觸摸區域整條高（48dp 級別），繪製時再對齊到候選詞那一行
        Rect(left, 0, left + width, measuredHeight)

    /** 圖標垂直中心 = 候選詞那一行的中心（comment_on_top 且真的有注釋時在拼音注釋下方）。 */
    private fun iconCenterY(rect: Rect): Float {
        val offset = if (showCommentRow && isCommentOnTop) commentHeight / 2f else 0f
        return rect.centerY() + offset
    }

    private fun addSymbol(button: String, left: Int) {
        computedCandidates.add(ComputedCandidate.Symbol(button, symbolRect(left, symbolBoxSize)))
    }

    private fun dp(): Float = resources.displayMetrics.density

    /** 統一繪製 SF Symbols 風格矢量圖標（光學尺寸 20dp，輕柔對比與候選條比例和諧）。 */
    private fun drawVectorIcon(canvas: Canvas, rect: Rect, icon: Drawable?) {
        if (icon == null) return
        val size = (20f * dp()).roundToInt()
        val cx = rect.centerX()
        val cy = iconCenterY(rect).roundToInt()
        val half = size / 2
        icon.setTint(symbolPaint.color)
        icon.setBounds(cx - half, cy - half, cx + half, cy + half)
        icon.draw(canvas)
    }

    private fun drawMenuIcon(canvas: Canvas, rect: Rect) = drawVectorIcon(canvas, rect, iconSliders)
    private fun drawClipboardIcon(canvas: Canvas, rect: Rect) = drawVectorIcon(canvas, rect, iconClipboard)
    private fun drawEditIcon(canvas: Canvas, rect: Rect) = drawVectorIcon(canvas, rect, iconEdit)
    private fun drawSchemaIcon(canvas: Canvas, rect: Rect) = drawVectorIcon(canvas, rect, iconSchema)
    private fun drawLayoutIcon(canvas: Canvas, rect: Rect) = drawVectorIcon(canvas, rect, iconKeyboard)
    private fun drawPaletteIcon(canvas: Canvas, rect: Rect) = drawVectorIcon(canvas, rect, iconContrast)
    private fun drawChevron(canvas: Canvas, rect: Rect, up: Boolean) =
        drawVectorIcon(canvas, rect, if (up) iconChevronUp else iconChevronDown)

    /**
     * 單行可橫向滾動候選欄：最多排布 48 條候選詞，右側固定展開按鈕（▼/▲）與右緣漸變遮罩；
     * 每次按鍵/刷新自動歸零滾動偏移。候選為空時切換為工具欄與「收起鍵盤」按鈕。
     */
    private fun updateCandidateWidth() {
        computedCandidates.clear()
        scroller.abortAnimation()
        contentScrollX = 0
        maxContentScrollX = 0
        viewportRight = 0
        updateCandidates()

        val cands = candidates
        // 有實際 comment 時才預留註釋高度。
        showCommentRow =
            shouldShowComment &&
                numCandidates > 0 &&
                cands != null &&
                startNum in cands.indices &&
                !cands[startNum].comment.isNullOrEmpty()

        var avail = if (expectWidth > 0) expectWidth else measuredWidth
        if (avail <= 0) avail = resources.displayMetrics.widthPixels

        // 圖標只在「沒有候選」時出現：菜單（左）／配色 / 收起鍵盤（右）。
        // Gboard 工具欄規格：24dp 圖標 + 48dp 觸摸盒 + 8dp 頁邊距，盒相鄰即 24dp 視覺間隔。
        val density = resources.displayMetrics.density
        val edge = (8f * density).roundToInt()

        if (numCandidates <= 0 || cands == null) {
            val composingInput = if (Hkrime.isComposing()) Hkrime.getInput() else null
            if (!composingInput.isNullOrEmpty()) {
                val schemaId = Hkrime.getSchemaId()
                val pipeline = InputPipeline.fromLoadedDirectSchema(schemaId)
                if (pipeline == InputPipeline.TABLE) {
                    // 碼表方案無匹配候選（如五筆空碼 / 五筆畫過長）：對齊搜狗等主流輸入法，
                    // preedit 保留映射後的編碼，候選條留空（右側保留收起鍵盤箭頭，不塞假候選）。
                    val rightMost = avail - edge - symbolBoxSize
                    addSymbol(HIDE_KEYBOARD_BUTTON, rightMost)
                    ensureBarHeight()
                    return
                }
                // 非碼表直出方案組字中但引擎無候選：候選條展示當前編碼供直接上屏，右側保持展開箭頭。
                val displayInput = TableDisplayXlit.apply(schemaId, composingInput)
                val arrowLeft = avail - edge - symbolBoxSize
                val x = edge / 2
                val maxWordWidth = max(0f, (arrowLeft - candidateSpacing - x).toFloat())
                val textWidth = min(
                    maxWordWidth,
                    with(graphicUtils) { candidatePaint.measureText(displayInput, candidateFont) } + candidatePadding * 2,
                )
                computedCandidates.add(
                    ComputedCandidate.Word(
                        displayInput,
                        "",
                        Rect(x, 0, (x + textWidth).toInt(), measuredHeight),
                        false,
                    ),
                )
                addSymbol(PAGE_EX_BUTTON, arrowLeft)
                ensureBarHeight()
                return
            }
            val rightMost = avail - edge - symbolBoxSize
            val themeLeft = rightMost - symbolBoxSize
            addSymbol(MENU_BUTTON, edge)
            addSymbol(SCHEMA_BUTTON, edge + symbolBoxSize)
            addSymbol(LAYOUT_BUTTON, edge + symbolBoxSize * 2)
            addSymbol(CLIPBOARD_BUTTON, edge + symbolBoxSize * 3)
            addSymbol(EDIT_BUTTON, edge + symbolBoxSize * 4)
            addSymbol(THEME_BUTTON, themeLeft)
            addSymbol(HIDE_KEYBOARD_BUTTON, rightMost)
            ensureBarHeight()
            return
        }

        // 有候選時只留右側展開箭頭的位置，其餘寬度全部作為可橫向滾動視口
        val arrowLeft = avail - edge - symbolBoxSize
        val limit = arrowLeft - candidateSpacing
        viewportRight = max(0, limit)
        val maxSingleWidth = max(2 * candidatePadding + 1, limit - edge)
        val barH = desiredBarHeight()
        var x = edge / 2
        val cap = min(numCandidates, MAX_CANDIDATE_COUNT)
        for (i in 0 until cap) {
            val n = i + startNum
            val entry = cands[n]
            val text = entry.text
            var comment: String? = null
            var candidateWidth =
                with(graphicUtils) { candidatePaint.measureText(text, candidateFont) } + 2 * candidatePadding
            if (shouldShowComment) {
                comment = entry.comment
                if (!comment.isNullOrEmpty()) {
                    val commentWidth = with(graphicUtils) { commentPaint.measureText(comment, commentFont) }
                    candidateWidth = if (isCommentOnTop) {
                        max(candidateWidth, commentWidth)
                    } else {
                        candidateWidth + commentWidth
                    }
                }
            }
            val itemW = min(maxSingleWidth, candidateWidth.roundToInt())
            computedCandidates.add(
                ComputedCandidate.Word(
                    text,
                    comment,
                    Rect(x, 0, x + itemW, barH),
                    entry.openccModified,
                ),
            )
            x += itemW + candidateSpacing
        }
        val contentRight = if (x > edge / 2) x - candidateSpacing + edge / 2 else 0
        maxContentScrollX = max(0, contentRight - viewportRight)

        // 只要還有候選就常駐右側固定展開箭頭（▼/▲）
        addSymbol(PAGE_EX_BUTTON, arrowLeft)

        ensureBarHeight()
    }

    /** 內容高度（是否預留註釋行）變了才請求重新測量；高度由 onMeasure 決定。 */
    private fun ensureBarHeight() {
        if (measuredHeight == desiredBarHeight()) return
        requestLayout()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        updateCandidateWidth()
    }

    /**
     * 候選條手勢：右側固定圖標只響應點擊；左側候選詞區域以 touchSlop 嚴格區分點擊與水平滾動，
     * 拖動時 1:1 跟手，抬手觸發單頁吸附翻頁（無論力度多大，每次固定翻 1 屏對齊完整詞邊界即停）。
     */
    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(me: MotionEvent): Boolean {
        val x = me.x.toInt()
        val y = me.y.toInt()

        when (me.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                if (!scroller.isFinished) {
                    scroller.abortAnimation()
                }
                touchDownX = me.x
                touchDownY = me.y
                lastTouchX = me.x
                dragStartScrollX = contentScrollX
                dragStartTimeMs = me.eventTime
                dragged = false
                scrolling = false
                val symIdx = getSymbolIndex(x, y)
                touchStartedOnSymbol = symIdx >= 0
                isPressed = true
                highlightIndex = if (touchStartedOnSymbol) symIdx else getWordIndex(x, y)
                invalidate()
            }
            MotionEvent.ACTION_MOVE -> {
                val curX = me.x
                val curY = me.y
                if (!scrolling && !dragged) {
                    val dx = abs(curX - touchDownX)
                    val dy = abs(curY - touchDownY)
                    if (!touchStartedOnSymbol && maxContentScrollX > 0 && dx > touchSlop && dx >= dy) {
                        scrolling = true
                        dragged = true
                        highlightIndex = -1
                        lastTouchX = curX
                    } else if (dx > touchSlop || dy > touchSlop) {
                        dragged = true
                        highlightIndex = -1
                    }
                }
                if (scrolling) {
                    val delta = (lastTouchX - curX).roundToInt()
                    lastTouchX = curX
                    val nextX = (contentScrollX + delta).coerceIn(0, maxContentScrollX)
                    if (nextX != contentScrollX) {
                        contentScrollX = nextX
                        invalidate()
                    }
                } else if (!dragged) {
                    highlightIndex = if (touchStartedOnSymbol) getSymbolIndex(x, y) else getWordIndex(x, y)
                    invalidate()
                } else {
                    invalidate()
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                isPressed = false
                if (me.actionMasked == MotionEvent.ACTION_UP) {
                    if (scrolling && maxContentScrollX > 0) {
                        val draggedDelta = contentScrollX - dragStartScrollX
                        val elapsedMs = max(1L, me.eventTime - dragStartTimeMs)
                        val avgSpeedPxPerSec = abs(draggedDelta) * 1000f / elapsedMs
                        val triggerDist = 28f * dp()
                        val triggerSpeed = 300f * dp()
                        if (draggedDelta != 0 &&
                            (abs(draggedDelta) >= triggerDist || avgSpeedPxPerSec >= triggerSpeed)
                        ) {
                            val targetX = computeNextPageScrollX(dragStartScrollX, draggedDelta > 0)
                            if (targetX != contentScrollX) {
                                scroller.startScroll(contentScrollX, 0, targetX - contentScrollX, 0, 160)
                                postInvalidateOnAnimation()
                            }
                        }
                    } else if (!dragged) {
                        onCandidateClick(highlightIndex)
                    }
                }
                highlightIndex = -1
                dragged = false
                scrolling = false
                touchStartedOnSymbol = false
                invalidate()
            }
        }
        return true
    }

    /** 命中右側固定圖標（不受水平滾動偏移影響）。 */
    private fun getSymbolIndex(x: Int, y: Int): Int {
        for (i in 0 until computedCandidates.size) {
            val c = computedCandidates[i]
            if (c is ComputedCandidate.Symbol && c.geometry.contains(x, y)) {
                return i
            }
        }
        return -1
    }

    /** 命中左側可滾動候選詞（疊加 contentScrollX 並在視口內校驗）。 */
    private fun getWordIndex(x: Int, y: Int): Int {
        if (viewportRight > 0 && x >= viewportRight) return -1
        val contentX = x + contentScrollX
        for (i in 0 until computedCandidates.size) {
            val c = computedCandidates[i]
            if (c is ComputedCandidate.Word && c.geometry.contains(contentX, y)) {
                return i
            }
        }
        return -1
    }

    private fun updateCandidates(): Int {
        if (useExternalCandidates) {
            candidates = externalCandidates
            startNum = 0
            highlightIndex = -1
            numCandidates = candidates?.size ?: 0
            return numCandidates
        }
        val rimeCandidates = Hkrime.getCandidates()
        if (rimeCandidates == null) {
            candidates = null
            numCandidates = 0
            return 0
        }
        val entries = Array(rimeCandidates.size) { i ->
            val candidate = rimeCandidates[i]
            BarEntry(
                candidate?.text.orEmpty(),
                candidate?.comment.orEmpty(),
                candidate?.opencc_modified == true,
            )
        }
        candidates = entries
        highlightIndex = Hkrime.getCandHighlightIndex() - startNum
        numCandidates = entries.size - startNum
        return numCandidates
    }

    companion object {
        private const val MAX_CANDIDATE_COUNT = 48
        const val PAGE_UP_BUTTON = "◀"
        const val PAGE_DOWN_BUTTON = "▶"
        const val PAGE_EX_BUTTON = "▼"

        /** 候選為空時的按鈕：點它收起輸入法鍵盤 */
        const val HIDE_KEYBOARD_BUTTON = "⌄"

        /** 候選為空時的剪切板按鈕：點它開/關原生剪切板面板 */
        const val CLIPBOARD_BUTTON = "📋"

        /** 候選為空時的編輯按鈕：點它開/關原生文字編輯面板 */
        const val EDIT_BUTTON = "✎"

        /** 候選為空時的快速切換方案按鈕：點它開/關原生輸入方案面板 */
        const val SCHEMA_BUTTON = "⧉"

        /** 候選為空時的快速切換布局按鈕：點它開/關原生鍵盤布局面板 */
        const val LAYOUT_BUTTON = "⌨"

        /** 左側菜單鍵（Gboard 式）：列出方案開關。 */
        const val MENU_BUTTON = "☰"

        /** 右側配色鍵（展開箭頭左邊）：打開配色對話框。 */
        const val THEME_BUTTON = "◑"

        private fun loadIcon(context: Context, @DrawableRes resId: Int): Drawable? =
            ContextCompat.getDrawable(context, resId)?.mutate()
    }
}
