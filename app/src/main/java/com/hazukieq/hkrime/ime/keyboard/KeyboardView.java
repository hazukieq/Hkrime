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

package com.hazukieq.hkrime.ime.keyboard;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Paint.Align;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
import android.os.Build;
import android.os.Message;
import android.text.TextPaint;
import android.text.TextUtils;
import android.util.AttributeSet;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.LayoutInflater;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.widget.PopupWindow;
import android.widget.TextView;
import androidx.annotation.DrawableRes;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.content.ContextCompat;
import androidx.core.graphics.ColorUtils;
import com.hazukieq.hkrime.R;
import com.hazukieq.hkrime.core.Rime;
import com.hazukieq.hkrime.data.AppPrefs;
import com.hazukieq.hkrime.data.Config;
import com.hazukieq.hkrime.databinding.KeyboardKeyPreviewBinding;
import com.hazukieq.hkrime.ime.enums.KeyEventType;
import com.hazukieq.hkrime.ime.lifecycle.CoroutineScopeJava;
import com.hazukieq.hkrime.ui.keyboard.KeyRole;
import com.hazukieq.hkrime.ui.theme.ThemeMetrics;
import com.hazukieq.hkrime.ui.theme.ThemePalette;
import com.hazukieq.hkrime.ui.theme.ThemeTokens;
import com.hazukieq.hkrime.util.LeakGuardHandlerWrapper;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import kotlin.coroutines.CoroutineContext;
import kotlinx.coroutines.CoroutineScope;
import timber.log.Timber;

/** 顯示{@link Keyboard 鍵盤}及{@link Key 按鍵} */
public class KeyboardView extends View implements View.OnClickListener, CoroutineScope {

  @NonNull
  @Override
  public CoroutineContext getCoroutineContext() {
    return CoroutineScopeJava.getMainScopeJava().getCoroutineContext();
  }

  /** 處理按鍵、觸摸等輸入事件 */
  public interface OnKeyboardActionListener {

    /**
     * Called when the user presses a key. This is sent before the {@link #onKey} is called. For
     * keys that repeat, this is only called once.
     *
     * @param primaryCode the unicode of the key being pressed. If the touch is not on a valid key,
     *     the value will be zero.
     */
    void onPress(final int primaryCode);

    /**
     * Called when the user releases a key. This is sent after the {@link #onKey} is called. For
     * keys that repeat, this is only called once.
     *
     * @param primaryCode the code of the key that was released
     */
    void onRelease(final int primaryCode);

    void onEvent(final Event event);

    /**
     * Send a key press to the listener.
     *
     * @param primaryCode this is the key that was pressed
     * @param mask the codes for all the possible alternative keys with the primary code being the
     *     first. If the primary key code is a single character such as an alphabet or number or
     *     symbol, the alternatives will include other characters that may be on the same key or
     *     adjacent keys. These codes are useful to correct for accidental presses of a key adjacent
     *     to the intended key.
     */
    void onKey(int primaryCode, int mask);

    /**
     * Sends a sequence of characters to the listener.
     *
     * @param text the sequence of characters to be displayed.
     */
    void onText(final CharSequence text);
  }

  private static final boolean DEBUG = false;
  private static final int NOT_A_KEY = -1;
  private static final int[] LONG_PRESSABLE_STATE_SET = {android.R.attr.state_long_pressable};

  private Keyboard mKeyboard;
  private int mCurrentKeyIndex = NOT_A_KEY;
  private int mLabelTextSize;
  private int mKeyTextSize;
  private ColorStateList mKeyTextColor;
  private StateListDrawable mKeyBackColor;
  private int key_symbol_color, hilited_key_symbol_color;
  private int mSymbolSize;
  private final Paint mPaintSymbol;
  private float mShadowRadius;
  private int mShadowColor;
  private float mBackgroundDimAmount;
  // private Drawable mBackground;

  private final TextView mPreviewText;
  private final PopupWindow mPreviewPopup;
  private int mPreviewOffset;
  private int mPreviewHeight;
  // Working variable
  private final int[] mCoordinates = new int[2];

  private final PopupWindow mPopupKeyboard;
  private boolean mMiniKeyboardOnScreen;
  private View mPopupParent;
  private int mMiniKeyboardOffsetX;
  private int mMiniKeyboardOffsetY;
  private final Map<Key, View> mMiniKeyboardCache;
  private Key[] mKeys;

  /** Listener for {@link OnKeyboardActionListener}. */
  private OnKeyboardActionListener mKeyboardActionListener;

  private static final int MSG_SHOW_PREVIEW = 1;
  private static final int MSG_REMOVE_PREVIEW = 2;
  private static final int MSG_REPEAT = 3;
  private static final int MSG_LONGPRESS = 4;

  private static final int DELAY_BEFORE_PREVIEW = 0;
  private static final int DELAY_AFTER_PREVIEW = 70;
  private static final int DEBOUNCE_TIME = 70;

  private int mVerticalCorrection;
  private int mProximityThreshold;

  private boolean mShowPreview = true;

  private int mLastX;
  private int mLastY;
  private int mStartX;
  private int mStartY;

  private boolean mProximityCorrectOn;

  private final Paint mPaint;
  private final Rect mPadding;

  private long mDownTime;
  private long mLastMoveTime;
  private int mLastKey;
  private int mLastCodeX;
  private int mLastCodeY;
  private int mCurrentKey = NOT_A_KEY;
  private int mDownKey = NOT_A_KEY;
  private long mLastKeyTime;
  private long mCurrentKeyTime;
  private final int[] mKeyIndices = new int[12];
  private int mRepeatKeyIndex = NOT_A_KEY;
  private final int mPopupLayout;
  private boolean mAbortKey;
  private Key mInvalidatedKey;
  private final Rect mClipRegion = new Rect(0, 0, 0, 0);

  // Variables for dealing with multiple pointers
  private int mOldPointerCount = 1;
  private final int[] mComboCodes = new int[10];
  private int mComboCount = 0;
  private boolean mComboMode = false;

  private static int REPEAT_INTERVAL = 50; // ~20 keys per second
  private static int REPEAT_START_DELAY = 400;
  private static int LONG_PRESS_TIMEOUT = ViewConfiguration.getLongPressTimeout();

  private static final int MAX_NEARBY_KEYS = 12;
  private final int[] mDistances = new int[MAX_NEARBY_KEYS];

  // For multi-tap
  private int mLastSentIndex;
  private long mLastTapTime;
  private static int MULTI_TAP_INTERVAL = 800; // milliseconds
  private final StringBuilder mPreviewLabel = new StringBuilder(1);

  /** 複用 FontMetrics：官方文檔註明 `getFontMetrics()` 每次都 Allocates a new FontMetrics。 */
  private final Paint.FontMetrics mSymbolFontMetrics = new Paint.FontMetrics();
  // The accessibility manager for accessibility support */
  // private AccessibilityManager mAccessibilityManager;
  // The audio manager for accessibility support */
  // private AudioManager mAudioManager;
  /**
   * Whether the requirement of a headset to hear passwords if accessibility is enabled is
   * announced.
   */
  private boolean mHeadsetRequiredToHearPasswordsAnnounced;

  private boolean mShowHint = true, mShowSymbol = true;

  private String labelEnter = "";
  private Map<String, String> mEnterLabels;
  private int enterLabelMode;

  // Pure Canvas Classic Apple renderer (reads immutable ThemeTokens directly, zero Drawable mutation)
  private float mDensity = 1f;
  private ThemeTokens mThemeTokens =
      ThemeTokens.compile(ThemeTokens.APPLE_LIGHT, new ThemeMetrics());
  private final Paint mKeySurfacePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
  private final Paint mKeyLipPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
  private final Paint mKeyTopHighlightPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
  private final RectF mKeyRectF = new RectF();
  private final TextPaint mEllipsizePaint = new TextPaint(Paint.ANTI_ALIAS_FLAG);
  private Drawable mIconBackspace;
  private Drawable mIconReturn;
  private Drawable mIconShift;
  private Drawable mIconShiftFill;
  private Drawable mIconCapsLock;
  private Drawable mIconGlobe;
  private Drawable mIconSymbols;

  public void resetEnterLabel() {
    labelEnter = mEnterLabels.get("default");
  }

