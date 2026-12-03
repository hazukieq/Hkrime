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

package com.hazukieq.hkrime.core;

import android.content.Context;
import android.text.TextUtils;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import com.hazukieq.hkrime.core.twelvekey.TwelveKeyPreedit;
import com.hazukieq.hkrime.data.AppPrefs;
import com.hazukieq.hkrime.data.DataManager;
import com.hazukieq.hkrime.data.opencc.OpenCCDictManager;
import com.hazukieq.hkrime.ime.core.Trime;
import java.io.BufferedReader;
import java.io.CharArrayWriter;
import java.io.File;
import java.io.FileReader;
import java.io.FileWriter;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import timber.log.Timber;

/**
 * Rime與OpenCC的Java實現
 *
 * @see <a href="https://github.com/rime/librime">Rime</a> <a
 *     href="https://github.com/BYVoid/OpenCC">OpenCC</a>
 */
public class Rime {
  /** Rime編碼區 */
  public static class RimeComposition {
    int length;
    int cursor_pos;
    int sel_start;
    int sel_end;
    String preedit;
    byte[] bytes;

    public String getText() {
      if (length == 0) return "";
      bytes = preedit.getBytes();
      return preedit;
    }

    public int getLength() { return length; }
    public int getCursorPos() { return cursor_pos; }
    public int getSelStart() { return sel_start; }
    public int getSelEnd() { return sel_end; }

    public int getStart() {
      if (length == 0) return 0;
      byte[] b = preedit == null ? bytes : preedit.getBytes();
      return new String(b, 0, safeUtf8Length(b, sel_start)).length();
    }

    public int getEnd() {
      if (length == 0) return 0;
      byte[] b = preedit == null ? bytes : preedit.getBytes();
      return new String(b, 0, safeUtf8Length(b, sel_end)).length();
    }

    /** 把字節偏移夾到 [0, len] 且不回退到 UTF-8 多字節字符中間。 */
    private static int safeUtf8Length(byte[] b, int offset) {
      if (b == null) return 0;
      int n = Math.max(0, Math.min(offset, b.length));
      while (n > 0 && n < b.length && (b[n] & 0xC0) == 0x80) n--;
      return n;
    }

    /**
     * preedit 被 12 鍵方案改寫後，librime 原始的 length/cursor_pos/sel_* 是舊 preedit 的字節偏移，
     * 必須重新按新文本歸一化，否則 {@link #getStart()}/{@link #getEnd()} 會越界。
     */
    /** 複製一份，避免把「改寫後的 preedit」寫回 librime context 的鏡像物件。 */
    RimeComposition copy() {
      RimeComposition c = new RimeComposition();
      c.length = length;
      c.cursor_pos = cursor_pos;
      c.sel_start = sel_start;
      c.sel_end = sel_end;
      c.preedit = preedit;
      c.bytes = bytes;
      return c;
    }

    void normalizeAfterRewrite() {
      if (preedit == null) return;
      bytes = preedit.getBytes();
      length = bytes.length;
      cursor_pos = Math.max(0, Math.min(cursor_pos, bytes.length));
      sel_start = Math.max(0, Math.min(sel_start, bytes.length));
      sel_end = Math.max(sel_start, Math.min(sel_end, bytes.length));
    }
  }

  /** Rime候選項 */
  public static class RimeCandidate {
    public String text;
    public String comment;
    public boolean opencc_modified;
  }

  /** Rime候選區，包含多個{@link RimeCandidate 候選項} */
  public static class RimeMenu {
    int page_size;
    int page_no;
    boolean is_last_page;
    int highlighted_candidate_index;
    int num_candidates;
    RimeCandidate[] candidates;
    String select_keys;
  }

  /** Rime上屏的字符串 */
  public static class RimeCommit {
    int data_size;
    // v0.9
    String text;
  }

  /** Rime環境，包括 {@link RimeComposition 編碼區} 、{@link RimeMenu 候選區} */
  public static class RimeContext {
    int data_size;
    // v0.9
    RimeComposition composition;
    RimeMenu menu;
    // v0.9.2
    String commit_text_preview;
    String[] select_labels;

    public int size() {
      if (menu == null) return 0;
      return menu.num_candidates;
    }

    public RimeCandidate[] getCandidates() {
      return size() == 0 ? null : menu.candidates;
    }
  }

  /** Rime狀態 */
  public static class RimeStatus {
    int data_size;
    // v0.9
    String schema_id;
    String schema_name;
    boolean is_disabled;
    boolean is_composing;
    boolean is_ascii_mode;
    boolean is_full_shape;
    boolean is_simplified;
    boolean is_traditional;
    boolean is_ascii_punct;
  }

  /** Rime方案 */
  public static class RimeSchema {
    private final String kRadioSelected = " ✓";

    Map<String, Object> schema = new HashMap<String, Object>();
    List<Map<String, Object>> switches = new ArrayList<Map<String, Object>>();

    public RimeSchema(String schema_id) {
      Timber.d("RimeSchema() start");
      Object o;
      o = getSchemaValueCached(schema_id, "schema");
      if (o == null || !(o instanceof Map)) return;
      Timber.d("RimeSchema() switch");
      schema = (Map<String, Object>) o;
      o = getSchemaValueCached(schema_id, "switches");
      if (o == null || !(o instanceof List)) return;
      switches = new ArrayList<>((List<Map<String, Object>>) o);
      check(); // 檢查不在選單中顯示的選項
      Timber.d("RimeSchema() menu");
      o = getSchemaValueCached(schema_id, "menu");
      if (o == null || !(o instanceof Map)) return;
      Timber.d("RimeSchema() menu.page_size=" + ((Map<Object, Object>) o).get("page_size"));
    }

    public void check() {
      if (switches.isEmpty()) return;
      for (Iterator<?> it = switches.iterator(); it.hasNext(); ) {
        Map<?, ?> o = (Map<?, ?>) it.next();
        if (!o.containsKey("states")) it.remove();
      }
    }

    public RimeCandidate[] getCandidates() {
      if (switches.isEmpty()) return null;
      RimeCandidate[] candidates = new RimeCandidate[switches.size()];
      int i = 0;
      for (Map<String, Object> o : switches) {
        candidates[i] = new RimeCandidate();
        final List<?> states = (List<?>) o.get("states");
        Integer value = (Integer) o.get("value");
        if (value == null) value = 0;
        candidates[i].text = states.get(value).toString();

        String kRightArrow = "→ ";
        candidates[i].comment =
            o.containsKey("options") ? "" : kRightArrow + states.get(1 - value).toString();
        i++;
      }
      return candidates;
    }

    /** 開關的易懂名稱：librime 的 option name 對普通用戶沒意義。 */
    private static String switchTitle(String name, List<?> states) {
      switch (name) {
        case "ywz":
          return "颜文字";
        case "emoji":
          return "表情";
        case "lenth":
          return "联想短语";
        case "simplification":
          return "简繁转换";
        case "ascii_mode":
          return "中英文";
        case "half_shape":
        case "full_shape":
          return "全半角";
        default:
          if (states != null && states.size() >= 2) {
            String a = states.get(0).toString();
            String b = states.get(1).toString();
            // 像 [关, 情] 這種：用後一個狀態當名稱（情 / 联）
            if (("关".equals(a) || "關".equals(a)) && !"开".equals(b) && !"開".equals(b)) {
              return b;
            }
          }
          return name;
      }
    }

    /**
     * 方案開關標籤同時顯示名稱、當前狀態與點按後狀態。
     */
    public String[] getSwitchDialogLabels() {
      if (switches.isEmpty()) return new String[0];
      String[] out = new String[switches.size()];
      for (int i = 0; i < switches.size(); i++) {
        Map<String, Object> o = switches.get(i);
        List<?> states = (List<?>) o.get("states");
        String name = String.valueOf(o.get("name"));
        String title = switchTitle(name, states);
        Integer value = (Integer) o.get("value");
        if (value == null) value = 0;
        if (states == null || states.size() < 2) {
          out[i] = title;
          continue;
        }
        int cur = Math.floorMod(value, states.size());
        int next = (cur + 1) % states.size();
        String curLabel = states.get(cur).toString().trim();
        String nextLabel = states.get(next).toString().trim();
        boolean on = value != 0;
        out[i] =
            (on ? "✓ " : "○ ")
                + title
                + "：当前 "
                + curLabel
                + "（点按切到 "
                + nextLabel
                + "）";
      }
      return out;
    }

