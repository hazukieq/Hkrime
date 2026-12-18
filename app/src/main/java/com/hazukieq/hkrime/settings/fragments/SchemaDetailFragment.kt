package com.hazukieq.hkrime.settings.fragments

import android.content.Context
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.os.Bundle
import android.util.TypedValue
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.widget.SwitchCompat
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import com.blankj.utilcode.util.ToastUtils
import com.hazukieq.hkrime.R
import com.hazukieq.hkrime.core.Hkrime
import com.hazukieq.hkrime.core.HkrimeSchemaMeta
import com.hazukieq.hkrime.data.AppPrefs
import com.hazukieq.hkrime.data.Config
import com.hazukieq.hkrime.ime.core.Trime
import com.hazukieq.hkrime.ime.dialog.ModernListDialog
import com.hazukieq.hkrime.settings.components.KeyboardLayoutPickerDialog
import com.hazukieq.hkrime.util.HkrimeUtils
import com.hazukieq.hkrime.util.SchemaSpecValidator
import com.hazukieq.hkrime.util.createLoadingDialog
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import timber.log.Timber

/**
 * 三级页「方案详情」：采用与设置页统一的 Apple / iOS 整体分组卡片呈现：
 * - 卡片 1「操作与布局」：激活切换、启停开关、该方案专属键盘布局选择
 * - 卡片 2「方案设计信息」：标识与版本、作者、解码架构、词库模型、方案简介（整张卡片内清晰排版）
 * - 卡片 3「使用说明」：按方案类型与音系自动生成的可读说明卡片
 *
 * 视图在 onCreateView 一次构建完毕，仅在用户主动操作时局部更新，避免页面跳转闪烁。
 */
class SchemaDetailFragment : Fragment(), CoroutineScope by MainScope() {

    private var schemaId: String = ""
    private var schemaName: String = ""
    private var kbType: String = "qwerty"
    private var kbDefault: String = ""

    private var activateRow: View? = null
    private var activateTitle: TextView? = null
    private var activateSub: TextView? = null
    private var activateBadge: TextView? = null
    private var enableSwitch: SwitchCompat? = null
    private var enableSub: TextView? = null
    private var layoutSub: TextView? = null