  public void setEnterLabel(int action, CharSequence actionLabel) {
    // enter_label_mode 取值：
    // 0不使用，1只使用actionlabel，2优先使用，3当其他方式没有获得label时才读取actionlabel

    if (enterLabelMode == 1) {
      if (actionLabel != null && actionLabel.length() > 0) labelEnter = actionLabel.toString();
      else labelEnter = mEnterLabels.get("default");
      return;
    }

    if (enterLabelMode == 2) {
      if (actionLabel != null && actionLabel.length() > 0) {
        labelEnter = actionLabel.toString();
        return;
      }
    }

    switch (action) {
      case EditorInfo.IME_ACTION_DONE:
        labelEnter = mEnterLabels.get("done");
        break;
      case EditorInfo.IME_ACTION_GO:
        labelEnter = mEnterLabels.get("go");
        break;
      case EditorInfo.IME_ACTION_NEXT:
        labelEnter = mEnterLabels.get("next");
        break;
      case EditorInfo.IME_ACTION_PREVIOUS:
        labelEnter = mEnterLabels.get("pre");
        break;
      case EditorInfo.IME_ACTION_SEARCH:
        labelEnter = mEnterLabels.get("search");
        break;
      case EditorInfo.IME_ACTION_SEND:
        labelEnter = mEnterLabels.get("send");
        break;
      case EditorInfo.IME_ACTION_NONE:
        labelEnter = mEnterLabels.get("none");
      default:
        if (enterLabelMode == 3) {
          if (actionLabel != null && actionLabel.length() > 0) {
            labelEnter = actionLabel.toString();
            return;
          }
        }
        labelEnter = mEnterLabels.get("default");
    }
  }

  @NonNull
  private AppPrefs getPrefs() {
    return AppPrefs.Companion.defaultInstance();
  }

  private final MyHandler mHandler = new MyHandler(this);

  private static class MyHandler extends LeakGuardHandlerWrapper<KeyboardView> {

    public MyHandler(@NonNull final KeyboardView view) {
      super(view);
    }

    @Override
    public void handleMessage(Message msg) {
      final KeyboardView mKeyboardView = getOwnerInstanceOrNull();
      if (mKeyboardView == null) return;
      switch (msg.what) {
        case MSG_SHOW_PREVIEW:
          mKeyboardView.showKey(msg.arg1, msg.arg2);
          break;
        case MSG_REMOVE_PREVIEW:
          mKeyboardView.mPreviewText.setVisibility(INVISIBLE);
          break;
        case MSG_REPEAT:
          if (mKeyboardView.repeatKey()) {
            Message repeat = Message.obtain(this, MSG_REPEAT);
            sendMessageDelayed(repeat, REPEAT_INTERVAL);
          }
          break;
        case MSG_LONGPRESS:
          mKeyboardView.openPopupIfRequired((MotionEvent) msg.obj);
          break;
      }
    }
  }

  public void setShowHint(final boolean value) {
    mShowHint = value;
  }

  public void setShowSymbol(final boolean value) {
    mShowSymbol = value;
  }

  public void reset(final Context context) {
    final Config config = Config.get(context);
    key_symbol_color = config.getColor("key_symbol_color");
    hilited_key_symbol_color = config.getColor("hilited_key_symbol_color");
    mShadowColor = config.getColor("shadow_color");

    mSymbolSize = config.getPixel("symbol_text_size", 10);
    mKeyTextSize = config.getPixel("key_text_size", 22);
    mVerticalCorrection = config.getPixel("vertical_correction");
    setProximityCorrectionEnabled(config.getBoolean("proximity_correction"));
    mPreviewOffset = config.getPixel("preview_offset");
    mPreviewHeight = config.getPixel("preview_height");
    mLabelTextSize = config.getPixel("key_long_text_size");
    if (mLabelTextSize == 0) mLabelTextSize = mKeyTextSize;

    mBackgroundDimAmount = config.getFloat("background_dim_amount");
    mShadowRadius = config.getFloat("shadow_radius");
    final float mRoundCorner = config.getFloat("round_corner");

    mKeyBackColor = new StateListDrawable();
    mKeyBackColor.addState(
        Key.KEY_STATE_PRESSED_ON, config.getColorDrawable("hilited_on_key_back_color"));
    mKeyBackColor.addState(
        Key.KEY_STATE_PRESSED_OFF, config.getColorDrawable("hilited_off_key_back_color"));
    mKeyBackColor.addState(Key.KEY_STATE_NORMAL_ON, config.getColorDrawable("on_key_back_color"));
    mKeyBackColor.addState(Key.KEY_STATE_NORMAL_OFF, config.getColorDrawable("off_key_back_color"));
    mKeyBackColor.addState(
        Key.KEY_STATE_PRESSED, config.getColorDrawable("hilited_key_back_color"));
    mKeyBackColor.addState(Key.KEY_STATE_NORMAL, config.getColorDrawable("key_back_color"));

    mKeyTextColor =
        new ColorStateList(
            Key.KEY_STATES,
            new int[] {
              config.getColor("hilited_on_key_text_color"),
              config.getColor("hilited_off_key_text_color"),
              config.getColor("on_key_text_color"),
              config.getColor("off_key_text_color"),
              config.getColor("hilited_key_text_color"),
              config.getColor("key_text_color")
            });

    final Integer color = config.getColor("preview_text_color");
    if (color != null) mPreviewText.setTextColor(color);
    final Integer previewBackColor = config.getColor("preview_back_color");
    if (previewBackColor != null) {
      final GradientDrawable background = new GradientDrawable();
      background.setColor(previewBackColor);
      background.setCornerRadius(mRoundCorner);
      mPreviewText.setBackground(background);
    }
    final int mPreviewTextSizeLarge = config.getInt("preview_text_size");
    mPreviewText.setTextSize(mPreviewTextSizeLarge);
    mShowPreview = false;

    mPaint.setTypeface(config.getFont("key_font"));
    mPaintSymbol.setTypeface(config.getFont("symbol_font"));
    mPaintSymbol.setColor(key_symbol_color);
    mPaintSymbol.setTextSize(mSymbolSize);
    mPreviewText.setTypeface(config.getFont("preview_font"));

    REPEAT_INTERVAL = config.getRepeatInterval();
    REPEAT_START_DELAY = config.getLongTimeout() + 1;
    LONG_PRESS_TIMEOUT = config.getLongTimeout();
    MULTI_TAP_INTERVAL = config.getLongTimeout();

    mEnterLabels = config.getmEnterLabels();
    enterLabelMode = config.getInt("enter_label_mode");

    // Bind immutable ThemeTokens for pure Canvas rendering (zero per-key Drawable mutation)
    mDensity = context.getResources().getDisplayMetrics().density;
    if (mDensity <= 0f) mDensity = 1f;
    final ThemeTokens tokens = config.getThemeTokens();
    if (tokens != null) {
      mThemeTokens = tokens;
    }
    mKeySurfacePaint.setStyle(Paint.Style.FILL);
    mKeyLipPaint.setStyle(Paint.Style.FILL);
    mKeyLipPaint.setColor(mThemeTokens.getKeyLipShadow());
    mKeyTopHighlightPaint.setStyle(Paint.Style.STROKE);
    mKeyTopHighlightPaint.setStrokeWidth(Math.max(1f, 0.5f * mDensity));
    mKeyTopHighlightPaint.setColor(mThemeTokens.getKeyTopHighlight());
    mIconBackspace = loadKeyIcon(context, R.drawable.ic_sf_delete_left);
    mIconReturn = loadKeyIcon(context, R.drawable.ic_sf_return);
    mIconShift = loadKeyIcon(context, R.drawable.ic_sf_shift);
    mIconShiftFill = loadKeyIcon(context, R.drawable.ic_sf_shift_fill);
    mIconCapsLock = loadKeyIcon(context, R.drawable.ic_sf_capslock_fill);
    mIconGlobe = loadKeyIcon(context, R.drawable.ic_sf_globe);
    mIconSymbols = loadKeyIcon(context, R.drawable.ic_sf_emoji_symbols);

    mLastComposingForKeys = Rime.isComposing();
    invalidateAllKeys();
  }

  @Nullable
  private static Drawable loadKeyIcon(final Context context, @DrawableRes final int resId) {
    final Drawable d = ContextCompat.getDrawable(context, resId);
    return d != null ? d.mutate() : null;
  }

  public KeyboardView(final Context context, final AttributeSet attrs) {
    super(context, attrs);

    mPreviewText = KeyboardKeyPreviewBinding.inflate(LayoutInflater.from(context)).getRoot();
    mPaint = new Paint();
    mPaint.setAntiAlias(true);
    mPaint.setTextAlign(Align.CENTER);
    mPaintSymbol = new Paint();
    mPaintSymbol.setAntiAlias(true);
    mPaintSymbol.setTextAlign(Align.CENTER);
    // reset(context);

    mPreviewPopup = new PopupWindow(context);
    mPreviewPopup.setContentView(mPreviewText);
    mPreviewPopup.setBackgroundDrawable(null);
    mPreviewPopup.setTouchable(false);

    mPopupLayout = R.layout.keyboard_popup_keyboard;
    mPopupKeyboard = new PopupWindow(context);
    mPopupKeyboard.setBackgroundDrawable(null);

    mPopupParent = this;
    mPadding = new Rect(0, 0, 0, 0);
    mMiniKeyboardCache = new HashMap<>();

    resetMultiTap();
  }