    /** 方案開關的「當前 → 下一個」標籤，供 ☰ 菜單列表使用。 */
    public String[] getSwitchLabels() {
      if (switches.isEmpty()) return new String[0];
      String[] out = new String[switches.size()];
      for (int i = 0; i < switches.size(); i++) {
        Map<String, Object> o = switches.get(i);
        List<?> states = (List<?>) o.get("states");
        if (states == null || states.isEmpty()) {
          out[i] = "";
          continue;
        }
        Integer value = (Integer) o.get("value");
        if (value == null) value = 0;
        String cur = states.get(value % states.size()).toString().trim();
        String next = states.get((value + 1) % states.size()).toString().trim();
        out[i] = cur + "  →  " + next;
      }
      return out;
    }

    public void getValue() {
      if (switches.isEmpty()) return; // 無方案
      for (int j = 0; j < switches.size(); j++) {
        final Map<String, Object> o = switches.get(j);
        if (o.containsKey("options")) {
          List<?> options = (List<?>) o.get("options");
          for (int i = 0; i < options.size(); i++) {
            final String s = (String) options.get(i);
            if (Rime.get_option(s)) {
              o.put("value", i);
              break;
            }
          }
        } else {
          o.put("value", Rime.get_option(o.get("name").toString()) ? 1 : 0);
        }
        switches.set(j, o);
      }
    }

    public void toggleOption(int i) {
      if (switches.isEmpty()) return;
      Map<String, Object> o = switches.get(i);
      Integer value = (Integer) o.get("value");
      if (value == null) value = 0;
      if (o.containsKey("options")) {
        List<String> options = (List<String>) o.get("options");
        Rime.setOption(options.get(value), false);
        value = (value + 1) % options.size();
        Rime.setOption(options.get(value), true);
      } else {
        value = 1 - value;
        Rime.setOption(o.get("name").toString(), value == 1);
      }
      o.put("value", value);
      switches.set(i, o);
    }
  }

  private static volatile Rime self;

  /**
   * 主線程不等待維護：先標記 pending，交背景 join，完成後建立 session、讀方案並重綁鍵盤。
   */
  private static volatile boolean maintenancePending = false;

  public static boolean isMaintenancePending() {
    return maintenancePending;
  }

  /** 是否正在執行部署（destroy + reinit）：期間主線程按鍵直接 fast-fail 丟棄，絕不阻塞等 ENGINE_LOCK。 */
  private static volatile boolean deploying = false;

  public static void setDeploying(boolean value) {
    deploying = value;
  }

  public static boolean isDeploying() {
    return deploying;
  }

  /** 背景維護完成後需要重綁鍵盤；由 Trime.onCreateInputView() 消費（此時控件才建好）。 */
  private static volatile boolean keyboardRebindPending = false;
  private static volatile Context appContext;

  private static volatile RimeCommit mCommit = new RimeCommit();
  private static volatile RimeContext mContext = new RimeContext();
  /**
   * librime session 非線程安全：後台枚舉、UI 按鍵、release 事件都必須串行。
   * Kotlin 側 MultiKeyController.ENGINE_LOCK 直接引用這一顆鎖。
   */
  public static final Object ENGINE_LOCK = new Object();

  private static volatile RimeStatus mStatus = new RimeStatus();
  private static volatile RimeSchema mSchema;

  /**
   * 引擎是否可用于 UI 交互。
   *
   * 維護被延後（{@code maintenancePending}）或正在部署（{@code deploying}）時，session/schema 不可用；
   * 所有入口先看這個，未就緒就當作「無輸入」丟棄，等後台維護/部署完成後自然恢復。
   */
  private static boolean isEngineReady() {
    return !deploying && !maintenancePending && mSchema != null && mSchemaList != null;
  }
  private static volatile List<?> mSchemaList;
  private static final ThreadLocal<Boolean> mOnMessage =
      ThreadLocal.withInitial(() -> Boolean.FALSE);

  private static boolean isOnMessage() {
    return Boolean.TRUE.equals(mOnMessage.get());
  }

  static {
    System.loadLibrary("rime_jni");
  }

  /*
  Android SDK包含了如下6个修饰键的状态，其中function键会被trime消费掉，因此只处理5个键
  Android和librime对按键命名并不一致。读取可能有误。librime按键命名见如下链接，
  https://github.com/rime/librime/blob/master/src/rime/key_table.cc
   */
  public static int META_SHIFT_ON = get_modifier_by_name("Shift");
  public static int META_CTRL_ON = get_modifier_by_name("Control");
  public static int META_ALT_ON = get_modifier_by_name("Alt");
  public static int META_SYM_ON = get_modifier_by_name("Super");
  public static int META_META_ON = get_modifier_by_name("Meta");

  public static int META_RELEASE_ON = get_modifier_by_name("Release");
  private static boolean showSwitches = true;

  public static void setShowSwitches(boolean show) {
    showSwitches = show;
  }

  public static boolean hasMenu() {
    RimeContext ctx = mContext;
    return isComposing() && ctx != null && ctx.menu != null && ctx.menu.num_candidates != 0;
  }

  public static int getMenuPageNo() {
    RimeContext ctx = mContext;
    return (isComposing() && ctx != null && ctx.menu != null && ctx.menu.num_candidates != 0)
        ? ctx.menu.page_no
        : 0;
  }

  public static int getMenuPageSize() {
    RimeContext ctx = mContext;
    return (ctx != null && ctx.menu != null && ctx.menu.page_size > 0)
        ? ctx.menu.page_size
        : 5;
  }

  public static boolean isMenuLastPage() {
    RimeContext ctx = mContext;
    return !isComposing() || ctx == null || ctx.menu == null
        || ctx.menu.num_candidates == 0 || ctx.menu.is_last_page;
  }

  public static boolean hasLeft() {
    RimeContext ctx = mContext;
    return isComposing() && ctx != null && ctx.menu != null
        && ctx.menu.num_candidates != 0 && ctx.menu.page_no != 0;
  }

  public static boolean hasRight() {
    RimeContext ctx = mContext;
    return isComposing() && ctx != null && ctx.menu != null
        && ctx.menu.num_candidates != 0 && !ctx.menu.is_last_page;
  }

  public static boolean isPaging() {
    return hasLeft();
  }

  public static boolean isComposing() {
    RimeStatus st = mStatus;
    return st != null && st.is_composing;
  }

  public static boolean isAsciiMode() {
    RimeStatus st = mStatus;
    return st != null && st.is_ascii_mode;
  }

  public static String getRawPreedit() {
    RimeContext ctx = mContext;
    return ctx == null || ctx.composition == null ? "" : ctx.composition.preedit;
  }

  public static RimeComposition getComposition() {
    RimeContext ctx = mContext;
    if (ctx == null) return null;
    RimeComposition composition = ctx.composition;
    // 12 鍵方案的 preedit 是「鍵碼」，schema 的 preedit_format 反推拼音不可靠
    // （一個碼對應多個字母），這裡改用字典反查音節，切不出來就維持原樣。
    if (composition != null
        && composition.preedit != null
        && isTwelveKeySchema()) {
      // 12 鍵 preedit 的顯示規則在 PreeditPresentation（綁定快照 + 緩存），
      // 解碼/改寫在 TwelveKeyPreedit；讀音取「候選條第一條」優先、引擎 menu 第一條兜底，
      // 保留已選文字與前綴、尾部碼段轉拼音、按下的鍵全部顯示。
      RimeCandidate[] cs = ctx.getCandidates();
      String engineText = (cs != null && cs.length > 0) ? cs[0].text : null;
      String engineComment = (cs != null && cs.length > 0) ? cs[0].comment : null;
      String decoded = com.hazukieq.hkrime.core.multikey.PreeditPresentation.INSTANCE.render(
          composition.preedit, RimeGetInput(), engineText, engineComment);
      if (com.hazukieq.hkrime.util.DiagLog.INSTANCE.getVerbose()) {
        com.hazukieq.hkrime.util.DiagLog.INSTANCE.d(
            "preedit",
            "raw=[" + composition.preedit + "] engine=[" + engineText + "/" + engineComment
                + "] decoded=[" + decoded + "]"
        );
      }
      if (decoded != null && !decoded.equals(composition.preedit)) {
        // 只改「返回給 UI 的副本」：mContext.composition 是 librime context 的鏡像，
        // 寫回去會讓下一次讀到的 raw 已經是被改寫過的拼音，也會讓 getCompositionPrefix()
        // 之類的調用看到殘留。
        RimeComposition rewritten = composition.copy();
        rewritten.preedit = decoded;
        rewritten.normalizeAfterRewrite();
        return rewritten;
      }
    } else if (composition != null && composition.preedit != null) {
      String rawInput = RimeGetInput();
      if (rawInput != null && rawInput.indexOf('\'') >= 0) {
        String restored = TwelveKeyPreedit.restoreDelimiters(composition.preedit, rawInput);
        if (restored != null && !restored.equals(composition.preedit)) {
          RimeComposition rewritten = composition.copy();
          rewritten.preedit = restored;
          rewritten.normalizeAfterRewrite();
          return rewritten;
        }
      }
    }
    return composition;
  }