    private var cachedSelectedIds: List<String> = emptyList()
    private var suppressSwitchCallback = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        schemaId = arguments?.getString(ARG_SCHEMA_ID).orEmpty()
        schemaName = arguments?.getString(ARG_SCHEMA_NAME).orEmpty().ifEmpty { schemaId }
    }

    override fun onResume() {
        super.onResume()
        activity?.title = schemaName.ifEmpty { schemaId }
    }

    override fun onDestroy() {
        cancel()
        super.onDestroy()
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?,
    ): View {
        val ctx = requireContext()
        runCatching { Hkrime.get(ctx, false) }

        kbType = runCatching { Hkrime.getSchemaKeyboardType(schemaId) }.getOrDefault("qwerty")
        kbDefault = readSchemaString("keyboard/default").orEmpty()
        val version = readSchemaString("schema/version").orEmpty()
        val description = readSchemaString("schema/description").orEmpty()
        val authors = readSchemaStringList("schema/author")
        val dictName = readSchemaString("lexicon/dictionary").orEmpty()
        val script = readSchemaString("lexicon/script").orEmpty().ifEmpty { "hans" }
        val grammar = readSchemaString("lexicon/grammar").orEmpty()
        val hasPhonology = runCatching { Hkrime.getSchemaValueCached(schemaId, "phonology") != null }.getOrDefault(false)
        val hasDoublePinyin = runCatching { Hkrime.getSchemaValueCached(schemaId, "double_pinyin") != null }.getOrDefault(false)
        val hasTable = runCatching { Hkrime.getSchemaValueCached(schemaId, "table") != null }.getOrDefault(false)
        val sentenceSchema = HkrimeSchemaMeta.sentenceSchema(schemaId)
        val multigraphs = readSchemaStringList("phonology/initials/multigraphs")
        val codas = readSchemaStringList("phonology/finals/codas")
        val suffixOnly = readSchemaStringList("phonology/finals/suffix_only")

        val ink = ContextCompat.getColor(ctx, R.color.modern_ink)
        val ink2 = ContextCompat.getColor(ctx, R.color.modern_ink2)
        val hairline = ContextCompat.getColor(ctx, R.color.modern_hairline)
        val accent = ContextCompat.getColor(ctx, R.color.modern_accent)
        val night = (ctx.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES
        val accentSoft = if (night) 0x260A84FF else 0x1A007AFF
        val rippleTint = if (night) 0x22FFFFFF else 0x12000000

        val content = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(ctx, 4), 0, dp(ctx, 28))
        }

        // ── Card 1: 操作与布局 ──
        content.addView(makeSectionHeader(ctx, "操作与布局", ink2))
        val actionCard = makeCard(ctx)

        // Row 1: Activate schema
        val actTitle = TextView(ctx).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15.5f)
            setTextColor(ink)
        }
        val actSub = TextView(ctx).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setTextColor(ink2)
            setPadding(0, dp(ctx, 2), 0, 0)
        }
        val actBadge = TextView(ctx).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            setPadding(dp(ctx, 11), dp(ctx, 5), dp(ctx, 11), dp(ctx, 5))
        }
        val actRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(ctx, 60)
            setPadding(dp(ctx, 16), dp(ctx, 12), dp(ctx, 16), dp(ctx, 12))
            background = makeRipple(rippleTint)
            isClickable = true
            isFocusable = true
            addView(LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                addView(actTitle)
                addView(actSub)
            }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(actBadge)
            setOnClickListener {
                if (switchToSchema(schemaId)) {
                    ToastUtils.showShort("已切换到：$schemaName")
                    refreshActionCard(ctx, accent, accentSoft, ink2)
                }
            }
        }
        activateRow = actRow
        activateTitle = actTitle
        activateSub = actSub
        activateBadge = actBadge
        actionCard.addView(actRow)
        actionCard.addView(makeInsetDivider(ctx, hairline))

        // Row 2: Enable switch
        val enSub = TextView(ctx).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setTextColor(ink2)
            setPadding(0, dp(ctx, 2), 0, 0)
        }
        val sw = SwitchCompat(ctx).apply {
            setOnCheckedChangeListener { _, isChecked ->
                if (suppressSwitchCallback) return@setOnCheckedChangeListener
                toggleSchemaEnabled(ctx, isChecked, accent, accentSoft, ink2)
            }
        }
        enableSub = enSub
        enableSwitch = sw
        actionCard.addView(LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(ctx, 60)
            setPadding(dp(ctx, 16), dp(ctx, 12), dp(ctx, 14), dp(ctx, 12))
            addView(LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                addView(TextView(ctx).apply {
                    text = "启用此方案"
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 15.5f)
                    setTextColor(ink)
                })
                addView(enSub)
            }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(sw)
        })
        actionCard.addView(makeInsetDivider(ctx, hairline))

        // Row 3: Keyboard layout picker
        val laySub = TextView(ctx).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setTextColor(ink2)
            setPadding(0, dp(ctx, 2), 0, 0)
        }
        layoutSub = laySub
        actionCard.addView(LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(ctx, 60)
            setPadding(dp(ctx, 16), dp(ctx, 12), dp(ctx, 16), dp(ctx, 12))
            background = makeRipple(rippleTint)
            isClickable = true
            isFocusable = true
            addView(LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                addView(TextView(ctx).apply {
                    text = getString(R.string.looks__selected_keyboard_layout_title)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 15.5f)
                    setTextColor(ink)
                })
                addView(laySub)
            }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(TextView(ctx).apply {
                text = "›"
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f)
                setTextColor(ink2)
                setPadding(dp(ctx, 8), 0, 0, 0)
            })
            setOnClickListener {
                KeyboardLayoutPickerDialog(
                    context = ctx,
                    targetSchemaId = schemaId,
                    targetSchemaName = schemaName,
                    targetSchemaType = kbType,
                ) {
                    refreshLayoutRow(ctx)
                }.show()
            }
        })

        // Row 4 (仅音码方案): 整句语法模型开关（默认开启，推荐）
        if (sentenceSchema != null) {
            actionCard.addView(makeInsetDivider(ctx, hairline))
            val kbPrefs = com.hazukieq.hkrime.data.AppPrefs.defaultInstance().keyboard
            val grammarSub = TextView(ctx).apply {
                text = "开启后结合通用跨词语法模型与端侧神经精排，显著提升长句与首拼准确率（默认开启，推荐）"
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
                setTextColor(ink2)
                setPadding(0, dp(ctx, 2), 0, 0)
            }
            val grammarSwitch = SwitchCompat(ctx).apply {
                isChecked = kbPrefs.isSchemaGrammarEnabled(schemaId)
                setOnCheckedChangeListener { _, isChecked ->
                    kbPrefs.setSchemaGrammarEnabled(schemaId, isChecked)
                    if (schemaId == Hkrime.getSchemaId()) {
                        runCatching { Hkrime.syncGlobalSwitches() }
                    }
                }
            }
            actionCard.addView(LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                minimumHeight = dp(ctx, 64)
                setPadding(dp(ctx, 16), dp(ctx, 12), dp(ctx, 14), dp(ctx, 12))
                addView(LinearLayout(ctx).apply {
                    orientation = LinearLayout.VERTICAL
                    addView(TextView(ctx).apply {
                        text = "整句语法模型（推荐）"
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 15.5f)
                        setTextColor(ink)
                    })
                    addView(grammarSub)
                }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                addView(grammarSwitch)
            })

            // Row 5 (仅方言音码方案): 使用普通话神经底座开关（独立记忆桶隔离，不串普通话方案）
            if (sentenceSchema.supportsMandarin) {
                actionCard.addView(makeInsetDivider(ctx, hairline))
                val neuralZhSub = TextView(ctx).apply {
                    text = "开启后使用普通话神经模型推理，自学习与纠错存入独立记忆桶（不串普通话方案，关闭即恢复原方言记忆）"
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
                    setTextColor(ink2)
                    setPadding(0, dp(ctx, 2), 0, 0)
                }
                val neuralZhSwitch = SwitchCompat(ctx).apply {
                    isChecked = kbPrefs.isSchemaNeuralMandarinEnabled(schemaId)
                    setOnCheckedChangeListener { _, isChecked ->
                        kbPrefs.setSchemaNeuralMandarinEnabled(schemaId, isChecked)
                        com.hazukieq.hkrime.core.panel.NeuralLmReranker.invalidateScoreCache()
                        if (schemaId == Hkrime.getSchemaId()) {
                            runCatching { Hkrime.syncGlobalSwitches() }
                        }
                    }
                }
                actionCard.addView(LinearLayout(ctx).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    minimumHeight = dp(ctx, 64)
                    setPadding(dp(ctx, 16), dp(ctx, 12), dp(ctx, 14), dp(ctx, 12))
                    addView(LinearLayout(ctx).apply {
                        orientation = LinearLayout.VERTICAL
                        addView(TextView(ctx).apply {
                            text = "使用普通话神经底座"
                            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15.5f)
                            setTextColor(ink)
                        })
                        addView(neuralZhSub)
                    }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                    addView(neuralZhSwitch)
                })
            }
        } else if (hasTable) {
            // 非音码（v2 table: 码表）方案原生声明式选项：直接更新 schema.yaml 中 table: 区块并增量部署
            val autoSelectInit = readSchemaBool("table/auto_select")
                ?: readSchemaBool("speller/auto_select")
                ?: false
            val completionInit = readSchemaBool("table/enable_completion")
                ?: readSchemaBool("translator/enable_completion")
                ?: true
            var currentMaxCodeLen = (readSchemaInt("table/max_code_length")
                ?: readSchemaInt("speller/max_code_length")
                ?: 0).coerceAtLeast(0)

            actionCard.addView(makeInsetDivider(ctx, hairline))
            val autoSelectSwitch = SwitchCompat(ctx).apply {
                isChecked = autoSelectInit
                setOnCheckedChangeListener { _, isChecked ->
                    updateTableSchemaOption(ctx, "auto_select", isChecked.toString(), "满码自动上屏（顶功）")
                }
            }
            actionCard.addView(LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                minimumHeight = dp(ctx, 64)
                setPadding(dp(ctx, 16), dp(ctx, 12), dp(ctx, 14), dp(ctx, 12))
                addView(LinearLayout(ctx).apply {
                    orientation = LinearLayout.VERTICAL
                    addView(TextView(ctx).apply {
                        text = "满码自动上屏（顶功）"
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 15.5f)
                        setTextColor(ink)
                    })
                    addView(TextView(ctx).apply {
                        text = "满最大码长唯一时自动上屏；有重码时输入下一码自动顶上首选（适合五笔连打）"
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
                        setTextColor(ink2)
                        setPadding(0, dp(ctx, 2), 0, 0)
                    })
                }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                addView(autoSelectSwitch)
            })

            actionCard.addView(makeInsetDivider(ctx, hairline))
            val completionSwitch = SwitchCompat(ctx).apply {
                isChecked = completionInit
                setOnCheckedChangeListener { _, isChecked ->
                    updateTableSchemaOption(ctx, "enable_completion", isChecked.toString(), "编码补全提示")
                }
            }
            actionCard.addView(LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                minimumHeight = dp(ctx, 64)
                setPadding(dp(ctx, 16), dp(ctx, 12), dp(ctx, 14), dp(ctx, 12))
                addView(LinearLayout(ctx).apply {
                    orientation = LinearLayout.VERTICAL
                    addView(TextView(ctx).apply {
                        text = "编码补全提示"
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 15.5f)
                        setTextColor(ink)
                    })
                    addView(TextView(ctx).apply {
                        text = "输入前几码时在候选旁显示剩余编码补全提示"
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
                        setTextColor(ink2)
                        setPadding(0, dp(ctx, 2), 0, 0)
                    })
                }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                addView(completionSwitch)
            })

            actionCard.addView(makeInsetDivider(ctx, hairline))
            val maxCodeOptions = listOf(0, 2, 3, 4, 5, 6)
            val maxCodeLabels = maxCodeOptions.map { if (it == 0) "不限" else "$it 码" }
            val maxCodeSub = TextView(ctx).apply {
                text = if (currentMaxCodeLen == 0) "当前：不限" else "当前：$currentMaxCodeLen 码"
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                setTextColor(ink2)
                setPadding(0, dp(ctx, 2), 0, 0)
            }
            actionCard.addView(LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                minimumHeight = dp(ctx, 60)
                setPadding(dp(ctx, 16), dp(ctx, 12), dp(ctx, 16), dp(ctx, 12))
                background = makeRipple(rippleTint)
                isClickable = true
                isFocusable = true
                addView(LinearLayout(ctx).apply {
                    orientation = LinearLayout.VERTICAL
                    addView(TextView(ctx).apply {
                        text = "最大码长"
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 15.5f)
                        setTextColor(ink)
                    })
                    addView(maxCodeSub)
                }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                addView(TextView(ctx).apply {
                    text = "›"
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f)
                    setTextColor(ink2)
                    setPadding(dp(ctx, 8), 0, 0, 0)
                })
                setOnClickListener {
                    val idx = maxCodeOptions.indexOf(currentMaxCodeLen).coerceAtLeast(0)
                    ModernListDialog.singleChoice(
                        ctx,
                        "最大码长",
                        maxCodeLabels,
                        idx,
                    ) { picked ->
                        val nextLen = maxCodeOptions.getOrElse(picked) { 4 }
                        if (nextLen != currentMaxCodeLen) {
                            currentMaxCodeLen = nextLen
                            maxCodeSub.text = if (nextLen == 0) "当前：不限" else "当前：$nextLen 码"
                            updateTableSchemaOption(ctx, "max_code_length", nextLen.toString(), "最大码长")
                        }
                    }.show()
                }
            })
        }
        content.addView(actionCard)

        // ── Card 2: 方案设计信息（整体一张卡片）──
        content.addView(makeSectionHeader(ctx, "方案设计信息", ink2))
        val infoCard = makeCard(ctx)
        val infoPairs = ArrayList<Pair<String, String>>()
        infoPairs.add("方案标识" to if (version.isNotEmpty()) "$schemaId · v$version" else schemaId)
        if (authors.isNotEmpty()) {
            infoPairs.add("作者" to authors.joinToString("、"))
        }
        val engineDesc = when {
            hasDoublePinyin -> "双拼方案（${SchemasFragment.formatKeyboardType(kbType)}）"
            hasPhonology -> "音码方案（${SchemasFragment.formatKeyboardType(kbType)}）"
            hasTable -> "码表方案（${SchemasFragment.formatKeyboardType(kbType)}）"
            else -> SchemasFragment.formatKeyboardType(kbType)
        }
        infoPairs.add("方案类型" to engineDesc)
        if (dictName.isNotEmpty()) {
            val scriptLabel = if (script.equals("hant", ignoreCase = true)) "繁体" else "简体"
            infoPairs.add("词库" to "$dictName（$scriptLabel）")
        }

        infoPairs.forEachIndexed { idx, (label, value) ->
            if (idx > 0) infoCard.addView(makeInsetDivider(ctx, hairline))
            infoCard.addView(LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                minimumHeight = dp(ctx, 46)
                setPadding(dp(ctx, 16), dp(ctx, 11), dp(ctx, 16), dp(ctx, 11))
                addView(TextView(ctx).apply {
                    text = label
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f)
                    setTextColor(ink2)
                    minWidth = dp(ctx, 76)
                })
                addView(TextView(ctx).apply {
                    text = value
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f)
                    setTextColor(ink)
                    gravity = Gravity.END
                    setPadding(dp(ctx, 12), 0, 0, 0)
                }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            })
        }
        if (description.isNotEmpty()) {
            infoCard.addView(makeInsetDivider(ctx, hairline))
            infoCard.addView(LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(ctx, 16), dp(ctx, 12), dp(ctx, 16), dp(ctx, 14))
                addView(TextView(ctx).apply {
                    text = "方案简介"
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                    setTextColor(ink2)
                })
                addView(TextView(ctx).apply {
                    text = description
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                    setTextColor(ink)
                    setLineSpacing(dp(ctx, 3).toFloat(), 1f)
                    setPadding(0, dp(ctx, 4), 0, 0)
                })
            })
        }
        content.addView(infoCard)

        // ── Card 3: 使用说明（整体一张卡片）──
        content.addView(makeSectionHeader(ctx, "使用说明", ink2))
        val guideCard = makeCard(ctx)
        val guides = buildUsageGuides(kbType, hasPhonology, hasTable, multigraphs, codas, suffixOnly)
        guides.forEachIndexed { idx, (gTitle, gBody) ->
            if (idx > 0) guideCard.addView(makeInsetDivider(ctx, hairline))
            guideCard.addView(LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(ctx, 16), dp(ctx, 13), dp(ctx, 16), dp(ctx, 13))
                addView(TextView(ctx).apply {
                    text = gTitle
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f)
                    setTextColor(ink)
                    typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
                })
                addView(TextView(ctx).apply {
                    text = gBody
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
                    setTextColor(ink2)
                    setLineSpacing(dp(ctx, 3).toFloat(), 1f)
                    setPadding(0, dp(ctx, 4), 0, 0)
                })
            })
        }
        content.addView(guideCard)

        refreshActionCard(ctx, accent, accentSoft, ink2)
        refreshLayoutRow(ctx)

        return ScrollView(ctx).apply {
            overScrollMode = View.OVER_SCROLL_NEVER
            isVerticalScrollBarEnabled = false
            setBackgroundColor(ContextCompat.getColor(ctx, R.color.modern_bg))
            addView(content)
        }
    }

    private fun refreshActionCard(ctx: Context, accent: Int, accentSoft: Int, ink2: Int) {
        val selectedIds = runCatching {
            Hkrime.get_selected_schema_list().mapNotNull { it["schema_id"] }
        }.getOrDefault(emptyList())
        cachedSelectedIds = selectedIds
        val schemaEnabled = schemaId in selectedIds
        val isActive = schemaId == runCatching { Hkrime.getSchemaId().orEmpty() }.getOrDefault("")

        activateTitle?.text = if (isActive) "当前正在使用此方案" else "设为当前输入方案"
        activateSub?.text = when {
            isActive -> "已在输入法中激活"
            schemaEnabled -> "点击立即切换到「$schemaName」"
            else -> "请先开启下方「启用此方案」开关"
        }
        activateRow?.isEnabled = !isActive && schemaEnabled
        activateRow?.isClickable = !isActive && schemaEnabled

        activateBadge?.apply {
            when {
                isActive -> {
                    visibility = View.VISIBLE
                    text = "当前使用"
                    setTextColor(accent)
                    background = GradientDrawable().apply {
                        cornerRadius = dp(ctx, 10).toFloat()
                        setColor(accentSoft)
                    }
                }
                schemaEnabled -> {
                    visibility = View.VISIBLE
                    text = "切换"
                    setTextColor(Color.WHITE)
                    background = GradientDrawable().apply {
                        cornerRadius = dp(ctx, 10).toFloat()
                        setColor(accent)
                    }
                }
                else -> {
                    visibility = View.VISIBLE
                    text = "未启用"
                    setTextColor(ink2)
                    background = null
                }
            }
        }

        suppressSwitchCallback = true
        enableSwitch?.isChecked = schemaEnabled
        suppressSwitchCallback = false
        enableSub?.text = if (schemaEnabled) "已加入输入法方案切换列表" else "开启后可在输入法中随时切换"
    }

    private fun refreshLayoutRow(ctx: Context) {
        val config = runCatching { Config.get(ctx).also { it.reset() } }.getOrNull()
        val overrideId = AppPrefs.defaultInstance().looks.selectedKeyboardLayout(schemaId)
        val resolvedId = config?.getResolvedDefaultLayoutIdForSchema(schemaId, kbType, kbDefault) ?: kbDefault
        val resolvedName = config?.getAvailableLayoutsForSchema(schemaId)
            ?.firstOrNull { it.id == resolvedId }?.name ?: resolvedId
        layoutSub?.text = if (overrideId.isEmpty()) {
            "${getString(R.string.looks__keyboard_layout_follow_theme)}（当前：$resolvedName）"
        } else {
            "$resolvedName（已单独指定）"
        }
    }

    private fun switchToSchema(targetId: String): Boolean = runCatching {
        val list = Hkrime.get_selected_schema_list()
        val idx = list.indexOfFirst { it["schema_id"] == targetId }
        if (idx < 0) return false
        val ok = Hkrime.selectSchema(idx)
        if (ok) {
            Trime.getServiceOrNull()?.initKeyboard()
        }
        ok
    }.getOrDefault(false)

    private fun toggleSchemaEnabled(
        ctx: Context,
        wantEnable: Boolean,
        accent: Int,
        accentSoft: Int,
        ink2: Int,
    ) {
        val nextIds = cachedSelectedIds.toMutableList()
        if (wantEnable) {
            if (schemaId !in nextIds) nextIds.add(schemaId)
        } else {
            if (nextIds.size <= 1 && schemaId in nextIds) {
                ToastUtils.showShort("至少需要保留 1 个已启用方案")
                refreshActionCard(ctx, accent, accentSoft, ink2)
                return
            }
            nextIds.remove(schemaId)
        }

        val userDir = runCatching { File(AppPrefs.defaultInstance().conf.userDataDir) }.getOrNull()
        val sharedDir = runCatching { File(AppPrefs.defaultInstance().conf.sharedDataDir) }.getOrNull()
        if (wantEnable) {
            val check = SchemaSpecValidator.validateSchemaFiles(userDir, sharedDir, schemaId)
            if (!check.valid) {
                ToastUtils.showLong(check.formatMessage())
                refreshActionCard(ctx, accent, accentSoft, ink2)
                return
            }
        }

        val progress = createLoadingDialog(ctx, R.string.deploy_progress).also { it.show() }
        launch {
            try {
                withContext(Dispatchers.IO) {
                    Hkrime.select_schemas(nextIds.toTypedArray())
                    HkrimeUtils.deploy(ctx)
                }
                Trime.getServiceOrNull()?.initKeyboard()
            } catch (e: Exception) {
                Timber.e(e, "toggleSchemaEnabled failed for %s", schemaId)
                ToastUtils.showShort("更新方案状态失败")
            } finally {
                progress.dismiss()
                if (isAdded) {
                    refreshActionCard(ctx, accent, accentSoft, ink2)
                }
            }
        }
    }

    private fun buildUsageGuides(
        kbType: String,
        hasPhonology: Boolean,
        hasTable: Boolean,
        multigraphs: List<String>,
        codas: List<String>,
        suffixOnly: List<String>,
    ): List<Pair<String, String>> {
        val guides = ArrayList<Pair<String, String>>()
        when {
            kbType.equals("12key", ignoreCase = true) -> {
                val mgHint = if (multigraphs.isNotEmpty()) {
                    "组合声母 ${multigraphs.joinToString(" / ")} 独立成键并按整段简拼，不会与韵尾混淆。"
                } else {
                    "支持按多字母按键直接连打长句。"
                }
                guides.add("12 键连打与候选面板" to "$mgHint 点击候选栏右侧「⌄」展开全量面板，左列可按音节或声母逐段确认，右列固定显示候选。")
                if (suffixOnly.isNotEmpty()) {
                    guides.add("韵尾与特殊后缀" to "支持韵尾 ${codas.joinToString(" / ")}；后缀 ${suffixOnly.joinToString(" / ")} 支持词中及词尾输入（如手儿头）。")
                }
                guides.add("模糊音与纠错" to "可在「输入与按键 → 模糊音与纠错」按需开启模糊音或添加自定义规则。")
            }
            kbType.equals("9key", ignoreCase = true) -> {
                guides.add("9 键连打与分词" to "按九宫格连续输入整句，需要精确切分时可使用左侧音节列或分词键。")
                guides.add("简拼与模糊音" to "支持首字母简拼与全拼混打，可在「输入与按键 → 模糊音与纠错」按需配置。")
            }
            hasTable -> {
                guides.add("码表输入" to "按编码直接输入，支持补全与精确匹配，也支持外接物理键盘。")
            }
            hasPhonology -> {
                guides.add("26 键全拼与简拼" to "支持全拼、首字母简拼及整句连打。")
                guides.add("模糊音与外接键盘" to "可在「输入与按键 → 模糊音与纠错」按需配置，连接物理键盘时自动支持悬浮候选窗。")
            }
            else -> {
                guides.add("基本输入" to "启用并设为当前方案后即可在任意输入框使用。")
            }
        }
        return guides
    }

    private fun makeSectionHeader(ctx: Context, title: String, color: Int): TextView =
        TextView(ctx).apply {
            text = title
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            letterSpacing = 0.06f
            setTextColor(color)
            setPadding(dp(ctx, 24), dp(ctx, 18), dp(ctx, 24), dp(ctx, 6))
        }

    private fun makeCard(ctx: Context): LinearLayout =
        LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            background = ContextCompat.getDrawable(ctx, R.drawable.pref_card_bg)
            clipToOutline = true
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply {
                leftMargin = dp(ctx, 16)
                rightMargin = dp(ctx, 16)
            }
        }

    private fun makeInsetDivider(ctx: Context, color: Int): View =
        View(ctx).apply {
            setBackgroundColor(color)
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1).apply {
                leftMargin = dp(ctx, 16)
            }
        }

    private fun makeRipple(tint: Int): RippleDrawable =
        RippleDrawable(ColorStateList.valueOf(tint), null, ColorDrawable(Color.WHITE))

    private fun dp(ctx: Context, v: Int): Int =
        TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            v.toFloat(),
            ctx.resources.displayMetrics,
        ).toInt()

    private fun readSchemaString(key: String): String? = runCatching {
        Hkrime.getSchemaValueCached(schemaId, key)?.toString()?.trim()?.takeIf { it.isNotEmpty() }
    }.getOrNull()

    private fun readSchemaBool(key: String): Boolean? = runCatching {
        when (val v = Hkrime.getSchemaValueCached(schemaId, key)) {
            is Boolean -> v
            is String -> v.trim().lowercase().let {
                when (it) {
                    "true", "yes", "1" -> true
                    "false", "no", "0" -> false
                    else -> null
                }
            }
            else -> null
        }
    }.getOrNull()

    private fun readSchemaInt(key: String): Int? = runCatching {
        when (val v = Hkrime.getSchemaValueCached(schemaId, key)) {
            is Number -> v.toInt()
            is String -> v.trim().toIntOrNull()
            else -> null
        }
    }.getOrNull()

    /** 直接更新 `<schema_id>.toml`（优先）或 `.schema.yaml` 中 `[table]`/`table:` 区块对应项并实时生效 + 增量部署。 */
    private fun updateTableSchemaOption(ctx: Context, tableKey: String, value: String, label: String) {
        val appCtx = ctx.applicationContext
        if (schemaId == Hkrime.getSchemaId()) {
            when (tableKey) {
                "max_code_length" -> value.toIntOrNull()?.let { Hkrime.setTableOptions(it, -1, -1) }
                "auto_select" -> Hkrime.setTableOptions(-1, if (value == "true") 1 else 0, -1)
                "enable_completion", "completion" ->
                    Hkrime.setTableOptions(-1, -1, if (value == "true") 1 else 0)
            }
        }
        launch(Dispatchers.IO) {
            val saved = TableSchemaConfigUpdater.updateFile(schemaId, tableKey, value)
            if (saved) {
                HkrimeUtils.deploy(appCtx, full = false)
            }
            withContext(Dispatchers.Main) {
                if (saved) {
                    ToastUtils.showShort("已更新「$label」并重新部署")
                } else {
                    ToastUtils.showShort("未找到可写入的 $schemaId 方案配置文件")
                }
            }
        }
    }

    private fun readSchemaStringList(key: String): List<String> = runCatching {
        val raw = Hkrime.getSchemaValueCached(schemaId, key)
        when (raw) {
            is List<*> -> raw.mapNotNull { it?.toString()?.trim()?.takeIf { s -> s.isNotEmpty() } }
            is String -> raw.trim().takeIf { it.isNotEmpty() }?.let { listOf(it) } ?: emptyList()
            else -> emptyList()
        }
    }.getOrDefault(emptyList())

    companion object {
        const val ARG_SCHEMA_ID = "schema_id"
        const val ARG_SCHEMA_NAME = "schema_name"
        const val ARG_ENABLED = "enabled"
    }
}

