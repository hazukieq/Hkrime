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

package com.hazukieq.hkrime.ime.text;

import android.annotation.SuppressLint;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Rect;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.PaintDrawable;
import android.text.TextPaint;
import android.text.TextUtils;
import android.util.AttributeSet;
import android.view.MotionEvent;
import android.view.ViewConfiguration;
import android.view.View;
import android.view.animation.DecelerateInterpolator;
import android.widget.OverScroller;
import androidx.annotation.DrawableRes;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.content.ContextCompat;
import androidx.core.graphics.ColorUtils;
import com.hazukieq.hkrime.R;
import com.hazukieq.hkrime.core.Rime;
import com.hazukieq.hkrime.data.AppPrefs;
import com.hazukieq.hkrime.data.Config;
import com.hazukieq.hkrime.ime.core.Trime;
import com.hazukieq.hkrime.util.GraphicUtils;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.List;

/** 顯示候選字詞 */
public class Candidate extends View {

  /**
   * 候選條的一項（12 鍵路徑由 App 的快照直接餵入，不再回讀 Rime.getCandidates()）。
   */
  public static class BarEntry {
    public final String text;
    public final String comment;
    public final boolean openccModified;

    public BarEntry(String text, String comment) {
      this(text, comment, false);
    }

    public BarEntry(String text, String comment, boolean openccModified) {
      this.text = text;
      this.comment = comment;
      this.openccModified = openccModified;
    }
  }

  /** 處理候選條選字事件 */
  public interface EventListener {
    void onCandidatePressed(int index);

    void onCandidateSymbolPressed(String arrow);

    void onCandidateLongClicked(int index);
  }

  private static final int MAX_CANDIDATE_COUNT = 48;
  public static final String PAGE_UP_BUTTON = "◀";
  public static final String PAGE_DOWN_BUTTON = "▶";
  public static final String PAGE_EX_BUTTON = "▼";
  /** 候選為空時的按鈕：點它收起輸入法鍵盤 */
  public static final String HIDE_KEYBOARD_BUTTON = "⌄";
  /** 候選為空時的剪切板按鈕：點它開/關原生剪切板面板 */
  public static final String CLIPBOARD_BUTTON = "📋";
  /** 候選為空時的編輯按鈕：點它開/關原生文字編輯面板 */
  public static final String EDIT_BUTTON = "✎";
  /** 候選為空時的快速切換方案按鈕：點它開/關原生輸入方案面板 */
  public static final String SCHEMA_BUTTON = "⧉";
  /** 候選為空時的快速切換布局按鈕：點它開/關原生鍵盤布局面板 */
  public static final String LAYOUT_BUTTON = "⌨";

  /** 左側菜單鍵（Gboard 式）：列出方案開關。 */
  public static final String MENU_BUTTON = "☰";

  /** 右側配色鍵（展開箭頭左邊）：打開配色對話框。 */
  public static final String THEME_BUTTON = "◑";
  private int expectWidth = 0;

  private WeakReference<EventListener> listener = new WeakReference<>(null);
  private final GraphicUtils graphicUtils;
  private int highlightIndex = -1;
  private final int touchSlop =
      ViewConfiguration.get(getContext()).getScaledTouchSlop();
  private final OverScroller scroller =
      new OverScroller(getContext(), new DecelerateInterpolator(1.6f));
  private float touchDownX, touchDownY, lastTouchX;
  private int dragStartScrollX = 0;
  private long dragStartTimeMs = 0L;
  private boolean dragged = false;
  private boolean scrolling = false;
  private boolean touchStartedOnSymbol = false;
  /** 候選詞區域水平滾動偏移與上限（不影響右側固定按鈕）。 */
  private int contentScrollX = 0;
  private int maxContentScrollX = 0;
  /** 候選詞可見視口右邊界（右側展開按鈕之前）。 */
  private int viewportRight = 0;
  private final Paint edgeFadePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
  private int edgeFadeBgColor = Color.TRANSPARENT;
  private int cachedFadeLeft = -1;
  private int cachedFadeRight = -1;
  private int cachedFadeColor = 0;
  /** 展開面板是否處於打開狀態（影響 ▼ 的繪製方向）。 */
  private boolean panelOpen = false;
  private int symbolBoxSize;
  private BarEntry[] candidates;
  /** 非 null 時候選條只讀這份外部快照（12 鍵路徑），不再回讀 Rime。 */
  private BarEntry[] externalCandidates;
  private boolean useExternalCandidates = false;
  private final ArrayList<ComputedCandidate> computedCandidates =
      new ArrayList<>(MAX_CANDIDATE_COUNT);
  private int numCandidates;
  private int startNum = 0;

