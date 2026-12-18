package com.hazukieq.hkrime.settings.components

import android.app.Dialog
import android.content.Context
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.text.InputType
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.hazukieq.hkrime.core.Hkrime
import com.hazukieq.hkrime.util.HkrimeUtils
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import java.io.File

/**
 * Hkrime `stabledb` (`custom_phrase.txt`) 单条自定义短语模型。
 *
 * 标准行格式：`文本\t编码\t权重`（默认权重 1）。
 */
data class CustomPhraseEntry(
    val text: String,
    val code: String,
    val weight: Int = 1,
)

/**
 * `custom_phrase.txt` 文件读写与序列化（纯 File 逻辑，便于 JVM 单测）。
 */
object CustomPhraseStore {
    private val DEFAULT_HEADER = listOf(
        "# Hkrime table",
        "#@/db_name\tcustom_phrase",
        "#@/db_type\ttabledb",
        "#@/rime_version\t1.7.3",
        "#@/tick\t0",
    )

    fun resolveFile(userDataDir: String? = null): File {
        val dir = userDataDir?.takeIf { it.isNotBlank() && it != "." }
            ?: runCatching { Hkrime.get_user_data_dir() }.getOrNull()
                ?.takeIf { it.isNotBlank() && it != "." && File(it).isDirectory }
            ?: "/sdcard/hkrime"
        val dictsTsv = File(dir, "dicts/custom_phrase.tsv")
        val legacyDictsTxt = File(dir, "dicts/custom_phrase.txt")
        val legacyRootTxt = File(dir, "custom_phrase.txt")
        return when {
            dictsTsv.isFile -> dictsTsv
            legacyDictsTxt.isFile -> legacyDictsTxt
            legacyRootTxt.isFile -> legacyRootTxt
            else -> dictsTsv
        }
    }

    fun parse(raw: String): Pair<List<String>, List<CustomPhraseEntry>> {
        val headers = ArrayList<String>()
        val entries = ArrayList<CustomPhraseEntry>()
        for (line in raw.lineSequence()) {
            val trimmed = line.trimEnd('\r')
            if (trimmed.isBlank()) continue
            if (trimmed.startsWith("#")) {
                headers.add(trimmed)
                continue
            }
            val parts = trimmed.split('\t')
            if (parts.size < 2) continue
            val text = parts[0].trim()
            val code = parts[1].trim()
            if (text.isEmpty() || code.isEmpty()) continue
            val weight = parts.getOrNull(2)?.trim()?.toIntOrNull()?.coerceAtLeast(1) ?: 1
            entries.add(CustomPhraseEntry(text = text, code = code, weight = weight))
        }
        return (if (headers.isNotEmpty()) headers else DEFAULT_HEADER) to entries
    }

    fun serialize(headers: List<String>, entries: List<CustomPhraseEntry>): String {
        val hdr = if (headers.isNotEmpty()) headers else DEFAULT_HEADER
        return buildString {
            for (h in hdr) {
                append(h).append('\n')
            }
            for (e in entries) {
                val safeText = e.text.replace('\t', ' ').replace('\n', ' ').replace('\r', ' ').trim()
                val safeCode = e.code.replace('\t', ' ').replace('\n', ' ').replace('\r', ' ').trim()
                if (safeText.isEmpty() || safeCode.isEmpty()) continue
                append(safeText).append('\t').append(safeCode).append('\t').append(e.weight.coerceAtLeast(1)).append('\n')
            }
        }
    }

    fun load(file: File = resolveFile()): Pair<List<String>, MutableList<CustomPhraseEntry>> {
        if (!file.isFile) return DEFAULT_HEADER to mutableListOf()
        val raw = runCatching { file.readText(Charsets.UTF_8) }.getOrDefault("")
        val (hdr, list) = parse(raw)
        return hdr to list.toMutableList()
    }