/**
 * 原地更新 v2 声明式 `*.schema.yaml` 中 `table:` 区块的标量配置项（不破坏其他区块与注释）。
 */
internal object TableSchemaConfigUpdater {

    fun resolveSchemaFile(schemaId: String, userDataDir: String? = null): File? {
        val dir = userDataDir?.takeIf { it.isNotBlank() && it != "." }
            ?: runCatching { Hkrime.get_user_data_dir() }.getOrNull()
                ?.takeIf { it.isNotBlank() && it != "." && File(it).isDirectory }
            ?: "/sdcard/hkrime"
        val inSchemasToml = File(dir, "schemas/$schemaId.toml")
        if (inSchemasToml.isFile) return inSchemasToml
        val inSchemasYaml = File(dir, "schemas/$schemaId.schema.yaml")
        if (inSchemasYaml.isFile) return inSchemasYaml
        val inRootYaml = File(dir, "$schemaId.schema.yaml")
        if (inRootYaml.isFile) return inRootYaml
        return null
    }

    fun updateFile(schemaId: String, key: String, value: String, userDataDir: String? = null): Boolean {
        val file = resolveSchemaFile(schemaId, userDataDir) ?: return false
        return runCatching {
            val raw = file.readText(Charsets.UTF_8)
            val updated = if (file.name.endsWith(".toml")) {
                val tomlKey = if (key == "enable_completion") "completion" else key
                upsertTomlTableKey(raw, tomlKey, value)
            } else {
                upsertTableKey(raw, key, value)
            }
            val tmp = File(file.parentFile, "${file.name}.tmp")
            tmp.writeText(updated, Charsets.UTF_8)
            if (!tmp.renameTo(file)) {
                file.writeText(updated, Charsets.UTF_8)
                tmp.delete()
            }
            true
        }.getOrDefault(false)
    }

