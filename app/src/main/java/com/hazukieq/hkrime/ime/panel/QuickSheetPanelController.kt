package com.hazukieq.hkrime.ime.panel

import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.graphics.ColorUtils
import androidx.core.widget.ImageViewCompat
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.hazukieq.hkrime.core.Rime
import com.hazukieq.hkrime.data.AppPrefs
import com.hazukieq.hkrime.data.Config
import com.hazukieq.hkrime.ime.core.Trime
import com.hazukieq.hkrime.ime.dialog.ImePickerDialogs
import com.hazukieq.hkrime.settings.PrefMainActivity
import com.hazukieq.hkrime.util.RimeUtils
import com.hazukieq.hkrime.util.SchemaSpecValidator
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 原生快捷面板（與 `ClipboardPanelController` 保持 1:1 視覺與交互統一）：
 * 統一承載三種內嵌面板，不再彈出搶焦點的透明 Activity 對話框：
 * - [Mode.LAYOUT]：候選條左側「⌨」快速切換當前方案兼容的鍵盤布局（如 12 鍵 ↔ 26 鍵、26 鍵 ↔ 9 鍵）；
 * - [Mode.SWITCH]：候選條左側「☰」全局候選增強/轉換開關（簡繁、Emoji、顏文字、自定義短語）；
 * - [Mode.THEME]：候選條右側「◑」配色方案切換（即時在面板內預覽生效）。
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

    private data class SheetItem(
        val id: String,
        val title: String,
        val subtitle: String = "",
        val badgeText: String = "",
        val selected: Boolean = false,
        val swatchColor: Int? = null,
        val onClick: () -> Unit,
    )

    var onDismissed: (() -> Unit)? = null

    val isShown: Boolean get() = panelRoot.visibility == View.VISIBLE
    var currentMode: Mode? = null
        private set

    private var items: List<SheetItem> = emptyList()
    private val adapter = SheetAdapter()
    private val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var availableSchemas: List<Pair<String, String>> = emptyList()
    private val pendingEnabledSchemas = LinkedHashSet<String>()
    private var savingSchemas: Boolean = false

    // Theme colors synced from active IME Config (exact parity with ClipboardPanelController)
    private var panelBgColor: Int = 0xFFF1F3F4.toInt()
    private var cardBgColor: Int = 0xFFFFFFFF.toInt()
    private var textColor: Int = 0xFF202124.toInt()
    private var subTextColor: Int = 0xFF5F6368.toInt()
    private var borderColor: Int = 0xFFDADCE0.toInt()
    private var accentColor: Int = 0xFF007AFF.toInt()
    private var actionBgColor: Int = 0xFFE8EAED.toInt()

    init {
        listView.layoutManager = LinearLayoutManager(context)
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
        panelBgColor = cfg?.getColor("keyboard_back_color") ?: 0xFFF1F3F4.toInt()
        cardBgColor = cfg?.getColor("key_back_color") ?: 0xFFFFFFFF.toInt()
        textColor = cfg?.getColor("key_text_color") ?: 0xFF202124.toInt()
        subTextColor = ColorUtils.setAlphaComponent(textColor, 145)
        borderColor = cfg?.getColor("key_border_color")
            ?: cfg?.getColor("border_color")
            ?: ColorUtils.setAlphaComponent(textColor, 36)
        accentColor = cfg?.getColor("hilited_key_back_color") ?: 0xFF007AFF.toInt()
        actionBgColor = cfg?.getColor("off_key_back_color")
            ?: ColorUtils.blendARGB(panelBgColor, textColor, 0.08f)

        panelRoot.setBackgroundColor(panelBgColor)
        titleView.setTextColor(textColor)
        ImageViewCompat.setImageTintList(iconBack, ColorStateList.valueOf(textColor))
        topDivider.setBackgroundColor(ColorUtils.setAlphaComponent(textColor, 26))
        actionView.setTextColor(textColor)
        actionView.background = makeCardBackground(actionBgColor, borderColor, dp(14).toFloat())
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
            else -> dp(250)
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
        val schemaId = Rime.getSchemaId().orEmpty()
        val schemaName = Rime.getSchemaName().orEmpty().ifEmpty { schemaId }
        val prefs = AppPrefs.defaultInstance().looks
        val overrideId = prefs.selectedKeyboardLayout(schemaId)
        val activeId = cfg?.resolvedDefaultLayoutId.orEmpty()
        val layouts = cfg?.availableLayoutsForCurrentSchema.orEmpty()

        titleView.text = if (schemaName.isNotEmpty()) "键盘布局 · $schemaName" else "键盘布局"
        if (overrideId.isNotEmpty()) {
            actionView.text = "跟随默认"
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
                subtitle = formatKeyboardType(info.type),
                badgeText = if (isCurrent) "当前" else "",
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
        titleView.text = "候选增强 / 转换"
        actionView.text = "设置"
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

        val defs = listOf(
            Triple("繁体输出", if (kb.globalTraditionalOutput) "当前输出繁体" else "当前输出简体", kb.globalTraditionalOutput),
            Triple("Emoji 联想", "候选栏自动附带 Emoji 表情", kb.globalEmojiEnabled),
            Triple("颜文字联想", "候选栏自动附带颜文字", kb.globalYwzEnabled),
            Triple("自定义短语", "启用自定义短语词库", kb.globalCustomPhraseEnabled),
        )
        items = defs.mapIndexed { idx, (title, sub, enabled) ->
            SheetItem(
                id = "switch_$idx",
                title = title,
                subtitle = sub,
                badgeText = if (enabled) "已开启" else "已关闭",
                selected = enabled,
                onClick = {
                    ImePickerDialogs.toggleGlobalEnhancement(idx)
                    refresh()
                },
            )
        }
    }

    private fun buildSchemaNameMap(): Map<String, String> {
        val avail = runCatching { Rime.get_available_schema_list() }.getOrNull().orEmpty()
        val out = HashMap<String, String>(avail.size)
        for (m in avail) {
            val id = m["schema_id"]?.trim().orEmpty()
            val name = m["name"]?.trim().orEmpty()
            if (id.isNotEmpty() && name.isNotEmpty()) out[id] = name
        }
        return out
    }

    private fun formatCompatKeyboards(schemaId: String): String {
        val compatTypes = runCatching { Rime.getSchemaCompatibleKeyboardTypes(schemaId) }
            .getOrDefault(emptyList())
            .map { formatKeyboardType(it) }
            .distinct()
        return compatTypes.joinToString(" / ")
    }

    private fun bindSchemaItems() {
        val selectedList = runCatching { Rime.get_selected_schema_list() }.getOrNull().orEmpty()
        val fallbackNames = runCatching { Rime.getSchemaNames() }.getOrNull() ?: emptyArray()
        val nameById = buildSchemaNameMap()
        val currentIdx = runCatching { Rime.getSchemaIndex() }.getOrDefault(-1)

        titleView.text = "输入方案"
        actionView.text = "启用/停用"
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
                badgeText = if (isCurrent) "当前" else "",
                selected = isCurrent,
                onClick = {
                    if (!isCurrent) {
                        synchronized(Rime.ENGINE_LOCK) { Rime.selectSchema(idx) }
                    }
                    hide()
                },
            )
        }
    }

    private fun openSchemaManage() {
        val avail = runCatching { Rime.get_available_schema_list() }.getOrNull().orEmpty()
        availableSchemas = avail.mapNotNull { m ->
            val id = m["schema_id"]?.trim().orEmpty()
            if (id.isEmpty()) null else id to (m["name"]?.trim().orEmpty().ifEmpty { id })
        }.sortedBy { it.first }
        pendingEnabledSchemas.clear()
        runCatching { Rime.get_selected_schema_list() }.getOrNull().orEmpty()
            .mapNotNull { it["schema_id"]?.trim()?.takeIf { id -> id.isNotEmpty() } }
            .forEach { pendingEnabledSchemas.add(it) }
        savingSchemas = false
        currentMode = Mode.SCHEMA_MANAGE
        refresh()
    }

    private fun bindSchemaManageItems() {
        titleView.text = "启用 / 停用方案"
        actionView.text = if (savingSchemas) "部署中…" else "保存"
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
                badgeText = if (enabled) "已启用" else "未启用",
                selected = enabled,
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
        val chosen = availableSchemas.map { it.first }.filter { it in pendingEnabledSchemas }
        if (chosen.isEmpty()) return
        savingSchemas = true
        refresh()
        ioScope.launch {
            val userDir = runCatching { Rime.get_user_data_dir() }.getOrNull()?.takeIf { it.isNotBlank() }?.let { File(it) }
            val sharedDir = runCatching { Rime.get_shared_data_dir() }.getOrNull()?.takeIf { it.isNotBlank() }?.let { File(it) }
            val validIds = ArrayList<String>(chosen.size)
            val rejected = ArrayList<String>()
            withContext(Dispatchers.IO) {
                for (id in chosen) {
                    val check = SchemaSpecValidator.validateSchemaFiles(userDir, sharedDir, id)
                    if (check.valid) validIds.add(id) else rejected.add(check.formatMessage())
                }
                if (validIds.isNotEmpty()) {
                    Rime.selectSchemas(validIds.toTypedArray())
                    RimeUtils.deploy(context)
                }
            }
            if (rejected.isNotEmpty()) {
                com.blankj.utilcode.util.ToastUtils.showLong(rejected.joinToString("\n"))
            }
            if (validIds.isNotEmpty()) {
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
        val keys = cfg?.colorKeys?.sortedArray() ?: emptyArray()
        val names = cfg?.getColorNames(keys) ?: emptyArray()

        titleView.text = "配色方案"
        actionView.visibility = View.GONE
        actionView.setOnClickListener(null)
        emptyView.text = "暂无可用配色方案"

        items = keys.indices.map { i ->
            val key = keys[i]
            val name = names.getOrNull(i)?.takeIf { it.isNotBlank() } ?: key
            val isCurrent = key == selectedColor
            val swatch = resolveSchemePreviewColor(cfg, key)
            SheetItem(
                id = key,
                title = name,
                subtitle = if (name != key) key else "",
                badgeText = if (isCurrent) "当前" else "",
                selected = isCurrent,
                swatchColor = swatch,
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

    private fun resolveSchemePreviewColor(cfg: Config?, colorKey: String): Int? {
        val map = cfg?.getColorScheme(colorKey) ?: return null
        val raw = map["hilited_key_back_color"] ?: map["keyboard_back_color"] ?: return null
        return parseHexColor(raw)
    }

    private fun parseHexColor(raw: String): Int? {
        val s = raw.trim()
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
        else -> type
    }

    private inner class SheetAdapter : RecyclerView.Adapter<SheetViewHolder>() {
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): SheetViewHolder {
            val card = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(12), dp(10), dp(10), dp(10))
                layoutParams = RecyclerView.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ).apply {
                    bottomMargin = dp(6)
                }
                isClickable = true
                isFocusable = true
            }

            val swatch = View(context).apply {
                layoutParams = LinearLayout.LayoutParams(dp(16), dp(16)).apply {
                    marginEnd = dp(10)
                }
                visibility = View.GONE
            }
            card.addView(swatch)

            val textCol = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginEnd = dp(8)
                }
            }
            val titleTv = TextView(context).apply {
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f)
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            }
            val subTv = TextView(context).apply {
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                visibility = View.GONE
            }
            textCol.addView(titleTv)
            textCol.addView(subTv)
            card.addView(textCol)

            val badge = TextView(context).apply {
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
                gravity = Gravity.CENTER
                setPadding(dp(9), dp(3), dp(9), dp(3))
                visibility = View.GONE
            }
            card.addView(badge)

            return SheetViewHolder(card, swatch, titleTv, subTv, badge)
        }

        override fun getItemCount(): Int = items.size

        override fun onBindViewHolder(holder: SheetViewHolder, position: Int) {
            val item = items[position]
            val bgColor = if (item.selected) {
                ColorUtils.blendARGB(cardBgColor, accentColor, 0.08f)
            } else {
                cardBgColor
            }
            val strokeColor = if (item.selected) {
                ColorUtils.setAlphaComponent(accentColor, 130)
            } else {
                borderColor
            }
            holder.card.background = makeCardBackground(bgColor, strokeColor, dp(10).toFloat())
            holder.card.setOnClickListener { item.onClick() }

            if (item.swatchColor != null) {
                holder.swatch.visibility = View.VISIBLE
                holder.swatch.background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(item.swatchColor)
                    setStroke(dp(1), ColorUtils.setAlphaComponent(textColor, 50))
                }
            } else {
                holder.swatch.visibility = View.GONE
            }

            holder.titleTv.text = item.title
            holder.titleTv.setTextColor(textColor)

            if (item.subtitle.isNotEmpty()) {
                holder.subTv.visibility = View.VISIBLE
                holder.subTv.text = item.subtitle
                holder.subTv.setTextColor(subTextColor)
            } else {
                holder.subTv.visibility = View.GONE
            }

            if (item.badgeText.isNotEmpty()) {
                holder.badge.visibility = View.VISIBLE
                holder.badge.text = item.badgeText
                if (item.selected) {
                    holder.badge.setTextColor(accentColor)
                    holder.badge.background = makeCardBackground(
                        ColorUtils.setAlphaComponent(accentColor, 26),
                        0,
                        dp(11).toFloat(),
                    )
                } else {
                    holder.badge.setTextColor(subTextColor)
                    holder.badge.background = makeCardBackground(actionBgColor, 0, dp(11).toFloat())
                }
            } else {
                holder.badge.visibility = View.GONE
            }
        }
    }

    private class SheetViewHolder(
        val card: LinearLayout,
        val swatch: View,
        val titleTv: TextView,
        val subTv: TextView,
        val badge: TextView,
    ) : RecyclerView.ViewHolder(card)

    private fun makeCardBackground(fillColor: Int, strokeColor: Int, radiusPx: Float): StateListDrawable {
        val normal = GradientDrawable().apply {
            cornerRadius = radiusPx
            setColor(fillColor)
            if (strokeColor != 0) setStroke(1, strokeColor)
        }
        val pressed = GradientDrawable().apply {
            cornerRadius = radiusPx
            setColor(ColorUtils.blendARGB(fillColor, textColor, 0.12f))
            if (strokeColor != 0) setStroke(1, strokeColor)
        }
        return StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_pressed), pressed)
            addState(intArrayOf(), normal)
        }
    }

    private fun dp(value: Int): Int =
        (value * context.resources.displayMetrics.density + 0.5f).toInt()
}