  private PaintDrawable candidateHighlight;
  private final Paint separatorPaint;
  private final Paint candidatePaint;
  private final TextPaint ellipsizePaint = new TextPaint();
  private final Paint symbolPaint;
  private final Paint commentPaint;
  private final Paint openccDotPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
  private Typeface candidateFont, symbolFont, commentFont;
  private int candidateTextColor, hilitedCandidateTextColor;
  private int commentTextColor, hilitedCommentTextColor;
  private int candidateViewHeight, commentHeight, candidateSpacing, candidatePadding;
  private boolean shouldShowComment = true, isCommentOnTop, candidateUseCursor;
  /**
   * 只在當前候選確實含 comment 時預留註釋行，避免空註釋增加候選條高度。
   */
  private boolean showCommentRow = false;
  @Nullable private Drawable iconSliders;
  @Nullable private Drawable iconClipboard;
  @Nullable private Drawable iconEdit;
  @Nullable private Drawable iconSchema;
  @Nullable private Drawable iconKeyboard;
  @Nullable private Drawable iconContrast;
  @Nullable private Drawable iconChevronDown;
  @Nullable private Drawable iconChevronUp;

  @Nullable
  private static Drawable loadIcon(Context context, @DrawableRes int resId) {
    Drawable d = ContextCompat.getDrawable(context, resId);
    return d != null ? d.mutate() : null;
  }

  public void reset(Context context) {
    Config config = Config.get(context);
    iconSliders = loadIcon(context, R.drawable.ic_sf_sliders);
    iconClipboard = loadIcon(context, R.drawable.ic_sf_clipboard);
    iconEdit = loadIcon(context, R.drawable.ic_sf_edit);
    iconSchema = loadIcon(context, R.drawable.ic_sf_schema);
    iconKeyboard = loadIcon(context, R.drawable.ic_sf_keyboard);
    iconContrast = loadIcon(context, R.drawable.ic_sf_contrast);
    iconChevronDown = loadIcon(context, R.drawable.ic_sf_chevron_down);
    iconChevronUp = loadIcon(context, R.drawable.ic_sf_chevron_up);
    candidateHighlight = new PaintDrawable(config.getColor("hilited_candidate_back_color"));
    candidateHighlight.setCornerRadius(8f * dp());
    int sepColor = config.getColor("candidate_separator_color");
    separatorPaint.setColor(
        Color.argb(Math.min(110, Color.alpha(sepColor)), Color.red(sepColor), Color.green(sepColor), Color.blue(sepColor)));
    candidateSpacing = config.getPixel("candidate_spacing");
    candidatePadding = config.getPixel("candidate_padding");

    candidateTextColor = config.getColor("candidate_text_color");
    commentTextColor = config.getColor("comment_text_color");
    hilitedCandidateTextColor = config.getColor("hilited_candidate_text_color");
    hilitedCommentTextColor = config.getColor("hilited_comment_text_color");
    edgeFadeBgColor = resolveBarBackgroundColor(config);
    cachedFadeLeft = -1;

    int candidate_text_size = config.getPixel("candidate_text_size");
    int comment_text_size = config.getPixel("comment_text_size");
    candidateViewHeight = config.getPixel("candidate_view_height");
    commentHeight = config.getPixel("comment_height");

    candidateFont = config.getFont("candidate_font");
    commentFont = config.getFont("comment_font");
    symbolFont = config.getFont("symbol_font");
    symbolBoxSize = Math.round(44 * getResources().getDisplayMetrics().density);

    candidatePaint.setTextSize(candidate_text_size);
    candidatePaint.setTypeface(candidateFont);
    ellipsizePaint.set(candidatePaint);
    ellipsizePaint.setTypeface(candidateFont);
    symbolPaint.setTextSize(candidate_text_size);
    symbolPaint.setTypeface(symbolFont);
    commentPaint.setTextSize(comment_text_size);
    commentPaint.setTypeface(commentFont);

    isCommentOnTop = config.getBoolean("comment_on_top");
    candidateUseCursor = config.getBoolean("candidate_use_cursor");
    // 主題可能改了 candidate_view_height / comment_height：讓 onMeasure 重新算高度。
    requestLayout();
    invalidate();
  }

  public void setShowComment(boolean value) {
    shouldShowComment = value;
  }

  public Candidate(Context context, AttributeSet attrs) {
    super(context, attrs);
    candidatePaint = new Paint();
    candidatePaint.setAntiAlias(true);
    candidatePaint.setStrokeWidth(0);
    symbolPaint = new Paint();
    symbolPaint.setAntiAlias(true);
    symbolPaint.setStrokeWidth(0);
    commentPaint = new Paint();
    commentPaint.setAntiAlias(true);
    commentPaint.setStrokeWidth(0);

    separatorPaint = new Paint();
    separatorPaint.setColor(Color.BLACK);
    openccDotPaint.setStyle(Paint.Style.FILL);

    graphicUtils = new GraphicUtils(context);

    // reset(context);

    setWillNotDraw(false);
  }

  public void setCandidateListener(@Nullable EventListener listener) {
    this.listener = new WeakReference<>(listener);
  }

  /**
   * 12 鍵路徑：候選條只讀 App 快照（與展開面板同源），不調 Rime.getCandidates()。
   *
   * <p>空列表時會顯示右側「⌄」收起鍵盤按鈕，行為與舊的空候選一致。
   */
  public void setCandidates(@Nullable List<BarEntry> entries) {
    if (entries == null || entries.isEmpty()) {
      externalCandidates = new BarEntry[0];
    } else {
      externalCandidates = entries.toArray(new BarEntry[0]);
    }
    useExternalCandidates = true;
    setText(0);
  }