  public void setOnKeyboardActionListener(OnKeyboardActionListener listener) {
    mKeyboardActionListener = listener;
  }

  /**
   * Returns the {@link OnKeyboardActionListener} object.
   *
   * @return the listener attached to this keyboard
   */
  protected OnKeyboardActionListener getOnKeyboardActionListener() {
    return mKeyboardActionListener;
  }

  private void setKeyboardBackground() {
    if (mKeyboard == null) return;
    Drawable d = mPreviewText.getBackground();
    if (d instanceof GradientDrawable) {
      ((GradientDrawable) d).setCornerRadius(mKeyboard.getRoundCorner());
      mPreviewText.setBackground(d);
    }
    d = mKeyboard.getBackground();
    setBackground(d);
  }

  /**
   * Attaches a keyboard to this view. The keyboard can be switched at any time and the view will
   * re-layout itself to accommodate the keyboard.
   *
   * @see Keyboard
   * @see #getKeyboard()
   * @param keyboard the keyboard to display in this view
   */
  public void setKeyboard(Keyboard keyboard) {
    if (mKeyboard != null) {
      showPreview(NOT_A_KEY);
    }
    // Remove any pending messages
    removeMessages();
    mRepeatKeyIndex = NOT_A_KEY;
    mKeyboard = keyboard;
    List<Key> keys = mKeyboard.getKeys();
    mKeys = keys.toArray(new Key[keys.size()]);
    setKeyboardBackground();
    requestLayout();
    mLastComposingForKeys = Rime.isComposing();
    invalidateAllKeys();
    computeProximityThreshold(keyboard);
    mMiniKeyboardCache.clear(); // Not really necessary to do every time, but will free up views
    // Switching to a different keyboard should abort any pending keys so that the key up
    // doesn't get delivered to the old or new keyboard
    mAbortKey = true; // Until the next ACTION_DOWN
  }

  /**
   * Returns the current keyboard being displayed by this view.
   *
   * @return the currently attached keyboard
   * @see #setKeyboard(Keyboard)
   */
  public Keyboard getKeyboard() {
    return mKeyboard;
  }

  /**
   * 设置键盘修饰键的状态
   *
   * @param key 按下的修饰键
   * @return
   */
  public boolean setModifier(Key key) {
    if (mKeyboard != null) {
      if (mKeyboard.clikModifierKey(key.isShiftLock(), key.getModifierKeyOnMask())) {
        mLastComposingForKeys = Rime.isComposing();
    invalidateAllKeys();
        return true;
      }
    }
    return false;
  }

  /**
   * 設定鍵盤的Shift鍵狀態
   *
   * @param on 是否保持Shift按下狀態
   * @param shifted 是否按下Shift
   * @return Shift鍵狀態是否改變
   * @see Keyboard#setShifted(boolean, boolean) KeyboardView#isShifted()
   */
  public boolean setShifted(boolean on, boolean shifted) {
    if (mKeyboard != null) {
      // todo 扩展为设置全部修饰键的状态
      if (mKeyboard.setShifted(on, shifted)) {
        // The whole keyboard probably needs to be redrawn
        mLastComposingForKeys = Rime.isComposing();
    invalidateAllKeys();
        return true;
      }
    }
    return false;
  }

  private boolean resetShifted() {
    if (mKeyboard != null) {
      if (mKeyboard.resetShifted()) {
        // The whole keyboard probably needs to be redrawn
        mLastComposingForKeys = Rime.isComposing();
    invalidateAllKeys();
        return true;
      }
    }
    return false;
  }

  // 重置全部修饰键的状态
  private boolean resetModifer() {
    if (mKeyboard != null) {
      if (mKeyboard.resetModifer()) {
        // The whole keyboard probably needs to be redrawn
        mLastComposingForKeys = Rime.isComposing();
    invalidateAllKeys();
        return true;
      }
    }
    return false;
  }

  // 重置全部修饰键的状态(如果有锁定则不重置）
  private void refreshModifier() {
    if (mKeyboard != null) {
      if (mKeyboard.refreshModifier()) {
        mLastComposingForKeys = Rime.isComposing();
    invalidateAllKeys();
      }
    }
  }

  public boolean hasModifier() {
    if (mKeyboard != null) {
      return mKeyboard.hasModifier();
    }
    return false;
  }

  /**
   * Returns the state of the shift key of the keyboard, if any.
   *
   * @return true if the shift is in a pressed state, false otherwise. If there is no shift key on
   *     the keyboard or there is no keyboard attached, it returns false.
   * @see KeyboardView#setShifted(boolean, boolean)
   */
  public boolean isShifted() {
    if (mKeyboard != null) {
      return mKeyboard.isShifted();
    }
    return false;
  }

  /**
   * 返回鍵盤是否爲大寫狀態
   *
   * @return true 如果大寫
   */
  public boolean isCapsOn() {
    if (mKeyboard != null && mKeyboard.getmShiftKey() != null)
      return mKeyboard.getmShiftKey().isOn();
    return false;
  }

  public boolean isShiftOn() {
    if (mKeyboard != null && mKeyboard.getmShiftKey() != null)
      return mKeyboard.getmShiftKey().isOn();
    return false;
  }

  public boolean isAltOn() {
    if (mKeyboard != null && mKeyboard.getmAltKey() != null) return mKeyboard.getmAltKey().isOn();
    return false;
  }

  public boolean isSysOn() {
    if (mKeyboard != null && mKeyboard.getmSymKey() != null) return mKeyboard.getmSymKey().isOn();
    return false;
  }

  public boolean isCtrlOn() {
    if (mKeyboard != null && mKeyboard.getmCtrlKey() != null) return mKeyboard.getmCtrlKey().isOn();
    return false;
  }

  public boolean isMetaOn() {
    if (mKeyboard != null && mKeyboard.getmMetaKey() != null) return mKeyboard.getmMetaKey().isOn();
    return false;
  }

  /**
   * Enables or disables the key feedback popup. This is a popup that shows a magnified version of
   * the depressed key. By default the preview is enabled.
   *
   * @param previewEnabled whether or not to enable the key feedback popup
   * @see #isPreviewEnabled()
   */
  public void setPreviewEnabled(final boolean previewEnabled) {
    mShowPreview = previewEnabled;
  }

  /**
   * Returns the enabled state of the key feedback popup.
   *
   * @return whether or not the key feedback popup is enabled
   * @see #setPreviewEnabled(boolean)
   */
  public boolean isPreviewEnabled() {
    return mShowPreview;
  }

  // public void setVerticalCorrection(int verticalOffset) {}

  private void setPopupParent(final View v) {
    mPopupParent = v;
  }

  private void setPopupOffset(final int x, final int y) {
    mMiniKeyboardOffsetX = x;
    mMiniKeyboardOffsetY = y;
    if (mPreviewPopup.isShowing()) {
      mPreviewPopup.dismiss();
    }
  }

  /**
   * When enabled, calls to {@link OnKeyboardActionListener#onKey} will include key codes for
   * adjacent keys. When disabled, only the primary key code will be reported.
   *
   * @param enabled whether or not the proximity correction is enabled
   */
  private void setProximityCorrectionEnabled(boolean enabled) {
    mProximityCorrectOn = enabled;
  }

  /**
   * 檢查是否允許距離校正
   *
   * @return 是否允許距離校正
   */
  public boolean isProximityCorrectionEnabled() {
    return mProximityCorrectOn;
  }

  /**
   * 關閉彈出鍵盤
   *
   * @param v 鍵盤視圖
   */
  @Override
  public void onClick(final View v) {
    dismissPopupKeyboard();
  }

  @Override
  public void onMeasure(final int widthMeasureSpec, final int heightMeasureSpec) {
    // Round up a little
    if (mKeyboard == null) {
      setMeasuredDimension(
          getPaddingLeft() + getPaddingRight(), getPaddingTop() + getPaddingBottom());
    } else {
      int width = mKeyboard.getMinWidth() + getPaddingLeft() + getPaddingRight();
      if (MeasureSpec.getSize(widthMeasureSpec) < width + 10) {
        width = MeasureSpec.getSize(widthMeasureSpec);
      }
      setMeasuredDimension(width, mKeyboard.getHeight() + getPaddingTop() + getPaddingBottom());
    }
  }

