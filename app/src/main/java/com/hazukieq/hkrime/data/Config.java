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

package com.hazukieq.hkrime.data;

import android.annotation.SuppressLint;
import android.content.Context;
import android.content.res.AssetManager;
import android.content.res.Resources;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.NinePatch;
import android.graphics.Rect;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.NinePatchDrawable;
import android.os.SystemClock;
import android.util.TypedValue;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import com.hazukieq.hkrime.core.Rime;
import com.hazukieq.hkrime.ime.keyboard.BuiltinKeyboards;
import com.hazukieq.hkrime.ime.keyboard.Key;
import com.hazukieq.hkrime.ui.keyboard.KeyboardJsonLoader;
import com.hazukieq.hkrime.ui.keyboard.KeyboardSpec;
import com.hazukieq.hkrime.ui.theme.ThemeJsonLoader;
import com.hazukieq.hkrime.ui.theme.ThemeMetrics;
import com.hazukieq.hkrime.ui.theme.ThemeScheme;
import com.hazukieq.hkrime.ui.theme.ThemeTokens;
import com.hazukieq.hkrime.util.AppVersionUtils;
import com.hazukieq.hkrime.util.ConfigGetter;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.FilenameFilter;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import timber.log.Timber;

/** 解析 YAML 配置文件 */
public class Config {
  // 默认的用户数据路径
  private static final String RIME = "rime";
  // private static final String TAG = "Config";

  private static Config self = null;
  private static AssetManager assetManager = null;

  private static final AppPrefs appPrefs = AppPrefs.defaultInstance();

  private static final String sharedDataDir = appPrefs.getConf().getSharedDataDir();
  private static final String userDataDir = appPrefs.getConf().getUserDataDir();

  public static synchronized Config get(Context context) {
    if (self == null) self = new Config(context);
    return self;
  }

  private Context appContext;
  private Map<?, ?> mStyle, mDefaultStyle;
  private String themeName;
  private static final String defaultName = "hakka.trime";
  private static final String FALLBACK_COLORS_CONFIG = "fallback_colors";
  private String schema_id, colorID;

  private Map<?, ?> fallbackColors;
  private Map<String, Map<String, String>> presetColorSchemes;
  private Map<String, Map<String, ?>> customKeyboards;



  public Config(@NonNull Context context) {
    this(context, false);
  }

  public Config(@NonNull Context context, boolean skipDeploy) {
    String methodName =
        "\t<TrimeInit>\t" + Thread.currentThread().getStackTrace()[2].getMethodName() + "\t";
    Timber.d(methodName);
    self = this;
    appContext = context.getApplicationContext();
    assetManager = context.getAssets();
    // 固定使用內置默認主題 hakka.trime，不再提供顯示主題切換（同時平滑覆蓋舊偏好中的 hakka_theme.trime）。
    themeName = defaultName;
    if (!defaultName.equals(appPrefs.getLooks().getSelectedTheme())) {
      appPrefs.getLooks().setSelectedTheme(defaultName);
    }

    Timber.d("%sprepareRime", methodName);
    prepareRime(context);

    Timber.d("%sinit", methodName);
    init(true);

    Timber.d("%sfinish", methodName);
  }

  public String getTheme() {
    return themeName;
  }

  public void prepareRime(Context context) {
    String methodName =
        "\t<TrimeInit>\t" + Thread.currentThread().getStackTrace()[2].getMethodName() + "\t";
    Timber.d(methodName);
    boolean isExist = new File(sharedDataDir).exists();
    boolean isOverwrite = AppVersionUtils.INSTANCE.isDifferentVersion(appPrefs);
    final String engineSentinel = "default.yaml";
    Timber.d("%scopy", methodName);
    if (isOverwrite) {
      copyFileOrDir("", true);
    } else if (isExist) {
      copyFileOrDir(new File("", engineSentinel).getPath(), false);
    } else {
      copyFileOrDir("", false);
    }
    Timber.d("%scopy2", methodName);
    while (!new File(sharedDataDir, engineSentinel).exists()) {
      SystemClock.sleep(100);
      copyFileOrDir("", isOverwrite);
    }
    // 缺失导致获取方案列表为空
    Timber.d("%scopy default.custom.yaml", methodName);
    final String defaultCustom = "default.custom.yaml";
    if (!new File(sharedDataDir, defaultCustom).exists()) {
      try {
        new File(sharedDataDir, defaultCustom).createNewFile();
      } catch (IOException e) {
        e.printStackTrace();
      }
    }
    // 從 /sdcard/rime 補充用戶學習數據，來源目錄保持只讀。
    migrateLegacyUserDict(methodName);
    // 冪等遷移舊根目錄散落文件至分層子目錄（schemas/、dicts/、models/、userdb/）。
    migrateToLayeredDirs(methodName);
    Timber.d("%sRime.get", methodName);
    if (!isExist) {
      // 首次全新安裝需要同步解壓並全量部署
      Rime.get(context, true);
    }
    // 已有數據目錄時不在 onCreate 搶佔首幀 CPU/IO；由 Trime 在鍵盤首幀繪製完成後統一觸發後台引擎初始化。
    Timber.d("%sfinish", methodName);
  }

  /**
   * 從 /sdcard/rime 補充缺失的 userdb 與 custom_phrase.txt，不覆蓋目標已有項。
   */
  private void migrateLegacyUserDict(String methodName) {
    try {
      final String legacyDir = "/sdcard/rime";
      if (userDataDir.equals(legacyDir) || sharedDataDir.equals(legacyDir)) return;
      File legacy = new File(legacyDir);
      if (!legacy.isDirectory()) return;
      File userDir = new File(userDataDir);
      if (!userDir.exists() && !userDir.mkdirs()) return;

      File[] items = legacy.listFiles();
      if (items == null) return;
      for (File src : items) {
        String n = src.getName();
        String subDir;
        if (n.endsWith(".userdb")) {
          subDir = "userdb";
        } else if (n.equals("custom_phrase.txt")) {
          subDir = "dicts";
        } else {
          continue;
        }
        File legacyDst = new File(userDir, n);
        File targetDir = new File(userDir, subDir);
        File dst = new File(targetDir, n);
        if (dst.exists() || legacyDst.exists()) continue;
        if (!targetDir.exists() && !targetDir.mkdirs()) continue;
        if (src.isDirectory()) copyDir(src, dst);
        else copyFile(src, dst);
        Timber.d("%slegacy: copied %s -> %s/", methodName, n, subDir);
      }
    } catch (Exception e) {
      Timber.e(e, "%slegacy migrate failed", methodName);
    }
  }

