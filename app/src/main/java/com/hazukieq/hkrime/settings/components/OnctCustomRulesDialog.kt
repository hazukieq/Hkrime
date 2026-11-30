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
import android.text.InputFilter
import android.text.InputType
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
import com.hazukieq.hkrime.core.Rime
import com.hazukieq.hkrime.data.AppPrefs
import com.hazukieq.hkrime.ime.core.Trime

/**
 * ONCT 音位槽自定义模糊/纠错规则模型与序列化。
 *
 * 与 librime `onct_decoder.h` 的 `onct_custom_rules` 协议一一对应：
 * - `~a=b`：声母双向模糊（如 `~f=h`、`~n=l`、`~t=th`）
 * - `@a=b`：韵尾双向模糊（如 `@t=k`、`@p=k`）
 * - `~wrong>right`：声母单向手误纠错（如 `~ht>th`）
 * - `@wrong>right`：韵尾单向手误纠错（如 `@gn>ng`）
 */
data class OnctCustomRule(
    val slot: Slot,
    val kind: Kind,
    val first: String,
    val second: String,
) {
    enum class Slot(val prefix: Char, val label: String) {
        ONSET('~', "声母"),
        CODA('@', "韵尾"),
    }

    enum class Kind(val op: Char, val label: String) {
        FUZZY('=', "模糊"),
        CORRECTION('>', "纠错"),
    }

    fun serialize(): String = "${slot.prefix}$first${kind.op}$second"

    fun pairText(): String {
        val left = if (slot == Slot.CODA && kind == Kind.FUZZY) "-$first" else first
        val right = if (slot == Slot.CODA && kind == Kind.FUZZY) "-$second" else second
        val arrow = if (kind == Kind.FUZZY) "↔" else "→"
        return "$left $arrow $right"
    }

    fun displayLabel(): String = "${slot.label}${kind.label}：${pairText()}"

    companion object {
        /** 实测性能拐点在 6→8 条：超过 6 条自定义规则会显著增加延迟并稀释 12 键候选精度。 */
        const val MAX_RULES = 6
        private val TOKEN_REGEX = Regex("^[a-z]{1,4}$")

        fun isValidToken(raw: String): Boolean = TOKEN_REGEX.matches(raw.trim().lowercase())

        fun parseSingle(raw: String): OnctCustomRule? {
            val s = raw.trim().lowercase()
            if (s.length < 4) return null
            val slot = when (s[0]) {
                '~' -> Slot.ONSET
                '@' -> Slot.CODA
                else -> return null
            }
            val body = s.substring(1)
            val eq = body.indexOf('=')
            val gt = body.indexOf('>')
            val (kind, a, b) = when {
                eq > 0 && eq + 1 < body.length -> Triple(Kind.FUZZY, body.substring(0, eq), body.substring(eq + 1))
                gt > 0 && gt + 1 < body.length -> Triple(Kind.CORRECTION, body.substring(0, gt), body.substring(gt + 1))
                else -> return null
            }
            if (a == b || !isValidToken(a) || !isValidToken(b)) return null
            return OnctCustomRule(slot, kind, a, b)
        }

        fun parseList(spec: String): List<OnctCustomRule> {
            if (spec.isBlank()) return emptyList()
            val seen = LinkedHashSet<String>()
            val out = ArrayList<OnctCustomRule>()
            for (part in spec.split(',', ';', '\n', '\r', ' ', '\t')) {
                val r = parseSingle(part) ?: continue
                val key = r.serialize()
                if (seen.add(key)) {
                    out.add(r)
                    if (out.size >= MAX_RULES) break
                }
            }
            return out
        }

        fun serializeList(rules: List<OnctCustomRule>): String =
            rules.map { it.serialize() }.distinct().take(MAX_RULES).joinToString(",")

        fun summarize(spec: String): String {
            val list = parseList(spec)
            if (list.isEmpty()) {
                return "最多 $MAX_RULES 条，点击添加或管理（如 f↔h、n↔l、-t↔-k）"
            }
            val preview = list.take(3).joinToString("、") { r ->
                val arrow = if (r.kind == Kind.FUZZY) "↔" else "→"
                val l = if (r.slot == Slot.CODA && r.kind == Kind.FUZZY) "-${r.first}" else r.first
                val rr = if (r.slot == Slot.CODA && r.kind == Kind.FUZZY) "-${r.second}" else r.second
                "$l$arrow$rr"
            }
            val suffix = if (list.size > 3) " 等（${list.size}/$MAX_RULES 条）" else "（${list.size}/$MAX_RULES 条）"
            return "已添加：$preview$suffix"
        }
    }
}