  /**
   * 計算水平和豎直方向的相鄰按鍵中心的平均距離的平方，這樣不需要做開方運算
   *
   * @param keyboard 鍵盤
   */
  private void computeProximityThreshold(Keyboard keyboard) {
    if (keyboard == null) return;
    final Key[] keys = mKeys;
    if (keys == null) return;
    int length = keys.length;
    int dimensionSum = 0;
    for (Key key : keys) {
      dimensionSum += Math.min(key.getWidth(), key.getHeight()) + key.getGap();
    }
    if (dimensionSum < 0 || length == 0) return;
    mProximityThreshold = (int) (dimensionSum * Keyboard.SEARCH_DISTANCE / length);
    mProximityThreshold *= mProximityThreshold; // Square it
  }

  @Override
  public void onSizeChanged(final int w, final int h, final int oldw, final int oldh) {
    super.onSizeChanged(w, h, oldw, oldh);
    // 直接畫在硬件加速的 Canvas 上，沒有需要釋放的軟件位圖。
  }

  @Override
  public void onDraw(final Canvas canvas) {
    super.onDraw(canvas);
    drawKeys(canvas);
  }

  /**
   * 直接在硬件加速的 Canvas 上逐鍵繪製。
   *
   * <p>旧实现沿用 AOSP KeyboardView 的软体双缓冲：整块键盘先画进一张全屏 ARGB_8888 位图
   * （每像素 4 bytes），再 blit 到硬件 Canvas。硬件加速下这条路的代价是「每次脏区重绘都要 CPU
   * 光栅 + 整张位图合成」，而且官方已废弃 {@code invalidate(rect)} 的脏矩形语义（API 21 起框架
   * 用内部计算的区域重绘，API 28 标为 deprecated），所以脏矩形位图缓存已无意义。
   *
   * <p>现在 onDraw 里直接用 clip bounds 剔除区域外的键，仅绘制真正需要重绘的按键；键与键之间用
   * {@code canvas.save()/restore()} 保护位移，避免中途异常后矩阵错位。
   */
  private void drawKeys(final Canvas canvas) {
    if (mKeyboard == null || mKeys == null) return;

    final Rect clipRegion = mClipRegion;
    if (!canvas.getClipBounds(clipRegion)) return;

    final Paint paint = mPaint;
    final Rect padding = mPadding;
    final int kbdPaddingLeft = getPaddingLeft();
    final int kbdPaddingTop = getPaddingTop();
    final Key[] keys = mKeys;

    mPaintSymbol.getFontMetrics(mSymbolFontMetrics);
    final float symbolBase = padding.top - mSymbolFontMetrics.top;
    final float hintBase = -padding.bottom - mSymbolFontMetrics.bottom;

    final ThemeTokens tokens = mThemeTokens;
    final ThemePalette pal = tokens.getPalette();
    final float lipOffset = Math.max(1f, 1.0f * mDensity);

    for (final Key key : keys) {
      final int keyLeft = key.getX() + kbdPaddingLeft;
      final int keyTop = key.getY() + kbdPaddingTop;
      // 只画与当前脏区相交的键（框架只会重绘损坏区域）
      if (keyLeft + key.getWidth() < clipRegion.left
          || keyLeft > clipRegion.right
          || keyTop + key.getHeight() < clipRegion.top
          || keyTop > clipRegion.bottom) {
        continue;
      }

      final KeyRole role = key.getRole();
      if (role == KeyRole.SPACER) continue;

      final float cornerRadius =
          key.getRound_corner() != null && key.getRound_corner() > 0
              ? key.getRound_corner()
              : mKeyboard.getRoundCorner();
      final int keyCode = key.getCode();
      final boolean isSpaceKey = keyCode == KeyEvent.KEYCODE_SPACE;
      final boolean isPressed = key.isPressed();
      final boolean isActiveSticky =
          key.isOn()
              || ((keyCode == KeyEvent.KEYCODE_SHIFT_LEFT
                      || keyCode == KeyEvent.KEYCODE_SHIFT_RIGHT)
                  && isShifted());

      // 语义角色直接映射到不可变 ThemeTokens（纯 Canvas 绘制，零 Drawable 状态机开销）
      final int bgColor;
      final int textColor;
      final boolean hasVisibleBg;
      if (role == KeyRole.GHOST) {
        hasVisibleBg = false;
        bgColor = isPressed ? ColorUtils.setAlphaComponent(pal.getInk(), 28) : Color.TRANSPARENT;
        textColor = pal.getInk();
      } else if (role == KeyRole.ACCENT) {
        hasVisibleBg = true;
        bgColor = isPressed ? tokens.getAccentPressed() : pal.getAccent();
        textColor = pal.getAccentInk();
      } else if (role == KeyRole.FUNCTIONAL) {
        hasVisibleBg = true;
        if (isActiveSticky) {
          bgColor = tokens.isDark() ? pal.getKey() : Color.WHITE;
        } else {
          bgColor = isPressed ? tokens.getFunctionalPressed() : pal.getFunctional();
        }
        textColor = pal.getInk();
      } else {
        hasVisibleBg = true;
        bgColor = isPressed ? tokens.getKeyPressed() : pal.getKey();
        textColor = pal.getInk();
      }

      mPaint.setColor(textColor);
      mPaintSymbol.setColor(
          role == KeyRole.ACCENT
              ? pal.getAccentInk()
              : ColorUtils.setAlphaComponent(pal.getSecondaryInk(), 165));

      String label = key.getLabel();
      if (label.equals("enter_labels")) label = labelEnter;
      if (isSpaceKey) {
        label = resolveSpacebarLabel();
      } else if (role == KeyRole.PRIMARY) {
        label = applyIpaKeycapLabel(label);
      }
      final String hint = key.getHint();
      int left = (key.getWidth() - padding.left - padding.right) / 2 + padding.left;
      int top = padding.top;

      final int saveCount = canvas.save();
      canvas.translate(keyLeft, keyTop);

      // 1) Classic Apple 柔和 1dp 底部键帽立体投影（按下时下沉收起，无顶部刺眼白边）
      final float pressOffsetY = isPressed ? 0.5f * mDensity : 0f;
      if (hasVisibleBg && !isPressed) {
        mKeyRectF.set(0f, lipOffset, key.getWidth(), key.getHeight() + lipOffset);
        canvas.drawRoundRect(mKeyRectF, cornerRadius, cornerRadius, mKeyLipPaint);
      }
      // 2) 键帽本体填充（纯净平面，零描边杂讯）
      if (Color.alpha(bgColor) > 0) {
        mKeySurfacePaint.setColor(bgColor);
        mKeyRectF.set(0f, pressOffsetY, key.getWidth(), key.getHeight() + pressOffsetY);
        canvas.drawRoundRect(mKeyRectF, cornerRadius, cornerRadius, mKeySurfacePaint);
      }

      final String labelSymbol = mShowSymbol ? key.getSymbolLabel() : null;
      final boolean hasTopSymbol = !TextUtils.isEmpty(labelSymbol);
      final float opticalOffsetY = hasTopSymbol ? 2.0f * mDensity : 0f;

      final Drawable sfIcon = resolveKeyIcon(key, keyCode, label);
      if (sfIcon != null) {
        drawKeyIcon(
            canvas,
            sfIcon,
            key.getWidth(),
            key.getHeight(),
            padding,
            textColor,
            Math.round(pressOffsetY + (hasTopSymbol ? 2.5f * mDensity : 0f)));
      } else if (!TextUtils.isEmpty(label)) {
        // 多字標籤（如 2~4 字切換鍵、空格方案名）依按鍵可用寬度自適應縮放字號，過長截斷。
        float baseSize =
            (key.getKey_text_size() != null && key.getKey_text_size() > 0)
                ? key.getKey_text_size()
                : (isSpaceKey
                    ? Math.min(mLabelTextSize, 13.5f * mDensity)
                    : (label.length() > 1 ? mLabelTextSize : mKeyTextSize));
        paint.setTextSize(baseSize);
        float availW =
            key.getWidth()
                - padding.left
                - padding.right
                - (isSpaceKey ? 16f * mDensity : mSymbolSize * 0.4f);
        String drawLabel = label;
        if (availW > 0f) {
          float measuredW = paint.measureText(drawLabel);
          if (measuredW > availW) {
            float minSize = Math.max(isSpaceKey ? 10.5f * mDensity : mSymbolSize * 0.85f, 10f);
            float scaled = Math.max(minSize, baseSize * (availW / measuredW));
            paint.setTextSize(scaled);
            if (isSpaceKey && paint.measureText(drawLabel) > availW) {
              mEllipsizePaint.set(paint);
              drawLabel =
                  TextUtils.ellipsize(drawLabel, mEllipsizePaint, availW, TextUtils.TruncateAt.END)
                      .toString();
            }
          }
        }
        if (isSpaceKey) {
          paint.setColor(ColorUtils.setAlphaComponent(textColor, 198));
        }
        canvas.drawText(
            drawLabel,
            left + key.getKey_text_offset_x(),
            (key.getHeight() - padding.top - padding.bottom) / 2f
                + (paint.getTextSize() - paint.descent()) / 2f
                + top
                + pressOffsetY
                + opticalOffsetY
                + key.getKey_text_offset_y(),
            paint);
        if (isSpaceKey) {
          paint.setColor(textColor);
        }
      }
      // 顶部辅助长按标注（如符号键上的「菜单」、音素键上的符号）：图标键与文字键统一绘制
      if (hasTopSymbol) {
        mPaintSymbol.setTextSize(
            key.getSymbol_text_size() != null && key.getSymbol_text_size() > 0
                ? key.getSymbol_text_size()
                : mSymbolSize);
        canvas.drawText(
            labelSymbol,
            left + key.getKey_symbol_offset_x(),
            symbolBase + pressOffsetY + 1.5f * mDensity + key.getKey_symbol_offset_y(),
            mPaintSymbol);
      }
      if (mShowHint && !TextUtils.isEmpty(hint)) {
        canvas.drawText(
            hint,
            left + key.getKey_hint_offset_x(),
            key.getHeight() + hintBase + pressOffsetY + key.getKey_hint_offset_y(),
            mPaintSymbol);
      }
      canvas.restoreToCount(saveCount);
    }
    mInvalidatedKey = null;

    // Overlay a dark rectangle to dim the keyboard
    if (mMiniKeyboardOnScreen) {
      paint.setColor((int) (mBackgroundDimAmount * 0xFF) << 24);
      canvas.drawRect(0, 0, getWidth(), getHeight(), paint);
    }

    boolean mShowTouchPoints = true;
    if (DEBUG && mShowTouchPoints) {
      paint.setAlpha(128);
      paint.setColor(0xFFFF0000);
      canvas.drawCircle(mStartX, mStartY, 3, paint);
      canvas.drawLine(mStartX, mStartY, mLastX, mLastY, paint);
      paint.setColor(0xFF0000FF);
      canvas.drawCircle(mLastX, mLastY, 3, paint);
      paint.setColor(0xFF00FF00);
      canvas.drawCircle((mStartX + mLastX) / 2f, (mStartY + mLastY) / 2f, 2f, paint);
    }
  }