  /**
   * 冪等整理舊版根目錄散落文件到分層子目錄（schemas/、dicts/、models/、userdb/）。
   * 不覆蓋目標已存在的同名文件/目錄；已整理完成時僅掃描根目錄一次（< 1ms）。
   */
  private void migrateToLayeredDirs(String methodName) {
    migrateDirToLayered(methodName, new File(userDataDir));
    if (sharedDataDir != null && !sharedDataDir.equals(userDataDir)) {
      migrateDirToLayered(methodName, new File(sharedDataDir));
    }
  }

  private static String layeredSubdirFor(File f) {
    String n = f.getName();
    if (f.isDirectory()) {
      if (n.endsWith(".userdb")) return "userdb";
      if (n.equals("cn_dicts")) return "dicts";
      return null;
    }
    if (n.endsWith(".schema.yaml")) return "schemas";
    if (n.endsWith(".custom.yaml")) {
      if (n.equals("default.custom.yaml")
          || n.equals("user.custom.yaml")
          || n.equals("installation.custom.yaml")) {
        return null;
      }
      return "schemas";
    }
    if (n.endsWith(".dict.yaml")
        || n.equals("custom_phrase.txt")
        || n.equals("hakka_syllables.txt")
        || n.equals("hakka_char_freq.txt")
        || n.equals("hakka_char_rank.txt")) {
      return "dicts";
    }
    if (n.endsWith(".gram") || n.endsWith(".klm")) return "models";
    if (n.endsWith(".userdb.fastidx.bin")
        || n.endsWith(".userdb.txt")
        || n.endsWith(".bigram.tsv")) {
      return "userdb";
    }
    return null;
  }

  private static void migrateDirToLayered(String methodName, File root) {
    try {
      if (!root.isDirectory()) return;
      File[] items = root.listFiles();
      if (items == null) return;
      int moved = 0;
      for (File src : items) {
        String sub = layeredSubdirFor(src);
        if (sub == null) continue;
        File dstDir = new File(root, sub);
        if (!dstDir.exists() && !dstDir.mkdirs()) continue;
        File dst = new File(dstDir, src.getName());
        if (dst.exists()) continue;
        if (src.renameTo(dst)) {
          moved++;
        }
      }
      if (moved > 0) {
        Timber.i("%ssegmented %d legacy entries in %s", methodName, moved, root.getAbsolutePath());
      }
    } catch (Exception e) {
      Timber.w(e, "%ssegmented migrate failed for %s", methodName, root);
    }
  }

  private static void copyFile(File src, File dst) throws IOException {
    try (java.io.FileInputStream in = new java.io.FileInputStream(src);
        java.io.FileOutputStream out = new java.io.FileOutputStream(dst)) {
      byte[] buf = new byte[8192];
      int n;
      while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
    }
  }

  private static void copyDir(File src, File dst) throws IOException {
    if (!dst.exists() && !dst.mkdirs()) return;
    File[] children = src.listFiles();
    if (children == null) return;
    for (File c : children) {
      File t = new File(dst, c.getName());
      if (c.isDirectory()) copyDir(c, t);
      else copyFile(c, t);
    }
  }

  public static String[] getThemeKeys(boolean isUser) {
    File d = new File(isUser ? userDataDir : sharedDataDir);
    FilenameFilter trimeFilter = (dir, filename) -> filename.endsWith("trime.yaml");
    String[] list = d.list(trimeFilter);
    if (list != null) return list;
    return new String[] {};
  }

  public static String[] getYamlFileNames(String[] keys) {
    if (keys == null) return null;
    final int n = keys.length;
    final String[] names = new String[n];
    for (int i = 0; i < keys.length; i++) {
      final String k =
          keys[i].replace(".trime.yaml", "").replace(".sound.yaml", "").replace(".yaml", "");
      names[i] = k;
    }
    return names;
  }

  @SuppressLint("SuspiciousIndentation")
  public boolean copyFileOrDir(String path, boolean overwrite) {
    try {
      final String assetPath = new File(RIME, path).getPath();
      final String[] assets = assetManager.list(assetPath);
      if (assets.length == 0) {
        // Files
        copyFile(path, overwrite);
      } else {
        // Dirs
        final File dir = new File(sharedDataDir, path);

        if (!dir.exists()) dir.mkdirs();
        for (String asset : assets) {
          final String subPath = new File(path, asset).getPath();
          copyFileOrDir(subPath, overwrite);
        }
      }
    } catch (Exception e) {
      e.printStackTrace();
      return false;
    }
    return true;
  }

  private void copyFile(String fileName, boolean overwrite) {
    if (fileName == null) return;

    final String targetFileName = new File(sharedDataDir, fileName).getPath();
    if (new File(targetFileName).exists() && !overwrite) return;
    final String sourceFileName = new File(RIME, fileName).getPath();
    try (InputStream in = assetManager.open(sourceFileName);
        final FileOutputStream out = new FileOutputStream(targetFileName)) {
      final byte[] buffer = new byte[1024];
      int read;
      while ((read = in.read(buffer)) != -1) {
        out.write(buffer, 0, read);
      }
      out.flush();
    } catch (IOException e) {
      e.printStackTrace();
    }
  }

  private void deployTheme() {
    if (userDataDir.contentEquals(sharedDataDir)) return; // 相同文件夾不部署主題
    final String[] configs = getThemeKeys(false);
    for (String config : configs) Rime.deploy_config_file(config, "config_version");
  }