/**
 * 自定义 ONCT 音位规则管理弹窗（与 SymbolTabsManagerDialog / ModernListDialog 统一的 Apple / iOS 卡片风格）。
 */
class OnctCustomRulesDialog(
    private val context: Context,
    private val onUpdated: () -> Unit,
) {
    private data class Preset(val title: String, val badge: String, val tokens: List<String>)

    private val presets = listOf(
        Preset("入声韵尾 -t ↔ -k", "韵尾", listOf("@t=k")),
        Preset("唇齿/喉音 f ↔ h", "声母", listOf("~f=h")),
        Preset("鼻边音 n ↔ l", "声母", listOf("~n=l")),
        Preset("客语送气 t ↔ th", "声母", listOf("~t=th")),
        Preset("平翘舌 z/c/s ↔ zh/ch/sh", "3条", listOf("~z=zh", "~c=ch", "~s=sh")),
    )

    private val night: Boolean =
        (context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES

    private val surface: Int get() = if (night) 0xFF1C1C1E.toInt() else Color.WHITE
    private val groupedFill: Int get() = if (night) 0xFF2C2C2E.toInt() else 0xFFF2F2F7.toInt()
    private val activePill: Int get() = if (night) 0xFF3A3A3C.toInt() else Color.WHITE
    private val inkPrimary: Int get() = if (night) 0xFFF2F2F7.toInt() else 0xFF1C1C1E.toInt()
    private val inkSecondary: Int get() = 0xFF8E8E93.toInt()
    private val hairline: Int get() = if (night) 0xFF38383A.toInt() else 0xFFE5E5EA.toInt()
    private val accent: Int get() = if (night) 0xFF0A84FF.toInt() else 0xFF007AFF.toInt()
    private val accentSoft: Int get() = if (night) 0x260A84FF else 0x1A007AFF
    private val danger: Int get() = if (night) 0xFFFF453A.toInt() else 0xFFFF3B30.toInt()
    private val dangerSoft: Int get() = if (night) 0x26FF453A else 0x18FF3B30
    private val rippleTint: Int get() = if (night) 0x22FFFFFF else 0x14000000

    fun show() {
        val current = OnctCustomRule.parseList(AppPrefs.defaultInstance().keyboard.onctCustomRules)
            .toMutableList()

        val dialog = Dialog(context).apply {
            requestWindowFeature(Window.FEATURE_NO_TITLE)
        }
        val root = FrameLayout(context).apply {
            setOnClickListener { dialog.dismiss() }
        }
        val card = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            isClickable = true
            elevation = 0f
            background = GradientDrawable().apply {
                cornerRadius = dp(22).toFloat()
                setColor(surface)
            }
        }

        val titleView = TextView(context).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f)
            setTextColor(inkPrimary)
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            gravity = Gravity.CENTER
            setPadding(dp(20), dp(20), dp(20), dp(4))
        }
        val subtitleView = TextView(context).apply {
            text = "ONCT 槽位级实时生效 · 最多 ${OnctCustomRule.MAX_RULES} 条以保证输入流畅"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            setTextColor(inkSecondary)
            gravity = Gravity.CENTER
            setPadding(dp(20), 0, dp(20), dp(14))
        }
        card.addView(titleView)
        card.addView(subtitleView)
        card.addView(makeHairline(horizontal = true))

        val listContainer = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
        }
        val scroll = ScrollView(context).apply {
            overScrollMode = View.OVER_SCROLL_NEVER
            addView(listContainer)
        }
        val maxBodyHeight = (context.resources.displayMetrics.heightPixels * 0.42f)
            .toInt()
            .coerceIn(dp(180), dp(340))
        card.addView(
            scroll,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ),
        )

        card.addView(makeHairline(horizontal = true))
        val footer = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            minimumHeight = dp(48)
        }
        val clearBtn = makeFooterButton("清空全部", danger, bold = false) {}
        val addBtn = makeFooterButton("添加规则", accent, bold = false) {}
        val closeBtn = makeFooterButton("完成", accent, bold = true) { dialog.dismiss() }
        footer.addView(clearBtn, LinearLayout.LayoutParams(0, dp(48), 1f))
        footer.addView(makeHairline(horizontal = false))
        footer.addView(addBtn, LinearLayout.LayoutParams(0, dp(48), 1f))
        footer.addView(makeHairline(horizontal = false))
        footer.addView(closeBtn, LinearLayout.LayoutParams(0, dp(48), 1f))
        card.addView(footer)

        fun rebuildList() {
            titleView.text = "自定义 ONCT 音位规则（${current.size}/${OnctCustomRule.MAX_RULES}）"
            listContainer.removeAllViews()
            if (current.isEmpty()) {
                listContainer.addView(TextView(context).apply {
                    text = "暂无自定义规则\n点击下方「添加规则」从预设或手动补充"
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                    setTextColor(inkSecondary)
                    gravity = Gravity.CENTER
                    setLineSpacing(dp(4).toFloat(), 1f)
                    setPadding(dp(24), dp(32), dp(24), dp(32))
                })
            } else {
                current.forEachIndexed { idx, rule ->
                    if (idx > 0) {
                        val div = makeHairline(horizontal = true)
                        (div.layoutParams as? LinearLayout.LayoutParams)?.leftMargin = dp(20)
                        listContainer.addView(
                            div,
                            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1).apply {
                                leftMargin = dp(20)
                            },
                        )
                    }
                    listContainer.addView(buildRuleRow(rule) {
                        current.removeAt(idx)
                        saveAndNotify(current)
                        rebuildList()
                    })
                }
            }
            scroll.layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                if (current.size >= 6) maxBodyHeight else ViewGroup.LayoutParams.WRAP_CONTENT,
            )
            clearBtn.alpha = if (current.isEmpty()) 0.35f else 1f
            clearBtn.isEnabled = current.isNotEmpty()
            clearBtn.setOnClickListener {
                if (current.isEmpty()) return@setOnClickListener
                current.clear()
                saveAndNotify(current)
                rebuildList()
                Toast.makeText(context, "已清空全部自定义音位规则", Toast.LENGTH_SHORT).show()
            }
            val atCap = current.size >= OnctCustomRule.MAX_RULES
            addBtn.setTextColor(if (atCap) inkSecondary else accent)
            addBtn.setOnClickListener {
                if (current.size >= OnctCustomRule.MAX_RULES) {
                    Toast.makeText(
                        context,
                        "最多支持 ${OnctCustomRule.MAX_RULES} 条自定义规则（超出将影响输入性能），请先删除旧规则",
                        Toast.LENGTH_SHORT,
                    ).show()
                } else {
                    dialog.dismiss()
                    showAddDialog(current)
                }
            }
        }
        rebuildList()

        val cardWidth = minOf(
            context.resources.displayMetrics.widthPixels - dp(48),
            dp(440),
        ).coerceAtLeast(dp(280))
        root.addView(
            card,
            FrameLayout.LayoutParams(cardWidth, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                gravity = Gravity.CENTER
                topMargin = dp(24)
                bottomMargin = dp(24)
            },
        )
        dialog.setContentView(root)
        configureAppleWindow(dialog)
        dialog.show()
        applyCenteredFullscreenLayout(dialog)
    }

    private fun buildRuleRow(rule: OnctCustomRule, onDelete: () -> Unit): View {
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(52)
            setPadding(dp(20), dp(10), dp(16), dp(10))
        }
        val badgeText = "${rule.slot.label}${rule.kind.label}"
        val badge = TextView(context).apply {
            text = badgeText
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            setTextColor(accent)
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            setPadding(dp(8), dp(3), dp(8), dp(3))
            background = GradientDrawable().apply {
                cornerRadius = dp(8).toFloat()
                setColor(accentSoft)
            }
        }
        row.addView(
            badge,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { rightMargin = dp(10) },
        )

        val pairView = TextView(context).apply {
            text = rule.pairText()
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15.5f)
            setTextColor(inkPrimary)
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }
        row.addView(
            pairView,
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f),
        )

        val delPill = TextView(context).apply {
            text = "删除"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            setTextColor(danger)
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            setPadding(dp(12), dp(5), dp(12), dp(5))
            background = makePillRipple(dangerSoft, dp(10))
            isClickable = true
            isFocusable = true
            setOnClickListener { onDelete() }
        }
        row.addView(delPill)
        return row
    }

    private fun showAddDialog(current: MutableList<OnctCustomRule>) {
        val dialog = Dialog(context).apply {
            requestWindowFeature(Window.FEATURE_NO_TITLE)
        }
        val root = FrameLayout(context).apply {
            setOnClickListener {
                dialog.dismiss()
                show()
            }
        }
        val card = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            isClickable = true
            elevation = 0f
            background = GradientDrawable().apply {
                cornerRadius = dp(22).toFloat()
                setColor(surface)
            }
        }

        val titleView = TextView(context).apply {
            text = "添加 ONCT 音位规则"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f)
            setTextColor(inkPrimary)
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            gravity = Gravity.CENTER
            setPadding(dp(20), dp(20), dp(20), dp(4))
        }
        val subtitleView = TextView(context).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            setTextColor(inkSecondary)
            gravity = Gravity.CENTER
            setPadding(dp(20), 0, dp(20), dp(14))
        }
        fun refreshSubtitle() {
            val rem = (OnctCustomRule.MAX_RULES - current.size).coerceAtLeast(0)
            subtitleView.text = "还可添加 $rem 条（当前 ${current.size}/${OnctCustomRule.MAX_RULES}）"
        }
        refreshSubtitle()

        card.addView(titleView)
        card.addView(subtitleView)
        card.addView(makeHairline(horizontal = true))

        val body = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(14), dp(20), dp(16))
        }

        // Section 1: Quick presets
        body.addView(TextView(context).apply {
            text = "常用预设（点击即添加）"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            setTextColor(inkSecondary)
            setPadding(dp(4), 0, 0, dp(8))
        })

        val presetCard = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                cornerRadius = dp(14).toFloat()
                setColor(groupedFill)
            }
        }
        val presetActionViews = ArrayList<Pair<Preset, TextView>>()
        presets.forEachIndexed { idx, preset ->
            if (idx > 0) {
                presetCard.addView(
                    makeHairline(horizontal = true),
                    LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1).apply {
                        leftMargin = dp(14)
                    },
                )
            }
            val row = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                minimumHeight = dp(44)
                setPadding(dp(14), dp(8), dp(14), dp(8))
                background = makeRectRipple()
                isClickable = true
                isFocusable = true
            }
            val label = TextView(context).apply {
                text = preset.title
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                setTextColor(inkPrimary)
            }
            val actionTag = TextView(context).apply {
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
                setPadding(dp(8), dp(3), dp(8), dp(3))
            }
            presetActionViews.add(preset to actionTag)
            row.addView(label, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            row.addView(actionTag)
            row.setOnClickListener {
                val toAdd = preset.tokens.mapNotNull { OnctCustomRule.parseSingle(it) }
                    .filter { cand -> current.none { it.serialize() == cand.serialize() } }
                if (toAdd.isEmpty()) {
                    Toast.makeText(context, "该预设已存在", Toast.LENGTH_SHORT).show()
                    return@setOnClickListener
                }
                val remaining = OnctCustomRule.MAX_RULES - current.size
                if (toAdd.size > remaining) {
                    Toast.makeText(
                        context,
                        "剩余名额不足（最多 ${OnctCustomRule.MAX_RULES} 条，还可添加 $remaining 条）",
                        Toast.LENGTH_SHORT,
                    ).show()
                    return@setOnClickListener
                }
                current.addAll(toAdd)
                saveAndNotify(current)
                refreshSubtitle()
                presetActionViews.forEach { (p, tv) -> updatePresetTag(p, tv, current) }
                Toast.makeText(
                    context,
                    "已添加：${preset.title}（${current.size}/${OnctCustomRule.MAX_RULES}）",
                    Toast.LENGTH_SHORT,
                ).show()
            }
            presetCard.addView(row)
        }
        presetActionViews.forEach { (p, tv) -> updatePresetTag(p, tv, current) }
        body.addView(presetCard)

        // Section 2: Manual rule form
        body.addView(TextView(context).apply {
            text = "手动添加自定义规则"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            setTextColor(inkSecondary)
            setPadding(dp(4), dp(16), 0, dp(8))
        })

        // Segmented control (4 iOS pills)
        val modeLabels = listOf("声母模糊", "韵尾模糊", "声母纠错", "韵尾纠错")
        var selectedMode = 0
        val segTrack = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(dp(3), dp(3), dp(3), dp(3))
            background = GradientDrawable().apply {
                cornerRadius = dp(11).toFloat()
                setColor(groupedFill)
            }
        }
        val segButtons = ArrayList<TextView>()
        val arrowView = TextView(context).apply {
            text = "↔"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f)
            setTextColor(accent)
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            gravity = Gravity.CENTER
            setPadding(dp(10), 0, dp(10), 0)
        }
        val asciiFilter = arrayOf<InputFilter>(InputFilter.LengthFilter(4))
        val editA = makeAppleInput("如 f", asciiFilter)
        val editB = makeAppleInput("如 h", asciiFilter)

        fun updateModeSelection() {
            segButtons.forEachIndexed { i, tv ->
                val active = i == selectedMode
                tv.setTextColor(if (active) inkPrimary else inkSecondary)
                tv.typeface = Typeface.create(Typeface.DEFAULT, if (active) Typeface.BOLD else Typeface.NORMAL)
                tv.background = if (active) {
                    GradientDrawable().apply {
                        cornerRadius = dp(8).toFloat()
                        setColor(activePill)
                    }
                } else {
                    null
                }
            }
            val isFuzzy = selectedMode == 0 || selectedMode == 1
            arrowView.text = if (isFuzzy) "↔" else "→"
            when (selectedMode) {
                0 -> { editA.hint = "声母 A（如 f）"; editB.hint = "声母 B（如 h）" }
                1 -> { editA.hint = "韵尾 A（如 t）"; editB.hint = "韵尾 B（如 k）" }
                2 -> { editA.hint = "手误（如 ht）"; editB.hint = "正确（如 th）" }
                else -> { editA.hint = "手误（如 gn）"; editB.hint = "正确（如 ng）" }
            }
        }
        modeLabels.forEachIndexed { idx, label ->
            val tv = TextView(context).apply {
                text = label
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
                gravity = Gravity.CENTER
                setPadding(0, dp(7), 0, dp(7))
                isClickable = true
                setOnClickListener {
                    selectedMode = idx
                    updateModeSelection()
                }
            }
            segButtons.add(tv)
            segTrack.addView(tv, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        }
        updateModeSelection()
        body.addView(
            segTrack,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { bottomMargin = dp(10) },
        )

        val inputRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        inputRow.addView(editA, LinearLayout.LayoutParams(0, dp(42), 1f))
        inputRow.addView(arrowView)
        inputRow.addView(editB, LinearLayout.LayoutParams(0, dp(42), 1f))
        body.addView(inputRow)

        val scroll = ScrollView(context).apply {
            overScrollMode = View.OVER_SCROLL_NEVER
            addView(body)
        }
        card.addView(
            scroll,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ),
        )

        card.addView(makeHairline(horizontal = true))
        val footer = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            minimumHeight = dp(48)
        }
        footer.addView(
            makeFooterButton("返回", inkSecondary, bold = false) {
                dialog.dismiss()
                show()
            },
            LinearLayout.LayoutParams(0, dp(48), 1f),
        )
        footer.addView(makeHairline(horizontal = false))
        footer.addView(
            makeFooterButton("添加", accent, bold = true) {
                if (current.size >= OnctCustomRule.MAX_RULES) {
                    Toast.makeText(
                        context,
                        "最多支持 ${OnctCustomRule.MAX_RULES} 条自定义规则，请先删除旧规则",
                        Toast.LENGTH_SHORT,
                    ).show()
                    return@makeFooterButton
                }
                val a = editA.text.toString().trim().lowercase()
                val b = editB.text.toString().trim().lowercase()
                if (!OnctCustomRule.isValidToken(a) || !OnctCustomRule.isValidToken(b) || a == b) {
                    Toast.makeText(context, "请输入两个不同的 1~4 位英文字母音位", Toast.LENGTH_SHORT).show()
                    return@makeFooterButton
                }
                val (slot, kind) = when (selectedMode) {
                    0 -> OnctCustomRule.Slot.ONSET to OnctCustomRule.Kind.FUZZY
                    1 -> OnctCustomRule.Slot.CODA to OnctCustomRule.Kind.FUZZY
                    2 -> OnctCustomRule.Slot.ONSET to OnctCustomRule.Kind.CORRECTION
                    else -> OnctCustomRule.Slot.CODA to OnctCustomRule.Kind.CORRECTION
                }
                val rule = OnctCustomRule(slot, kind, a, b)
                if (current.none { it.serialize() == rule.serialize() }) {
                    current.add(rule)
                    saveAndNotify(current)
                    Toast.makeText(
                        context,
                        "已添加：${rule.displayLabel()}（${current.size}/${OnctCustomRule.MAX_RULES}）",
                        Toast.LENGTH_SHORT,
                    ).show()
                    dialog.dismiss()
                    show()
                } else {
                    Toast.makeText(context, "规则已存在", Toast.LENGTH_SHORT).show()
                }
            },
            LinearLayout.LayoutParams(0, dp(48), 1f),
        )
        card.addView(footer)

        val cardWidth = minOf(
            context.resources.displayMetrics.widthPixels - dp(48),
            dp(440),
        ).coerceAtLeast(dp(280))
        root.addView(
            card,
            FrameLayout.LayoutParams(cardWidth, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                gravity = Gravity.CENTER
                topMargin = dp(24)
                bottomMargin = dp(24)
            },
        )
        dialog.setContentView(root)
        configureAppleWindow(dialog)
        dialog.show()
        applyCenteredFullscreenLayout(dialog)
    }

    private fun updatePresetTag(preset: Preset, tv: TextView, current: List<OnctCustomRule>) {
        val existing = current.map { it.serialize() }.toSet()
        val allAdded = preset.tokens.all { tok ->
            val r = OnctCustomRule.parseSingle(tok)
            r != null && r.serialize() in existing
        }
        if (allAdded) {
            tv.text = "已添加"
            tv.setTextColor(inkSecondary)
            tv.background = null
        } else {
            tv.text = "＋ 添加"
            tv.setTextColor(accent)
            tv.background = GradientDrawable().apply {
                cornerRadius = dp(8).toFloat()
                setColor(accentSoft)
            }
        }
    }

    private fun makeAppleInput(hintText: String, filtersArr: Array<InputFilter>): EditText =
        EditText(context).apply {
            hint = hintText
            setHintTextColor(inkSecondary)
            setTextColor(inkPrimary)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f)
            gravity = Gravity.CENTER
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
            filters = filtersArr
            setPadding(dp(10), 0, dp(10), 0)
            background = GradientDrawable().apply {
                cornerRadius = dp(11).toFloat()
                setColor(groupedFill)
            }
        }

    private fun makeHairline(horizontal: Boolean): View = View(context).apply {
        setBackgroundColor(hairline)
        layoutParams = if (horizontal) {
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1)
        } else {
            LinearLayout.LayoutParams(1, ViewGroup.LayoutParams.MATCH_PARENT)
        }
    }

    private fun makeFooterButton(
        label: String,
        color: Int,
        bold: Boolean,
        onClick: () -> Unit,
    ): TextView = TextView(context).apply {
        text = label
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 15.5f)
        setTextColor(color)
        typeface = Typeface.create(Typeface.DEFAULT, if (bold) Typeface.BOLD else Typeface.NORMAL)
        gravity = Gravity.CENTER
        background = makeRectRipple()
        isClickable = true
        isFocusable = true
        setOnClickListener { onClick() }
    }

    private fun makeRectRipple(): RippleDrawable =
        RippleDrawable(ColorStateList.valueOf(rippleTint), null, ColorDrawable(Color.WHITE))

    private fun makePillRipple(fillColor: Int, radiusPx: Int): RippleDrawable {
        val bg = GradientDrawable().apply {
            cornerRadius = radiusPx.toFloat()
            setColor(fillColor)
        }
        val mask = GradientDrawable().apply {
            cornerRadius = radiusPx.toFloat()
            setColor(Color.WHITE)
        }
        return RippleDrawable(ColorStateList.valueOf(rippleTint), bg, mask)
    }

    private fun configureAppleWindow(dialog: Dialog) {
        dialog.window?.apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            setDimAmount(0.4f)
            setElevation(0f)
            setGravity(Gravity.CENTER)
        }
        dialog.setCanceledOnTouchOutside(true)
    }

    private fun applyCenteredFullscreenLayout(dialog: Dialog) {
        dialog.window?.setLayout(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT,
        )
        dialog.window?.setGravity(Gravity.CENTER)
    }

    private fun dp(v: Int): Int =
        TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            v.toFloat(),
            context.resources.displayMetrics,
        ).toInt()

    private fun saveAndNotify(rules: List<OnctCustomRule>) {
        AppPrefs.defaultInstance().keyboard.onctCustomRules = OnctCustomRule.serializeList(rules)
        Rime.syncGlobalSwitches()
        Trime.getServiceOrNull()?.resetCandidate()
        onUpdated()
    }
}