    fun upsertTomlTableKey(raw: String, key: String, value: String): String {
        val lines = raw.replace("\r\n", "\n").split('\n').toMutableList()
        val headerIdx = lines.indexOfFirst { it.trim() == "[table]" }
        if (headerIdx < 0) {
            if (lines.isNotEmpty() && lines.last().isNotEmpty()) lines.add("")
            lines.add("[table]")
            lines.add("$key = $value")
            return lines.joinToString("\n")
        }
        var sectionEnd = headerIdx + 1
        while (sectionEnd < lines.size) {
            val t = lines[sectionEnd].trim()
            if (t.startsWith("[") && t.endsWith("]")) break
            sectionEnd++
        }
        val keyRegex = Regex("^(\\s*)${Regex.escape(key)}\\s*=.*$")
        for (i in (headerIdx + 1) until sectionEnd) {
            val m = keyRegex.matchEntire(lines[i])
            if (m != null) {
                lines[i] = "${m.groupValues[1]}$key = $value"
                return lines.joinToString("\n")
            }
        }
        var insertAt = sectionEnd
        while (insertAt > headerIdx + 1 && lines[insertAt - 1].isBlank()) {
            insertAt--
        }
        lines.add(insertAt, "$key = $value")
        return lines.joinToString("\n")
    }

