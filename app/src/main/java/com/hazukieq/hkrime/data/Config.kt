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

package com.hazukieq.hkrime.data

import android.content.Context
import android.content.res.AssetManager
import android.content.res.Configuration
import android.content.res.Resources
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.NinePatch
import android.graphics.Rect
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.NinePatchDrawable
import android.os.SystemClock
import android.util.TypedValue
import com.hazukieq.hkrime.core.Hkrime
import com.hazukieq.hkrime.ime.keyboard.BuiltinKeyboards
import com.hazukieq.hkrime.ime.keyboard.Key
import com.hazukieq.hkrime.ui.theme.ThemeJsonLoader
import com.hazukieq.hkrime.ui.theme.ThemeMetrics
import com.hazukieq.hkrime.ui.theme.ThemeTokens
import com.hazukieq.hkrime.util.AppVersionUtils
import com.hazukieq.hkrime.util.FontFallback
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.util.Locale
import timber.log.Timber

/** 解析主題、配色與方案布局配置 */
class Config @JvmOverloads constructor(
    context: Context,
    @Suppress("UNUSED_PARAMETER") skipDeploy: Boolean = false,
) {
    private val appContext: Context = context.applicationContext
    private var mStyle: MutableMap<*, *>? = null
    private var mDefaultStyle: MutableMap<String, Any?>? = null
    private var themeName: String = DEFAULT_NAME
    private var schemaIdValue: String? = null
    private var colorID: String? = null

    private var fallbackColors: Map<String, String> = emptyMap()
    private var presetColorSchemes: Map<String, Map<String, String>>? = null

    private var themeBundle: ThemeJsonLoader.LoadedThemeBundle? = null
    var themeTokens: ThemeTokens = ThemeTokens.compile(ThemeTokens.APPLE_LIGHT, ThemeMetrics())
        private set

    private var keyboardPaddingValue: IntArray = IntArray(3)
    private var oneHandMode: Int = 0
    private var hasDarkLightValue: Boolean = false
    private var mEnterLabels: MutableMap<String, String> = HashMap()
    private val curcentColors = HashMap<String, Any>()
    private var backgroundFolder: String = ""

    init {
        val methodName = "\t<TrimeInit>\tConfig.<init>\t"
        Timber.d(methodName)
        self = this
        assetManager = context.assets
        // 固定使用內置默認主題 hakka.trime，不再提供顯示主題切換（同時平滑覆蓋舊偏好中的 hakka_theme.trime）。
        themeName = DEFAULT_NAME
        if (DEFAULT_NAME != appPrefs.looks.selectedTheme) {
            appPrefs.looks.selectedTheme = DEFAULT_NAME
        }

        Timber.d("%sprepareRime", methodName)
        prepareRime(context)

        Timber.d("%sinit", methodName)
        init()

        Timber.d("%sfinish", methodName)
    }

    fun prepareRime(context: Context) {
        val methodName = "\t<TrimeInit>\tprepareRime\t"
        Timber.d(methodName)
        val isExist = File(sharedDataDir).exists()
        val isOverwrite = AppVersionUtils.isDifferentVersion(appPrefs)
        val engineSentinel = "default.yaml"
        Timber.d("%scopy", methodName)
        when {
            isOverwrite -> copyFileOrDir("", true)
            isExist -> {
                val hasCleanLexicons = File(sharedDataDir, "schemas/hakka.toml").isFile &&
                    File(sharedDataDir, "dicts/hakka_chars.tsv").isFile &&
                    File(sharedDataDir, "dicts/hakka_words.tsv").isFile &&
                    File(sharedDataDir, "dicts/hakka_general.tsv").isFile &&
                    File(sharedDataDir, "dicts/cn_dicts/chars.tsv").isFile &&
                    File(sharedDataDir, "dicts/cn_dicts/words.tsv").isFile &&
                    File(sharedDataDir, "conv/s2t_chars.tsv").isFile
                if (!hasCleanLexicons) {
                    // Upgrade from legacy dict layout: purge obsolete librime build artifacts & dict.yaml
                    purgeObsoleteLegacyFiles(File(sharedDataDir))
                    copyFileOrDir("", true)
                } else {
                    copyFileOrDir(engineSentinel, false)
                }
            }
            else -> copyFileOrDir("", false)
        }
        Timber.d("%scopy2", methodName)
        while (!File(sharedDataDir, engineSentinel).exists()) {
            SystemClock.sleep(100)
            copyFileOrDir("", isOverwrite)
        }
        // 缺失导致获取方案列表为空
        Timber.d("%scopy default.custom.yaml", methodName)
        val defaultCustom = "default.custom.yaml"
        val customFile = File(sharedDataDir, defaultCustom)
        if (!customFile.exists()) {
            try {
                customFile.createNewFile()
            } catch (e: IOException) {
                Timber.w(e, "create default.custom.yaml failed")
            }
        }
        // 從 /sdcard/rime 補充用戶學習數據，來源目錄保持只讀。
        migrateLegacyUserDict(methodName)
        // 冪等遷移舊根目錄散落文件至分層子目錄（schemas/、dicts/、models/、userdb/）。
        migrateToLayeredDirs(methodName)
        Timber.d("%sRime.get", methodName)
        if (!isExist) {
            // 首次全新安裝需要同步解壓並全量部署
            Hkrime.get(context, true)
        }
        // 已有數據目錄時不在 onCreate 搶佔首幀 CPU/IO；由 Trime 在鍵盤首幀繪製完成後統一觸發後台引擎初始化。
        Timber.d("%sfinish", methodName)
    }

    /**
     * 從 /sdcard/rime 補充缺失的 userdb 與 custom_phrase.txt，不覆蓋目標已有項。
     */
    private fun migrateLegacyUserDict(methodName: String) {
        try {
            val legacyDir = "/sdcard/rime"
            if (userDataDir == legacyDir || sharedDataDir == legacyDir) return
            val legacy = File(legacyDir)
            if (!legacy.isDirectory) return
            val userDir = File(userDataDir)
            if (!userDir.exists() && !userDir.mkdirs()) return

            val items = legacy.listFiles() ?: return
            for (src in items) {
                val n = src.name
                val subDir = when {
                    n.endsWith(".userdb") -> "userdb"
                    n == "custom_phrase.txt" -> "dicts"
                    else -> continue
                }
                val legacyDst = File(userDir, n)
                val targetDir = File(userDir, subDir)
                val dst = File(targetDir, n)
                if (dst.exists() || legacyDst.exists()) continue
                if (!targetDir.exists() && !targetDir.mkdirs()) continue
                if (src.isDirectory) copyDir(src, dst) else copyFile(src, dst)
                Timber.d("%slegacy: copied %s -> %s/", methodName, n, subDir)
            }
        } catch (e: Exception) {
            Timber.e(e, "%slegacy migrate failed", methodName)
        }
    }

    /**
     * 冪等整理舊版根目錄散落文件到分層子目錄（schemas/、dicts/、models/、userdb/）。
     * 不覆蓋目標已存在的同名文件/目錄；已整理完成時僅掃描根目錄一次（< 1ms）。
     */
    private fun migrateToLayeredDirs(methodName: String) {
        migrateDirToLayered(methodName, File(userDataDir))
        if (sharedDataDir != userDataDir) {
            migrateDirToLayered(methodName, File(sharedDataDir))
        }
    }

    fun copyFileOrDir(path: String, overwrite: Boolean): Boolean {
        return try {
            val am = assetManager ?: return false
            val assetPath = File(RIME, path).path
            val assets = am.list(assetPath) ?: return false
            if (assets.isEmpty()) {
                copyAssetFile(path, overwrite)
            } else {
                val dir = File(sharedDataDir, path)
                if (!dir.exists()) dir.mkdirs()
                for (asset in assets) {
                    val subPath = File(path, asset).path
                    copyFileOrDir(subPath, overwrite)
                }
            }
            true
        } catch (e: Exception) {
            Timber.w(e, "copyFileOrDir failed: %s", path)
            false
        }
    }

    private fun copyAssetFile(fileName: String?, overwrite: Boolean) {
        if (fileName == null) return
        val am = assetManager ?: return
        val targetFileName = File(sharedDataDir, fileName).path
        val sourceFileName = File(RIME, fileName).path
        if (fileName.endsWith(".migrations.yaml")) {
            MigrationManifest.install(File(targetFileName), am.open(sourceFileName).use { it.readBytes() })
            return
        }
        if (File(targetFileName).exists() && !overwrite) return
        try {
            am.open(sourceFileName).use { input ->
                FileOutputStream(targetFileName).use { output ->
                    val buffer = ByteArray(1024)
                    var read: Int
                    while (input.read(buffer).also { read = it } != -1) {
                        output.write(buffer, 0, read)
                    }
                    output.flush()
                }
            }
        } catch (e: IOException) {
            Timber.w(e, "copyFile failed: %s", fileName)
        }
    }

    fun setTheme(theme: String) {
        themeName = theme
        appPrefs.looks.selectedTheme = themeName
        init()
    }

    fun getColorScheme(key: String): Map<String, String>? = presetColorSchemes?.get(key)

    private fun init() {
        Timber.d("init() themeName=%s schema_id=%s (JSON/DSL pure-UI pipeline)", themeName, schemaIdValue)
        try {
            val userDir = Hkrime.get_user_data_dir()
            val sharedDir = Hkrime.get_shared_data_dir()

            // 1) 纯本地强类型 JSON 主题加载（内置 Classic Apple + 可选 theme.json / themes/*.json），彻底脱离 librime C++
            fallbackColors = ThemeDefaults.defaultFallbackColors()
            val bundle = ThemeJsonLoader.loadFromDirs(userDir, sharedDir)
            themeBundle = bundle
            if (bundle.warnings.isNotEmpty()) {
                Timber.w("ThemeJsonLoader warnings: %s", bundle.warnings)
            }

            // 构建样式度量表
            val m = bundle.metrics
            val style = HashMap<String, Any?>(ThemeDefaults.systemStyleDefaults())
            style["color_scheme"] = bundle.defaultScheme
            style["keyboard_height"] = m.heightPortrait
            style["keyboard_height_land"] = m.heightLandscape
            style["horizontal_gap"] = m.gapX
            style["vertical_gap"] = m.gapY
            style["round_corner"] = m.cornerRadius
            style["key_text_size"] = m.keyTextSize
            style["key_long_text_size"] = m.longTextSize
            style["symbol_text_size"] = m.symbolTextSize
            style["candidate_view_height"] = m.candidateHeight
            style["candidate_text_size"] = m.candidateTextSize
            style["candidate_padding"] = m.candidatePadding
            style["candidate_spacing"] = m.candidateSpacing
            style["comment_text_size"] = m.commentTextSize
            style["comment_height"] = m.commentHeight
            style["comment_on_top"] = m.commentOnTop
            mDefaultStyle = style

            // 2) 将强类型 ThemeScheme 映射到 presetColorSchemes（含动态 MD3 取色，兼容配色选择器与所有子面板）
            val sysDark = isSystemNightMode()
            val colorMap = LinkedHashMap<String, Map<String, String>>()
            for ((key, value) in bundle.schemes) {
                val scheme = if (key == "md3") {
                    ThemeTokens.resolveMd3Scheme(appContext, sysDark)
                } else {
                    value
                }
                val compiled = ThemeTokens.compile(scheme, m)
                val flat = LinkedHashMap<String, String>()
                flat["name"] = scheme.name
                flat["light_scheme"] = scheme.lightScheme
                flat["dark_scheme"] = scheme.darkScheme
                for ((ck, cv) in compiled.toLegacyColorMap()) {
                    flat[ck] = String.format("0x%08x", cv)
                }
                colorMap[key] = flat
            }
            presetColorSchemes = colorMap

            // 3) 僅載入工程內置強類型 DSL 鍵盤佈局（不再允許用戶級外置自定義鍵盤佈局）
            val mergedPresetKeys = HashMap<String, Map<String, String>>()
            BuiltinKeyboards.registerPresetKeys(mergedPresetKeys)
            Key.presetKeys = mergedPresetKeys
            reset()
            Timber.d("init() reset done")
            initCurrentColors()
            initEnterLabels()
            Timber.d("init() finish")
        } catch (e: Exception) {
            Timber.e(e, "Config.init failed")
        }
    }

    fun reset() {
        Timber.d("reset()")
        if (!Hkrime.isInitialized()) {
            // 引擎仍在後台線程初始化：絕不在主線程搶 ENGINE_LOCK 等 400ms，直接用上次持久化的方案立刻畫出鍵盤。
            val saved = appPrefs.general.lastActiveSchemaId
            if (saved.isNotEmpty()) schemaIdValue = saved
        } else {
            val live = Hkrime.getSchemaId()
            if ((live.isNullOrEmpty() || live == ".default") && Hkrime.isMaintenancePending()) {
                val saved = appPrefs.general.lastActiveSchemaId
                schemaIdValue = if (saved.isNotEmpty()) saved else live
            } else {
                schemaIdValue = live
            }
        }
        val sid = schemaIdValue
        if (sid != null && !Hkrime.isMaintenancePending()) {
            mStyle = Hkrime.getSchemaValueCached(sid, "style") as? MutableMap<*, *>
        }
    }

    private fun getNestedValue(k1: String, k2: String): Any? {
        val style = mStyle
        if (style != null && style.containsKey(k1)) {
            val m = style[k1] as? Map<*, *>
            if (m != null && m.containsKey(k2)) return m[k2]
        }
        val def = mDefaultStyle
        if (def != null && def.containsKey(k1)) {
            val m = def[k1] as? Map<*, *>
            if (m != null && m.containsKey(k2)) return m[k2]
        }
        return null
    }

    private fun getNestedValue(k1: String, k2: String, defaultValue: Any?): Any? {
        val style = mStyle
        if (style != null && style.containsKey(k1)) {
            val m = style[k1] as? Map<*, *>
            if (m != null && m.containsKey(k2)) return m[k2]
        }
        val def = mDefaultStyle
        if (def != null && def.containsKey(k1)) {
            val m = def[k1] as? Map<*, *>
            if (m != null && m.containsKey(k2)) return m[k2]
        }
        return defaultValue
    }

    private fun getFlatValue(k1: String): Any? {
        val style = mStyle
        if (style != null && style.containsKey(k1)) return style[k1]
        val def = mDefaultStyle
        if (def != null && def.containsKey(k1)) return def[k1]
        return null
    }

    private fun getFlatValue(k1: String, defaultValue: Any?): Any? {
        val style = mStyle
        if (style != null && style.containsKey(k1)) return style[k1]
        val def = mDefaultStyle
        if (def != null && def.containsKey(k1)) return def[k1]
        return defaultValue
    }

    fun getValue(s: String): Any? {
        val ss = s.split("/")
        return when (ss.size) {
            1 -> getFlatValue(ss[0])
            2 -> getNestedValue(ss[0], ss[1])
            else -> null
        }
    }

    fun getValue(s: String, defaultValue: Any?): Any? {
        val ss = s.split("/")
        return when (ss.size) {
            1 -> getFlatValue(ss[0], defaultValue)
            2 -> getNestedValue(ss[0], ss[1], defaultValue)
            else -> null
        }
    }

    fun hasKey(s: String): Boolean = getValue(s) != null

    /** 當前方案 ID（由 reset() 與 Hkrime 同步）。 */
    val schemaId: String?
        get() = schemaIdValue

    /** 當前方案聲明的鍵盤類型（缺省 qwerty）。冷啟動維護中回退上次持久化類型，避免閃出 26 鍵。 */
    val currentSchemaKeyboardType: String
        get() {
            if (Hkrime.isMaintenancePending()) {
                val savedType = appPrefs.general.lastActiveKeyboardType
                if (savedType.isNotEmpty()) return savedType
            }
            return Hkrime.getSchemaKeyboardType(schemaIdValue)
        }

    /** 按「用戶覆蓋 → 方案推薦 → 主題 keyboard.defaults → 同類型首項」解析當前方案默認布局（支持 compatible_types）。 */
    val resolvedDefaultLayoutId: String
        get() {
            if (Hkrime.isMaintenancePending()) {
                val savedLayout = appPrefs.general.lastActiveLayoutId
                if (savedLayout.isNotEmpty()) return savedLayout
            }
            val sid = schemaIdValue
            val schemaType = currentSchemaKeyboardType
            val compatTypes = Hkrime.getSchemaCompatibleKeyboardTypes(sid)
            val schemaDef = sid?.let { Hkrime.getSchemaValueCached(it, "keyboard/default")?.toString() }
            val userSelected = appPrefs.looks.selectedKeyboardLayout(sid)
            val themeDefs = getValue("keyboard_defaults") as? Map<*, *>
            val resolved = KeyboardLayoutResolver.resolveDefaultLayout(
                schemaType,
                schemaDef,
                userSelected,
                themeDefs,
                null,
                compatTypes,
            )
            if (!Hkrime.isMaintenancePending() &&
                !sid.isNullOrEmpty() &&
                sid != ".default" &&
                resolved != appPrefs.general.lastActiveLayoutId
            ) {
                appPrefs.general.lastActiveLayoutId = resolved
            }
            return resolved
        }

    /** 列出當前可用內置且與指定方案 compatible_types 匹配的所有主鍵盤布局。 */
    fun getAvailableLayoutsForSchema(schemaId: String?): List<KeyboardLayoutResolver.LayoutInfo> =
        KeyboardLayoutResolver.availableLayouts(Hkrime.getSchemaCompatibleKeyboardTypes(schemaId), null)

    /** 列出當前可用內置且與當前方案 compatible_types 匹配的所有主鍵盤布局。 */
    val availableLayoutsForCurrentSchema: List<KeyboardLayoutResolver.LayoutInfo>
        get() = getAvailableLayoutsForSchema(schemaIdValue)

    /** 列出當前可用且與指定 keyboardType 嚴格匹配的所有主鍵盤布局。 */
    fun getAvailableLayoutsForType(keyboardType: String): List<KeyboardLayoutResolver.LayoutInfo> =
        KeyboardLayoutResolver.availableLayouts(keyboardType, null)

    /** 解析指定方案的默認主鍵盤布局 ID（結合用戶覆寫、主題默認與方案聲明）。 */
    fun getResolvedDefaultLayoutIdForSchema(
        schemaId: String?,
        schemaType: String?,
        schemaDefault: String?,
    ): String {
        val compatTypes = Hkrime.getSchemaCompatibleKeyboardTypes(schemaId)
        val userSelected = appPrefs.looks.selectedKeyboardLayout(schemaId)
        val themeDefs = getValue("keyboard_defaults") as? Map<*, *>
        return KeyboardLayoutResolver.resolveDefaultLayout(
            schemaType,
            schemaDefault,
            userSelected,
            themeDefs,
            null,
            compatTypes,
        )
    }

    /** 判斷指定布局是否屬於給定鍵盤類型。 */
    fun isKeyboardLayoutOfType(layoutId: String?, type: String?): Boolean =
        KeyboardLayoutResolver.isCompatible(layoutId, type, null)

    /**
     * 當前方案的鍵盤列表：第 0 項固定為當前方案解析出的默認主打字布局，
     * 其後按需懶加載內置工具鍵盤（`english`、`number`）。
     */
    val keyboardNames: List<String>
        get() {
            val keyboards = ArrayList<String>()
            keyboards.add(resolvedDefaultLayoutId)
            for (util in BuiltinKeyboards.utilityNames()) {
                if (!keyboards.contains(util)) keyboards.add(util)
            }
            return keyboards
        }

    fun destroy() {
        mDefaultStyle?.clear()
        mStyle?.clear()
        self = null
    }

    val keyboardPadding: IntArray
        get() = keyboardPaddingValue

    fun getKeyboardPadding(landMode: Boolean): IntArray {
        Timber.i("update KeyboardPadding: getKeyboardPadding(boolean land_mode)")
        return getKeyboardPadding(oneHandMode, landMode)
    }

    fun getKeyboardPadding(oneHandMode: Int, landMode: Boolean): IntArray {
        val padding = IntArray(3)
        this.oneHandMode = oneHandMode
        if (landMode) {
            padding[0] = getPixel("keyboard_padding_land")
            padding[1] = padding[0]
            padding[2] = getPixel("keyboard_padding_land_bottom")
        } else {
            when (oneHandMode) {
                0 -> {
                    padding[0] = getPixel("keyboard_padding")
                    padding[1] = padding[0]
                    padding[2] = getPixel("keyboard_padding_bottom")
                }
                1 -> {
                    padding[0] = getPixel("keyboard_padding_left")
                    padding[1] = getPixel("keyboard_padding_right")
                    padding[2] = getPixel("keyboard_padding_bottom")
                }
                2 -> {
                    padding[1] = getPixel("keyboard_padding_left")
                    padding[0] = getPixel("keyboard_padding_right")
                    padding[2] = getPixel("keyboard_padding_bottom")
                }
            }
        }
        keyboardPaddingValue = padding
        Timber.d(
            "update KeyboardPadding: %s %s %s one_hand_mode=%s",
            padding[0],
            padding[1],
            padding[2],
            oneHandMode,
        )
        return padding
    }

    fun getPixel(key: String): Int = getPixel(getFloat(key))

    fun getPixel(key: String, defaultValue: Int): Int {
        val v = getFloat(key, Float.MAX_VALUE)
        if (v == Float.MAX_VALUE) return defaultValue
        return getPixel(v)
    }

    // API 2.0
    fun getColor(key: String): Int? {
        if (curcentColors.containsKey(key)) {
            val cached = curcentColors[key]
            if (cached is Int) return cached
        }
        val o = getColorObject(key) ?: presetColorSchemes?.get(colorID)?.get(key)
        return parseColor(o)
    }

    // API 2.0
    fun getDrawable(m: Map<*, *>, k: String): Drawable? {
        if (m.containsKey(k)) {
            return drawableObject(m[k])
        }
        return null
    }

    fun getBoolean(key: String): Boolean {
        val o = getValue(key) ?: return true
        return o.toString().toBoolean()
    }

    fun getDouble(key: String): Double {
        val o = getValue(key) ?: return 0.0
        return o.toString().toDouble()
    }

    fun getFloat(key: String): Float {
        val o = getValue(key) ?: return 0f
        return o.toString().toFloat()
    }

    fun getFloat(key: String, defaultValue: Float): Float {
        val o = getValue(key, defaultValue) ?: return defaultValue
        return o.toString().toFloat()
    }

    fun getInt(key: String): Int {
        val o = getValue(key) ?: return 0
        return java.lang.Long.decode(o.toString()).toInt()
    }

    fun getString(key: String): String {
        val o = getValue(key) ?: return ""
        return o.toString()
    }

    // 获取当前配色方案的 key 的 value，或者从 fallback 获取值。
    private fun getColorObject(key: String): Any? {
        val schemes = presetColorSchemes ?: return null
        val cid = colorID ?: return null
        val map = schemes[cid] ?: return null
        appPrefs.looks.selectedColor = cid
        var o: Any? = map[key]
        var fallbackKey = key
        while (o == null && fallbackColors.containsKey(fallbackKey)) {
            fallbackKey = fallbackColors[fallbackKey] ?: break
            o = map[fallbackKey]
        }
        return o
    }

    fun hasDarkLight(): Boolean = hasDarkLightValue

    /**
     * 获取暗黑模式/明亮模式下配色方案的名称
     */
    private fun getColorSchemeName(darkMode: Boolean): String {
        val schemes = presetColorSchemes ?: return "default"
        var scheme = appPrefs.looks.selectedColor
        if (!schemes.containsKey(scheme)) scheme = getString("color_scheme")
        if (!schemes.containsKey(scheme)) scheme = "default"
        val color = schemes[scheme] ?: return scheme
        if (color.containsKey("dark_scheme") || color.containsKey("light_scheme")) {
            hasDarkLightValue = true
        }
        if (darkMode) {
            color["dark_scheme"]?.let { return it }
        } else {
            color["light_scheme"]?.let { return it }
        }
        return scheme
    }

    fun getCurrentColor(key: String): Int? = parseColor(getColorObject(key))

    val colorKeys: Array<String>
        get() = presetColorSchemes?.keys?.toTypedArray() ?: emptyArray()

    fun getColorNames(keys: Array<out String?>?): Array<String>? {
        if (keys == null) return null
        val schemes = presetColorSchemes ?: return null
        return Array(keys.size) { i ->
            val key = keys[i]
            val m = if (key != null) schemes[key] else null
            m?.get("name").orEmpty()
        }
    }

    fun getmEnterLabels(): Map<String, String> = mEnterLabels

    fun initEnterLabels() {
        val enterLabels = getValue("enter_labels")
        @Suppress("UNCHECKED_CAST")
        mEnterLabels = (enterLabels as? MutableMap<String, String>) ?: HashMap()

        val defaultEnterLabel = mEnterLabels["default"] ?: "Enter".also { mEnterLabels["default"] = it }
        mEnterLabels.putIfAbsent("done", defaultEnterLabel)
        mEnterLabels.putIfAbsent("go", defaultEnterLabel)
        mEnterLabels.putIfAbsent("next", defaultEnterLabel)
        mEnterLabels.putIfAbsent("none", defaultEnterLabel)
        mEnterLabels.putIfAbsent("pre", defaultEnterLabel)
        mEnterLabels.putIfAbsent("search", defaultEnterLabel)
        mEnterLabels.putIfAbsent("send", defaultEnterLabel)
    }

    fun getFont(key: String): Typeface = FontFallback.resolve(getString(key))

    // 返回 drawable。参数可以是颜色或者图片。如果参数缺失，返回 null
    private fun drawableObject(o: Any?): Drawable? {
        if (o == null) return null
        val name = o.toString()
        var color = parseColor(o)
        if (color == null && curcentColors.containsKey(name)) {
            color = parseColor(curcentColors[name])
        }
        if (color != null) {
            return GradientDrawable().apply { setColor(color) }
        }
        return drawableBitmapObject(name)
    }

    // 返回图片的 drawable。如果参数缺失、非图片，返回 null
    private fun drawableBitmapObject(o: Any?): Drawable? {
        if (o !is String) return null
        var name = o
        var nameDirectory = DataManager.getDataDir("backgrounds${File.separator}$backgroundFolder")
        var f = File(nameDirectory, name)
        if (!f.exists()) {
            nameDirectory = DataManager.getDataDir("backgrounds")
            f = File(nameDirectory, name)
        }
        if (!f.exists() && curcentColors.containsKey(name)) {
            val mapped = curcentColors[name]
            if (mapped is String) f = File(mapped)
        }
        if (f.exists()) {
            name = f.path
            if (name.contains(".9.png")) {
                val bitmap = BitmapFactory.decodeFile(name) ?: return null
                val chunk = bitmap.ninePatchChunk
                if (NinePatch.isNinePatchChunk(chunk)) {
                    @Suppress("DEPRECATION")
                    return NinePatchDrawable(bitmap, chunk, Rect(), null)
                }
            }
            return Drawable.createFromPath(name)
        }
        return null
    }

    fun getColorDrawable(key: String): Drawable? = drawableObject(getColorObject(key))

    val longTimeout: Int
        get() {
            val raw = appPrefs.keyboard.longPressTimeout
            return if (raw <= 60) {
                raw.coerceIn(10, 60) * 10 + 100
            } else {
                raw.coerceIn(100, 1000)
            }
        }

    val repeatInterval: Int
        get() = 50

    // 获取当前色彩 Config 2.0
    fun getCurrentColor_(key: String): Int? = curcentColors[key] as? Int

    // 返回 drawable。Config 2.0
    fun getDrawable_(key: String?): Drawable? {
        if (key == null) return null
        val o = curcentColors[key]
        return when (o) {
            is Int -> GradientDrawable().apply { setColor(o) }
            is String -> getDrawableBitmap_(key)
            else -> null
        }
    }

    // 返回图片或背景的 drawable, 支持 null 参数。Config 2.0
    fun getDrawable(
        key: String?,
        borderKey: String?,
        borderColorKey: String?,
        roundCornerKey: String?,
        alphaKey: String?,
    ): Drawable? {
        if (key == null) return null
        val drawable = getDrawableBitmap_(key)
        if (drawable != null) {
            if (alphaKey != null && hasKey(alphaKey)) {
                drawable.alpha = getInt("layout/alpha").coerceIn(0, 255)
            }
            return drawable
        }

        val o = curcentColors[key] as? Int ?: return null
        val gd = GradientDrawable()
        gd.setColor(o)

        if (roundCornerKey != null) gd.cornerRadius = getFloat(roundCornerKey)

        if (borderColorKey != null && borderKey != null) {
            val border = getPixel(borderKey)
            val borderColor = curcentColors[borderColorKey] as? Int
            if (borderColor != null && border > 0) {
                gd.setStroke(border, borderColor)
            }
        }

        if (alphaKey != null && hasKey(alphaKey)) {
            gd.alpha = getInt("layout/alpha").coerceIn(0, 255)
        }

        return gd
    }

    // 返回图片的 drawable。Config 2.0
    fun getDrawableBitmap_(key: String?): Drawable? {
        if (key == null) return null
        val path = curcentColors[key] as? String ?: return null
        if (path.contains(".9.png")) {
            val bitmap = BitmapFactory.decodeFile(path) ?: return null
            val chunk = bitmap.ninePatchChunk
            if (NinePatch.isNinePatchChunk(chunk)) {
                @Suppress("DEPRECATION")
                return NinePatchDrawable(bitmap, chunk, Rect(), null)
            }
        }
        return Drawable.createFromPath(path)
    }

    private fun isSystemNightMode(): Boolean {
        val mode = appContext.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK
        return mode == Configuration.UI_MODE_NIGHT_YES
    }

    // 初始化当前配色：仅在开启「键盘跟随系统深色」或选中 Material You 动态色（md3）时跟随系统深浅
    fun initCurrentColors() {
        val followDark = appPrefs.looks.autoDark
        val requested = appPrefs.looks.selectedColor
        val dark = if (requested == "md3") isSystemNightMode() else (followDark && isSystemNightMode())
        initCurrentColorsInternal(dark, followDark)
    }

    // 当系统切换暗黑模式时，刷新全部配色与 ThemeTokens（自动支持 MD3 动态取色与自动深色派生）
    fun initCurrentColors(darkMode: Boolean) {
        initCurrentColorsInternal(darkMode, true)
    }

    private fun initCurrentColorsInternal(darkMode: Boolean, followLightPairing: Boolean) {
        curcentColors.clear()
        val requestedId = appPrefs.looks.selectedColor
        val baseId = if (requestedId.isNotEmpty() && presetColorSchemes?.containsKey(requestedId) == true) {
            requestedId
        } else {
            getColorSchemeName(darkMode)
        }
        backgroundFolder = getString("background_folder")
        Timber.d(
            "initCurrentColors() baseId=%s darkMode=%s followLight=%s themeName=%s",
            baseId,
            darkMode,
            followLightPairing,
            themeName,
        )

        val bundle = themeBundle
        if (bundle != null) {
            val resolved = bundle.resolveScheme(baseId, darkMode, appContext, followLightPairing)
            colorID = resolved.id
            themeTokens = ThemeTokens.compile(resolved, bundle.metrics)
            appPrefs.looks.selectedColor = baseId
            for ((ck, cv) in themeTokens.toLegacyColorMap()) {
                curcentColors[ck] = cv
            }
            return
        }

        colorID = baseId
        val map = presetColorSchemes?.get(baseId)
        if (map == null) {
            Timber.i("no colorID %s", baseId)
            return
        }
        appPrefs.looks.selectedColor = baseId
        for ((k, v) in map) {
            val value = getColorRealValue(v)
            if (value != null) curcentColors[k] = value
        }
    }

    // 获取参数的真实 value，Config 2.0
    // 如果是色彩返回 int，如果是背景图返回 path string，如果处理失败返回 null
    private fun getColorRealValue(obj: Any?): Any? {
        if (obj == null) return null
        if (obj is Int) return obj
        if (obj is Long) return obj.toInt()
        var s = obj.toString()
        if (!s.matches(Regex(".*[.\\\\/].*"))) {
            try {
                s = s.lowercase(Locale.getDefault())
                if (s.startsWith("0x")) {
                    s = when {
                        s.length == 3 || s.length == 4 ->
                            String.format("#%02x000000", java.lang.Long.decode(s.substring(2)))
                        s.length < 8 ->
                            String.format("#%06x", java.lang.Long.decode(s.substring(2)))
                        s.length == 9 -> "#0" + s.substring(2)
                        else -> s
                    }
                }
                if (s.matches(Regex("(0x|#)?[a-f0-9]+"))) {
                    return Color.parseColor(s.replace("0x", "#"))
                }
            } catch (e: Exception) {
                Timber.e(e, "getColorRealValue() unknown color, %s ; object %s", s, obj)
            }
        }

        var nameDirectory = DataManager.getDataDir("backgrounds${File.separator}$backgroundFolder")
        var f = File(nameDirectory, s)
        if (!f.exists()) {
            nameDirectory = DataManager.getDataDir("backgrounds")
            f = File(nameDirectory, s)
        }
        return if (f.exists()) f.path else null
    }

    companion object {
        private const val RIME = "rime"
        private const val DEFAULT_NAME = "hakka.trime"

        @Volatile
        private var self: Config? = null
        private var assetManager: AssetManager? = null

        private val appPrefs: AppPrefs = AppPrefs.defaultInstance()
        private val sharedDataDir: String = appPrefs.conf.sharedDataDir
        private val userDataDir: String = appPrefs.conf.userDataDir

        @JvmStatic
        @Synchronized
        fun get(context: Context): Config = self ?: Config(context).also { self = it }

        private fun layeredSubdirFor(f: File): String? {
            val n = f.name
            if (f.isDirectory) {
                if (n.endsWith(".userdb")) return "userdb"
                if (n == "cn_dicts") return "dicts"
                return null
            }
            if (n.endsWith(".schema.yaml")) return "schemas"
            if (n.endsWith(".custom.yaml")) {
                if (n == "default.custom.yaml" ||
                    n == "user.custom.yaml" ||
                    n == "installation.custom.yaml"
                ) {
                    return null
                }
                return "schemas"
            }
            if (n.endsWith(".dict.yaml") ||
                n.endsWith(".tsv") ||
                n == "custom_phrase.txt" ||
                n == "hakka_syllables.txt" ||
                n == "hakka_char_freq.txt" ||
                n == "hakka_char_rank.txt"
            ) {
                return "dicts"
            }
            if (n.endsWith(".gram") || n.endsWith(".klm")) return "models"
            if (n.endsWith(".userdb.fastidx.bin") ||
                n.endsWith(".userdb.txt") ||
                n.endsWith(".bigram.tsv")
            ) {
                return "userdb"
            }
            return null
        }

        private fun purgeObsoleteLegacyFiles(root: File) {
            if (!root.isDirectory) return
            // Never touch userdb/ or models/! Only remove dead librime build artifacts and legacy .dict.yaml files.
            root.resolve("build").listFiles()?.forEach { f ->
                val n = f.name
                if (n.endsWith(".table.bin") || n.endsWith(".prism.bin") ||
                    n.endsWith(".reverse.bin") || n.endsWith(".schema.yaml") ||
                    n == "default.yaml"
                ) {
                    runCatching { f.delete() }
                }
            }
            root.resolve("dicts").listFiles()?.forEach { f ->
                val n = f.name
                if (n.endsWith(".dict.yaml") || n.endsWith(".migrations.yaml") ||
                    n == "hakka.tsv" || n == "hakka_zon.tsv" || n == "hakka_ext.tsv"
                ) {
                    runCatching { f.delete() }
                }
            }
            root.resolve("dicts/cn_dicts").listFiles()?.forEach { f ->
                val n = f.name
                if (n.endsWith(".dict.yaml") || n == "8105.tsv" || n == "base.tsv" ||
                    n == "others.tsv" || n == "rime_ice_words.tsv"
                ) {
                    runCatching { f.delete() }
                }
            }
        }

        private fun migrateDirToLayered(methodName: String, root: File) {
            try {
                if (!root.isDirectory) return
                val items = root.listFiles() ?: return
                var moved = 0
                for (src in items) {
                    val sub = layeredSubdirFor(src) ?: continue
                    val dstDir = File(root, sub)
                    if (!dstDir.exists() && !dstDir.mkdirs()) continue
                    val dst = File(dstDir, src.name)
                    if (dst.exists()) continue
                    if (src.renameTo(dst)) moved++
                }
                if (moved > 0) {
                    Timber.i("%ssegmented %d legacy entries in %s", methodName, moved, root.absolutePath)
                }
            } catch (e: Exception) {
                Timber.w(e, "%ssegmented migrate failed for %s", methodName, root)
            }
        }

        @Throws(IOException::class)
        private fun copyFile(src: File, dst: File) {
            FileInputStream(src).use { input ->
                FileOutputStream(dst).use { output ->
                    val buf = ByteArray(8192)
                    var n: Int
                    while (input.read(buf).also { n = it } > 0) {
                        output.write(buf, 0, n)
                    }
                }
            }
        }

        @Throws(IOException::class)
        private fun copyDir(src: File, dst: File) {
            if (!dst.exists() && !dst.mkdirs()) return
            val children = src.listFiles() ?: return
            for (c in children) {
                val t = File(dst, c.name)
                if (c.isDirectory) copyDir(c, t) else copyFile(c, t)
            }
        }

        private fun getPixel(f: Float?): Int {
            if (f == null) return 0
            return TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_SP,
                f,
                Resources.getSystem().displayMetrics,
            ).toInt()
        }

        @JvmStatic
        fun getColor(context: Context, m: Map<*, *>, k: String): Int? {
            if (!m.containsKey(k)) return null
            val o = m[k]
            return parseColor(o) ?: o?.let { get(context).getCurrentColor(it.toString()) }
        }

        @JvmStatic
        fun getValue(m: Map<*, *>, k: String, o: Any?): Any? =
            if (m.containsKey(k)) m[k] else o

        @JvmStatic
        @JvmOverloads
        fun getString(m: Map<*, *>, k: String, s: Any? = ""): String =
            getValue(m, k, s)?.toString().orEmpty()

        private fun parseColor(obj: Any?): Int? {
            if (obj == null) return null
            if (obj is Int) return obj
            if (obj is Long) return obj.toInt()
            return parseColor(obj.toString())
        }

        private fun parseColor(raw: String): Int? {
            if (raw.contains(".")) return null // picture name
            return try {
                var s = raw.lowercase(Locale.getDefault())
                if (s.startsWith("0x")) {
                    s = when {
                        s.length == 3 || s.length == 4 ->
                            String.format("#%02x000000", java.lang.Long.decode(s.substring(2)))
                        s.length < 8 ->
                            String.format("#%06x", java.lang.Long.decode(s.substring(2)))
                        s.length == 9 -> "#0" + s.substring(2)
                        else -> s
                    }
                }
                Color.parseColor(s.replace("0x", "#"))
            } catch (_: Exception) {
                null
            }
        }
    }
}