  /**
   * 12 鍵：librime preedit 裡「已選中的前綴」（如 `咧le` 的 `咧`）。
   *
   * 12 鍵多音節輸入時，選中一段的字不會立刻 commit，而是留在 librime 的 context 裡，
   * preedit 呈 `已選字 + 剩餘碼`。嵌入式預覽要把這段前綴也顯示出來，否則選中的字會「消失」。
   */
  public static String getCompositionPrefix() {
    RimeContext ctx = mContext;
    if (ctx == null || ctx.composition == null) return "";
    return TwelveKeyPreedit.INSTANCE.compositionPrefix(ctx.composition.preedit);
  }

  public static String getCompositionText() {
    RimeComposition composition = getComposition();
    return (composition == null || composition.preedit == null) ? "" : composition.preedit;
  }

  public static String getComposingText() {
    RimeContext ctx = mContext;
    if (ctx == null || ctx.commit_text_preview == null) return "";
    return ctx.commit_text_preview;
  }

  public Rime(Context context, boolean full_check) {
    appContext = context == null ? null : context.getApplicationContext();
    // 必須在 init() 之前發布 self，防止 init() 內部的 Notification 回調重入 Rime.get() 造成無限遞歸。
    self = this;
    init(full_check);
  }

  private static void notifyRejectedSchema(@NonNull String message) {
    final android.os.Handler handler = new android.os.Handler(android.os.Looper.getMainLooper());
    handler.post(() -> com.blankj.utilcode.util.ToastUtils.showLong(message));
  }

  private static void initSchema() {
    mSchemaList = get_schema_list();
    String schema_id = getSchemaId();
    if (!isEmpty(schema_id)) {
      com.hazukieq.hkrime.util.SchemaSpecValidator.ValidationResult validation =
          com.hazukieq.hkrime.util.SchemaSpecValidator.logAndCheckLoaded(schema_id);
      if (!validation.getValid()) {
        notifyRejectedSchema(validation.formatMessage());
        String fallbackId = null;
        if (mSchemaList != null) {
          for (Object o : mSchemaList) {
            if (!(o instanceof Map<?, ?>)) continue;
            Map<?, ?> m = (Map<?, ?>) o;
            Object idObj = m.get("schema_id");
            String candidate = idObj != null ? idObj.toString() : "";
            if (!candidate.isEmpty()
                && !candidate.equals(schema_id)
                && com.hazukieq.hkrime.util.SchemaSpecValidator.logAndCheckLoaded(candidate).getValid()) {
              fallbackId = candidate;
              break;
            }
          }
        }
        if (fallbackId != null && select_schema(fallbackId)) {
          schema_id = getSchemaId();
        } else {
          Timber.e("initSchema: no compliant schema available, refusing legacy %s", schema_id);
          schema_id = ".default";
        }
      }
    }
    Timber.d("initSchema() RimeSchema");
    // librime 每次切換方案都會重建 Engine 實例，先前已預熱的快取失效，必須重置以允許新方案再次後台預熱。
    sWarmedSchema = null;
    mSchema = new RimeSchema(schema_id);
    if (schema_id != null && !schema_id.isEmpty() && !".default".equals(schema_id)) {
      try {
        AppPrefs.General general = AppPrefs.defaultInstance().getGeneral();
        if (!schema_id.equals(general.getLastActiveSchemaId())) {
          general.setLastActiveSchemaId(schema_id);
        }
        String kbType = getSchemaKeyboardType(schema_id);
        if (kbType != null && !kbType.equals(general.getLastActiveKeyboardType())) {
          general.setLastActiveKeyboardType(kbType);
        }
        List<String> compatTypes = getSchemaCompatibleKeyboardTypes(schema_id);
        boolean hwSupported =
            compatTypes.contains(com.hazukieq.hkrime.data.KeyboardLayoutResolver.TYPE_QWERTY)
                || compatTypes.contains(com.hazukieq.hkrime.data.KeyboardLayoutResolver.TYPE_WUBI);
        if (hwSupported != general.getLastActiveHardwareSupported()) {
          general.setLastActiveHardwareSupported(hwSupported);
        }
      } catch (Throwable ignored) {
      }
    }
    if (!isHardwareModeActive()) {
      com.hazukieq.hkrime.core.twelvekey.TwelveKeyPreedit.updatePhonology(
          com.hazukieq.hkrime.core.multikey.PhonologySpec.fromJson(get_phonology_spec()));
    }
    if (isOnMessage()) {
      // 正在 librime Service::Notify 回調內（持有非遞歸 Service::mutex_）：
      // 同步調用 set_option 會再次觸發 Service::Notify 造成主線程自死鎖，延後到主線程下一幀執行。
      new android.os.Handler(android.os.Looper.getMainLooper()).post(Rime::syncGlobalSwitches);
    } else {
      syncGlobalSwitchesLocked(schema_id);
    }
    Timber.d("initSchema() getStatus");
    getStatus();
    Timber.d("initSchema() done");
  }

  /** 将 App 全局「候选增强/转换」设置同步到 librime 会话选项（简繁/Emoji/颜文字/自定义短语）。 */
  public static void syncGlobalSwitches() {
    synchronized (ENGINE_LOCK) {
      if (!isEngineReady()) return;
      syncGlobalSwitchesLocked(getSchemaId());
      getStatus();
    }
  }

  private static void setOptionIfChanged(String name, boolean want) {
    if (get_option(name) != want) {
      set_option(name, want);
    }
  }

  private static void syncGlobalSwitchesLocked(String schemaId) {
    try {
      com.hazukieq.hkrime.data.AppPrefs.Keyboard kb =
          com.hazukieq.hkrime.data.AppPrefs.defaultInstance().getKeyboard();
      boolean wantTrad = kb.getGlobalTraditionalOutput();
      Object scriptObj = !isEmpty(schemaId) ? getSchemaValueCached(schemaId, "lexicon/script") : null;
      String dictScript = scriptObj != null ? scriptObj.toString().trim() : "hans";
      boolean dictIsHant = "hant".equalsIgnoreCase(dictScript);
      boolean needScriptConvert = (wantTrad && !dictIsHant) || (!wantTrad && dictIsHant);
      setOptionIfChanged("global_script_convert", needScriptConvert);
      setOptionIfChanged("global_emoji", kb.getGlobalEmojiEnabled());
      setOptionIfChanged("global_ywz", kb.getGlobalYwzEnabled());
      setOptionIfChanged("global_custom_phrase", kb.getGlobalCustomPhraseEnabled());
      setOptionIfChanged("hkrime_grammar_off", !kb.isSchemaGrammarEnabled(schemaId));
      setOptionIfChanged("onct_fuzzy_m_n", kb.getOnctFuzzyMN());
      setOptionIfChanged("onct_fuzzy_p_t", kb.getOnctFuzzyPT());
      setOptionIfChanged("onct_fuzzy_n_ng", kb.getOnctFuzzyNNg());
      setOptionIfChanged("onct_corrections", kb.getOnctCorrections());
      String customRules = kb.getOnctCustomRules();
      String wantRules = customRules != null ? customRules : "";
      String curRules = get_property("onct_custom_rules");
      if (!wantRules.equals(curRules != null ? curRules : "")) {
        set_property("onct_custom_rules", wantRules);
      }
    } catch (Throwable t) {
      Timber.w(t, "syncGlobalSwitchesLocked skipped");
    }
  }

  @SuppressWarnings("UnusedReturnValue")
  private static boolean getStatus() {
    synchronized (ENGINE_LOCK) {
      RimeSchema schema = mSchema;
      if (schema == null || mSchemaList == null) return false;
      schema.getValue();
      RimeStatus next = new RimeStatus();
      boolean ok = get_status(next);
      if (ok) {
        mStatus = next;
      }
      return ok;
    }
  }

  private static void init(boolean full_check) {
    clearSchemaConfigCache();
    String methodName =
        "\t<TrimeInit>\t" + Thread.currentThread().getStackTrace()[2].getMethodName() + "\t";
    Timber.d(methodName);
    mOnMessage.set(Boolean.FALSE);
    final AppPrefs appPrefs = AppPrefs.defaultInstance();
    final String sharedDataDir = appPrefs.getConf().getSharedDataDir();
    final String userDataDir = appPrefs.getConf().getUserDataDir();

    Timber.d(methodName + "setup");
    // Initialize librime APIs
    setup(sharedDataDir, userDataDir);
    Timber.d(methodName + "initlialize");
    initialize(sharedDataDir, userDataDir);

    Timber.d(methodName + "check");
    check(full_check);
    Timber.d(methodName + "set_notification_handler");
    set_notification_handler();
    if (maintenancePending) {
      // 維護在背景跑：先不建 session，避免 librime 在維護模式下建 session 失敗。
      // UI 側對「無方案」的調用都做了 null/空值的保護（getSchemaId 返回 .default 等）。
      mSchemaList = java.util.Collections.emptyList();
      Timber.w("Rime.init: maintenance pending, deferred session creation");
      return;
    }
    if (!find_session()) {
      if (create_session() == 0) {
        Timber.wtf("Error creating rime session");
        return;
      }
    }
    Timber.d(methodName + "initSchema");
    initSchema();
    if (!maintenancePending) {
      warmupEngineAsync();
    }

    Timber.d(methodName + "finish");
  }