  public void setTheme(String theme) {
    themeName = theme;
    appPrefs.getLooks().setSelectedTheme(themeName);
    init(false);
  }

  public Map<String, String> getColorScheme(String key) {
    return presetColorSchemes != null ? presetColorSchemes.get(key) : null;
  }

  private ThemeJsonLoader.LoadedThemeBundle themeBundle;
  private ThemeTokens currentThemeTokens =
      ThemeTokens.compile(ThemeTokens.APPLE_LIGHT, new ThemeMetrics());

  public ThemeTokens getThemeTokens() {
    return currentThemeTokens;
  }

  private void init(boolean skip_delopy) {
    Timber.d("init() themeName=%s schema_id=%s (JSON/DSL pure-UI pipeline)", themeName, schema_id);
    try {
      final String userDir = Rime.get_user_data_dir();
      final String sharedDir = Rime.get_shared_data_dir();

      // 1) 纯本地强类型 JSON 主题加载（内置 Classic Apple + 可选 theme.json / themes/*.json），彻底脱离 librime C++
      fallbackColors = ThemeDefaults.defaultFallbackColors();
      themeBundle = ThemeJsonLoader.loadFromDirs(userDir, sharedDir);
      if (!themeBundle.getWarnings().isEmpty()) {
        Timber.w("ThemeJsonLoader warnings: %s", themeBundle.getWarnings());
      }

      // 构建样式度量表
      final ThemeMetrics m = themeBundle.getMetrics();
      Map<String, Object> style = new HashMap<>(ThemeDefaults.systemStyleDefaults());
      style.put("color_scheme", themeBundle.getDefaultScheme());
      style.put("keyboard_height", m.getHeightPortrait());
      style.put("keyboard_height_land", m.getHeightLandscape());
      style.put("horizontal_gap", m.getGapX());
      style.put("vertical_gap", m.getGapY());
      style.put("round_corner", m.getCornerRadius());
      style.put("key_text_size", m.getKeyTextSize());
      style.put("key_long_text_size", m.getLongTextSize());
      style.put("symbol_text_size", m.getSymbolTextSize());
      style.put("candidate_view_height", m.getCandidateHeight());
      style.put("candidate_text_size", m.getCandidateTextSize());
      style.put("candidate_padding", m.getCandidatePadding());
      style.put("candidate_spacing", m.getCandidateSpacing());
      style.put("comment_text_size", m.getCommentTextSize());
      style.put("comment_height", m.getCommentHeight());
      style.put("comment_on_top", m.getCommentOnTop());
      mDefaultStyle = style;

      // 2) 将强类型 ThemeScheme 映射到 presetColorSchemes（含动态 MD3 取色，兼容配色选择器与所有子面板）
      final boolean sysDark = isSystemNightMode();
      Map<String, Map<String, String>> colorMap = new LinkedHashMap<>();
      for (Map.Entry<String, ThemeScheme> entry : themeBundle.getSchemes().entrySet()) {
        ThemeScheme scheme =
            "md3".equals(entry.getKey())
                ? ThemeTokens.resolveMd3Scheme(appContext, sysDark)
                : entry.getValue();
        ThemeTokens compiled = ThemeTokens.compile(scheme, m);
        Map<String, String> flat = new LinkedHashMap<>();
        flat.put("name", scheme.getName());
        flat.put("light_scheme", scheme.getLightScheme());
        flat.put("dark_scheme", scheme.getDarkScheme());
        for (Map.Entry<String, Integer> ce : compiled.toLegacyColorMap().entrySet()) {
          flat.put(ce.getKey(), String.format("0x%08x", ce.getValue()));
        }
        colorMap.put(entry.getKey(), flat);
      }
      presetColorSchemes = colorMap;

      // 3) 加载外置 JSON 自定义键盘布局（<userDir>/keyboards/*.json）并走强类型 Token-Set 校验
      KeyboardJsonLoader.LoadResult jsonKbs = KeyboardJsonLoader.loadFromDirs(userDir, sharedDir);
      if (!jsonKbs.getWarnings().isEmpty()) {
        Timber.w("KeyboardJsonLoader warnings: %s", jsonKbs.getWarnings());
      }
      Map<String, Map<String, ?>> rawKeyboards = null;
      if (!jsonKbs.getKeyboards().isEmpty()) {
        rawKeyboards = new LinkedHashMap<>();
        for (Map.Entry<String, KeyboardSpec> entry : jsonKbs.getKeyboards().entrySet()) {
          rawKeyboards.put(entry.getKey(), entry.getValue().toLegacyKeyboardMap());
        }
      }

      KeyboardLayoutResolver.ThemeValidationResult themeCheck =
          KeyboardLayoutResolver.validateAndFilterTheme(rawKeyboards, null);
      Map<String, Map<String, String>> mergedPresetKeys = new HashMap<>();
      customKeyboards = themeCheck.getKeyboards();
      BuiltinKeyboards.registerPresetKeys(mergedPresetKeys);
      BuiltinKeyboards.registerCustomKeyboardTriggers(mergedPresetKeys, customKeyboards);
      Key.presetKeys = mergedPresetKeys;

      if (!themeCheck.getRejectedReasons().isEmpty()) {
        final String msg =
            "拒绝加载不合规自定义布局："
                + android.text.TextUtils.join("；", themeCheck.getRejectedReasons());
        Timber.w("Config: %s", msg);
        new android.os.Handler(android.os.Looper.getMainLooper())
            .post(() -> com.blankj.utilcode.util.ToastUtils.showLong(msg));
      }
      Rime.setShowSwitches(false);
      reset();
      Timber.d("init() reset done");
      initCurrentColors();
      initEnterLabels();
      Timber.d("init() finish");
    } catch (Exception e) {
      Timber.e(e, "Config.init failed");
    }
  }