  /** 離開 12 鍵路徑：恢復「候選條自己回讀 Rime.getCandidates()」的舊行為。 */
  public void clearExternalCandidates() {
    useExternalCandidates = false;
    externalCandidates = null;
    setText(0);
  }

  /** 展開面板開/關：讓右側箭頭在 ▼ / ▲ 之間切換（尺寸不變）。 */
  public void setPanelOpen(boolean open) {
    if (panelOpen == open) return;
    panelOpen = open;
    invalidate();
  }

  /**
   * 刷新候選列表
   *
   * @param start 候選的起始編號
   */
  public void setText(int start) {
    startNum = start;
    removeHighlight();
    updateCandidateWidth();
    // 候選為空時也要重繪，否則「收起鍵盤」按鈕不會出現（舊狀態會殘留在 Canvas 上）
    invalidate();
  }

  public void setExpectWidth(int expectWidth) {
    if (this.expectWidth == expectWidth) return;
    this.expectWidth = expectWidth;
    requestLayout();
  }

  /** 候選條高度：只有「真的有註釋且註釋在上方」時才多留一行。 */
  private int desiredBarHeight() {
    return (showCommentRow && isCommentOnTop)
        ? candidateViewHeight + commentHeight
        : candidateViewHeight;
  }

  /**
   * 官方對自定義 View 的契約：寬高必須在 onMeasure() 內自行算出並呼叫 setMeasuredDimension()，
   * 而不是由外部反覆改寫 LayoutParams —— 後者每次都會觸發父容器 requestLayout，連帶整棵
   * 視圖樹重新測量。這裡寬度尊重父容器給的 MeasureSpec，高度由內容（是否顯示註釋行）決定。
   */
  @Override
  protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
    final int specSize = MeasureSpec.getSize(widthMeasureSpec);
    final int available =
        MeasureSpec.getMode(widthMeasureSpec) == MeasureSpec.UNSPECIFIED
            ? (expectWidth > 0 ? expectWidth : getResources().getDisplayMetrics().widthPixels)
            : specSize;
    final int desiredWidth = expectWidth > 0 ? Math.min(expectWidth, available) : available;
    final int width = resolveSize(desiredWidth, widthMeasureSpec);
    final int height =
        resolveSize(
            Math.max(desiredBarHeight(), getSuggestedMinimumHeight()), heightMeasureSpec);
    setMeasuredDimension(width, height);
  }

  /**
   * 選取候選項
   *
   * @param index 候選項序號（從0開始），{@code -1}表示選擇當前高亮候選項
   * @return 是否成功選字
   */
  private void onCandidateClick(int index, boolean isLongClick) {
    ComputedCandidate candidate = null;
    if (index >= 0 && index < computedCandidates.size()) {
      candidate = computedCandidates.get(index);
      if (candidate != null) {
        if (candidate instanceof ComputedCandidate.Word) {
          if (listener.get() != null) {
            listener.get().onCandidatePressed(index + startNum);
          }
        }
        if (candidate instanceof ComputedCandidate.Symbol) {
          String arrow = ((ComputedCandidate.Symbol) candidate).getArrow();
          if (listener.get() != null) {
            listener.get().onCandidateSymbolPressed(arrow);
          }
        }
      }
    }
  }

  private void removeHighlight() {
    // 每次刷新都 requestLayout 會讓候選條整條重新 measure/layout；沒有高亮時沒必要。
    if (highlightIndex == -1) return;
    highlightIndex = -1;
    invalidate();
    requestLayout();
  }

  private boolean isHighlighted(int i) {
    return candidateUseCursor && i == highlightIndex;
  }

  private int resolveBarBackgroundColor(Config config) {
    Drawable bg = getBackground();
    if (bg instanceof ColorDrawable) {
      int c = ((ColorDrawable) bg).getColor();
      if (Color.alpha(c) > 0) return c;
    }
    int c = config.getColor("back_color");
    if (Color.alpha(c) > 0) return c;
    return config.getColor("keyboard_back_color");
  }

  private void ensureEdgeFadeShader(int fadeLeft, int fadeRight, int bgColor) {
    if (cachedFadeLeft == fadeLeft && cachedFadeRight == fadeRight && cachedFadeColor == bgColor) {
      return;
    }
    cachedFadeLeft = fadeLeft;
    cachedFadeRight = fadeRight;
    cachedFadeColor = bgColor;
    int transparent = Color.argb(0, Color.red(bgColor), Color.green(bgColor), Color.blue(bgColor));
    int opaque = Color.argb(255, Color.red(bgColor), Color.green(bgColor), Color.blue(bgColor));
    edgeFadePaint.setShader(
        new LinearGradient(fadeLeft, 0f, fadeRight, 0f, transparent, opaque, Shader.TileMode.CLAMP));
  }

  @Override
  public void computeScroll() {
    if (scroller.computeScrollOffset()) {
      int nextX = Math.max(0, Math.min(maxContentScrollX, scroller.getCurrX()));
      if (nextX != contentScrollX) {
        contentScrollX = nextX;
        invalidate();
      }
      if (!scroller.isFinished()) {
        postInvalidateOnAnimation();
      }
    }
  }

  /** 單次翻頁目標計算：無論滑動力度多大，每次只翻 1 屏並對齊到完整候選詞左邊界。 */
  private int computeNextPageScrollX(int startScrollX, boolean forward) {
    final int pageW = viewportRight > 0 ? viewportRight : getWidth();
    if (pageW <= 0 || maxContentScrollX <= 0) return contentScrollX;
    final int leftInset = Math.round(4f * dp());
    if (forward) {
      final int rightEdge = startScrollX + pageW;
      int aligned = -1;
      for (int i = 0; i < computedCandidates.size(); i++) {
        ComputedCandidate c = computedCandidates.get(i);
        if (!(c instanceof ComputedCandidate.Word)) continue;
        Rect r = c.getGeometry();
        if (r.right > rightEdge) {
          aligned = Math.max(0, r.left - leftInset);
          break;
        }
      }
      int target = aligned > startScrollX ? aligned : startScrollX + Math.round(pageW * 0.85f);
      return Math.max(0, Math.min(maxContentScrollX, target));
    } else {
      final int rawTarget = Math.max(0, startScrollX - pageW);
      if (rawTarget == 0) return 0;
      int aligned = rawTarget;
      for (int i = 0; i < computedCandidates.size(); i++) {
        ComputedCandidate c = computedCandidates.get(i);
        if (!(c instanceof ComputedCandidate.Word)) continue;
        Rect r = c.getGeometry();
        if (r.right > rawTarget) {
          aligned = Math.max(0, r.left - leftInset);
          break;
        }
      }
      if (aligned >= startScrollX) {
        aligned = Math.max(0, startScrollX - Math.round(pageW * 0.85f));
      }
      return Math.max(0, Math.min(maxContentScrollX, aligned));
    }
  }

  @Override
  protected void onDraw(Canvas canvas) {
    if (canvas == null) return;
    // 先画背景：候選為空時也要擦掉舊像素，並畫出「收起鍵盤」按鈕
    super.onDraw(canvas);
    if (computedCandidates.isEmpty()) return;

    final int h = getHeight();
    final int clipRight = viewportRight > 0 ? viewportRight : getWidth();

    // 1. 裁剪並平移繪製可見區間內的候選詞（O(可見項)，零額外繪製開銷）
    canvas.save();
    canvas.clipRect(0, 0, clipRight, h);
    canvas.translate(-contentScrollX, 0);
    final int visibleLeft = contentScrollX;
    final int visibleRight = contentScrollX + clipRight;
    final int count = computedCandidates.size();
    for (int i = 0; i < count; i++) {
      ComputedCandidate computedCandidate = computedCandidates.get(i);
      if (!(computedCandidate instanceof ComputedCandidate.Word)) continue;
      final Rect geom = computedCandidate.getGeometry();
      if (geom.right <= visibleLeft) continue;
      if (geom.left >= visibleRight) break;

      if (candidateUseCursor && i == highlightIndex) {
        candidateHighlight.setBounds(geom);
        candidateHighlight.draw(canvas);
      }
      canvas.save();
      canvas.clipRect(geom);
      float wordX = geom.centerX();
      float wordY =
          geom.centerY() - (candidatePaint.ascent() + candidatePaint.descent()) / 2;
      // 有 comment 時整排候選共同預留註釋高度，保持文字基線一致。
      if (showCommentRow) {
        wordY += isCommentOnTop ? commentHeight / 2.0f : -commentHeight / 2.0f;
      }
      // 候選區：只有第一個候選標拼音（其餘候選共用同一讀音，重複標註很難看）
      if (showCommentRow && i == 0) {
        String comment = ((ComputedCandidate.Word) computedCandidate).getComment();
        if (comment != null && !comment.isEmpty()) {
          float commentX = geom.centerX();
          float commentY =
              commentHeight / 2.0f - (commentPaint.ascent() + commentPaint.descent()) / 2;
          if (!isCommentOnTop) {
            commentY += geom.bottom - commentHeight;
          }
          commentPaint.setColor(isHighlighted(i) ? hilitedCommentTextColor : commentTextColor);
          graphicUtils.drawText(canvas, comment, commentX, commentY, commentPaint, commentFont);
        }
      }
      String word = ((ComputedCandidate.Word) computedCandidate).getWord();
      final boolean openccModified = ((ComputedCandidate.Word) computedCandidate).getOpenccModified();
      final float maxWordW = Math.max(1f, geom.width() - 2f * candidatePadding);
      if (graphicUtils.measureText(candidatePaint, word, candidateFont) > maxWordW) {
        word =
            TextUtils.ellipsize(word, ellipsizePaint, maxWordW, TextUtils.TruncateAt.END)
                .toString();
      }
      final boolean highlighted = isHighlighted(i);
      candidatePaint.setColor(highlighted ? hilitedCandidateTextColor : candidateTextColor);
      graphicUtils.drawText(canvas, word, wordX, wordY, candidatePaint, candidateFont);
      if (openccModified) {
        drawOpenccMarker(canvas, geom, wordY, highlighted);
      }
      canvas.restore();

      // Draw separators (only between candidate words; keep idle toolbar clean)
      if (i + 1 < count && computedCandidates.get(i + 1) instanceof ComputedCandidate.Word) {
        canvas.drawRect(
            geom.right - candidateSpacing,
            geom.height() * 0.30f,
            geom.right + candidateSpacing,
            geom.height() * 0.70f,
            separatorPaint);
      }
    }
    canvas.restore();

    // 2. 右側極淡漸變遮罩（僅當右側仍有未露出的候選時顯示，不遮擋展開按鈕）
    if (maxContentScrollX > 0 && contentScrollX < maxContentScrollX && clipRight > 0) {
      int bg = edgeFadeBgColor;
      if (Color.alpha(bg) == 0 && getBackground() instanceof ColorDrawable) {
        bg = ((ColorDrawable) getBackground()).getColor();
      }
      if (Color.alpha(bg) > 0) {
        int fadeW = Math.min(clipRight / 3, Math.round(24f * dp()));
        int fadeLeft = clipRight - fadeW;
        ensureEdgeFadeShader(fadeLeft, clipRight, bg);
        canvas.drawRect(fadeLeft, 0f, clipRight, h, edgeFadePaint);
      }
    }

    // 3. 繪製固定不動的右側展開按鈕 / 空閒工具欄圖標
    for (int i = 0; i < count; i++) {
      ComputedCandidate computedCandidate = computedCandidates.get(i);
      if (!(computedCandidate instanceof ComputedCandidate.Symbol)) continue;
      if (candidateUseCursor && i == highlightIndex) {
        candidateHighlight.setBounds(computedCandidate.getGeometry());
        candidateHighlight.draw(canvas);
      }
      String arrow = ((ComputedCandidate.Symbol) computedCandidate).getArrow();
      symbolPaint.setColor(isHighlighted(i) ? hilitedCandidateTextColor : candidateTextColor);
      if (PAGE_EX_BUTTON.equals(arrow) || HIDE_KEYBOARD_BUTTON.equals(arrow)) {
        boolean up = PAGE_EX_BUTTON.equals(arrow) && panelOpen;
        drawChevron(canvas, computedCandidate.getGeometry(), up);
      } else if (MENU_BUTTON.equals(arrow)) {
        drawMenuIcon(canvas, computedCandidate.getGeometry());
      } else if (CLIPBOARD_BUTTON.equals(arrow)) {
        drawClipboardIcon(canvas, computedCandidate.getGeometry());
      } else if (EDIT_BUTTON.equals(arrow)) {
        drawEditIcon(canvas, computedCandidate.getGeometry());
      } else if (SCHEMA_BUTTON.equals(arrow)) {
        drawSchemaIcon(canvas, computedCandidate.getGeometry());
      } else if (LAYOUT_BUTTON.equals(arrow)) {
        drawLayoutIcon(canvas, computedCandidate.getGeometry());
      } else if (THEME_BUTTON.equals(arrow)) {
        drawPaletteIcon(canvas, computedCandidate.getGeometry());
      } else {
        float arrowX =
            computedCandidate.getGeometry().centerX()
                - graphicUtils.measureText(symbolPaint, arrow, symbolFont) / 2;
        float arrowY =
            computedCandidate.getGeometry().centerY()
                - (candidatePaint.ascent() + candidatePaint.descent()) / 2;
        canvas.drawText(arrow, arrowX, arrowY, symbolPaint);
      }
    }

    // 底部 1px 精致分割线，清晰区分候选栏与键盘区
    canvas.drawRect(0f, h - Math.max(1f, 0.5f * dp()), getWidth(), h, separatorPaint);
  }

  /** OpenCC 改寫候選的輕標記：固定候選欄僅保留右上角微角標圓點（無橫向佔位）。 */
  private void drawOpenccMarker(Canvas canvas, Rect geom, float wordY, boolean highlighted) {
    final float d = dp();
    final int refInk = highlighted ? hilitedCandidateTextColor : candidateTextColor;
    final int markColor =
        ColorUtils.calculateLuminance(refInk) > 0.5 ? 0xFFFBBF24 : 0xFFD97706;
    openccDotPaint.setColor(ColorUtils.setAlphaComponent(markColor, 235));

    final float dotR = 2.3f * d;
    final float dotX = geom.right - Math.max(5.5f * d, candidatePadding * 0.6f);
    final float dotY =
        Math.max(geom.top + 5.5f * d, wordY + candidatePaint.ascent() + 2.0f * d);
    canvas.drawCircle(dotX, dotY, dotR, openccDotPaint);
  }

  /**
   * 圖標的點擊/繪製區域：只覆蓋「候選詞那一行」，
   * 這樣 comment_on_top 時候選上方有拼音注釋時，圖標仍與漢字對齊（而不是在整條中間）。
   */
  private Rect symbolRect(int left, int width) {
    // 觸摸區域整條高（48dp 級別），繪製時再對齊到候選詞那一行
    return new Rect(left, 0, left + width, getMeasuredHeight());
  }

  /** 圖標垂直中心 = 候選詞那一行的中心（comment_on_top 且真的有注釋時在拼音注釋下方）。 */
  private float iconCenterY(Rect rect) {
    final float offset = (showCommentRow && isCommentOnTop) ? commentHeight / 2f : 0f;
    return rect.centerY() + offset;
  }

  private void addMenuSymbol(int left) {
    computedCandidates.add(
        new ComputedCandidate.Symbol(MENU_BUTTON, symbolRect(left, symbolBoxSize)));
  }

  private void addClipboardSymbol(int left) {
    computedCandidates.add(
        new ComputedCandidate.Symbol(CLIPBOARD_BUTTON, symbolRect(left, symbolBoxSize)));
  }

  private void addEditSymbol(int left) {
    computedCandidates.add(
        new ComputedCandidate.Symbol(EDIT_BUTTON, symbolRect(left, symbolBoxSize)));
  }

  private void addSchemaSymbol(int left) {
    computedCandidates.add(
        new ComputedCandidate.Symbol(SCHEMA_BUTTON, symbolRect(left, symbolBoxSize)));
  }

  private void addLayoutSymbol(int left) {
    computedCandidates.add(
        new ComputedCandidate.Symbol(LAYOUT_BUTTON, symbolRect(left, symbolBoxSize)));
  }

  private void addThemeSymbol(int left) {
    computedCandidates.add(
        new ComputedCandidate.Symbol(THEME_BUTTON, symbolRect(left, symbolBoxSize)));
  }

  /** 圖標統一：線寬 2dp、圓頭、光學尺寸 ~16dp，顏色跟候選文字一致。 */

  private float dp() {
    return getResources().getDisplayMetrics().density;
  }

  /** 統一繪製 SF Symbols 風格矢量圖標（光學尺寸 20dp，輕柔對比與候選條比例和諧）。 */
  private void drawVectorIcon(Canvas canvas, Rect rect, @Nullable Drawable icon) {
    if (icon == null) return;
    final int size = Math.round(20f * dp());
    final int cx = rect.centerX();
    final int cy = Math.round(iconCenterY(rect));
    final int half = size / 2;
    icon.setTint(symbolPaint.getColor());
    icon.setBounds(cx - half, cy - half, cx + half, cy + half);
    icon.draw(canvas);
  }

  /** 菜單：SF sliders 圖標。 */
  private void drawMenuIcon(Canvas canvas, Rect rect) {
    drawVectorIcon(canvas, rect, iconSliders);
  }

  /** 剪切板：SF clipboard 圖標。 */
  private void drawClipboardIcon(Canvas canvas, Rect rect) {
    drawVectorIcon(canvas, rect, iconClipboard);
  }

  /** 編輯：SF square.and.pencil 圖標。 */
  private void drawEditIcon(Canvas canvas, Rect rect) {
    drawVectorIcon(canvas, rect, iconEdit);
  }

  /** 輸入方案：SF square.stack 圖標。 */
  private void drawSchemaIcon(Canvas canvas, Rect rect) {
    drawVectorIcon(canvas, rect, iconSchema);
  }

  /** 鍵盤布局：SF keyboard 圖標。 */
  private void drawLayoutIcon(Canvas canvas, Rect rect) {
    drawVectorIcon(canvas, rect, iconKeyboard);
  }

  /** 配色：SF contrast 半填充圓圖標。 */
  private void drawPaletteIcon(Canvas canvas, Rect rect) {
    drawVectorIcon(canvas, rect, iconContrast);
  }

  /** 展開/收起/收起鍵盤共用 SF chevron 折線圖標。 */
  private void drawChevron(Canvas canvas, Rect rect, boolean up) {
    drawVectorIcon(canvas, rect, up ? iconChevronUp : iconChevronDown);
  }

  /**
   * 單行可橫向滾動候選欄：最多排布 48 條候選詞，右側固定展開按鈕（▼/▲）與右緣漸變遮罩；
   * 每次按鍵/刷新自動歸零滾動偏移。候選為空時切換為工具欄與「收起鍵盤」按鈕。
   */
  private void updateCandidateWidth() {
    computedCandidates.clear();
    scroller.abortAnimation();
    contentScrollX = 0;
    maxContentScrollX = 0;
    viewportRight = 0;
    updateCandidates();

    // 有實際 comment 時才預留註釋高度。
    showCommentRow =
        shouldShowComment
            && numCandidates > 0
            && candidates != null
            && !TextUtils.isEmpty(candidates[startNum].comment);

    int avail = expectWidth > 0 ? expectWidth : getMeasuredWidth();
    if (avail <= 0) avail = getResources().getDisplayMetrics().widthPixels;

    // 圖標只在「沒有候選」時出現：菜單（左）／配色 / 收起鍵盤（右）。
    // Gboard 工具欄規格：24dp 圖標 + 48dp 觸摸盒 + 8dp 頁邊距，盒相鄰即 24dp 視覺間隔。
    final float density = getResources().getDisplayMetrics().density;
    final int edge = Math.round(8 * density);

    if (numCandidates <= 0 || candidates == null) {
      final String composingInput = Rime.isComposing() ? Rime.RimeGetInput() : null;
      if (composingInput != null && !composingInput.isEmpty()) {
        final String schemaId = Rime.getSchemaId();
        final com.hazukieq.hkrime.core.panel.InputPipeline pipeline =
            com.hazukieq.hkrime.core.panel.InputPipeline.fromLoadedDirectSchema(schemaId);
        if (pipeline == com.hazukieq.hkrime.core.panel.InputPipeline.TABLE) {
          // 碼表方案無匹配候選（如五筆空碼 / 五筆畫過長）：對齊搜狗等主流輸入法，
          // preedit 保留映射後的編碼，候選條留空（右側保留收起鍵盤箭頭，不塞假候選）。
          final int rightMost = avail - edge - symbolBoxSize;
          computedCandidates.add(
              new ComputedCandidate.Symbol(
                  HIDE_KEYBOARD_BUTTON, symbolRect(rightMost, symbolBoxSize)));
          ensureBarHeight();
          return;
        }
        // 非碼表直出方案組字中但引擎無候選：候選條展示當前編碼供直接上屏，右側保持展開箭頭。
        final String displayInput =
            com.hazukieq.hkrime.core.panel.TableDisplayXlit.apply(schemaId, composingInput);
        final int arrowLeft = avail - edge - symbolBoxSize;
        final int x = edge / 2;
        final float maxWordWidth = Math.max(0f, arrowLeft - candidateSpacing - x);
        final float textWidth =
            Math.min(
                maxWordWidth,
                graphicUtils.measureText(candidatePaint, displayInput, candidateFont)
                    + candidatePadding * 2);
        computedCandidates.add(
            new ComputedCandidate.Word(
                displayInput,
                "",
                new Rect(x, 0, (int) (x + textWidth), getMeasuredHeight()),
                false));
        computedCandidates.add(
            new ComputedCandidate.Symbol(PAGE_EX_BUTTON, symbolRect(arrowLeft, symbolBoxSize)));
        ensureBarHeight();
        return;
      }
      final int rightMost = avail - edge - symbolBoxSize;
      final int themeLeft = rightMost - symbolBoxSize;
      addMenuSymbol(edge);
      addSchemaSymbol(edge + symbolBoxSize);
      addLayoutSymbol(edge + symbolBoxSize * 2);
      addClipboardSymbol(edge + symbolBoxSize * 3);
      addEditSymbol(edge + symbolBoxSize * 4);
      addThemeSymbol(themeLeft);
      computedCandidates.add(
          new ComputedCandidate.Symbol(HIDE_KEYBOARD_BUTTON, symbolRect(rightMost, symbolBoxSize)));
      ensureBarHeight();
      return;
    }

    // 有候選時只留右側展開箭頭的位置，其餘寬度全部作為可橫向滾動視口
    final int arrowLeft = avail - edge - symbolBoxSize;
    final int limit = arrowLeft - candidateSpacing;
    viewportRight = Math.max(0, limit);
    final int maxSingleWidth = Math.max(2 * candidatePadding + 1, limit - edge);
    final int barH = desiredBarHeight();
    int x = edge / 2;
    final int cap = Math.min(numCandidates, MAX_CANDIDATE_COUNT);
    for (int i = 0; i < cap; i++) {
      int n = i + startNum;
      String text = candidates[n].text;
      String comment = null;
      float candidateWidth =
          graphicUtils.measureText(candidatePaint, text, candidateFont) + 2 * candidatePadding;
      if (shouldShowComment) {
        comment = candidates[n].comment;
        if (!TextUtils.isEmpty(comment)) {
          float commentWidth = graphicUtils.measureText(commentPaint, comment, commentFont);
          candidateWidth =
              isCommentOnTop
                  ? Math.max(candidateWidth, commentWidth)
                  : candidateWidth + commentWidth;
        }
      }
      final boolean openccModified = candidates[n].openccModified;
      int itemW = Math.min(maxSingleWidth, Math.round(candidateWidth));
      computedCandidates.add(
          new ComputedCandidate.Word(
              text, comment, new Rect(x, 0, x + itemW, barH), openccModified));
      x += itemW + candidateSpacing;
    }
    final int contentRight = x > edge / 2 ? x - candidateSpacing + edge / 2 : 0;
    maxContentScrollX = Math.max(0, contentRight - viewportRight);

    // 只要還有候選就常駐右側固定展開箭頭（▼/▲）
    computedCandidates.add(
        new ComputedCandidate.Symbol(PAGE_EX_BUTTON, symbolRect(arrowLeft, symbolBoxSize)));

    ensureBarHeight();
  }

  /** 內容高度（是否預留註釋行）變了才請求重新測量；高度由 onMeasure 決定。 */
  private void ensureBarHeight() {
    if (getMeasuredHeight() == desiredBarHeight()) return;
    requestLayout();
  }

  @Override
  protected void onSizeChanged(int w, int h, int oldw, int oldh) {
    super.onSizeChanged(w, h, oldw, oldh);
    updateCandidateWidth();
  }

  /**
   * 候選條手勢：右側固定圖標只響應點擊；左側候選詞區域以 touchSlop 嚴格區分點擊與水平滾動，
   * 拖動時 1:1 跟手，抬手觸發單頁吸附翻頁（無論力度多大，每次固定翻 1 屏對齊完整詞邊界即停）。
   */
  @SuppressLint("ClickableViewAccessibility")
  @Override
  public boolean onTouchEvent(@NonNull MotionEvent me) {
    int x = (int) me.getX();
    int y = (int) me.getY();

    switch (me.getActionMasked()) {
      case MotionEvent.ACTION_DOWN:
        if (!scroller.isFinished()) {
          scroller.abortAnimation();
        }
        touchDownX = me.getX();
        touchDownY = me.getY();
        lastTouchX = me.getX();
        dragStartScrollX = contentScrollX;
        dragStartTimeMs = me.getEventTime();
        dragged = false;
        scrolling = false;
        int symIdx = getSymbolIndex(x, y);
        touchStartedOnSymbol = symIdx >= 0;
        setPressed(true);
        highlightIndex = touchStartedOnSymbol ? symIdx : getWordIndex(x, y);
        invalidate();
        break;
      case MotionEvent.ACTION_MOVE:
        float curX = me.getX();
        float curY = me.getY();
        if (!scrolling && !dragged) {
          float dx = Math.abs(curX - touchDownX);
          float dy = Math.abs(curY - touchDownY);
          if (!touchStartedOnSymbol && maxContentScrollX > 0 && dx > touchSlop && dx >= dy) {
            scrolling = true;
            dragged = true;
            highlightIndex = -1;
            lastTouchX = curX;
          } else if (dx > touchSlop || dy > touchSlop) {
            dragged = true;
            highlightIndex = -1;
          }
        }
        if (scrolling) {
          int delta = Math.round(lastTouchX - curX);
          lastTouchX = curX;
          int nextX = Math.max(0, Math.min(maxContentScrollX, contentScrollX + delta));
          if (nextX != contentScrollX) {
            contentScrollX = nextX;
            invalidate();
          }
        } else if (!dragged) {
          highlightIndex = touchStartedOnSymbol ? getSymbolIndex(x, y) : getWordIndex(x, y);
          invalidate();
        } else {
          invalidate();
        }
        break;
      case MotionEvent.ACTION_UP:
      case MotionEvent.ACTION_CANCEL:
        setPressed(false);
        if (me.getActionMasked() == MotionEvent.ACTION_UP) {
          if (scrolling && maxContentScrollX > 0) {
            int draggedDelta = contentScrollX - dragStartScrollX;
            long elapsedMs = Math.max(1L, me.getEventTime() - dragStartTimeMs);
            float avgSpeedPxPerSec = Math.abs(draggedDelta) * 1000f / elapsedMs;
            float triggerDist = 28f * dp();
            float triggerSpeed = 300f * dp();
            if (draggedDelta != 0 &&
                (Math.abs(draggedDelta) >= triggerDist || avgSpeedPxPerSec >= triggerSpeed)) {
              int targetX = computeNextPageScrollX(dragStartScrollX, draggedDelta > 0);
              if (targetX != contentScrollX) {
                scroller.startScroll(contentScrollX, 0, targetX - contentScrollX, 0, 160);
                postInvalidateOnAnimation();
              }
            }
          } else if (!dragged) {
            onCandidateClick(highlightIndex, false);
          }
        }
        highlightIndex = -1;
        dragged = false;
        scrolling = false;
        touchStartedOnSymbol = false;
        invalidate();
        break;
    }
    return true;
  }

  /** 命中右側固定圖標（不受水平滾動偏移影響）。 */
  private int getSymbolIndex(int x, int y) {
    for (int i = 0; i < computedCandidates.size(); i++) {
      ComputedCandidate c = computedCandidates.get(i);
      if (c instanceof ComputedCandidate.Symbol && c.getGeometry().contains(x, y)) {
        return i;
      }
    }
    return -1;
  }

  /** 命中左側可滾動候選詞（疊加 contentScrollX 並在視口內校驗）。 */
  private int getWordIndex(int x, int y) {
    if (viewportRight > 0 && x >= viewportRight) return -1;
    final int contentX = x + contentScrollX;
    for (int i = 0; i < computedCandidates.size(); i++) {
      ComputedCandidate c = computedCandidates.get(i);
      if (c instanceof ComputedCandidate.Word && c.getGeometry().contains(contentX, y)) {
        return i;
      }
    }
    return -1;
  }

  private int updateCandidates() {
    if (useExternalCandidates) {
      candidates = externalCandidates;
      startNum = 0;
      highlightIndex = -1;
      numCandidates = candidates == null ? 0 : candidates.length;
      return numCandidates;
    }
    Rime.RimeCandidate[] rimeCandidates = Rime.getCandidates();
    if (rimeCandidates == null) {
      candidates = null;
      numCandidates = 0;
      return 0;
    }
    BarEntry[] entries = new BarEntry[rimeCandidates.length];
    for (int i = 0; i < rimeCandidates.length; i++) {
      Rime.RimeCandidate candidate = rimeCandidates[i];
      entries[i] =
          new BarEntry(
              candidate == null ? "" : candidate.text,
              candidate == null ? "" : candidate.comment,
              candidate != null && candidate.opencc_modified);
    }
    candidates = entries;
    highlightIndex = Rime.getCandHighlightIndex() - startNum;
    numCandidates = candidates.length - startNum;
    return numCandidates;
  }
}