    fun save(file: File, headers: List<String>, entries: List<CustomPhraseEntry>): Boolean = runCatching {
        val target = if (file.name == "custom_phrase.txt") {
            val baseDir = if (file.parentFile?.name == "dicts") file.parentFile else File(file.parentFile, "dicts")
            File(baseDir, "custom_phrase.tsv")
        } else {
            file
        }
        target.parentFile?.mkdirs()
        val tmp = File(target.parentFile, "${target.name}.tmp")
        tmp.writeText(serialize(headers, entries), Charsets.UTF_8)
        if (!tmp.renameTo(target)) {
            target.writeText(serialize(headers, entries), Charsets.UTF_8)
            tmp.delete()
        }
        true
    }.getOrDefault(false)

    fun summarize(file: File = resolveFile()): String {
        val (_, list) = load(file)
        if (list.isEmpty()) return "暂无短语，点击添加、编辑或删除"
        val preview = list.take(3).joinToString("、") { "${it.code}→${it.text}" }
        return if (list.size > 3) "共 ${list.size} 条：$preview 等" else "共 ${list.size} 条：$preview"
    }
}

/**
 * 设置页「自定义短语」增删改管理弹窗（与 OnctCustomRulesDialog 统一的 Apple / iOS 卡片风格）。
 */