  private static boolean isConfigStale(String fileName) {
    File build = new File(Rime.get_user_data_dir() + File.separator + "build", fileName);
    File source = new File(Rime.get_user_data_dir(), fileName);
    if (!source.exists()) {
      source = new File(Rime.get_shared_data_dir(), fileName);
    }
    return !build.exists() || (source.exists() && source.lastModified() > build.lastModified());
  }

  public void reset() {
    Timber.d("reset()");
    if (!Rime.isInitialized()) {
      // 引擎仍在後台線程初始化：絕不在主線程搶 ENGINE_LOCK 等 400ms，直接用上次持久化的方案立刻畫出鍵盤。
      String saved = appPrefs.getGeneral().getLastActiveSchemaId();
      schema_id = (saved != null && !saved.isEmpty()) ? saved : schema_id;
    } else {
      String live = Rime.getSchemaId();
      if ((live == null || live.isEmpty() || ".default".equals(live)) && Rime.isMaintenancePending()) {
        String saved = appPrefs.getGeneral().getLastActiveSchemaId();
        schema_id = (saved != null && !saved.isEmpty()) ? saved : live;
      } else {
        schema_id = live;
      }
    }
    if (schema_id != null && !Rime.isMaintenancePending()) {
      mStyle = (Map<?, ?>) Rime.getSchemaValueCached(schema_id, "style");
    }
  }

  @Nullable
  private Object _getValue(String k1, String k2) {
    Map<?, ?> m;
    if (mStyle != null && mStyle.containsKey(k1)) {
      m = (Map<?, ?>) mStyle.get(k1);
      if (m != null && m.containsKey(k2)) return m.get(k2);
    }
    if (mDefaultStyle != null && mDefaultStyle.containsKey(k1)) {
      m = (Map<?, ?>) mDefaultStyle.get(k1);
      if (m != null && m.containsKey(k2)) return m.get(k2);
    }
    return null;
  }

  private Object _getValue(String k1, String k2, Object defaultValue) {
    Map<?, ?> m;
    if (mStyle != null && mStyle.containsKey(k1)) {
      m = (Map<?, ?>) mStyle.get(k1);
      if (m != null && m.containsKey(k2)) return m.get(k2);
    }
    if (mDefaultStyle != null && mDefaultStyle.containsKey(k1)) {
      m = (Map<?, ?>) mDefaultStyle.get(k1);
      if (m != null && m.containsKey(k2)) return m.get(k2);
    }
    return defaultValue;
  }

  @Nullable
  private Object _getValue(String k1) {
    if (mStyle != null && mStyle.containsKey(k1)) return mStyle.get(k1);
    if (mDefaultStyle != null && mDefaultStyle.containsKey(k1)) return mDefaultStyle.get(k1);
    return null;
  }

  private Object _getValue(String k1, Object defaultValue) {
    if (mStyle != null && mStyle.containsKey(k1)) return mStyle.get(k1);
    if (mDefaultStyle != null && mDefaultStyle.containsKey(k1)) return mDefaultStyle.get(k1);
    return defaultValue;
  }

  public Object getValue(@NonNull String s) {
    final String[] ss = s.split("/");
    if (ss.length == 1) return _getValue(ss[0]);
    else if (ss.length == 2) return _getValue(ss[0], ss[1]);
    return null;
  }

  public Object getValue(@NonNull String s, Object defaultValue) {
    final String[] ss = s.split("/");
    if (ss.length == 1) return _getValue(ss[0], defaultValue);
    else if (ss.length == 2) return _getValue(ss[0], ss[1], defaultValue);
    return null;
  }

  public boolean hasKey(String s) {
    return getValue(s) != null;
  }

  /** 當前方案 ID（由 reset() 與 Rime 同步）。 */
  public String getSchemaId() {
    return schema_id;
  }

  /** 當前方案聲明的鍵盤類型（缺省 qwerty）。冷啟動維護中回退上次持久化類型，避免閃出 26 鍵。 */
  public String getCurrentSchemaKeyboardType() {
    if (Rime.isMaintenancePending()) {
      String savedType = appPrefs.getGeneral().getLastActiveKeyboardType();
      if (savedType != null && !savedType.isEmpty()) return savedType;
    }
    return Rime.getSchemaKeyboardType(schema_id);
  }

  /** 按「用戶覆蓋 → 方案推薦 → 主題 keyboard.defaults → 同類型首項」解析當前方案默認布局（支持 compatible_types）。 */
  public String getResolvedDefaultLayoutId() {
    if (Rime.isMaintenancePending()) {
      String savedLayout = appPrefs.getGeneral().getLastActiveLayoutId();
      if (savedLayout != null && !savedLayout.isEmpty()) {
        return savedLayout;
      }
    }
    final String schemaType = getCurrentSchemaKeyboardType();
    final List<String> compatTypes = Rime.getSchemaCompatibleKeyboardTypes(schema_id);
    final Object schemaDefObj =
        schema_id != null ? Rime.getSchemaValueCached(schema_id, "keyboard/default") : null;
    final String schemaDef = schemaDefObj != null ? schemaDefObj.toString() : null;
    final String userSelected = appPrefs.getLooks().selectedKeyboardLayout(schema_id);
    final Object themeDefsObj = getValue("keyboard_defaults");
    final Map<?, ?> themeDefs = themeDefsObj instanceof Map ? (Map<?, ?>) themeDefsObj : null;
    final String resolved = KeyboardLayoutResolver.resolveDefaultLayout(
        schemaType,
        schemaDef,
        userSelected,
        themeDefs,
        customKeyboards,
        compatTypes);
    if (!Rime.isMaintenancePending()
        && schema_id != null
        && !schema_id.isEmpty()
        && !".default".equals(schema_id)
        && resolved != null
        && !resolved.equals(appPrefs.getGeneral().getLastActiveLayoutId())) {
      appPrefs.getGeneral().setLastActiveLayoutId(resolved);
    }
    return resolved;
  }

  /** 列出當前可用（內置 + 主題自定義）且與指定方案 compatible_types 匹配的所有主鍵盤布局。 */
  public List<KeyboardLayoutResolver.LayoutInfo> getAvailableLayoutsForSchema(String schemaId) {
    return KeyboardLayoutResolver.availableLayouts(
        Rime.getSchemaCompatibleKeyboardTypes(schemaId), customKeyboards);
  }