  private static boolean isTransparentDrawable(@Nullable final Drawable d) {
    if (d == null) return true;
    if (d instanceof ColorDrawable) {
      return Color.alpha(((ColorDrawable) d).getColor()) == 0;
    }
    if (d instanceof GradientDrawable && Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
      final ColorStateList cs = ((GradientDrawable) d).getColor();
      if (cs != null && Color.alpha(cs.getDefaultColor()) == 0) return true;
    }
    return false;
  }

  private String applyIpaKeycapLabel(String label) {
    if (TextUtils.isEmpty(label) || !getPrefs().getKeyboard().getIpaKeycapLabelsEnabled()) {
      return label;
    }
    switch (label.toLowerCase(java.util.Locale.ROOT)) {
      case "nz":
        return "ȵ";
      case "ng":
        return "ŋ";
      case "th":
        return "θ";
      default:
        return label;
    }
  }

  private String resolveSpacebarLabel() {
    if (!getPrefs().getKeyboard().getSpaceSchemaLabelEnabled()) {
      return "";
    }
    if (mKeyboard != null && mKeyboard.getAsciiMode()) {
      return "English";
    }
    try {
      final String schemaName = Rime.getSchemaName();
      if (!TextUtils.isEmpty(schemaName)) {
        return schemaName.trim();
      }
    } catch (Throwable ignored) {
      // Fallback when Rime is not initialized yet (e.g. preview/unit test)
    }
    return "空格";
  }

  @Nullable
  private Drawable resolveKeyIcon(final Key key, final int keyCode, @Nullable final String label) {
    if (keyCode == KeyEvent.KEYCODE_DEL) {
      return mIconBackspace;
    }
    if (keyCode == KeyEvent.KEYCODE_SHIFT_LEFT || keyCode == KeyEvent.KEYCODE_SHIFT_RIGHT) {
      if (key.isOn()) return mIconCapsLock;
      if (isShifted()) return mIconShiftFill;
      return mIconShift;
    }
    if (keyCode == KeyEvent.KEYCODE_ENTER) {
      if (TextUtils.isEmpty(label)
          || "回车".equals(label)
          || "Enter".equalsIgnoreCase(label)) {
        return mIconReturn;
      }
      return null;
    }
    final Event click = key.getClick();
    final String select = click != null ? click.getSelect() : null;
    if ("symbols".equals(select)
        && ("符".equals(label) || "符号".equals(label) || "🙂".equals(label))) {
      return mIconSymbols;
    }
    if (("english".equals(select) || ".last".equals(select))
        && ("英文".equals(label) || "中".equals(label) || "英".equals(label))) {
      return mIconGlobe;
    }
    return null;
  }

  private void drawKeyIcon(
      final Canvas canvas,
      final Drawable icon,
      final int keyW,
      final int keyH,
      final Rect padding,
      final int tintColor,
      final int offsetY) {
    final int availW = Math.max(1, keyW - padding.left - padding.right);
    final int availH = Math.max(1, keyH - padding.top - padding.bottom);
    final int targetSize =
        Math.min(Math.round(20f * mDensity), Math.min(availW, availH) - Math.round(6f * mDensity));
    final int size = Math.max(Math.round(14f * mDensity), targetSize);
    final int left = padding.left + (availW - size) / 2;
    final int top = padding.top + (availH - size) / 2 + offsetY;
    icon.setTint(tintColor);
    icon.setBounds(left, top, left + size, top + size);
    icon.draw(canvas);
  }

  private int getKeyIndices(final int x, final int y, final int[] allKeys) {
    final Key[] keys = mKeys;
    int primaryIndex = NOT_A_KEY;
    int closestKey = NOT_A_KEY;
    int closestKeyDist = mProximityThreshold + 1;
    java.util.Arrays.fill(mDistances, Integer.MAX_VALUE);
    final int[] nearestKeyIndices = mKeyboard.getNearestKeys(x, y);
    for (int nearestKeyIndex : nearestKeyIndices) {
      final Key key = keys[nearestKeyIndex];
      int dist = 0;
      boolean isInside = key.isInside(x, y);
      if (isInside) {
        primaryIndex = nearestKeyIndex;
      }

      if ((mProximityCorrectOn && (dist = key.squaredDistanceFrom(x, y)) < mProximityThreshold)
          || isInside) {
        // Find insertion point
        final int nCodes = 1;
        if (dist < closestKeyDist) {
          closestKeyDist = dist;
          closestKey = nearestKeyIndex;
        }

        if (allKeys == null) continue;

        for (int j = 0; j < mDistances.length; j++) {
          if (mDistances[j] > dist) {
            // Make space for nCodes codes
            System.arraycopy(mDistances, j, mDistances, j + nCodes, mDistances.length - j - nCodes);
            System.arraycopy(allKeys, j, allKeys, j + nCodes, allKeys.length - j - nCodes);
            allKeys[j] = key.getCode();
            mDistances[j] = dist;
            break;
          }
        }
      }
    }
    if (primaryIndex == NOT_A_KEY) {
      primaryIndex = closestKey;
    }
    return primaryIndex;
  }

  private void releaseKey(int code) {
    Timber.d(
        "\t<TrimeInput>\treleaseKey() key=%d, mComboCount=%d, mComboMode=%s",
        code, mComboCount, mComboMode);
    if (mComboMode) {
      if (mComboCount > 9) mComboCount = 9;
      mComboCodes[mComboCount++] = code;
    } else {
      mKeyboardActionListener.onRelease(code);
      if (mComboCount > 0) {
        for (int i = 0; i < mComboCount; i++) {
          mKeyboardActionListener.onRelease(mComboCodes[i]);
        }
        mComboCount = 0;
      }
    }
    Timber.d("\t<TrimeInput>\treleaseKey() finish");
  }