class CustomPhraseDialog(
    private val context: Context,
    private val onUpdated: () -> Unit,
) {
    private val night: Boolean =
        (context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES

    private val surface: Int get() = if (night) 0xFF1C1C1E.toInt() else Color.WHITE
    private val groupedFill: Int get() = if (night) 0xFF2C2C2E.toInt() else 0xFFF2F2F7.toInt()
    private val inkPrimary: Int get() = if (night) 0xFFF2F2F7.toInt() else 0xFF1C1C1E.toInt()
    private val inkSecondary: Int get() = 0xFF8E8E93.toInt()
    private val hairline: Int get() = if (night) 0xFF38383A.toInt() else 0xFFE5E5EA.toInt()
    private val accent: Int get() = if (night) 0xFF0A84FF.toInt() else 0xFF007AFF.toInt()
    private val accentSoft: Int get() = if (night) 0x260A84FF else 0x1A007AFF
    private val danger: Int get() = if (night) 0xFFFF453A.toInt() else 0xFFFF3B30.toInt()
    private val dangerSoft: Int get() = if (night) 0x26FF453A else 0x18FF3B30
    private val rippleTint: Int get() = if (night) 0x22FFFFFF else 0x14000000

    private val phraseFile = CustomPhraseStore.resolveFile()
    private var headers: List<String> = emptyList()
    private val entries = mutableListOf<CustomPhraseEntry>()
    private var editingIndex: Int = -1
    private var dirty: Boolean = false

    fun show() {
        val (hdr, loaded) = CustomPhraseStore.load(phraseFile)
        headers = hdr
        entries.clear()
        entries.addAll(loaded)

        val dialog = Dialog(context)
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
        dialog.window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))

        val dm = context.resources.displayMetrics
        val cardWidth = (dm.widthPixels * 0.92f).toInt().coerceAtMost(dp(420))

        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            background = roundRect(surface, 20f)
            clipToOutline = true
        }

        // 1. Header
        val header = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(20), dp(18), dp(14), dp(12))
        }
        val titleCol = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
        }
        titleCol.addView(TextView(context).apply {
            text = "管理自定义短语"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            setTextColor(inkPrimary)
        })
        titleCol.addView(TextView(context).apply {
            text = "点击短语可编辑，保存后自动增量生效"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            setTextColor(inkSecondary)
            setPadding(0, dp(2), 0, 0)
        })
        header.addView(titleCol, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        header.addView(TextView(context).apply {
            text = "完成"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setTextColor(accent)
            setPadding(dp(12), dp(8), dp(12), dp(8))
            background = rippleRoundRect(Color.TRANSPARENT, 10f)
            setOnClickListener { dialog.dismiss() }
        })
        root.addView(header)
        root.addView(makeDivider())

        // 2. Editor form (Add / Edit)
        val editorBox = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(14), dp(18), dp(12))
        }
        val modeLabel = TextView(context).apply {
            text = "添加新短语"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setTextColor(inkSecondary)
            setPadding(dp(2), 0, 0, dp(8))
        }
        editorBox.addView(modeLabel)

        val rowTop = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val codeInput = makeInput("短码（如 yx / dz）", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD)
        val weightInput = makeInput("权重", InputType.TYPE_CLASS_NUMBER).apply {
            setText("1")
        }
        rowTop.addView(codeInput, LinearLayout.LayoutParams(0, dp(42), 2.2f).apply { rightMargin = dp(8) })
        rowTop.addView(weightInput, LinearLayout.LayoutParams(0, dp(42), 1f))
        editorBox.addView(rowTop)

        val textInput = makeInput("短语文本（如邮箱、地址、常用语）", InputType.TYPE_CLASS_TEXT)
        editorBox.addView(textInput, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(42)).apply {
            topMargin = dp(8)
        })

        val btnRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END
            setPadding(0, dp(10), 0, 0)
        }
        val cancelEditBtn = TextView(context).apply {
            text = "取消编辑"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
            setTextColor(inkSecondary)
            gravity = Gravity.CENTER
            setPadding(dp(14), dp(8), dp(14), dp(8))
            background = rippleRoundRect(groupedFill, 10f)
            visibility = View.GONE
        }
        val saveBtn = TextView(context).apply {
            text = "添加短语"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            setPadding(dp(16), dp(8), dp(16), dp(8))
            background = rippleRoundRect(accent, 10f)
        }
        btnRow.addView(cancelEditBtn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            rightMargin = dp(8)
        })
        btnRow.addView(saveBtn)
        editorBox.addView(btnRow)
        root.addView(editorBox)
        root.addView(makeDivider())

        // 3. List container
        val countHeader = TextView(context).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            setTextColor(inkSecondary)
            setPadding(dp(20), dp(10), dp(20), dp(6))
        }
        root.addView(countHeader)

        val listContainer = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(2), dp(16), dp(16))
        }
        val scroll = ScrollView(context).apply {
            isVerticalScrollBarEnabled = false
            addView(listContainer)
        }
        root.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, (dm.heightPixels * 0.40f).toInt()))

        fun resetForm() {
            editingIndex = -1
            modeLabel.text = "添加新短语"
            saveBtn.text = "添加短语"
            cancelEditBtn.visibility = View.GONE
            codeInput.setText("")
            textInput.setText("")
            weightInput.setText("1")
        }

        fun persistAndRefresh(rebuildList: () -> Unit) {
            if (!CustomPhraseStore.save(phraseFile, headers, entries)) {
                Toast.makeText(context, "保存自定义短语失败，请检查存储权限", Toast.LENGTH_SHORT).show()
                return
            }
            dirty = true
            rebuildList()
            onUpdated()
        }

        lateinit var rebuildList: () -> Unit
        rebuildList = {
            countHeader.text = "已保存短语（${entries.size} 条）"
            listContainer.removeAllViews()
            if (entries.isEmpty()) {
                listContainer.addView(TextView(context).apply {
                    text = "暂无自定义短语\n在上方输入短码与文本即可添加"
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
                    setTextColor(inkSecondary)
                    gravity = Gravity.CENTER
                    setPadding(dp(12), dp(28), dp(12), dp(28))
                })
            } else {
                entries.forEachIndexed { idx, entry ->
                    val isEditing = idx == editingIndex
                    val row = LinearLayout(context).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.CENTER_VERTICAL
                        setPadding(dp(14), dp(10), dp(10), dp(10))
                        background = rippleRoundRect(if (isEditing) accentSoft else groupedFill, 12f)
                        setOnClickListener {
                            editingIndex = idx
                            modeLabel.text = "编辑短语（第 ${idx + 1} 条）"
                            saveBtn.text = "保存修改"
                            cancelEditBtn.visibility = View.VISIBLE
                            codeInput.setText(entry.code)
                            textInput.setText(entry.text)
                            weightInput.setText(entry.weight.toString())
                            textInput.requestFocus()
                            rebuildList()
                        }
                    }
                    val infoCol = LinearLayout(context).apply {
                        orientation = LinearLayout.VERTICAL
                    }
                    infoCol.addView(TextView(context).apply {
                        text = entry.text
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
                        setTextColor(inkPrimary)
                        maxLines = 2
                        ellipsize = TextUtils.TruncateAt.END
                    })
                    infoCol.addView(TextView(context).apply {
                        text = "${entry.code}  ·  权重 ${entry.weight}"
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                        setTextColor(if (isEditing) accent else inkSecondary)
                        setPadding(0, dp(2), 0, 0)
                    })
                    row.addView(infoCol, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                    row.addView(TextView(context).apply {
                        text = "删除"
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
                        setTextColor(danger)
                        setPadding(dp(10), dp(6), dp(10), dp(6))
                        background = rippleRoundRect(dangerSoft, 8f)
                        setOnClickListener {
                            entries.removeAt(idx)
                            if (editingIndex == idx) {
                                resetForm()
                            } else if (editingIndex > idx) {
                                editingIndex -= 1
                            }
                            persistAndRefresh(rebuildList)
                        }
                    })
                    listContainer.addView(row, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                        bottomMargin = dp(8)
                    })
                }
            }
        }

        cancelEditBtn.setOnClickListener {
            resetForm()
            rebuildList()
        }

        saveBtn.setOnClickListener {
            val code = codeInput.text.toString().trim()
            val text = textInput.text.toString().trim()
            val weight = weightInput.text.toString().trim().toIntOrNull()?.coerceAtLeast(1) ?: 1
            if (code.isEmpty() || text.isEmpty()) {
                Toast.makeText(context, "请填写短码和短语文本", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            val item = CustomPhraseEntry(text = text, code = code, weight = weight)
            if (editingIndex in entries.indices) {
                entries[editingIndex] = item
                resetForm()
            } else {
                entries.add(0, item)
                resetForm()
            }
            persistAndRefresh(rebuildList)
        }

        rebuildList()

        dialog.setOnDismissListener {
            if (dirty) {
                val appCtx = context.applicationContext
                CoroutineScope(Dispatchers.IO).launch {
                    runCatching { HkrimeUtils.deploy(appCtx, full = false) }
                }
            }
        }

        val frame = FrameLayout(context).apply {
            addView(root, FrameLayout.LayoutParams(cardWidth, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        dialog.setContentView(frame)
        dialog.window?.setLayout(cardWidth, ViewGroup.LayoutParams.WRAP_CONTENT)
        dialog.show()
    }

    private fun makeInput(hintText: String, inputType: Int): EditText = EditText(context).apply {
        hint = hintText
        this.inputType = inputType
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
        setTextColor(inkPrimary)
        setHintTextColor(inkSecondary)
        setSingleLine(true)
        setPadding(dp(12), dp(8), dp(12), dp(8))
        background = roundRect(groupedFill, 10f)
    }

    private fun makeDivider(): View = View(context).apply {
        setBackgroundColor(hairline)
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1)
    }

    private fun roundRect(color: Int, radiusDp: Float): GradientDrawable = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = dpF(radiusDp)
        setColor(color)
    }

    private fun rippleRoundRect(color: Int, radiusDp: Float): RippleDrawable = RippleDrawable(
        ColorStateList.valueOf(rippleTint),
        roundRect(color, radiusDp),
        roundRect(Color.WHITE, radiusDp),
    )

    private fun dp(v: Int): Int = (v * context.resources.displayMetrics.density).toInt()
    private fun dpF(v: Float): Float = v * context.resources.displayMetrics.density
}