  /** 列出當前可用（內置 + 主題自定義）且與當前方案 compatible_types 匹配的所有主鍵盤布局。 */
  public List<KeyboardLayoutResolver.LayoutInfo> getAvailableLayoutsForCurrentSchema() {
    return getAvailableLayoutsForSchema(schema_id);
  }

  /** 列出當前可用且與指定 keyboardType 嚴格匹配的所有主鍵盤布局。 */
  public List<KeyboardLayoutResolver.LayoutInfo> getAvailableLayoutsForType(String keyboardType) {
    return KeyboardLayoutResolver.availableLayouts(keyboardType, customKeyboards);
  }

  /** 解析指定方案的默認主鍵盤布局 ID（結合用戶覆寫、主題默認與方案聲明）。 */
  public String getResolvedDefaultLayoutIdForSchema(
      String schemaId, String schemaType, String schemaDefault) {
    final List<String> compatTypes = Rime.getSchemaCompatibleKeyboardTypes(schemaId);
    final String userSelected = appPrefs.getLooks().selectedKeyboardLayout(schemaId);
    final Object themeDefsObj = getValue("keyboard_defaults");
    final Map<?, ?> themeDefs = themeDefsObj instanceof Map ? (Map<?, ?>) themeDefsObj : null;
    return KeyboardLayoutResolver.resolveDefaultLayout(
        schemaType,
        schemaDefault,
        userSelected,
        themeDefs,
        customKeyboards,
        compatTypes);
  }

  /** 判斷指定布局是否屬於給定鍵盤類型。 */
  public boolean isKeyboardLayoutOfType(String layoutId, String type) {
    return KeyboardLayoutResolver.isCompatible(layoutId, type, customKeyboards);
  }

  /**
   * 當前方案的鍵盤列表：第 0 項固定為當前方案解析出的默認主打字布局，
   * 其後按需懶加載內置工具鍵盤（`english`、`number`）以及主題中自建的鍵盤（供 `Keyboard_xxx` 調用）。
   */
  public List<String> getKeyboardNames() {
    final List<String> keyboards = new ArrayList<>();
    keyboards.add(getResolvedDefaultLayoutId());
    for (String util : BuiltinKeyboards.utilityNames()) {
      if (!keyboards.contains(util)) keyboards.add(util);
    }
    if (customKeyboards != null) {
      for (String customId : customKeyboards.keySet()) {
        final String canonical = BuiltinKeyboards.canonicalName(customId);
        if (!keyboards.contains(canonical)) keyboards.add(canonical);
      }
    }
    return keyboards;
  }

  public Map<String, ?> getKeyboard(String name) {
    final String canonical = BuiltinKeyboards.canonicalName(name);
    if (customKeyboards != null && customKeyboards.containsKey(canonical)) {
      return customKeyboards.get(canonical);
    }
    return BuiltinKeyboards.build(canonical);
  }

  public void destroy() {
    if (mDefaultStyle != null) mDefaultStyle.clear();
    if (mStyle != null) mStyle.clear();
    self = null;
  }

  private int[] keyboardPadding;

  public int[] getKeyboardPadding() {
    return keyboardPadding;
  }

  public int[] getKeyboardPadding(boolean land_mode) {
    Timber.i("update KeyboardPadding: getKeyboardPadding(boolean land_mode) ");
    return getKeyboardPadding(one_hand_mode, land_mode);
  }

  private int one_hand_mode;

  public int[] getKeyboardPadding(int one_hand_mode, boolean land_mode) {
    keyboardPadding = new int[3];
    this.one_hand_mode = one_hand_mode;
    if (land_mode) {
      keyboardPadding[0] = getPixel("keyboard_padding_land");
      keyboardPadding[1] = keyboardPadding[0];
      keyboardPadding[2] = getPixel("keyboard_padding_land_bottom");
    } else {
      switch (one_hand_mode) {
        case 0:
          // 普通键盘 预留，目前未实装
          keyboardPadding[0] = getPixel("keyboard_padding");
          keyboardPadding[1] = keyboardPadding[0];
          keyboardPadding[2] = getPixel("keyboard_padding_bottom");
          break;
        case 1:
          // 左手键盘
          keyboardPadding[0] = getPixel("keyboard_padding_left");
          keyboardPadding[1] = getPixel("keyboard_padding_right");
          keyboardPadding[2] = getPixel("keyboard_padding_bottom");
          break;
        case 2:
          // 右手键盘
          keyboardPadding[1] = getPixel("keyboard_padding_left");
          keyboardPadding[0] = getPixel("keyboard_padding_right");
          keyboardPadding[2] = getPixel("keyboard_padding_bottom");
          break;
      }
    }
    Timber.d(
        "update KeyboardPadding: %s %s %s one_hand_mode=%s",
        keyboardPadding[0], keyboardPadding[1], keyboardPadding[2], one_hand_mode);
    return keyboardPadding;
  }