  private static volatile String sWarmedSchema = null;

  /**
   * 后台真预热引擎：通过主线程 MessageQueue.IdleHandler 在首帧/启动消息队列空闲的精准时刻触发
   * （无固定 sleep 魔法数，快机零空等、慢机绝不与主线程抢 ENGINE_LOCK）。
   * 按当前方案真实输入路径（多键走 push_token_key，26 键走 process_key）先触发
   * enumerate_candidates_packed(64) + get_context() 完成 Translator / ONCT / table.bin /
   * userdb / .gram / OpenCC 全部惰性冷加载，最后再 clear_composition()，彻底消除首键卡顿。
   */
  public static void warmupEngineAsync() {
    final android.os.Looper mainLooper = android.os.Looper.getMainLooper();
    if (mainLooper == null) {
      startWarmupThread();
      return;
    }
    final Runnable registerIdle = () ->
        android.os.Looper.myQueue().addIdleHandler(() -> {
          startWarmupThread();
          return false; // 僅觸發一次即自動移除
        });
    if (android.os.Looper.myLooper() == mainLooper) {
      registerIdle.run();
    } else {
      new android.os.Handler(mainLooper).post(registerIdle);
    }
  }

  private static void startWarmupThread() {
    final Thread t =
        new Thread(
            () -> {
              final long t0 = System.nanoTime();
              synchronized (ENGINE_LOCK) {
                try {
                  if (!isEngineReady()) return;
                  final String sid = getSchemaId();
                  if (sid == null || sid.isEmpty() || ".default".equals(sid) || sid.equals(sWarmedSchema)) {
                    return;
                  }
                  if (isComposing() || get_option("ascii_mode")) return;
                  Object autoSelect = getSchemaValueCached(sid, "speller/auto_select");
                  if (Boolean.TRUE.equals(autoSelect)
                      || (autoSelect != null && "true".equalsIgnoreCase(autoSelect.toString()))) {
                    sWarmedSchema = sid;
                    return;
                  }
                  boolean pushed;
                  int packedLen = 0;
                  // 統一使用單鍵探針預熱詞典/ONCT/OpenCC/.gram/userdb，絕不向 token_bindings_ 寫入偽造的多鍵句柄
                  // （否則會污染 9 鍵 / 12 鍵 / 自定義多鍵鍵盤的音素句柄映射）。
                  char probeChar =
                      com.hazukieq.hkrime.data.KeyboardLayoutResolver.capabilitiesOf(
                              getSchemaKeyboardType(sid))
                          .getWarmupProbeChar();
                  pushed = process_key(probeChar, 0);
                  if (pushed) {
                    // 關鍵：必須在 clear_composition() 之前枚舉候選與讀上下文，
                    // 否則 librime 的惰性 Menu::Prepare / OpenCC / .gram / userdb 完全不會觸發！
                    try {
                      String packed = enumerate_candidates_packed(16);
                      packedLen = packed != null ? packed.length() : 0;
                    } catch (Throwable ignored) {
                    }
                    RimeContext warmCtx = new RimeContext();
                    get_context(warmCtx);
                    clear_composition();
                  }
                  RimeContext cleanCtx = new RimeContext();
                  if (get_context(cleanCtx)) mContext = cleanCtx;
                  sWarmedSchema = sid;
                  Timber.i(
                      "Rime: engine warmup done for %s (hw=%b pushed=%b packed=%d) in %dms",
                      sid, isHardwareModeActive(), pushed, packedLen,
                      (System.nanoTime() - t0) / 1_000_000);
                } catch (Throwable e) {
                  Timber.w(e, "Rime: engine warmup failed");
                }
              }
            },
            "rime-warmup");
    t.setDaemon(true);
    t.start();
  }

  /** 背景執行維護，完成後回主線程補建 session / 重讀方案 / 讓輸入法重綁鍵盤。 */
  private static void runMaintenanceInBackground() {
    final long t0 = System.nanoTime();
    try {
      join_maintenance_thread();
      Timber.i("Rime: background maintenance finished in %dms",
          (System.nanoTime() - t0) / 1_000_000);
    } catch (Throwable e) {
      Timber.e(e, "Rime: background maintenance failed");
    }
    final android.os.Handler handler = new android.os.Handler(android.os.Looper.getMainLooper());
    handler.post(() -> {
      synchronized (ENGINE_LOCK) {
        try {
          if (self == null) return;
          if (!find_session() && create_session() == 0) {
            Timber.wtf("Rime: create session failed after maintenance");
            return;
          }
          // 必須先清除 maintenancePending 再調用 initSchema()，否則 initSchema() 內部
          // getSchemaId() 會誤返 ".default" 導致 mSchema 與全局開關初始化錯位。
          maintenancePending = false;
          initSchema();
          keyboardRebindPending = true;
          Timber.i("Rime: re-initialized after background maintenance (schema=%s)", getSchemaId());
        } catch (Throwable e) {
          Timber.e(e, "Rime: re-init after maintenance failed");
          return;
        }
      }
      warmupEngineAsync();
      rebindKeyboardWhenServiceReady(0);
    });
  }

  /**
   * 背景維護結束時，輸入法服務常常還沒 onCreate 完（Trime.getServiceOrNull() 為 null，
   * 或 IME 配置還沒建）。輪詢重試直到服務可用再重綁鍵盤，否則鍵盤會停在
   * 「schema=.default」解析出來的 default 布局（26 鍵），要重啟輸入法才恢復。
   */
  private static void rebindKeyboardWhenServiceReady(final int attempt) {
    if (attempt > 40) {
      Timber.w("Rime: give up rebinding keyboard (service not ready)");
      return;
    }
    final Trime trime = Trime.getServiceOrNull();
    if (trime != null && trime.isInputViewReady()) {
      try {
        trime.initKeyboard();
      } catch (Throwable e) {
        Timber.w(e, "Rime: rebind keyboard failed");
      }
      keyboardRebindPending = false;
      Timber.i("Rime: keyboard rebound after background maintenance (attempt=%d)", attempt);
      return;
    }
    final android.os.Handler handler = new android.os.Handler(android.os.Looper.getMainLooper());
    handler.postDelayed(() -> rebindKeyboardWhenServiceReady(attempt + 1), 150);
  }

  /** 取走「需要重綁鍵盤」標記（一次性）。 */
  public static boolean consumeKeyboardRebindPending() {
    if (!keyboardRebindPending) return false;
    keyboardRebindPending = false;
    return true;
  }