    fun upsertTableKey(raw: String, key: String, value: String): String {
        val lines = raw.replace("\r\n", "\n").split('\n').toMutableList()
        val tableHeaderIdx = lines.indexOfFirst { it.trimEnd() == "table:" }
        if (tableHeaderIdx < 0) {
            if (lines.isNotEmpty() && lines.last().isNotEmpty()) lines.add("")
            lines.add("table:")
            lines.add("  $key: $value")
            return lines.joinToString("\n")
        }
        var sectionEnd = tableHeaderIdx + 1
        while (sectionEnd < lines.size) {
            val line = lines[sectionEnd]
            if (line.isNotEmpty() && !line[0].isWhitespace() && !line.startsWith("#")) break
            sectionEnd++
        }
        val keyRegex = Regex("^(\\s+)${Regex.escape(key)}\\s*:.*$")
        for (i in (tableHeaderIdx + 1) until sectionEnd) {
            val m = keyRegex.matchEntire(lines[i])
            if (m != null) {
                lines[i] = "${m.groupValues[1]}$key: $value"
                return lines.joinToString("\n")
            }
        }
        var insertAt = sectionEnd
        while (insertAt > tableHeaderIdx + 1 && lines[insertAt - 1].isBlank()) {
            insertAt--
        }
        lines.add(insertAt, "  $key: $value")
        return lines.joinToString("\n")
    }
}
