package com.hazukieq.hkrime.ime.panel

import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.graphics.ColorUtils
import androidx.core.widget.ImageViewCompat
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.hazukieq.hkrime.core.Hkrime
import com.hazukieq.hkrime.data.AppPrefs
import com.hazukieq.hkrime.data.Config
import com.hazukieq.hkrime.ime.core.Trime
import com.hazukieq.hkrime.ime.dialog.ImePickerDialogs
import com.hazukieq.hkrime.settings.PrefMainActivity
import com.hazukieq.hkrime.util.HkrimeUtils
import com.hazukieq.hkrime.util.SchemaSpecValidator
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 原生快捷面板（现代网格美学设计，按场景采用差异化视觉呈现）：
 * - [Mode.THEME]：3 列「微缩键盘配色预览卡」（直出底板 / 主键 / 功能键 / 强调键色块 + 选中勾标）；
 * - [Mode.SWITCH]：2 列「控制中心拨片开关磁贴」（真实胶囊滑块开关 + 柔色激活态 + 右上角直达全部设置）；
 * - [Mode.LAYOUT] / [Mode.SCHEMA] / [Mode.SCHEMA_MANAGE]：2 列「清爽卡片网格」（类型标签 + 选中圆勾）。
 */
class QuickSheetPanelController(
    private val context: Context,
    private val keyboardView: View,
    private val inputArea: ViewGroup,
    private val panelRoot: View,
    private val btnBack: View,
    private val iconBack: ImageView,
    private val titleView: TextView,
    private val actionView: TextView,
    private val topDivider: View,
    private val listView: RecyclerView,
    private val emptyView: TextView,
) {
    enum class Mode {
        LAYOUT,
        SWITCH,
        THEME,
        SCHEMA,
        SCHEMA_MANAGE,
    }

    private data class ThemeSwatch(
        val canvas: Int,
        val key: Int,
        val functional: Int,
        val accent: Int,
    )

    private data class SheetItem(
        val id: String,
        val title: String,
        val subtitle: String = "",
        val tagText: String = "",
        val selected: Boolean = false,
        val isToggle: Boolean = false,
        val themeSwatch: ThemeSwatch? = null,
        val onClick: () -> Unit,
    )

    var onDismissed: (() -> Unit)? = null

    val isShown: Boolean get() = panelRoot.visibility == View.VISIBLE
    var currentMode: Mode? = null
        private set

    private var items: List<SheetItem> = emptyList()
    private val adapter = SheetAdapter()
    private val gridLayoutManager = GridLayoutManager(context, 2)
    private val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var availableSchemas: List<Pair<String, String>> = emptyList()
    private val initialEnabledSchemas = LinkedHashSet<String>()
    private val pendingEnabledSchemas = LinkedHashSet<String>()
    private var savingSchemas: Boolean = false

    // Theme colors synced from active IME Config
    private var panelBgColor: Int = 0xFFD2D5DC.toInt()
    private var cardBgColor: Int = 0xFFFFFFFF.toInt()
    private var textColor: Int = 0xFF141519.toInt()
    private var subTextColor: Int = 0xFF727680.toInt()
    private var accentColor: Int = 0xFF007AFF.toInt()
    private var actionBgColor: Int = 0xFFE5E7EB.toInt()

    init {
        listView.layoutManager = gridLayoutManager
        listView.adapter = adapter
        listView.itemAnimator = null
        btnBack.setOnClickListener {
            if (currentMode == Mode.SCHEMA_MANAGE && !savingSchemas) {
                currentMode = Mode.SCHEMA
                refresh()
            } else {
                hide()
            }
        }
        applyTheme()
    }

    fun applyTheme() {
        val cfg = runCatching { Config.get(context) }.getOrNull()
        panelBgColor = cfg?.getColor("keyboard_back_color") ?: 0xFFD2D5DC.toInt()
        cardBgColor = cfg?.getColor("key_back_color") ?: 0xFFFFFFFF.toInt()
        textColor = cfg?.getColor("key_text_color") ?: 0xFF141519.toInt()
        subTextColor = ColorUtils.setAlphaComponent(textColor, 140)
        accentColor = cfg?.getColor("hilited_key_back_color") ?: 0xFF007AFF.toInt()
        actionBgColor = ColorUtils.setAlphaComponent(accentColor, 26)

        panelRoot.setBackgroundColor(panelBgColor)
        titleView.setTextColor(textColor)
        ImageViewCompat.setImageTintList(iconBack, ColorStateList.valueOf(textColor))
        topDivider.setBackgroundColor(ColorUtils.setAlphaComponent(textColor, 22))
        actionView.setTextColor(accentColor)
        actionView.background = makeCardBackground(actionBgColor, 0, dp(14).toFloat())
        emptyView.setTextColor(subTextColor)

        listView.recycledViewPool.clear()
        adapter.notifyDataSetChanged()
    }

    fun show(mode: Mode) {
        currentMode = mode
        applyTheme()
        refresh()

        val kbHeight = when {
            keyboardView.height > 0 -> keyboardView.height
            keyboardView.measuredHeight > 0 -> keyboardView.measuredHeight
            else -> dp(252)
        }
        inputArea.layoutParams?.let { lp ->
            lp.height = kbHeight
            inputArea.requestLayout()
        }
        panelRoot.layoutParams?.let { lp ->
            lp.height = kbHeight
            panelRoot.layoutParams = lp
        }
        keyboardView.visibility = View.GONE
        panelRoot.visibility = View.VISIBLE
        listView.scrollToPosition(0)
    }

    fun destroy() {
        ioScope.cancel()
        onDismissed = null
    }

    fun hide() {
        if (!isShown) return
        currentMode = null
        panelRoot.visibility = View.GONE
        keyboardView.visibility = View.VISIBLE
        inputArea.layoutParams?.let { lp ->
            lp.height = ViewGroup.LayoutParams.WRAP_CONTENT
            inputArea.requestLayout()
        }
        onDismissed?.invoke()
    }

    fun refresh() {
        val targetSpan = when (currentMode) {
            Mode.THEME -> 3
            Mode.LAYOUT, Mode.SWITCH, Mode.SCHEMA, Mode.SCHEMA_MANAGE -> 2
            null -> return
        }
        if (gridLayoutManager.spanCount != targetSpan) {
            gridLayoutManager.spanCount = targetSpan
            listView.recycledViewPool.clear()
        }

        when (currentMode) {
            Mode.LAYOUT -> bindLayoutItems()
            Mode.SWITCH -> bindSwitchItems()
            Mode.THEME -> bindThemeItems()
            Mode.SCHEMA -> bindSchemaItems()
            Mode.SCHEMA_MANAGE -> bindSchemaManageItems()
            null -> return
        }
        if (items.isEmpty()) {
            listView.visibility = View.GONE
            emptyView.visibility = View.VISIBLE
        } else {
            emptyView.visibility = View.GONE
            listView.visibility = View.VISIBLE
        }
        adapter.notifyDataSetChanged()
    }

    private fun bindLayoutItems() {
        val cfg = runCatching { Config.get(context) }.getOrNull()
        val schemaId = Hkrime.getSchemaId().orEmpty()
        val schemaName = Hkrime.getSchemaName().orEmpty().ifEmpty { schemaId }
        val prefs = AppPrefs.defaultInstance().looks
        val overrideId = prefs.selectedKeyboardLayout(schemaId)
        val activeId = cfg?.resolvedDefaultLayoutId.orEmpty()
        val layouts = cfg?.availableLayoutsForCurrentSchema.orEmpty()

        titleView.text = if (schemaName.isNotEmpty()) "键盘布局 · $schemaName" else "键盘布局"
        if (overrideId.isNotEmpty()) {
            actionView.text = "恢复默认"
            actionView.visibility = View.VISIBLE
            actionView.setOnClickListener {
                prefs.setSelectedKeyboardLayout(schemaId, "")
                Trime.getServiceOrNull()?.initKeyboard()
                hide()
            }
        } else {
            actionView.visibility = View.GONE
            actionView.setOnClickListener(null)
        }
        emptyView.text = "当前方案暂无可切换布局"

        items = layouts.map { info ->
            val isCurrent = info.id == activeId
            SheetItem(
                id = info.id,
                title = info.name,
                subtitle = info.id,
                tagText = formatKeyboardType(info.type),
                selected = isCurrent,
                onClick = {
                    if (!isCurrent) {
                        prefs.setSelectedKeyboardLayout(schemaId, info.id)
                        Trime.getServiceOrNull()?.initKeyboard()
                    }
                    hide()
                },
            )
        }
    }

    private fun bindSwitchItems() {
        val kb = AppPrefs.defaultInstance().keyboard
        titleView.text = "快捷开关"
        actionView.text = "更多设置 ›"
        actionView.visibility = View.VISIBLE
        actionView.setOnClickListener {
            hide()
            val intent = Intent(context, PrefMainActivity::class.java).apply {
                addFlags(
                    Intent.FLAG_ACTIVITY_NEW_TASK or
                        Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED or
                        Intent.FLAG_ACTIVITY_CLEAR_TOP,
                )
            }
            context.startActivity(intent)
        }
        emptyView.text = ""

        val defs = mutableListOf(
            Triple("繁体输出", if (kb.globalTraditionalOutput) "繁體字输出" else "简体字输出", kb.globalTraditionalOutput),
            Triple("Emoji 联想", "候选附带表情", kb.globalEmojiEnabled),
            Triple("颜文字", "候选附带颜文字", kb.globalYwzEnabled),
        )
        val schemaId = runCatching { Hkrime.getSchemaId() }.getOrNull()
        if (ImePickerDialogs.supportsNeuralModelSwitch(schemaId)) {
            val useZh = kb.isSchemaNeuralMandarinEnabled(schemaId)
            defs.add(
                Triple(
                    "神经模型",
                    if (useZh) "普通话底座（独立记忆桶）" else "方言底座（默认）",
                    useZh,
                ),
            )
        }
        items = defs.mapIndexed { idx, (title, sub, enabled) ->
            SheetItem(
                id = "switch_$idx",
                title = title,
                subtitle = sub,
                selected = enabled,
                isToggle = true,
                onClick = {
                    ImePickerDialogs.toggleGlobalEnhancement(idx)
                    refresh()
                },
            )
        }
    }

    private fun buildSchemaNameMap(): Map<String, String> {
        val avail = runCatching { Hkrime.get_available_schema_list() }.getOrNull().orEmpty()
        val out = HashMap<String, String>(avail.size)
        for (m in avail) {
            val id = m["schema_id"]?.trim().orEmpty()
            val name = m["name"]?.trim().orEmpty()
            if (id.isNotEmpty() && name.isNotEmpty()) out[id] = name
        }
        return out
    }

    private fun formatCompatKeyboards(schemaId: String): String {
        val compatTypes = runCatching { Hkrime.getSchemaCompatibleKeyboardTypes(schemaId) }
            .getOrDefault(emptyList())
            .map { formatKeyboardType(it) }
            .distinct()
        return compatTypes.joinToString(" · ")
    }

    private fun bindSchemaItems() {
        val selectedList = runCatching { Hkrime.get_selected_schema_list() }.getOrNull().orEmpty()
        val fallbackNames = runCatching { Hkrime.getSchemaNames() }.getOrNull() ?: emptyArray()
        val nameById = buildSchemaNameMap()
        val currentIdx = runCatching { Hkrime.getSchemaIndex() }.getOrDefault(-1)

        titleView.text = "输入方案"
        actionView.text = "管理方案"
        actionView.visibility = View.VISIBLE
        actionView.setOnClickListener {
            openSchemaManage()
        }
        emptyView.text = "暂无已启用的输入方案"

        items = selectedList.mapIndexed { idx, map ->
            val id = map["schema_id"]?.trim().orEmpty()
            val name = map["name"]?.trim()?.takeIf { it.isNotEmpty() }
                ?: nameById[id]
                ?: fallbackNames.getOrNull(idx)?.takeIf { it.isNotBlank() }
                ?: id
            val isCurrent = idx == currentIdx
            SheetItem(
                id = id.ifEmpty { "schema_$idx" },
                title = name,
                subtitle = formatCompatKeyboards(id),
                selected = isCurrent,
                onClick = {
                    if (!isCurrent) {
                        synchronized(Hkrime.ENGINE_LOCK) { Hkrime.selectSchema(idx) }
                    }
                    hide()
                },
            )
        }
    }

    private fun openSchemaManage() {
        val avail = runCatching { Hkrime.get_available_schema_list() }.getOrNull().orEmpty()
        availableSchemas = avail.mapNotNull { m ->
            val id = m["schema_id"]?.trim().orEmpty()
            if (id.isEmpty()) null else id to (m["name"]?.trim().orEmpty().ifEmpty { id })
        }.sortedBy { it.first }
        initialEnabledSchemas.clear()
        pendingEnabledSchemas.clear()
        runCatching { Hkrime.get_selected_schema_list() }.getOrNull().orEmpty()
            .mapNotNull { it["schema_id"]?.trim()?.takeIf { id -> id.isNotEmpty() } }
            .forEach {
                initialEnabledSchemas.add(it)
                pendingEnabledSchemas.add(it)
            }
        savingSchemas = false
        currentMode = Mode.SCHEMA_MANAGE
        refresh()
    }

    private fun bindSchemaManageItems() {
        val hasChanges = pendingEnabledSchemas != initialEnabledSchemas
        titleView.text = "管理输入方案"
        actionView.text = when {
            savingSchemas -> "部署中…"
            hasChanges -> "保存"
            else -> "完成"
        }
        actionView.visibility = View.VISIBLE
        actionView.setOnClickListener {
            if (!savingSchemas) saveManagedSchemas()
        }
        emptyView.text = "未找到可用方案"

        items = availableSchemas.map { (id, name) ->
            val enabled = id in pendingEnabledSchemas
            SheetItem(
                id = "manage_$id",
                title = name,
                subtitle = formatCompatKeyboards(id),
                selected = enabled,
                isToggle = true,
                onClick = {
                    if (savingSchemas) return@SheetItem
                    if (enabled) {
                        if (pendingEnabledSchemas.size > 1) pendingEnabledSchemas.remove(id)
                    } else {
                        pendingEnabledSchemas.add(id)
                    }
                    refresh()
                },
            )
        }
    }

    private fun saveManagedSchemas() {
        // 惰性跳过：启用集合未发生任何变更时直接返回方案列表，不触发无意义的 redeploy。
        if (pendingEnabledSchemas == initialEnabledSchemas) {
            currentMode = Mode.SCHEMA
            refresh()
            return
        }
        val chosen = availableSchemas.map { it.first }.filter { it in pendingEnabledSchemas }
        if (chosen.isEmpty()) return
        savingSchemas = true
        refresh()
        ioScope.launch {
            val userDir = runCatching { Hkrime.get_user_data_dir() }.getOrNull()?.takeIf { it.isNotBlank() }?.let { File(it) }
            val sharedDir = runCatching { Hkrime.get_shared_data_dir() }.getOrNull()?.takeIf { it.isNotBlank() }?.let { File(it) }
            val validIds = ArrayList<String>(chosen.size)
            val rejected = ArrayList<String>()
            var deployed = false
            withContext(Dispatchers.IO) {
                for (id in chosen) {
                    val check = SchemaSpecValidator.validateSchemaFiles(userDir, sharedDir, id)
                    if (check.valid) validIds.add(id) else rejected.add(check.formatMessage())
                }
                if (validIds.isNotEmpty() && validIds.toSet() != initialEnabledSchemas) {
                    Hkrime.selectSchemas(validIds.toTypedArray())
                    HkrimeUtils.deploy(context)
                    deployed = true
                }
            }
            if (rejected.isNotEmpty()) {
                com.blankj.utilcode.util.ToastUtils.showLong(rejected.joinToString("\n"))
            }
            if (deployed) {
                runCatching { Trime.getServiceOrNull()?.initKeyboard() }
            }
            savingSchemas = false
            if (isShown && currentMode == Mode.SCHEMA_MANAGE) {
                currentMode = Mode.SCHEMA
                refresh()
            }
        }
    }

    private fun bindThemeItems() {
        val cfg = runCatching { Config.get(context) }.getOrNull()
        val prefs = AppPrefs.defaultInstance().looks
        val selectedColor = prefs.selectedColor
        val keys = cfg?.colorKeys ?: emptyArray()
        val names = cfg?.getColorNames(keys) ?: emptyArray()

        titleView.text = "主题配色"
        actionView.visibility = View.GONE
        actionView.setOnClickListener(null)
        emptyView.text = "暂无可用配色方案"

        items = keys.indices.map { i ->
            val key = keys[i]
            val name = names.getOrNull(i)?.takeIf { it.isNotBlank() } ?: key
            val isCurrent = key == selectedColor
            val swatch = resolveThemeSwatch(cfg, key)
            SheetItem(
                id = key,
                title = name,
                selected = isCurrent,
                themeSwatch = swatch,
                onClick = {
                    if (!isCurrent) {
                        prefs.selectedColor = key
                        Trime.getServiceOrNull()?.initKeyboard()
                        applyTheme()
                        refresh()
                    }
                },
            )
        }
    }

    private fun resolveThemeSwatch(cfg: Config?, colorKey: String): ThemeSwatch {
        val map = cfg?.getColorScheme(colorKey)
        val canvas = parseHexColor(map?.get("keyboard_back_color")) ?: 0xFFD2D5DC.toInt()
        val key = parseHexColor(map?.get("key_back_color")) ?: 0xFFFFFFFF.toInt()
        val func = parseHexColor(map?.get("off_key_back_color")) ?: 0xFFB6BCC8.toInt()
        val accent = parseHexColor(map?.get("hilited_key_back_color")) ?: 0xFF007AFF.toInt()
        return ThemeSwatch(canvas = canvas, key = key, functional = func, accent = accent)
    }

    private fun parseHexColor(raw: String?): Int? {
        val s = raw?.trim().orEmpty()
        if (s.isEmpty()) return null
        return runCatching {
            when {
                s.startsWith("#") -> Color.parseColor(s)
                s.startsWith("0x", ignoreCase = true) -> {
                    val hex = s.substring(2)
                    val v = hex.toLong(16)
                    if (hex.length <= 6) (0xFF000000L or v).toInt() else v.toInt()
                }
                else -> null
            }
        }.getOrNull()
    }

    private fun formatKeyboardType(type: String): String = when (type.lowercase()) {
        "12key" -> "12键"
        "9key" -> "9键"
        "qwerty" -> "26键"
        "wubi" -> "五笔"
        "stroke" -> "笔画"
        "bopomofo" -> "注音"
        "physic", "physical" -> "外设"
        else -> type
    }

    private inner class SheetAdapter : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
        private val typeTheme = 1
        private val typeCard = 2

        override fun getItemViewType(position: Int): Int =
            if (items[position].themeSwatch != null) typeTheme else typeCard

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
            return if (viewType == typeTheme) createThemeHolder() else createCardHolder()
        }

        private fun createThemeHolder(): ThemeViewHolder {
            val root = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
                setPadding(dp(7), dp(7), dp(7), dp(8))
                layoutParams = RecyclerView.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ).apply {
                    setMargins(dp(4), dp(0), dp(4), dp(8))
                }
                isClickable = true
                isFocusable = true
            }

            // 微缩键盘色板预览盒
            val previewWrap = FrameLayout(context).apply {
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    dp(54),
                )
            }

            val miniDeck = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                setPadding(dp(6), dp(6), dp(6), dp(6))
                layoutParams = FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT,
                )
            }

            fun keyRow(vararg weights: Float): Pair<LinearLayout, List<View>> {
                val row = LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        0,
                        1f,
                    )
                }
                val views = weights.mapIndexed { idx, w ->
                    View(context).apply {
                        layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, w).apply {
                            if (idx > 0) marginStart = dp(3)
                        }
                    }.also { row.addView(it) }
                }
                return row to views
            }

            val (row1, r1Keys) = keyRow(1f, 1f, 1f, 1f)
            val (row2, r2Keys) = keyRow(1f, 2f, 1.2f)
            (row2.layoutParams as LinearLayout.LayoutParams).topMargin = dp(4)
            miniDeck.addView(row1)
            miniDeck.addView(row2)
            previewWrap.addView(miniDeck)

            val checkBadge = TextView(context).apply {
                text = "✓"
                setTextColor(Color.WHITE)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f)
                typeface = Typeface.DEFAULT_BOLD
                gravity = Gravity.CENTER
                layoutParams = FrameLayout.LayoutParams(dp(18), dp(18), Gravity.TOP or Gravity.END).apply {
                    topMargin = dp(4)
                    marginEnd = dp(4)
                }
                visibility = View.GONE
            }
            previewWrap.addView(checkBadge)

            val titleTv = TextView(context).apply {
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                gravity = Gravity.CENTER
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ).apply { topMargin = dp(6) }
            }

            root.addView(previewWrap)
            root.addView(titleTv)
            return ThemeViewHolder(
                card = root,
                miniDeck = miniDeck,
                primaryKeys = listOf(r1Keys[1], r1Keys[2], r2Keys[1]),
                funcKeys = listOf(r1Keys[0], r1Keys[3], r2Keys[0]),
                accentKey = r2Keys[2],
                checkBadge = checkBadge,
                titleTv = titleTv,
            )
        }

        private fun createCardHolder(): CardViewHolder {
            val card = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(12), dp(11), dp(12), dp(11))
                minimumHeight = dp(68)
                gravity = Gravity.CENTER_VERTICAL
                layoutParams = RecyclerView.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ).apply {
                    setMargins(dp(4), dp(0), dp(4), dp(8))
                }
                isClickable = true
                isFocusable = true
            }

            val topRow = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                )
            }

            val titleTv = TextView(context).apply {
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginEnd = dp(6)
                }
            }

            // 方案/布局类型小标签
            val tagTv = TextView(context).apply {
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f)
                setPadding(dp(6), dp(2), dp(6), dp(2))
                visibility = View.GONE
            }

            // 选中圆勾（单选模式）
            val checkDot = TextView(context).apply {
                text = "✓"
                setTextColor(Color.WHITE)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f)
                typeface = Typeface.DEFAULT_BOLD
                gravity = Gravity.CENTER
                layoutParams = LinearLayout.LayoutParams(dp(18), dp(18)).apply {
                    marginStart = dp(4)
                }
                visibility = View.GONE
            }

            // iOS 风格胶囊开关（开关/多选模式）
            val toggleTrack = FrameLayout(context).apply {
                layoutParams = LinearLayout.LayoutParams(dp(34), dp(20)).apply {
                    marginStart = dp(4)
                }
                setPadding(dp(2), dp(2), dp(2), dp(2))
                visibility = View.GONE
            }
            val toggleThumb = View(context).apply {
                layoutParams = FrameLayout.LayoutParams(dp(16), dp(16), Gravity.START or Gravity.CENTER_VERTICAL)
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(Color.WHITE)
                }
            }
            toggleTrack.addView(toggleThumb)

            topRow.addView(titleTv)
            topRow.addView(tagTv)
            topRow.addView(checkDot)
            topRow.addView(toggleTrack)

            val subTv = TextView(context).apply {
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ).apply { topMargin = dp(4) }
                visibility = View.GONE
            }

            card.addView(topRow)
            card.addView(subTv)
            return CardViewHolder(card, titleTv, subTv, tagTv, checkDot, toggleTrack, toggleThumb)
        }

        override fun getItemCount(): Int = items.size

        override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
            val item = items[position]
            when (holder) {
                is ThemeViewHolder -> bindThemeHolder(holder, item)
                is CardViewHolder -> bindCardHolder(holder, item)
            }
        }

        private fun bindThemeHolder(holder: ThemeViewHolder, item: SheetItem) {
            val swatch = item.themeSwatch ?: return
            val stroke = if (item.selected) accentColor else 0
            val strokePx = if (item.selected) dp(2) else 0
            holder.card.background = makeCardBackground(cardBgColor, stroke, dp(12).toFloat(), strokePx)
            holder.card.setOnClickListener { item.onClick() }

            holder.miniDeck.background = GradientDrawable().apply {
                cornerRadius = dp(8).toFloat()
                setColor(swatch.canvas)
            }
            val keyRadius = dp(3).toFloat()
            holder.primaryKeys.forEach { v ->
                v.background = GradientDrawable().apply {
                    cornerRadius = keyRadius
                    setColor(swatch.key)
                }
            }
            holder.funcKeys.forEach { v ->
                v.background = GradientDrawable().apply {
                    cornerRadius = keyRadius
                    setColor(swatch.functional)
                }
            }
            holder.accentKey.background = GradientDrawable().apply {
                cornerRadius = keyRadius
                setColor(swatch.accent)
            }

            if (item.selected) {
                holder.checkBadge.visibility = View.VISIBLE
                holder.checkBadge.background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(accentColor)
                }
                holder.titleTv.setTextColor(accentColor)
            } else {
                holder.checkBadge.visibility = View.GONE
                holder.titleTv.setTextColor(textColor)
            }
            holder.titleTv.text = item.title
        }

        private fun bindCardHolder(holder: CardViewHolder, item: SheetItem) {
            val bg = if (item.selected) {
                ColorUtils.blendARGB(cardBgColor, accentColor, 0.09f)
            } else {
                cardBgColor
            }
            val stroke = if (item.selected) ColorUtils.setAlphaComponent(accentColor, 170) else 0
            val strokePx = if (item.selected) dp(1).coerceAtLeast(2) else 0
            holder.card.background = makeCardBackground(bg, stroke, dp(12).toFloat(), strokePx)
            holder.card.setOnClickListener { item.onClick() }

            holder.titleTv.text = item.title
            holder.titleTv.setTextColor(if (item.selected && !item.isToggle) accentColor else textColor)

            if (item.subtitle.isNotEmpty()) {
                holder.subTv.visibility = View.VISIBLE
                holder.subTv.text = item.subtitle
                holder.subTv.setTextColor(subTextColor)
            } else {
                holder.subTv.visibility = View.GONE
            }

            if (item.tagText.isNotEmpty()) {
                holder.tagTv.visibility = View.VISIBLE
                holder.tagTv.text = item.tagText
                holder.tagTv.setTextColor(if (item.selected) accentColor else subTextColor)
                holder.tagTv.background = GradientDrawable().apply {
                    cornerRadius = dp(6).toFloat()
                    setColor(
                        if (item.selected) ColorUtils.setAlphaComponent(accentColor, 26)
                        else ColorUtils.setAlphaComponent(textColor, 16),
                    )
                }
            } else {
                holder.tagTv.visibility = View.GONE
            }

            if (item.isToggle) {
                holder.checkDot.visibility = View.GONE
                holder.toggleTrack.visibility = View.VISIBLE
                holder.toggleTrack.background = GradientDrawable().apply {
                    cornerRadius = dp(10).toFloat()
                    setColor(if (item.selected) accentColor else ColorUtils.setAlphaComponent(textColor, 46))
                }
                val lp = holder.toggleThumb.layoutParams as FrameLayout.LayoutParams
                lp.gravity = (if (item.selected) Gravity.END else Gravity.START) or Gravity.CENTER_VERTICAL
                holder.toggleThumb.layoutParams = lp
            } else {
                holder.toggleTrack.visibility = View.GONE
                if (item.selected) {
                    holder.checkDot.visibility = View.VISIBLE
                    holder.checkDot.background = GradientDrawable().apply {
                        shape = GradientDrawable.OVAL
                        setColor(accentColor)
                    }
                } else {
                    holder.checkDot.visibility = View.GONE
                }
            }
        }
    }

    private class ThemeViewHolder(
        val card: LinearLayout,
        val miniDeck: LinearLayout,
        val primaryKeys: List<View>,
        val funcKeys: List<View>,
        val accentKey: View,
        val checkBadge: TextView,
        val titleTv: TextView,
    ) : RecyclerView.ViewHolder(card)

    private class CardViewHolder(
        val card: LinearLayout,
        val titleTv: TextView,
        val subTv: TextView,
        val tagTv: TextView,
        val checkDot: TextView,
        val toggleTrack: FrameLayout,
        val toggleThumb: View,
    ) : RecyclerView.ViewHolder(card)

    private fun makeCardBackground(
        fillColor: Int,
        strokeColor: Int,
        radiusPx: Float,
        strokePx: Int = if (strokeColor != 0) dp(1).coerceAtLeast(1) else 0,
    ): StateListDrawable {
        val normal = GradientDrawable().apply {
            cornerRadius = radiusPx
            setColor(fillColor)
            if (strokeColor != 0 && strokePx > 0) setStroke(strokePx, strokeColor)
        }
        val pressed = GradientDrawable().apply {
            cornerRadius = radiusPx
            setColor(ColorUtils.blendARGB(fillColor, textColor, 0.10f))
            if (strokeColor != 0 && strokePx > 0) setStroke(strokePx, strokeColor)
        }
        return StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_pressed), pressed)
            addState(intArrayOf(), normal)
        }
    }

    private fun dp(value: Int): Int =
        (value * context.resources.displayMetrics.density + 0.5f).toInt()
}