  private void detectAndSendKey(int index, int x, int y, long eventTime, KeyEventType type) {
    Timber.d(
        "\t<TrimeInput>\tdetectAndSendKey()\tindex=%d, x=%d, y=%d, type=%d, mKeys.length=%d",
        index, x, y, type.ordinal(), mKeys.length);

    if (index != NOT_A_KEY && index < mKeys.length) {
      final Key key = mKeys[index];

      if (Key.isTrimeModifierKey(key.getCode()) && !key.sendBindings(type.ordinal())) {
        Timber.d(
            "\t<TrimeInput>\tdetectAndSendKey()\tModifierKey, key.getEvent, KeyLabel=%s",
            key.getLabel());
        setModifier(key);
      } else {
        if (key.getClick().isRepeatable()) {
          if (type.ordinal() > KeyEventType.CLICK.ordinal()) mAbortKey = true;
          if (!key.hasEvent(type.ordinal())) return;
        }
        final int code = key.getCode(type.ordinal());
        // TextEntryState.keyPressedAt(key, x, y);
        final int[] codes = new int[MAX_NEARBY_KEYS];
        Arrays.fill(codes, NOT_A_KEY);
        getKeyIndices(x, y, codes);
        Timber.d("\t<TrimeInput>\tdetectAndSendKey()\tonEvent, code=%d, key.getEvent", code);
        // 可以在这里把 mKeyboard.getModifer() 获取的修饰键状态写入event里
        mKeyboardActionListener.onEvent(key.getEvent(type.ordinal()));
        releaseKey(code);
        Timber.d("\t<TrimeInput>\tdetectAndSendKey()\trefreshModifier");
        refreshModifier();
      }
      mLastSentIndex = index;
      mLastTapTime = eventTime;
      Timber.d("\t<TrimeInput>\tdetectAndSendKey()\tfinish");
    }
  }

  private void detectAndSendKey(final int index, final int x, final int y, final long eventTime) {
    detectAndSendKey(index, x, y, eventTime, KeyEventType.CLICK);
  }

  private void showPreview(final int keyIndex, final int type) {
    final int oldKeyIndex = mCurrentKeyIndex;
    final PopupWindow previewPopup = mPreviewPopup;

    mCurrentKeyIndex = keyIndex;
    // Release the old key and press the new key
    final Key[] keys = mKeys;
    if (oldKeyIndex != mCurrentKeyIndex) {
      if (oldKeyIndex != NOT_A_KEY && keys.length > oldKeyIndex) {
        final Key oldKey = keys[oldKeyIndex];
        oldKey.onReleased(mCurrentKeyIndex == NOT_A_KEY);
        invalidateKey(oldKeyIndex);
      }
      if (mCurrentKeyIndex != NOT_A_KEY && keys.length > mCurrentKeyIndex) {
        final Key newKey = keys[mCurrentKeyIndex];
        newKey.onPressed();
        invalidateKey(mCurrentKeyIndex);
      }
    }
    // If key changed and preview is on ...
    if (oldKeyIndex != mCurrentKeyIndex && mShowPreview) {
      mHandler.removeMessages(MSG_SHOW_PREVIEW);
      if (previewPopup.isShowing()) {
        if (keyIndex == NOT_A_KEY) {
          mHandler.sendMessageDelayed(
              mHandler.obtainMessage(MSG_REMOVE_PREVIEW), DELAY_AFTER_PREVIEW);
        }
      }
      if (keyIndex != NOT_A_KEY) {
        if (previewPopup.isShowing() && mPreviewText.getVisibility() == VISIBLE) {
          // Show right away, if it's already visible and finger is moving around
          showKey(keyIndex, type);
        } else {
          mHandler.sendMessageDelayed(
              mHandler.obtainMessage(MSG_SHOW_PREVIEW, keyIndex, type), DELAY_BEFORE_PREVIEW);
        }
      }
    }
  }

  private void showPreview(final int keyIndex) {
    showPreview(keyIndex, 0);
  }