  public static void destroy() {
    if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper() && maintenancePending) {
      // 主線程絕不直接 finalize1() 撞正在運行的維護線程（會造成 native UAF），改派後台安全收尾。
      Timber.w("Rime.destroy: maintenance still running, deferring destroy to background thread");
      Thread t = new Thread(Rime::destroy, "rime-destroy");
      t.setDaemon(true);
      t.start();
      return;
    }
    if (android.os.Looper.myLooper() != android.os.Looper.getMainLooper()) {
      // 等在途維護/修復線程收尾再銷毀，避免同進程兩條線程併發搶 LevelDB LOCK 導致 userdb 假死。
      join_maintenance_thread();
    }
    synchronized (ENGINE_LOCK) {
      maintenancePending = false;
      destroy_session();
      finalize1();
      self = null;
      mSchema = null;
      mSchemaList = null;
      mContext = new RimeContext();
      mStatus = new RimeStatus();
      mCommit = new RimeCommit();
    }
  }

  public static String getCommitText() {
    RimeCommit c = mCommit;
    return c == null ? null : c.text;
  }

  public static boolean getCommit() {
    synchronized (ENGINE_LOCK) {
      if (!isEngineReady()) return false;
      RimeCommit next = new RimeCommit();
      boolean ok = get_commit(next);
      if (ok) {
        mCommit = next;
      }
      return ok;
    }
  }

  public static void getContexts() {
    // session 非線程安全，按鍵、上下文讀取與後台枚舉共用 ENGINE_LOCK。
    // 使用不可變快照替換（Copy-On-Write），確保主線程繪製不會讀到半更新的 mContext/mStatus。
    synchronized (ENGINE_LOCK) {
      RimeContext next = new RimeContext();
      if (get_context(next)) {
        mContext = next;
      }
      getStatus();
    }
  }

  public static boolean isVoidKeycode(int keycode) {
    int XK_VoidSymbol = 0xffffff;
    return keycode <= 0 || keycode == XK_VoidSymbol;
  }

  // KeyProcess 调用JNI方法发送keycode和mask
  private static boolean onKey(int keycode, int mask) {
    if (!isEngineReady()) return false; // 延後維護/部署期間 fast-fail，絕不阻塞主線程等鎖
    synchronized (ENGINE_LOCK) {
      if (!isEngineReady()) return false;
      if (isVoidKeycode(keycode)) return false;
      final boolean b = process_key(keycode, mask);
      // 抬手事件（META_RELEASE_ON）若未被引擎消費，跳過無意義的 getContexts()；
      // 但修飾鍵（Shift/Ctrl/Alt/Meta，0xFFE1..0xFFEE）釋放會觸發 ascii_composer 切換中英文並返回 false，必須刷新上下文。
      final boolean isModifierKey = keycode >= 0xffe1 && keycode <= 0xffee;
      if (!b && (mask & META_RELEASE_ON) != 0 && !isModifierKey) {
        return false;
      }
      getContexts();
      return b;
    }
  }

  // KeyProcess 调用JNI方法发送keycode和mask
  public static boolean onKey(int[] event) {
    if (event != null && event.length == 2) return onKey(event[0], event[1]);
    return false;
  }

  public static boolean isValidText(CharSequence text) {
    if (text == null || text.length() == 0) return false;
    int ch = text.toString().codePointAt(0);
    return ch >= 0x20 && ch < 0x80;
  }

  public static boolean onText(CharSequence text) {
    if (!isEngineReady()) return false; // 延後維護/部署期間 fast-fail，不阻塞主線程等鎖
    if (!isValidText(text)) return false;
    synchronized (ENGINE_LOCK) {
      if (!isEngineReady()) return false;
      boolean b = simulate_key_sequence(text.toString().replace("{}", "{braceleft}{braceright}"));
      Timber.i("simulate key sequence = %s, input = %s", b, text);
      getContexts();
      return b;
    }
  }

  /** [hkrime] 原生多鍵按鍵分發：把按鍵的語義音素集直接送給引擎，不經 ASCII 佔位或 xlit。 */
  public static boolean pushTokenKey(@NonNull String[] tokens) {
    synchronized (ENGINE_LOCK) {
      if (!isEngineReady() || tokens.length == 0) return false;
      boolean ok = push_token_key(tokens);
      getContexts();
      return ok;
    }
  }

  /** [hkrime] 細化指定碼位上的候選音素集（保留同會話其餘碼位）。 */
  public static boolean narrowTokenAtom(int index, @NonNull String[] tokens) {
    synchronized (ENGINE_LOCK) {
      if (!isEngineReady() || index < 0 || tokens.length == 0) return false;
      boolean ok = narrow_token_atom(index, tokens);
      getContexts();
      return ok;
    }
  }

  /** [hkrime] 使用會話內部句柄串恢復待選輸入與對應音素集（部分選字後重放剩餘碼）。 */
  public static boolean setTokenInput(@NonNull String handles) {
    synchronized (ENGINE_LOCK) {
      if (!isEngineReady()) return false;
      boolean ok = set_token_input(handles);
      getContexts();
      return ok;
    }
  }

  /** [hkrime] 讀取當前方案由引擎編譯好的語音學規格（JSON，單一事實源，App 側不再重複解析 YAML）。 */
  @NonNull
  public static String getPhonologySpecJson() {
    synchronized (ENGINE_LOCK) {
      if (!isEngineReady()) return "";
      String s = get_phonology_spec();
      return s == null ? "" : s;
    }
  }

  /** [hkrime] 讀取當前引擎會話自動分配的「內部句柄 → 音素集」映射表。 */
  @NonNull
  public static Map<Character, List<String>> getTokenBindings() {
    synchronized (ENGINE_LOCK) {
      if (!isEngineReady()) return java.util.Collections.emptyMap();
      String packed = get_token_bindings();
      if (packed == null || packed.isEmpty()) return java.util.Collections.emptyMap();
      Map<Character, List<String>> out = new java.util.LinkedHashMap<>();
      String[] entries = packed.split("\u0002");
      for (String entry : entries) {
        if (entry.isEmpty()) continue;
        String[] parts = entry.split("\u0001");
        if (parts.length < 2 || parts[0].isEmpty()) continue;
        char handle = parts[0].charAt(0);
        List<String> atoms = new ArrayList<>(parts.length - 1);
        for (int i = 1; i < parts.length; i++) {
          if (!parts[i].isEmpty()) atoms.add(parts[i]);
        }
        if (!atoms.isEmpty()) out.put(handle, atoms);
      }
      return out;
    }
  }

  public static boolean isMultiKeySpeller() {
    if (isHardwareModeActive()) return false;
    String schemaId = getSchemaId();
    Object v = getSchemaValueCached(schemaId, "speller/multi_key");
    if (v instanceof Boolean) return (Boolean) v;
    if (v != null) return Boolean.parseBoolean(v.toString());
    Object pm = getSchemaValueCached(schemaId, "phonology/constraints/multi_key");
    if (pm instanceof Boolean) return (Boolean) pm;
    if (pm != null) {
      String s = pm.toString().trim();
      if ("true".equalsIgnoreCase(s)) return true;
      if ("false".equalsIgnoreCase(s)) return false;
    }
    if (getSchemaValueCached(schemaId, "phonology") != null) {
      Boolean override = activeMultiKeyKeyboardOverride;
      if (override != null) return override;
      Object kb = getSchemaValueCached(schemaId, "keyboard/type");
      if (kb != null) {
        String t = kb.toString().trim();
        return "12key".equals(t) || "9key".equals(t);
      }
    }
    return false;
  }

  @NonNull
  @SuppressWarnings("unchecked")
  public static List<String> getSchemaSuffixOnly() {
    String schemaId = getSchemaId();
    Object v = getSchemaValueCached(schemaId, "phonology/finals/suffix_only");
    if (v == null) {
      v = getSchemaValueCached(schemaId, "speller/suffix_only");
    }
    if (v instanceof List<?>) {
      List<?> raw = (List<?>) v;
      List<String> out = new ArrayList<>(raw.size());
      for (Object item : raw) {
        if (item != null) {
          String s = item.toString().trim();
          if (!s.isEmpty()) out.add(s);
        }
      }
      return out;
    }
    return java.util.Collections.emptyList();
  }

  /**
   * 候選條數據源。方案開關不再渲染到候選區（改由候選條左側 ☰ 菜單提供），
   * 因此這裡永遠返回真正的候選；未組字時為空，候選條顯示 ☰ / 配色 / ⌄。
   */
  public static RimeCandidate[] getCandidates() {
    return mContext.getCandidates();
  }

  public static RimeCandidate[] getCandidatesWithoutSwitch() {
    if (isComposing()) return mContext.getCandidates();
    return null;
  }

  public static String[] getSelectLabels() {
    if (mContext != null && mContext.size() > 0) {
      if (mContext.select_labels != null) return mContext.select_labels;
      if (mContext.menu.select_keys != null) return mContext.menu.select_keys.split("\\B");
      int n = mContext.size();
      String[] labels = new String[n];
      for (int i = 0; i < n; i++) {
        labels[i] = String.valueOf((i + 1) % 10);
      }
      return labels;
    }
    return null;
  }

  public static int getCandHighlightIndex() {
    return isComposing() ? mContext.menu.highlighted_candidate_index : -1;
  }

  public static boolean commitComposition() {
    if (!isEngineReady()) return false;
    synchronized (ENGINE_LOCK) {
      if (!isEngineReady()) return false;
      boolean b = commit_composition();
      getContexts();
      return b;
    }
  }

  public static void clearComposition() {
    if (!isEngineReady()) return;
    synchronized (ENGINE_LOCK) {
      if (!isEngineReady()) return;
      clear_composition();
      getContexts();
    }
  }

  public static boolean selectCandidate(int index) {
    if (!isEngineReady()) return false;
    synchronized (ENGINE_LOCK) {
      if (!isEngineReady()) return false;
      boolean b = select_candidate_on_current_page(index);
      getContexts();
      return b;
    }
  }

  public static boolean deleteCandidate(int index) {
    if (!isEngineReady()) return false;
    synchronized (ENGINE_LOCK) {
      if (!isEngineReady()) return false;
      boolean b = delete_candidate_on_current_page(index);
      getContexts();
      return b;
    }
  }

  public static void setOption(String option, boolean value) {
    if (isOnMessage() || option == null) return;
    synchronized (ENGINE_LOCK) {
      if (!isEngineReady()) return;
      if (get_option(option) == value) return;
      set_option(option, value);
    }
  }

  public static boolean getOption(String option) {
    if (option == null) return false;
    synchronized (ENGINE_LOCK) {
      if (!isEngineReady()) return false;
      return get_option(option);
    }
  }

  public static void toggleOption(String option) {
    synchronized (ENGINE_LOCK) {
      boolean b = getOption(option);
      setOption(option, !b);
    }
  }

  public static void toggleOption(int i) {
    synchronized (ENGINE_LOCK) {
      RimeSchema schema = mSchema;
      if (schema == null) return; // 延後維護期間沒有 schema
      schema.toggleOption(i);
    }
  }

  /** ☰ 菜單：方案開關的「當前 → 下一個」列表；沒有開關時返回空數組。 */
  public static String[] getSchemaSwitchLabels() {
    RimeSchema schema = mSchema;
    return schema == null ? new String[0] : schema.getSwitchLabels();
  }

  /** 方案開關對話框的行標籤（明確顯示「當前/切到」，見 Schema#getSwitchDialogLabels）。 */
  public static String[] getSchemaSwitchDialogLabels() {
    RimeSchema schema = mSchema;
    return schema == null ? new String[0] : schema.getSwitchDialogLabels();
  }

  public static void setProperty(String prop, String value) {
    if (isOnMessage() || prop == null) return;
    synchronized (ENGINE_LOCK) {
      if (!isEngineReady()) return;
      String want = value != null ? value : "";
      String current = get_property(prop);
      if (want.equals(current != null ? current : "")) return;
      set_property(prop, want);
    }
  }

  public static String getProperty(String prop) {
    if (prop == null) return null;
    synchronized (ENGINE_LOCK) {
      if (!isEngineReady()) return null;
      return get_property(prop);
    }
  }

  public static String getSchemaId() {
    if (maintenancePending) return ".default";
    synchronized (ENGINE_LOCK) {
      final String schema = get_current_schema();
      // 維護被延後時還沒有 session，native 返回 null：統一成 .default（= 無方案），
      // 讓 isEmpty()/UI 走「無方案」分支而不是 NPE。
      return schema == null ? ".default" : schema;
    }
  }

  private static final Object SCHEMA_CACHE_NULL = new Object();
  private static final java.util.concurrent.ConcurrentHashMap<String, Object> schemaRootCache =
      new java.util.concurrent.ConcurrentHashMap<>();
  private static final java.util.concurrent.ConcurrentHashMap<String, Object> schemaValueCache =
      new java.util.concurrent.ConcurrentHashMap<>();
  private static final java.util.concurrent.ConcurrentHashMap<String, String> schemaKeyboardTypeCache =
      new java.util.concurrent.ConcurrentHashMap<>();

  /** 清空方案配置內存緩存（僅在部署 / 重新初始化引擎時調用）。 */
  public static void clearSchemaConfigCache() {
    schemaRootCache.clear();
    schemaValueCache.clear();
    schemaKeyboardTypeCache.clear();
  }

  private static Object lookupPathInMap(Map<?, ?> root, String key) {
    if (key.isEmpty()) return root;
    Object cur = root;
    int start = 0;
    int len = key.length();
    while (start <= len) {
      int slash = key.indexOf('/', start);
      String seg = slash < 0 ? key.substring(start) : key.substring(start, slash);
      if (!seg.isEmpty()) {
        if (!(cur instanceof Map<?, ?>)) return null;
        cur = ((Map<?, ?>) cur).get(seg);
        if (cur == null) return null;
      }
      if (slash < 0) break;
      start = slash + 1;
    }
    return cur;
  }

  /**
   * 帶整檔內存緩存的方案配置讀取：每個 `schemaId` 整個進程週期內僅調用一次 `RimeSchemaOpen`
   * 拉取完整根 Map，所有子路徑（`keyboard/type`、`compatible_types`、`phonology`、`table` 等）
   * 全部在 JVM 內存 O(1) 解析，徹底消除查詢多鍵時反覆觸發臨時 `SchemaCompiler`。
   */
  public static Object getSchemaValueCached(String schemaId, String key) {
    if (schemaId == null || schemaId.isEmpty() || ".default".equals(schemaId) || key == null) {
      return null;
    }
    String cacheKey = schemaId + '\u0000' + key;
    Object cached = schemaValueCache.get(cacheKey);
    if (cached != null) {
      return cached == SCHEMA_CACHE_NULL ? null : cached;
    }
    Object root = schemaRootCache.get(schemaId);
    if (root == null) {
      Object loaded = null;
      try {
        loaded = schema_get_value(schemaId, "");
      } catch (Throwable ignored) {
      }
      root = (loaded instanceof Map<?, ?>) ? loaded : SCHEMA_CACHE_NULL;
      if (schemaRootCache.size() >= 32) {
        clearSchemaConfigCache();
      }
      schemaRootCache.put(schemaId, root);
    }
    Object value = null;
    if (root instanceof Map<?, ?>) {
      value = lookupPathInMap((Map<?, ?>) root, key);
    } else {
      try {
        value = schema_get_value(schemaId, key);
      } catch (Throwable ignored) {
      }
    }
    schemaValueCache.put(cacheKey, value != null ? value : SCHEMA_CACHE_NULL);
    return value;
  }

  /**
   * 讀取方案聲明的 `keyboard/type`（如 `12key`、`qwerty`、`9key`、`wubi`、`stroke`）；
   * 未顯式聲明時由 [KeyboardLayoutResolver.inferSchemaType] 自動適配常見方案（如霧凇 `t9` → `9key`）。
   * 結果按 `schemaId` 緩存，避免每次按鍵反覆打開並解析磁盤上的 `*.schema.yaml`。
   */
  public static String getSchemaKeyboardType(String schemaId) {
    if (schemaId == null || schemaId.isEmpty() || ".default".equals(schemaId)) {
      return com.hazukieq.hkrime.data.KeyboardLayoutResolver.TYPE_QWERTY;
    }
    String cached = schemaKeyboardTypeCache.get(schemaId);
    if (cached != null) return cached;
    Object v = getSchemaValueCached(schemaId, "keyboard/type");
    String declared = v != null ? v.toString() : null;
    String resolved = com.hazukieq.hkrime.data.KeyboardLayoutResolver.inferSchemaType(schemaId, declared);
    schemaKeyboardTypeCache.put(schemaId, resolved);
    return resolved;
  }

  private static volatile Boolean activeMultiKeyKeyboardOverride = null;

  public static void setActiveMultiKeyKeyboard(Boolean multiKey) {
    activeMultiKeyKeyboardOverride = multiKey;
  }

  public static List<String> getSchemaCompatibleKeyboardTypes(String schemaId) {
    List<String> out = new ArrayList<>();
    String primary = getSchemaKeyboardType(schemaId);
    out.add(primary);
    if (schemaId != null && !schemaId.isEmpty() && !".default".equals(schemaId)) {
      Object v = getSchemaValueCached(schemaId, "keyboard/compatible_types");
      if (v instanceof List<?>) {
        for (Object item : (List<?>) v) {
          if (item != null) {
            String t = com.hazukieq.hkrime.data.KeyboardLayoutResolver.normalizeType(item.toString());
            if (!out.contains(t)) out.add(t);
          }
        }
      }
    }
    return out;
  }

  /** 當前是否處於物理鍵盤接手模式（單一事實源，防止觸屏 12 鍵鏈路侵入外設 26 鍵輸入）。 */
  public static boolean isHardwareModeActive() {
    final Trime trime = Trime.getServiceOrNull();
    if (trime != null) {
      return trime.isHardwareKeyboardModeActive();
    }
    final Context ctx = appContext;
    return ctx != null
        && com.hazukieq.hkrime.ime.hardware.HardwareKeyboardController.isHardwareModeLikelyAtLaunch(
            ctx);
  }

  public static boolean isTwelveKeySchema() {
    if (isHardwareModeActive()) return false;
    Boolean override = activeMultiKeyKeyboardOverride;
    if (override != null) return override;
    return com.hazukieq.hkrime.data.KeyboardLayoutResolver.capabilitiesOf(
        getSchemaKeyboardType(getSchemaId())).getUseTwelveKeySession();
  }

  private static boolean isEmpty(@NonNull String s) {
    return s.contentEquals(".default"); // 無方案
  }

  public static boolean isEmpty() {
    return isEmpty(getSchemaId());
  }

  public static String[] getSchemaNames() {
    if (mSchemaList == null) return new String[0];
    int n = mSchemaList.size();
    String[] names = new String[n];
    int i = 0;
    for (Object o : mSchemaList) {
      Map<?, ?> m = (Map<?, ?>) o;
      names[i++] = (String) m.get("name");
    }
    return names;
  }

  public static int getSchemaIndex() {
    if (mSchemaList == null) return 0;
    String schema_id = getSchemaId();
    int i = 0;
    for (Object o : mSchemaList) {
      Map<?, ?> m = (Map<?, ?>) o;
      if (m.get("schema_id").toString().contentEquals(schema_id)) return i;
      i++;
    }
    return 0;
  }

  public static String getSchemaName() {
    return mStatus.schema_name;
  }

  public static boolean selectSchema(String schema_id) {
    Timber.d("selectSchema() schema_id=" + schema_id);
    com.hazukieq.hkrime.util.SchemaSpecValidator.ValidationResult validation =
        com.hazukieq.hkrime.util.SchemaSpecValidator.logAndCheckLoaded(schema_id);
    if (!validation.getValid()) {
      notifyRejectedSchema(validation.formatMessage());
      return false;
    }
    synchronized (ENGINE_LOCK) {
      if (!isEngineReady()) return false;
      boolean b = select_schema(schema_id);
      getContexts();
      return b;
    }
  }

  /** 線程安全地寫入已啟用方案列表（與 ENGINE_LOCK 串行，避免與輸入/枚舉併發操作 librime 配置）。 */
  public static boolean selectSchemas(@NonNull String[] schemaIds) {
    synchronized (ENGINE_LOCK) {
      return select_schemas(schemaIds);
    }
  }

  private static volatile int sLastAppliedHardwarePageSize = -1;
  private static volatile String sLastAppliedHardwarePageSchema = null;

  /**
   * 物理鍵盤模式專用：將用戶設定的每頁候選數（3..9）同步到當前方案的 compiled schema
   * `menu/page_size`，讓 librime 引擎原生分頁（- / = / 1-9 / ↑ ↓）與候選窗完全一致。
   * 若當前值已一致則立即返回，零開銷。
   */
  public static void applyHardwarePageSize(int pageSize) {
    if (isOnMessage()) return; // 嚴禁在 librime Notification 回調內重入 select_schema 導致遞歸/死鎖
    final int clamped = Math.max(3, Math.min(9, pageSize));
    synchronized (ENGINE_LOCK) {
      if (!isEngineReady()) return;
      final String schemaId = getSchemaId();
      if (schemaId == null || schemaId.isEmpty() || ".default".equals(schemaId)) return;
      if (clamped == sLastAppliedHardwarePageSize && schemaId.equals(sLastAppliedHardwarePageSchema)) {
        return;
      }
      // 必須在 select_schema 之前先寫入已應用標記，防止 SchemaEvent 回調重入。
      sLastAppliedHardwarePageSize = clamped;
      sLastAppliedHardwarePageSchema = schemaId;
      if (patchCompiledPageSize(schemaId, clamped)) {
        select_schema("nill");
        select_schema(schemaId);
        getContexts();
      }
    }
  }

  private static boolean patchCompiledPageSize(String schemaId, int pageSize) {
    File file =
        new File(Rime.get_user_data_dir() + File.separator + "build", schemaId + ".schema.yaml");
    if (!file.exists()) return false;
    try {
      StringBuilder sb = new StringBuilder();
      boolean changed = false;
      String sep = System.getProperty("line.separator");
      try (BufferedReader br = new BufferedReader(new FileReader(file))) {
        String line;
        while ((line = br.readLine()) != null) {
          if (!changed && line.trim().startsWith("page_size:")) {
            String trimmedVal = line.substring(line.indexOf(':') + 1).trim();
            if (String.valueOf(pageSize).equals(trimmedVal)) {
              return false; // 已是目標值，無需重寫或重載方案
            }
            sb.append(line.substring(0, line.indexOf(':') + 1))
                .append(' ')
                .append(pageSize)
                .append(sep);
            changed = true;
          } else {
            sb.append(line).append(sep);
          }
        }
      }
      if (!changed) return false;
      try (FileWriter out = new FileWriter(file)) {
        out.write(sb.toString());
      }
      return true;
    } catch (IOException e) {
      Timber.w(e, "patchCompiledPageSize failed for %s", schemaId);
      return false;
    }
  }

  public static boolean selectSchema(int id) {
    int n = mSchemaList.size();
    if (id < 0 || id >= n) return false;
    final String schema_id = getSchemaId();
    Map<String, String> m = (Map<String, String>) mSchemaList.get(id);
    final String target = m.get("schema_id");
    if (target.contentEquals(schema_id)) return false;
    return selectSchema(target);
  }

  public static Rime get(Context context, boolean full_check) {
    Rime instance = self;
    if (instance == null) {
      synchronized (ENGINE_LOCK) {
        instance = self;
        if (instance == null) {
          if (full_check) {
            OpenCCDictManager.internalDeploy();
          }
          instance = new Rime(context, full_check);
          self = instance;
        }
      }
    }
    return instance;
  }

  public static Rime get(Context context) {
    return get(context, false);
  }

  public static String RimeGetInput() {
    synchronized (ENGINE_LOCK) {
      String s = get_input();
      return s == null ? "" : s;
    }
  }

  /**
   * 取 librime Composition 的分段（比 caret 猜測可靠）。
   *
   * @return 每個 segment 三個 int：[start, end, status]；start/end 是 input 的字節偏移，
   * status 0..3 = void/guess/selected/confirmed
   */
  public static int[] getRimeCompositionSegments() {
    synchronized (ENGINE_LOCK) {
      int[] arr = getCompositionSegments();
      return arr == null ? new int[0] : arr;
    }
  }

  /**
   * 全量候選枚舉（不受 menu/page_size 限制，走 RimeCandidateListBegin/Next/End）。
   *
   * @param maxCount 上限（建議 600；單鍵最多可達 2000+ 條）
   * @return 扁平數組 [text0, comment0, text1, comment1, ...]；未組字或無候選返回空數組。
   *     下標 i 即 {@link #select_candidate(int)} 使用的全量下標（與本數組順序一致）。
   */
  public static String[] enumerateCandidates(int maxCount) {
    synchronized (ENGINE_LOCK) {
      if (!isEngineReady()) return new String[0];
      String[] arr = enumerate_candidates(maxCount);
      return arr == null ? new String[0] : arr;
    }
  }

  /**
   * 使用 packed native 返回 text/comment/start/end/sourceComment/index，保留篩選前全局下標。
   * 兼容舊庫兩字段與五字段記錄。
   * packed 符號不可用時回退逐項枚舉。
   */
  public static List<String[]> candidatesSnapshot(int maxCount) {
    final String packed;
    synchronized (ENGINE_LOCK) {
      if (!isEngineReady()) return java.util.Collections.emptyList();
      try {
        packed = enumerate_candidates_packed(maxCount);
      } catch (UnsatisfiedLinkError e) {
        // 舊 .so（未帶 packed 符號）時退回逐條接口，避免直接崩潰。
        String[] flat = enumerateCandidates(maxCount);
        List<String[]> out = new ArrayList<>(flat.length / 2);
        for (int i = 0; i + 1 < flat.length; i += 2) {
          out.add(new String[] {flat[i], flat[i + 1]});
        }
        return out;
      }
    }
    return PackedCandidates.parse(packed);
  }

  public static int RimeGetCaretPos() {
    synchronized (ENGINE_LOCK) {
      if (!isEngineReady()) return 0;
      return get_caret_pos();
    }
  }

  public static void RimeSetCaretPos(int caret_pos) {
    synchronized (ENGINE_LOCK) {
      if (!isEngineReady()) return;
      set_caret_pos(caret_pos);
      getContexts();
    }
  }

  public static void handleRimeNotification(String message_type, String message_value) {
    mOnMessage.set(Boolean.TRUE);
    try {
      final RimeEvent event = RimeEvent.create(message_type, message_value);
      Timber.i("Notification: %s", event);
      final Trime trime = Trime.getServiceOrNull();
      if (event instanceof RimeEvent.SchemaEvent) {
        initSchema();
        if (trime != null) {
          Runnable uiWork = () -> {
            try {
              trime.initKeyboard();
              // 切換方案後在主線程空閒首幀統一走 Rime.warmupEngineAsync()（雙多鍵探針 + 候選枚舉 + 上下文），
              // 徹底消除 9 鍵 ↔ 12 鍵切換後首鍵 200ms 冷加載卡頓。
              warmupEngineAsync();
            } catch (Throwable t) {
              Timber.w(t, "Notification: initKeyboard failed");
            }
          };
          if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) {
            uiWork.run();
          } else {
            new android.os.Handler(android.os.Looper.getMainLooper()).post(uiWork);
          }
        }
        Timber.i("Notification: solve SchemaEvent");
      } else if (event instanceof RimeEvent.OptionEvent) {
        getStatus();
        getContexts(); // 切換中英文、簡繁體時更新候選
        if (trime != null && message_value != null) {
          final boolean value = !message_value.startsWith("!");
          final String option = message_value.substring(value ? 0 : 1);
          Runnable optionWork = () -> {
            if (trime.isHardwareKeyboardModeActive()) {
              // 物理鍵盤接手模式：徹底與觸屏 TextInputManager / KeyboardSwitcher / TTS 隔離
              trime.onHardwareOptionChanged(option, value);
            } else if (trime.textInputManager != null) {
              trime.textInputManager.onOptionChanged(option, value);
            }
          };
          if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) {
            optionWork.run();
          } else {
            new android.os.Handler(android.os.Looper.getMainLooper()).post(optionWork);
          }
        }
      }
    } finally {
      mOnMessage.set(Boolean.FALSE);
    }
  }

  public static String openccConvert(String line, String name) {
    if (!TextUtils.isEmpty(name)) {
      final File f = new File(DataManager.getDataDir("opencc"), name);
      if (f.exists()) return opencc_convert(line, f.getAbsolutePath());
    }
    return line;
  }

  public static void check(boolean full_check) {
    final long t0 = System.nanoTime();
    final boolean started = start_maintenance(full_check);
    final long t1 = System.nanoTime();
    final boolean maint = is_maintenance_mode();
    Timber.i(
        "Rime.check(%b): start_maintenance=%b(%dms) maintenance_mode=%b",
        full_check, started, (t1 - t0) / 1_000_000, maint);
    if (started && maint) {
      if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) {
        // 主線程不能 join：大方案維護 1~2 分鐘，會讓 UI 直接白屏假死。
        // 丟到背景線程，等它完成再補初始化（見 runMaintenanceInBackground()）。
        maintenancePending = true;
        Timber.w("Rime.check: maintenance pending -> run in background, UI keeps responsive");
        final Thread worker = new Thread(Rime::runMaintenanceInBackground, "rime-maintenance");
        worker.setDaemon(true);
        worker.start();
        return;
      }
      join_maintenance_thread();
      Timber.i("Rime.check: joined maintenance in %dms", (System.nanoTime() - t1) / 1_000_000);
    }
  }

  public static boolean syncUserData(Context context) {
    // sync 任務只排隊；銷毀 session 前必須等待維護完成並寫盤。
    get(context, false);
    boolean b = sync_user_data();
    Timber.i("syncUserData: scheduled=%b", b);
    join_maintenance_thread();
    destroy();
    get(context, true);
    return b;
  }

  // init
  public static native void setup(String shared_data_dir, String user_data_dir);

  public static native void set_notification_handler();

  // entry and exit
  public static native void initialize(String shared_data_dir, String user_data_dir);

  public static native void finalize1();

  public static native boolean start_maintenance(boolean full_check);

  /**
   * 診斷用：直接問詞典「這個音節序列（空格分隔，如 "li nak si"）建表時收進去了嗎、
   * prism 認不認這些拼寫」。只在 debug 排查用（對應 librime ProbeDictEntry）。
   */

  public static native boolean is_maintenance_mode();

  public static native void join_maintenance_thread();

  // deployment
  public static native void deployer_initialize(String shared_data_dir, String user_data_dir);

  public static native boolean prebuild();

  public static native boolean deploy();

  public static native boolean deploy_schema(String schema_file);

  public static native boolean deploy_config_file(String file_name, String version_key);

  /**
   * 部署config文件到build目录
   *
   * @param name 配置名称，不含yaml后缀
   * @param skipIfExists 启用此模式时，如build目录已经存在对应名称的文件，且大小超过10k，则不重新部署，从而节约时间
   * @return
   */
  public static boolean deploy_config_file(String name, boolean skipIfExists) {
    String file_name = name + ".yaml";
    if (skipIfExists) {
      File f = new File(Rime.get_user_data_dir() + File.separator + "build", file_name);
      if (f.exists()) {
        if (f.length() > 10000) {
          Timber.d("deploy_config_file() skip");
          return true;
        }
      } else {
        return Rime.deploy_config_file(file_name, "config_version");
      }
    }
    return Rime.deploy_config_file(file_name, "config_version");
  }

  public static native boolean sync_user_data();

  // session management
  public static native int create_session();

  public static native boolean find_session();

  public static native boolean destroy_session();

  public static native void cleanup_stale_sessions();

  public static native void cleanup_all_sessions();

  // input
  public static native boolean process_key(int keycode, int mask);

  public static native boolean commit_composition();

  public static native void clear_composition();

  // output
  public static native boolean get_commit(RimeCommit commit);

  public static native boolean get_context(RimeContext context);

  public static native boolean get_status(RimeStatus status);

  // runtime options
  public static native void set_option(String option, boolean value);

  public static native boolean get_option(String option);

  public static native void set_property(String prop, String value);

  public static native String get_property(String prop);

  public static native List get_schema_list();

  public static native String get_current_schema();

  public static native boolean select_schema(String schema_id);

  // configuration
  public static native Boolean config_get_bool(String name, String key);

  public static native boolean config_set_bool(String name, String key, boolean value);

  public static native Integer config_get_int(String name, String key);

  public static native boolean config_set_int(String name, String key, int value);

  public static native Double config_get_double(String name, String key);

  public static native boolean config_set_double(String name, String key, double value);

  public static native String config_get_string(String name, String key);

  public static native boolean config_set_string(String name, String key, String value);

  public static native int config_list_size(String name, String key);

  public static native List config_get_list(String name, String key);

  @Nullable
  public static native Map<String, Map<String, ?>> config_get_map(String name, String key);

  public static native Object config_get_value(String name, String key);

  public static native Object schema_get_value(String name, String key);

  // testing
  public static native boolean simulate_key_sequence(String key_sequence);

  public static native String get_input();

  public static native int get_caret_pos();

  public static native int[] getCompositionSegments();

  /** @see #enumerateCandidates(int) */
  public static native String[] enumerate_candidates(int maxCount);

  /** packed 版：`text\u0001comment\u0002…`，见 {@link #candidatesSnapshot(int)}。 */
  public static native String enumerate_candidates_packed(int maxCount);

  /** [hkrime] 顯式寫入原生用戶詞庫（text + 空格分隔音節讀音）。 */
  public static native boolean learn_phrase(String text, String readings);

  /** [hkrime] 將 12 鍵逐段選字序列寫入原生馬爾可夫 Bigram 轉移表。 */
  public static native boolean record_bigram_sequence(String[] words);

  /** [hkrime] 查詢原生馬爾可夫 Bigram 轉移次數（滿 2 次觸發自動升格為 userdb 整詞）。 */
  public static native int query_bigram_count(String prev, String next);

  /** [hkrime] 查詢單音節常用字（用戶詞庫優先 + 主詞典烘焙字頻降序）。 */
  public static native String[] query_syllable_chars(String syllable, int limit);

  /** [hkrime] 原生多鍵 TokenSet 輸入原語。 */
  public static native boolean push_token_key(String[] tokens);

  public static native boolean narrow_token_atom(int index, String[] tokens);

  public static native boolean set_token_input(String handles);

  public static native String get_token_bindings();

  public static native String get_phonology_spec();

  /** [hkrime] 端側輕量雙語神經精排模型（INT8 GRU + Fusion MLP，個人模型本地熱加載）。 */
  public static native boolean neural_lm_load(String modelPath);

  public static native void neural_lm_unload();

  public static native boolean neural_lm_is_loaded();

  public static native void neural_lm_record_commit(int langId, String prefix, String committedWord);

  public static native float[] neural_lm_score_candidates(
      int langId, String prefix, String[] candidates, int[] matchTypes, int[] isUserFlags, float keyAmbiguity);

  public static native void set_caret_pos(int caret_pos);

  public static native boolean select_candidate(int index);

  public static native boolean select_candidate_on_current_page(int index);

  public static native boolean delete_candidate(int index);

  public static native boolean delete_candidate_on_current_page(int index);

  public static native String get_version();

  public static native String get_librime_version();

  // module
  public static native boolean run_task(String task_name);

  public static native String get_shared_data_dir();

  public static native String get_user_data_dir();

  public static native String get_sync_dir();

  /** 診斷：本次枚舉看到的 session / begin 結果 / 候選數（排查「後台枚舉 0 條」）。 */
  public static native String debug_enumerate_info();

  public static native String get_user_id();

  // key_table
  public static native int get_modifier_by_name(String name);

  public static native int get_keycode_by_name(String name);

  // customize setting
  public static native boolean customize_bool(String name, String key, boolean value);

  public static native boolean customize_int(String name, String key, int value);

  public static native boolean customize_double(String name, String key, double value);

  public static native boolean customize_string(String name, String key, String value);

  public static native List<Map<String, String>> get_available_schema_list();

  public static native List<Map<String, String>> get_selected_schema_list();

  public static native boolean select_schemas(String[] schema_id_list);

  // opencc
  public static native String get_opencc_version();

  public static native String opencc_convert(String line, String name);

  public static native void opencc_convert_dictionary(
      String inputFileName, String outputFileName, String formatFrom, String formatTo);

  public static native String get_trime_version();
}