  private static int getPixel(Float f) {
    if (f == null) return 0;
    return (int)
        TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_SP, f, Resources.getSystem().getDisplayMetrics());
  }

  public int getPixel(String key) {
    return getPixel(getFloat(key));
  }

  public int getPixel(String key, int defaultValue) {
    float v = getFloat(key, Float.MAX_VALUE);
    if (v == Float.MAX_VALUE) return defaultValue;
    return getPixel(v);
  }

  public static Integer getPixel(Map<?, ?> m, String k, Object s) {
    Object o = getValue(m, k, s);
    if (o == null) return null;
    return getPixel(Float.valueOf(o.toString()));
  }

  public static Integer getPixel(Map<?, ?> m, String k) {
    return getPixel(m, k, null);
  }

  public static Integer getColor(Context context, @NonNull Map<?, ?> m, String k) {
    Integer color = null;
    if (m.containsKey(k)) {
      Object o = m.get(k);
      color = parseColor(o);
      if (color == null) color = get(context).getCurrentColor(o.toString());
    }
    return color;
  }
  /*

    public Integer getColor(String key) {
      Object o = getColorObject(key);
      if (o == null) {
        o = ((Map<?, ?>) Objects.requireNonNull(presetColorSchemes.get(colorID))).get(key);
      }
      return parseColor(o);
    }
  */

  // API 2.0
  public Integer getColor(String key) {
    Object o;
    if (curcentColors.containsKey(key)) {
      o = curcentColors.get(key);
      if (o instanceof Integer) return (Integer) o;
    }
    o = getColorObject(key);
    if (o == null) {
      o = ((Map<?, ?>) Objects.requireNonNull(presetColorSchemes.get(colorID))).get(key);
    }
    return parseColor(o);
  }

  // API 2.0
  public Drawable getDrawable(@NonNull Map<?, ?> m, String k) {
    if (m.containsKey(k)) {
      final Object o = m.get(k);
      //      Timber.d("getColorDrawable()" + k + " " + o);
      return drawableObject(o);
    }
    return null;
  }

  public static Object getValue(@NonNull Map<?, ?> m, String k, Object o) {
    return m.containsKey(k) ? m.get(k) : o;
  }

  @NonNull
  public static String getString(Map<?, ?> m, String k, Object s) {
    final Object o = getValue(m, k, s);
    if (o == null) return "";
    return o.toString();
  }

  @NonNull
  public static String getString(Map<?, ?> m, String k) {
    return getString(m, k, "");
  }

  public boolean getBoolean(String key) {
    final Object o = getValue(key);
    if (o == null) return true;
    return Boolean.parseBoolean(o.toString());
  }

  public double getDouble(String key) {
    final Object o = getValue(key);
    if (o == null) return 0d;
    return Double.parseDouble(o.toString());
  }

  public float getFloat(String key) {
    final Object o = getValue(key);
    if (o == null) return 0f;
    return Float.parseFloat(o.toString());
  }

  public float getFloat(String key, float defaultValue) {
    final Object o = getValue(key, defaultValue);
    if (o == null) return defaultValue;
    return Float.parseFloat(o.toString());
  }

  public int getInt(String key) {
    final Object o = getValue(key);
    if (o == null) return 0;
    return Long.decode(o.toString()).intValue();
  }

  public String getString(String key) {
    final Object o = getValue(key);
    if (o == null) return "";
    return o.toString();
  }

  //  获取当前配色方案的key的value，或者从fallback获取值。
  @Nullable
  private Object getColorObject(String key) {
    final Map<?, ?> map = (Map<?, ?>) presetColorSchemes.get(colorID);
    if (map == null) return null;
    appPrefs.getLooks().setSelectedColor(colorID);
    Object o = map.get(key);
    String fallbackKey = key;
    while (o == null && fallbackColors.containsKey(fallbackKey)) {
      fallbackKey = (String) fallbackColors.get(fallbackKey);
      o = map.get(fallbackKey);
    }
    return o;
  }

  /**
   * 获取配色方案名<br>
   * 优先级：设置>color_scheme>default <br>
   * 避免直接读取 default
   *
   * @return java.lang.String 首个已配置的主题方案名
   */
  private String getColorSchemeName() {
    String scheme = appPrefs.getLooks().getSelectedColor();
    if (!presetColorSchemes.containsKey(scheme)) scheme = getString("color_scheme"); // 主題中指定的配色
    if (!presetColorSchemes.containsKey(scheme)) scheme = "default"; // 主題中的default配色
    Map<String, ?> color = (Map<String, ?>) presetColorSchemes.get(scheme);
    if (color.containsKey("dark_scheme") || color.containsKey("light_scheme")) hasDarkLight = true;
    return scheme;
  }

  private boolean hasDarkLight;

  public boolean hasDarkLight() {
    return hasDarkLight;
  }

  /**
   * 获取暗黑模式/明亮模式下配色方案的名称
   *
   * @param darkMode 是否暗黑模式
   * @return 配色方案名称
   */
  private String getColorSchemeName(boolean darkMode) {
    String scheme = appPrefs.getLooks().getSelectedColor();
    if (!presetColorSchemes.containsKey(scheme)) scheme = getString("color_scheme"); // 主題中指定的配色
    if (!presetColorSchemes.containsKey(scheme)) scheme = "default"; // 主題中的default配色
    Map<String, ?> color = (Map<String, ?>) presetColorSchemes.get(scheme);
    if (darkMode) {
      if (color.containsKey("dark_scheme")) {
        return (String) color.get("dark_scheme");
      }
    } else {
      if (color.containsKey("light_scheme")) {
        return (String) color.get("light_scheme");
      }
    }
    return scheme;
  }

  // API 2.0
  private static Integer parseColor(Object object) {
    if (object == null) return null;
    if (object instanceof Integer) {
      return (Integer) object;
    }
    if (object instanceof Long) {
      Long o = (Long) object;
      // 这个方法可以把超出Integer.MAX_VALUE的值处理为负数int
      return o.intValue();
    }
    return parseColor(object.toString());
  }

  private static Integer parseColor(String s) {
    Integer color = null;
    if (s.contains(".")) return color; // picture name
    try {
      s = s.toLowerCase(Locale.getDefault());
      if (s.startsWith("0x")) {
        if (s.length() == 3 || s.length() == 4)
          s = String.format("#%02x000000", Long.decode(s.substring(2))); // 0xAA
        else if (s.length() < 8) s = String.format("#%06x", Long.decode(s.substring(2)));
        else if (s.length() == 9) s = "#0" + s.substring(2);
      }
      color = Color.parseColor(s.replace("0x", "#"));
    } catch (Exception e) {
      // Log.e(TAG, "unknown color " + s);
    }
    return color;
  }

  public Integer getCurrentColor(String key) {
    Object o = getColorObject(key);
    return parseColor(o);
  }

  public String[] getColorKeys() {
    if (presetColorSchemes == null) return null;
    final Object[] keys = new String[presetColorSchemes.size()];
    presetColorSchemes.keySet().toArray(keys);
    return (String[]) keys;
  }

  @Nullable
  public String[] getColorNames(String[] keys) {
    if (keys == null) return null;
    final int n = keys.length;
    final String[] names = new String[n];
    for (int i = 0; i < n; i++) {
      final Map<?, ?> m = (Map<?, ?>) presetColorSchemes.get(keys[i]);
      assert m != null;
      names[i] = Objects.requireNonNull(m.get("name")).toString();
    }
    return names;
  }

  private Map<String, String> mEnterLabels;

  public Map<String, String> getmEnterLabels() {
    return mEnterLabels;
  }

  public void initEnterLabels() {
    Object enter_labels = getValue("enter_labels");
    if (enter_labels == null) mEnterLabels = new HashMap<>();
    else mEnterLabels = (Map<String, String>) enter_labels;

    String defaultEnterLabel = "Enter";
    if (mEnterLabels.containsKey("default")) defaultEnterLabel = mEnterLabels.get("default");
    else mEnterLabels.put("default", defaultEnterLabel);

    if (!mEnterLabels.containsKey("done")) mEnterLabels.put("done", defaultEnterLabel);
    if (!mEnterLabels.containsKey("go")) mEnterLabels.put("go", defaultEnterLabel);
    if (!mEnterLabels.containsKey("next")) mEnterLabels.put("next", defaultEnterLabel);
    if (!mEnterLabels.containsKey("none")) mEnterLabels.put("none", defaultEnterLabel);
    if (!mEnterLabels.containsKey("pre")) mEnterLabels.put("pre", defaultEnterLabel);
    if (!mEnterLabels.containsKey("search")) mEnterLabels.put("search", defaultEnterLabel);
    if (!mEnterLabels.containsKey("send")) mEnterLabels.put("send", defaultEnterLabel);
  }

  public Typeface getFont(String key) {
    final String name = getString(key);
    return com.hazukieq.hkrime.util.FontFallback.resolve(name);
  }

  //  返回drawable。参数可以是颜色或者图片。如果参数缺失，返回null
  private Drawable drawableObject(Object o) {
    if (o == null) return null;
    String name = o.toString();
    Integer color = parseColor(o);
    if (color == null) {
      if (curcentColors.containsKey(name)) {
        o = curcentColors.get(name);
        color = parseColor(o);
      }
    }
    if (color != null) {
      final GradientDrawable gd = new GradientDrawable();
      gd.setColor(color);
      return gd;
    }
    return drawableBitmapObject(name);
  }

  //  返回图片的drawable。如果参数缺失、非图片，返回null
  private Drawable drawableBitmapObject(Object o) {
    if (o == null) return null;
    if (o instanceof String) {
      String name = (String) o;
      String nameDirectory =
          DataManager.getDataDir("backgrounds" + File.separator + backgroundFolder);
      File f = new File(nameDirectory, name);

      if (!f.exists()) {
        nameDirectory = DataManager.getDataDir("backgrounds");
        f = new File(nameDirectory, name);
      }

      if (!f.exists()) {
        if (curcentColors.containsKey(name)) {
          o = curcentColors.get(name);
          if (o instanceof String) f = new File((String) o);
        }
      }

      if (f.exists()) {
        name = f.getPath();
        if (name.contains(".9.png")) {
          final Bitmap bitmap = BitmapFactory.decodeFile(name);
          final byte[] chunk = bitmap.getNinePatchChunk();
          // 如果 .9.png 没有经过第一步，那么 chunk 就是 null, 只能按照普通方式加载
          if (NinePatch.isNinePatchChunk(chunk))
            return new NinePatchDrawable(bitmap, chunk, new Rect(), null);
        }
        return Drawable.createFromPath(name);
      }
    }
    return null;
  }

  public Drawable getColorDrawable(String key) {
    final Object o = getColorObject(key);
    return drawableObject(o);
  }

  public int getLongTimeout() {
    int progress = appPrefs.getKeyboard().getLongPressTimeout();
    if (progress > 60) progress = 60;
    return progress * 10 + 100;
  }

  public int getRepeatInterval() {
    return 50;
  }

  // 获取当前色彩 Config 2.0
  public Integer getCurrentColor_(String key) {
    Object o = curcentColors.get(key);
    return (Integer) o;
  }

  // 获取当前背景图路径 Config 2.0
  public String getCurrentImage(String key) {
    Object o = curcentColors.get(key);
    if (o instanceof String) return (String) o;
    return "";
  }

  //  返回drawable。  Config 2.0
  //  参数可以是颜色或者图片。如果参数缺失，返回null
  public Drawable getDrawable_(String key) {
    if (key == null) return null;
    Object o = curcentColors.get(key);
    if (o instanceof Integer) {
      Integer color = (Integer) o;
      final GradientDrawable gd = new GradientDrawable();
      gd.setColor(color);
      return gd;
    } else if (o instanceof String) return getDrawableBitmap_(key);

    return null;
  }

  //  返回图片或背景的drawable,支持null参数。 Config 2.0
  public Drawable getDrawable(
      String key, String borderKey, String borderColorKey, String roundCornerKey, String alphaKey) {
    if (key == null) return null;
    Drawable drawable = getDrawableBitmap_(key);
    if (drawable != null) {
      if (alphaKey != null) {
        if (hasKey(alphaKey)) {
          int alpha = getInt("layout/alpha");
          if (alpha <= 0) alpha = 0;
          else if (alpha >= 255) alpha = 255;
          drawable.setAlpha(alpha);
        }
      }
      return drawable;
    }

    GradientDrawable gd = new GradientDrawable();
    Object o = curcentColors.get(key);
    if (!(o instanceof Integer)) return null;
    gd.setColor((int) o);

    if (roundCornerKey != null) gd.setCornerRadius(getFloat(roundCornerKey));

    if (borderColorKey != null && borderKey != null) {
      int border = getPixel(borderKey);
      Object borderColor = curcentColors.get(borderColorKey);
      if (borderColor instanceof Integer && border > 0) {
        gd.setStroke(border, getCurrentColor_(borderColorKey));
      }
    }

    if (alphaKey != null) {
      if (hasKey(alphaKey)) {
        int alpha = getInt("layout/alpha");
        if (alpha <= 0) alpha = 0;
        else if (alpha >= 255) alpha = 255;
        gd.setAlpha(alpha);
      }
    }

    return gd;
  }

  //  返回图片的drawable。 Config 2.0
  //  如果参数缺失、非图片，返回null. 在genCurrentColors()中已经验证存在文件，因此不需要重新验证。
  public Drawable getDrawableBitmap_(String key) {
    if (key == null) return null;

    Object o = curcentColors.get(key);
    if (o instanceof String) {
      String path = (String) o;
      if (path.contains(".9.png")) {
        final Bitmap bitmap = BitmapFactory.decodeFile(path);
        final byte[] chunk = bitmap.getNinePatchChunk();
        if (NinePatch.isNinePatchChunk(chunk))
          return new NinePatchDrawable(bitmap, chunk, new Rect(), null);
      }
      return Drawable.createFromPath(path);
    }
    return null;
  }

  // 遍历当前配色方案的值、fallback的值，从而获得当前方案的全部配色Map
  private final Map<String, Object> curcentColors = new HashMap<>();
  private String backgroundFolder;
  private boolean isSystemNightMode() {
    if (appContext == null) return false;
    int mode =
        appContext.getResources().getConfiguration().uiMode
            & android.content.res.Configuration.UI_MODE_NIGHT_MASK;
    return mode == android.content.res.Configuration.UI_MODE_NIGHT_YES;
  }

  // 初始化当前配色（手动选色时保留用户所选深浅方案；系统处于深色模式时自动派生未适配深色的浅色主题）
  public void initCurrentColors() {
    initCurrentColorsInternal(isSystemNightMode(), false);
  }

  // 当系统切换暗黑模式时，刷新全部配色与 ThemeTokens（自动支持 MD3 动态取色与自动深色派生）
  public void initCurrentColors(boolean darkMode) {
    initCurrentColorsInternal(darkMode, true);
  }

  private void initCurrentColorsInternal(boolean darkMode, boolean followLightPairing) {
    curcentColors.clear();
    final String requestedId = appPrefs.getLooks().getSelectedColor();
    final String baseId =
        (requestedId != null && !requestedId.isEmpty() && presetColorSchemes != null && presetColorSchemes.containsKey(requestedId))
            ? requestedId
            : getColorSchemeName(darkMode);
    backgroundFolder = getString("background_folder");
    Timber.d(
        "initCurrentColors() baseId=%s darkMode=%s followLight=%s themeName=%s",
        baseId, darkMode, followLightPairing, themeName);

    if (themeBundle != null) {
      ThemeScheme resolved = themeBundle.resolveScheme(baseId, darkMode, appContext, followLightPairing);
      colorID = resolved.getId();
      currentThemeTokens = ThemeTokens.compile(resolved, themeBundle.getMetrics());
      appPrefs.getLooks().setSelectedColor(baseId);
      for (Map.Entry<String, Integer> ce : currentThemeTokens.toLegacyColorMap().entrySet()) {
        curcentColors.put(ce.getKey(), ce.getValue());
      }
      return;
    }

    colorID = baseId;
    final Map<?, ?> map = presetColorSchemes != null ? (Map<?, ?>) presetColorSchemes.get(colorID) : null;
    if (map == null) {
      Timber.i("no colorID %s", colorID);
      return;
    }
    appPrefs.getLooks().setSelectedColor(colorID);
    for (Map.Entry<?, ?> entry : map.entrySet()) {
      Object value = getColorRealValue(entry.getValue());
      if (value != null) curcentColors.put(entry.getKey().toString(), value);
    }
  }

  // 获取参数的真实value，Config 2.0
  // 如果是色彩返回int，如果是背景图返回path string，如果处理失败返回null
  private Object getColorRealValue(Object object) {
    if (object == null) return null;
    if (object instanceof Integer) {
      return object;
    }
    if (object instanceof Long) {
      Long o = (Long) object;
      //      Timber.w("getColorRealValue() Long, %d ; 0X%s", o, data2hex(object));
      return o.intValue();
    }
    String s = object.toString();
    if (!s.matches(".*[.\\\\/].*")) {
      try {
        s = s.toLowerCase(Locale.getDefault());
        if (s.startsWith("0x")) {
          if (s.length() == 3 || s.length() == 4)
            s = String.format("#%02x000000", Long.decode(s.substring(2))); // 0xAA
          else if (s.length() < 8) s = String.format("#%06x", Long.decode(s.substring(2)));
          else if (s.length() == 9) s = "#0" + s.substring(2);
        }
        if (s.matches("(0x|#)?[a-f0-9]+")) return Color.parseColor(s.replace("0x", "#"));
      } catch (Exception e) {
        Timber.e("getColorRealValue() unknown color, %s ; object %s", s, object);
        e.printStackTrace();
      }
    }

    String nameDirectory =
        DataManager.getDataDir("backgrounds" + File.separator + backgroundFolder);
    File f = new File(nameDirectory, s);

    if (!f.exists()) {
      nameDirectory = DataManager.getDataDir("backgrounds");
      f = new File(nameDirectory, s);
    }

    if (f.exists()) return f.getPath();
    return null;
  }

  //  把int和long打印为hex，对color做debug使用
  public static String data2hex(Object data) {
    Long a;
    if (data instanceof Integer) a = (long) (int) data;
    else a = (Long) data;
    int len = (int) Math.ceil(Math.log(a) / Math.log(16));
    char[] result = new char[len];
    String s = "0123456789ABCDEF";

    for (int i = len - 1; i >= 0; i--) {
      int b = (int) (15 & a);
      result[i] = s.charAt(b);
      a = a >> 4;
    }
    return new String(result);
  }
}