  private void showKey(final int keyIndex, final int type) {
    final PopupWindow previewPopup = mPreviewPopup;
    final Key[] keys = mKeys;
    if (keyIndex < 0 || keyIndex >= mKeys.length) return;
    final Key key = keys[keyIndex];
    mPreviewText.setCompoundDrawables(null, null, null, null);
    mPreviewText.setText(applyIpaKeycapLabel(key.getPreviewText(type)));
    mPreviewText.measure(
        MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED),
        MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED));
    final int popupWidth =
        Math.max(
            mPreviewText.getMeasuredWidth(),
            key.getWidth() + mPreviewText.getPaddingLeft() + mPreviewText.getPaddingRight());
    final int popupHeight = mPreviewHeight;
    final ViewGroup.LayoutParams lp = mPreviewText.getLayoutParams();
    if (lp != null) {
      lp.width = popupWidth;
      lp.height = popupHeight;
    }
    int mPopupPreviewY;
    int mPopupPreviewX;
    boolean mPreviewCentered = false;
    if (!mPreviewCentered) {
      mPopupPreviewX = key.getX() - mPreviewText.getPaddingLeft() + getPaddingLeft();
      mPopupPreviewY = key.getY() - popupHeight + mPreviewOffset;
    } else {
      // TODO: Fix this if centering is brought back
      mPopupPreviewX = 160 - mPreviewText.getMeasuredWidth() / 2;
      mPopupPreviewY = -mPreviewText.getMeasuredHeight();
    }
    mHandler.removeMessages(MSG_REMOVE_PREVIEW);
    getLocationInWindow(mCoordinates);
    mCoordinates[0] += mMiniKeyboardOffsetX; // Offset may be zero
    mCoordinates[1] += mMiniKeyboardOffsetY; // Offset may be zero

    // Set the preview background state
    mPreviewText
        .getBackground()
        .setState(key.getPopupResId() != 0 ? LONG_PRESSABLE_STATE_SET : EMPTY_STATE_SET);
    mPopupPreviewX += mCoordinates[0];
    mPopupPreviewY += mCoordinates[1];

    // If the popup cannot be shown above the key, put it on the side
    getLocationOnScreen(mCoordinates);
    if (mPopupPreviewY + mCoordinates[1] < 0) {
      // If the key you're pressing is on the left side of the keyboard, show the popup on
      // the right, offset by enough to see at least one key to the left/right.
      if (key.getX() + key.getWidth() <= getWidth() / 2) {
        mPopupPreviewX += (int) (key.getWidth() * 2.5);
      } else {
        mPopupPreviewX -= (int) (key.getWidth() * 2.5);
      }
      mPopupPreviewY += popupHeight;
    }

    if (previewPopup.isShowing()) {
      // previewPopup.update(mPopupPreviewX, mPopupPreviewY, popupWidth, popupHeight);
      previewPopup.dismiss(); // 禁止窗口動畫
    }
    previewPopup.setWidth(popupWidth);
    previewPopup.setHeight(popupHeight);
    previewPopup.showAtLocation(mPopupParent, Gravity.NO_GRAVITY, mPopupPreviewX, mPopupPreviewY);
    mPreviewText.setVisibility(VISIBLE);
  }

  /**
   * Requests a redraw of the entire keyboard. 现在键盘直接画在硬件加速 Canvas 上，所以
   * {@link #invalidate()} 就是全部需要的动作（框架会重绘损坏区域）。
   *
   * @see #invalidateKey(int)
   */
  public void invalidateAllKeys() {
    Timber.d("\t<TrimeInput>\tinvalidateAllKeys()");
    invalidate();
  }

  /**
   * Invalidates a key so that it will be redrawn on the next repaint. Use this method if only one
   * key is changing it's content. Any changes that affect the position or size of the key may not
   * be honored.
   *
   * @param keyIndex the index of the key in the attached {@link Keyboard}.
   * @see #invalidateAllKeys
   */
  private void invalidateKey(int keyIndex) {
    Timber.d(
        "\t<TrimeInput>\tinvalidateKey()\tkeyIndex=%d, mKeysExist=%s", keyIndex, mKeys != null);
    if (mKeys == null) return;
    if (keyIndex < 0 || keyIndex >= mKeys.length) {
      return;
    }
    final Key key = mKeys[keyIndex];
    mInvalidatedKey = key;
    Timber.d("\t<TrimeInput>\tinvalidateKey()\tinvalidate");
    // 官方说明：API 21 起 invalidate(l,t,r,b) 的脏矩形会被内部计算区域取代，API 28 已 deprecated，
    // 直接 invalidate() 即可；drawKeys() 里会用 canvas clip bounds 跳过区域外的键。
    invalidate();
    Timber.d("\t<TrimeInput>\tinvalidateKey()\tfinish");
  }

  private void invalidateKeys(final List<Key> keys) {
    if (keys == null || keys.size() == 0) return;
    invalidate();
  }

  private boolean mLastComposingForKeys = false;

  public void invalidateComposingKeys() {
    if (mKeyboard == null) return;
    final List<Key> keys = mKeyboard.getComposingKeys();
    if (keys == null || keys.isEmpty()) return;
    final boolean composingNow = Rime.isComposing();
    if (composingNow == mLastComposingForKeys) return;
    mLastComposingForKeys = composingNow;
    if (keys.size() > 5) invalidateAllKeys();
    else invalidateKeys(keys);
  }

  private boolean openPopupIfRequired(final MotionEvent me) {
    // Check if we have a popup layout specified first.
    if (mPopupLayout == 0) {
      return false;
    }
    if (mCurrentKey < 0 || mCurrentKey >= mKeys.length) {
      return false;
    }
    showPreview(NOT_A_KEY);
    showPreview(mCurrentKey, KeyEventType.LONG_CLICK.ordinal());
    Key popupKey = mKeys[mCurrentKey];
    boolean result = onLongPress(popupKey);
    if (result) {
      mAbortKey = true;
      showPreview(NOT_A_KEY);
    }
    return result;
  }

  /**
   * Called when a key is long pressed. By default this will open any popup keyboard associated with
   * this key through the attributes popupLayout and popupCharacters.
   *
   * @param popupKey the key that was long pressed
   * @return true if the long press is handled, false otherwise. Subclasses should call the method
   *     on the base class if the subclass doesn't wish to handle the call.
   */
  private boolean onLongPress(@NonNull final Key popupKey) {
    final int popupKeyboardId = popupKey.getPopupResId();

    if (popupKeyboardId != 0) {
      View mMiniKeyboardContainer = mMiniKeyboardCache.get(popupKey);
      final KeyboardView mMiniKeyboard;
      if (mMiniKeyboardContainer == null) {
        final LayoutInflater inflater =
            (LayoutInflater) getContext().getSystemService(Context.LAYOUT_INFLATER_SERVICE);
        mMiniKeyboardContainer = inflater.inflate(mPopupLayout, null);
        mMiniKeyboard = mMiniKeyboardContainer.findViewById(android.R.id.keyboardView);
        final View closeButton = mMiniKeyboardContainer.findViewById(android.R.id.closeButton);
        if (closeButton != null) closeButton.setOnClickListener(this);
        mMiniKeyboard.setOnKeyboardActionListener(
            new OnKeyboardActionListener() {
              @Override
              public void onEvent(final Event event) {
                mKeyboardActionListener.onEvent(event);
                dismissPopupKeyboard();
              }

              @Override
              public void onKey(final int primaryCode, final int mask) {
                mKeyboardActionListener.onKey(primaryCode, mask);
                dismissPopupKeyboard();
              }

              @Override
              public void onText(final CharSequence text) {
                mKeyboardActionListener.onText(text);
                dismissPopupKeyboard();
              }

              @Override
              public void onPress(final int primaryCode) {
                Timber.d("\t<TrimeInput>\tonLongPress() onPress key=" + primaryCode);
                mKeyboardActionListener.onPress(primaryCode);
              }

              @Override
              public void onRelease(final int primaryCode) {
                mKeyboardActionListener.onRelease(primaryCode);
              }
            });
        // mInputView.setSuggest(mSuggest);
        final Keyboard keyboard;
        if (popupKey.getPopupCharacters() != null) {
          keyboard =
              new Keyboard(
                  getContext(),
                  popupKey.getPopupCharacters(),
                  -1,
                  getPaddingLeft() + getPaddingRight());
        } else {
          keyboard = new Keyboard(getContext());
        }
        mMiniKeyboard.setKeyboard(keyboard);
        mMiniKeyboard.setPopupParent(this);
        mMiniKeyboardContainer.measure(
            MeasureSpec.makeMeasureSpec(getWidth(), MeasureSpec.AT_MOST),
            MeasureSpec.makeMeasureSpec(getHeight(), MeasureSpec.AT_MOST));

        mMiniKeyboardCache.put(popupKey, mMiniKeyboardContainer);
      } else {
        mMiniKeyboard = mMiniKeyboardContainer.findViewById(android.R.id.keyboardView);
      }
      getLocationInWindow(mCoordinates);
      int mPopupX = popupKey.getX() + getPaddingLeft();
      int mPopupY = popupKey.getY() + getPaddingTop();
      mPopupX = mPopupX + popupKey.getWidth() - mMiniKeyboardContainer.getMeasuredWidth();
      mPopupY = mPopupY - mMiniKeyboardContainer.getMeasuredHeight();
      final int x = mPopupX + mMiniKeyboardContainer.getPaddingRight() + mCoordinates[0];
      final int y = mPopupY + mMiniKeyboardContainer.getPaddingBottom() + mCoordinates[1];
      mMiniKeyboard.setPopupOffset(Math.max(x, 0), y);

      // todo 只处理了shift
      Timber.w("only set isShifted, no others modifierkey");
      mMiniKeyboard.setShifted(false, isShifted());
      mPopupKeyboard.setContentView(mMiniKeyboardContainer);
      mPopupKeyboard.setWidth(mMiniKeyboardContainer.getMeasuredWidth());
      mPopupKeyboard.setHeight(mMiniKeyboardContainer.getMeasuredHeight());
      mPopupKeyboard.showAtLocation(this, Gravity.NO_GRAVITY, x, y);
      mMiniKeyboardOnScreen = true;
      // mMiniKeyboard.onTouchEvent(getTranslatedEvent(me));
      mLastComposingForKeys = Rime.isComposing();
    invalidateAllKeys();
      return true;
    } else {
      if (popupKey.getLongClick() != null) {
        removeMessages();
        mAbortKey = true;
        final Event e = popupKey.getLongClick();
        mKeyboardActionListener.onEvent(e);
        releaseKey(e.getCode());
        resetModifer();
        return true;
      }

      Timber.w("only set isShifted, no others modifierkey");
      if (popupKey.isShift() && !popupKey.sendBindings(KeyEventType.LONG_CLICK.ordinal())) {
        // todo 其他修饰键
        setShifted(!popupKey.isOn(), !popupKey.isOn());
        return true;
      }
    }
    return false;
  }

  /*
  @Override
  public boolean onHoverEvent(MotionEvent event) {
      if (mAccessibilityManager.isTouchExplorationEnabled() && event.getPointerCount() == 1) {
          final int action = event.getAction();
          switch (action) {
              case MotionEvent.ACTION_HOVER_ENTER: {
                  event.setAction(MotionEvent.ACTION_DOWN);
              } break;
              case MotionEvent.ACTION_HOVER_MOVE: {
                  event.setAction(MotionEvent.ACTION_MOVE);
              } break;
              case MotionEvent.ACTION_HOVER_EXIT: {
                  event.setAction(MotionEvent.ACTION_UP);
              } break;
          }
          return onTouchEvent(event);
      }
      return true;
  }
  */

  @Override
  public boolean performClick() {
    return super.performClick();
  }

  @Override
  public boolean onTouchEvent(@NonNull final MotionEvent me) {
    // Convert multi-pointer up/down events to single up/down events to
    // deal with the typical multi-pointer behavior of two-thumb typing
    final int index = me.getActionIndex();
    final int pointerCount = me.getPointerCount();
    final int action = me.getActionMasked();
    boolean result = false;
    final long now = me.getEventTime();

    mComboMode = false;
    if (action == MotionEvent.ACTION_DOWN || action == MotionEvent.ACTION_CANCEL) {
      mComboCount = 0;
    } else if (pointerCount > 1
        || action == MotionEvent.ACTION_POINTER_DOWN
        || action == MotionEvent.ACTION_POINTER_UP) {
      mComboMode = true;
    }

    if (action == MotionEvent.ACTION_POINTER_UP
        || (mOldPointerCount > 1 && action == MotionEvent.ACTION_UP)) {
      // 並擊鬆開前的虛擬按鍵事件
      final MotionEvent ev =
          MotionEvent.obtain(
              now,
              now,
              MotionEvent.ACTION_POINTER_DOWN,
              me.getX(index),
              me.getY(index),
              me.getMetaState());
      result = onModifiedTouchEvent(ev, false);
      ev.recycle();
      Timber.d("\t<TrimeInput>\tonTouchEvent()\tactionUp done");
    }

    if (action == MotionEvent.ACTION_POINTER_DOWN) {
      // 並擊中的按鍵事件，需要按鍵提示
      final MotionEvent ev =
          MotionEvent.obtain(
              now, now, MotionEvent.ACTION_DOWN, me.getX(index), me.getY(index), me.getMetaState());
      result = onModifiedTouchEvent(ev, false);
      ev.recycle();
      Timber.d("\t<TrimeInput>\tonModifiedTouchEvent()\tactionDown done");
    } else {
      Timber.d("\t<TrimeInput>\tonModifiedTouchEvent()\tonModifiedTouchEvent");
      result = onModifiedTouchEvent(me, false);
      Timber.d("\t<TrimeInput>\tonModifiedTouchEvent()\tnot actionDown done");
    }

    if (action != MotionEvent.ACTION_MOVE) mOldPointerCount = pointerCount;
    // 只在抬手时上报一次点击。以前这里无条件 performClick()，ACTION_MOVE 每秒几十次都会
    // 走一遍 OnClickListener 与 AccessibilityEvent(TYPE_VIEW_CLICKED)，既浪费也把
    // TalkBack 等辅助功能刷屏。
    if (action == MotionEvent.ACTION_UP) performClick();
    return result;
  }

  private boolean onModifiedTouchEvent(@NonNull final MotionEvent me, final boolean possiblePoly) {
    // final int pointerCount = me.getPointerCount();
    final int index = me.getActionIndex();
    int touchX = (int) me.getX(index) - getPaddingLeft();
    int touchY = (int) me.getY(index) - getPaddingTop();
    if (touchY >= -mVerticalCorrection) touchY += mVerticalCorrection;
    final int action = me.getActionMasked();
    final long eventTime = me.getEventTime();
    final int keyIndex = getKeyIndices(touchX, touchY, null);

    // Ignore all motion events until a DOWN.
    if (mAbortKey && action != MotionEvent.ACTION_DOWN && action != MotionEvent.ACTION_CANCEL) {
      return true;
    }

    if (mMiniKeyboardOnScreen && action != MotionEvent.ACTION_CANCEL) {
      return true;
    }

    switch (action) {
      case MotionEvent.ACTION_DOWN:
      case MotionEvent.ACTION_POINTER_DOWN:
        mAbortKey = false;
        mStartX = touchX;
        mStartY = touchY;
        mLastCodeX = touchX;
        mLastCodeY = touchY;
        mLastKeyTime = 0;
        mCurrentKeyTime = 0;
        mLastKey = NOT_A_KEY;
        mCurrentKey = keyIndex;
        mDownKey = keyIndex;
        mDownTime = me.getEventTime();
        mLastMoveTime = mDownTime;
        if (action == MotionEvent.ACTION_POINTER_DOWN) break; // 並擊鬆開前的虛擬按鍵事件
        checkMultiTap(eventTime, keyIndex);
        mKeyboardActionListener.onPress(keyIndex != NOT_A_KEY ? mKeys[keyIndex].getCode() : 0);
        if (mCurrentKey >= 0 && mKeys[mCurrentKey].getClick().isRepeatable()) {
          mRepeatKeyIndex = mCurrentKey;
          final Message msg = mHandler.obtainMessage(MSG_REPEAT);
          mHandler.sendMessageDelayed(msg, REPEAT_START_DELAY);
          // Delivering the key could have caused an abort
          if (mAbortKey) {
            mRepeatKeyIndex = NOT_A_KEY;
            break;
          }
        }
        if (mCurrentKey != NOT_A_KEY) {
          final Message msg = mHandler.obtainMessage(MSG_LONGPRESS, me);
          mHandler.sendMessageDelayed(msg, LONG_PRESS_TIMEOUT);
        }
        showPreview(keyIndex, 0);
        break;

      case MotionEvent.ACTION_MOVE:
        boolean continueLongPress = false;
        if (keyIndex != NOT_A_KEY) {
          if (mCurrentKey == NOT_A_KEY) {
            mCurrentKey = keyIndex;
            mCurrentKeyTime = eventTime - mDownTime;
          } else {
            if (keyIndex == mCurrentKey) {
              mCurrentKeyTime += eventTime - mLastMoveTime;
              continueLongPress = true;
            } else if (mRepeatKeyIndex == NOT_A_KEY) {
              resetMultiTap();
              mLastKey = mCurrentKey;
              mLastCodeX = mLastX;
              mLastCodeY = mLastY;
              mLastKeyTime = mCurrentKeyTime + eventTime - mLastMoveTime;
              mCurrentKey = keyIndex;
              mCurrentKeyTime = 0;
            }
          }
        }
        if (!mComboMode && !continueLongPress) {
          // Cancel old long press
          mHandler.removeMessages(MSG_LONGPRESS);
          // Start new long press if key has changed
          if (keyIndex != NOT_A_KEY) {
            final Message msg = mHandler.obtainMessage(MSG_LONGPRESS, me);
            mHandler.sendMessageDelayed(msg, LONG_PRESS_TIMEOUT);
          }
        }
        showPreview(mCurrentKey);
        mLastMoveTime = eventTime;
        break;

      case MotionEvent.ACTION_UP:
      case MotionEvent.ACTION_POINTER_UP:
        removeMessages();
        if (keyIndex == mCurrentKey) {
          mCurrentKeyTime += eventTime - mLastMoveTime;
        } else {
          resetMultiTap();
          mLastKey = mCurrentKey;
          mLastKeyTime = mCurrentKeyTime + eventTime - mLastMoveTime;
          mCurrentKey = keyIndex;
          mCurrentKeyTime = 0;
        }

        if (mCurrentKeyTime < mLastKeyTime
            && mCurrentKeyTime < DEBOUNCE_TIME
            && mLastKey != NOT_A_KEY) {
          mCurrentKey = mLastKey;
          touchX = mLastCodeX;
          touchY = mLastCodeY;
        }
        showPreview(NOT_A_KEY);
        Arrays.fill(mKeyIndices, NOT_A_KEY);
        // If we're not on a repeating key (which sends on a DOWN event)
        if (mRepeatKeyIndex != NOT_A_KEY && !mAbortKey) repeatKey();
        if (mRepeatKeyIndex == NOT_A_KEY && !mMiniKeyboardOnScreen && !mAbortKey) {
          Timber.d("\t<TrimeInput>\tonModifiedTouchEvent()\tdetectAndSendKey");
          detectAndSendKey(
              mCurrentKey,
              touchX,
              touchY,
              eventTime,
              (mOldPointerCount > 1 || mComboMode) ? KeyEventType.COMBO : KeyEventType.CLICK);
        }
        Timber.d("\t<TrimeInput>\tonModifiedTouchEvent()\tdetectAndSendKey finish");
        invalidateKey(keyIndex);
        mRepeatKeyIndex = NOT_A_KEY;
        break;
      case MotionEvent.ACTION_CANCEL:
        removeMessages();
        dismissPopupKeyboard();
        mAbortKey = true;
        showPreview(NOT_A_KEY);
        invalidateKey(mCurrentKey);
        break;
    }
    mLastX = touchX;
    mLastY = touchY;
    return true;
  }

  private boolean repeatKey() {
    Timber.d("\t<TrimeInput>\trepeatKey()");
    final Key key = mKeys[mRepeatKeyIndex];
    detectAndSendKey(mCurrentKey, key.getX(), key.getY(), mLastTapTime);
    return true;
  }

  public void closing() {
    if (mPreviewPopup.isShowing()) {
      mPreviewPopup.dismiss();
    }
    removeMessages();

    dismissPopupKeyboard();
    mMiniKeyboardCache.clear();
  }

  private void removeMessages() {
    mHandler.removeMessages(MSG_REPEAT);
    mHandler.removeMessages(MSG_LONGPRESS);
    mHandler.removeMessages(MSG_SHOW_PREVIEW);
  }

  @Override
  public void onDetachedFromWindow() {
    super.onDetachedFromWindow();
    closing();
  }

  private void dismissPopupKeyboard() {
    if (mPopupKeyboard.isShowing()) {
      mPopupKeyboard.dismiss();
      mMiniKeyboardOnScreen = false;
      mLastComposingForKeys = Rime.isComposing();
    invalidateAllKeys();
    }
  }

  public boolean handleBack() {
    if (mPopupKeyboard.isShowing()) {
      dismissPopupKeyboard();
      return true;
    }
    return false;
  }

  private void resetMultiTap() {
    mLastSentIndex = NOT_A_KEY;
    // final int mTapCount = 0;
    mLastTapTime = -1;
    // final boolean mInMultiTap = false;
  }

  private void checkMultiTap(long eventTime, int keyIndex) {
    if (keyIndex == NOT_A_KEY) return;
    // final Key key = mKeys[keyIndex];
    if (eventTime > mLastTapTime + MULTI_TAP_INTERVAL || keyIndex != mLastSentIndex) {
      resetMultiTap();
    }
  }
}
