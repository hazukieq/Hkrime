package com.hazukieq.hkrime.settings.fragments

import android.app.Dialog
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
import android.view.Window
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.widget.SwitchCompat
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import com.hazukieq.hkrime.R
import com.hazukieq.hkrime.core.Hkrime
import com.hazukieq.hkrime.data.AppPrefs
import com.hazukieq.hkrime.ime.dialog.ModernListDialog

/**
 * 物理键盘独立设置板块（与 SchemaDetailFragment 统一的 Apple / iOS 整体分组卡片设计）：
 * - 卡片 1「接手模式与手册」：物理键盘接手开关 + 完整使用手册（Apple 卡片弹窗）
 * - 卡片 2「候选窗与预编辑」：排列方式、每页候选数量、外设独立预编辑（受接手模式联动）
 * - 卡片 3「快捷键说明」：整张卡片内清晰展示全部外设快捷键与蓝底键位胶囊
 *
 * 视图在 onCreateView 一次构建完毕，仅在用户操作时局部更新对应行，零跳转闪烁。
 */
class HardwareKeyboardFragment : Fragment() {

    private var candidateCard: LinearLayout? = null
    private var orientationSub: TextView? = null
    private var countSub: TextView? = null
    private var commentModeSub: TextView? = null
    private var inlineSub: TextView? = null

    override fun onResume() {
        super.onResume()
        activity?.title = getString(R.string.pref_keyboard__hardware)
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?,
    ): View {
        val ctx = requireContext()
        val prefs = AppPrefs.defaultInstance()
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

        // ── Card 1: 接手模式与手册 ──
        content.addView(makeSectionHeader(ctx, getString(R.string.pref_keyboard__hardware_mode_section), ink2))
        val modeCard = makeCard(ctx)

        val modeSwitch = SwitchCompat(ctx).apply {
            isChecked = prefs.keyboard.hwKeyboardMode
            setOnCheckedChangeListener { _, isChecked ->
                prefs.keyboard.hwKeyboardMode = isChecked
                prefs.sync()
                updateCandidateCardEnabled(isChecked)
                com.hazukieq.hkrime.ime.core.Trime.getServiceOrNull()?.onHardwareModePrefChanged(isChecked)
            }
        }
        modeCard.addView(LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(ctx, 62)
            setPadding(dp(ctx, 16), dp(ctx, 12), dp(ctx, 14), dp(ctx, 12))
            addView(LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                addView(TextView(ctx).apply {
                    text = getString(R.string.keyboard__hw_keyboard_mode_title)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 15.5f)
                    setTextColor(ink)
                })
                addView(TextView(ctx).apply {
                    text = getString(R.string.keyboard__hw_keyboard_mode_summary)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                    setTextColor(ink2)
                    setLineSpacing(dp(ctx, 2).toFloat(), 1f)
                    setPadding(0, dp(ctx, 2), dp(ctx, 8), 0)
                })
            }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(modeSwitch)
        })
        modeCard.addView(makeInsetDivider(ctx, hairline))
        modeCard.addView(makeClickableRow(
            ctx = ctx,
            title = getString(R.string.keyboard__hw_manual_title),
            subtitle = getString(R.string.keyboard__hw_manual_summary),
            ink = ink,
            ink2 = ink2,
            rippleTint = rippleTint,
        ) {
            showHardwareManualDialog(ctx)
        })
        content.addView(modeCard)

        // ── Card 2: 候选窗与预编辑 ──
        content.addView(makeSectionHeader(ctx, getString(R.string.pref_keyboard__hardware_candidate_section), ink2))
        val candCard = makeCard(ctx)
        candidateCard = candCard

        val orientEntries = ctx.resources.getStringArray(R.array.keyboard__hw_candidate_orientation_entries).toList()
        val orientValues = ctx.resources.getStringArray(R.array.keyboard__hw_candidate_orientation_values).toList()
        val orientRow = makeValueRow(
            ctx = ctx,
            title = getString(R.string.keyboard__hw_candidate_orientation_title),
            ink = ink,
            ink2 = ink2,
            rippleTint = rippleTint,
            onSubCreated = { orientationSub = it },
        ) {
            if (!prefs.keyboard.hwKeyboardMode) return@makeValueRow
            val cur = prefs.keyboard.hwCandidateOrientation
            val idx = orientValues.indexOf(cur).coerceAtLeast(0)
            ModernListDialog.singleChoice(
                ctx,
                getString(R.string.keyboard__hw_candidate_orientation_title),
                orientEntries,
                idx,
            ) { picked ->
                val v = orientValues.getOrElse(picked) { "horizontal" }
                prefs.keyboard.hwCandidateOrientation = v
                prefs.sync()
                refreshCandidateSummaries(ctx, orientEntries, orientValues)
                com.hazukieq.hkrime.ime.core.Trime.getServiceOrNull()?.let { svc ->
                    if (svc.isHardwareKeyboardModeActive) svc.updateComposing()
                }
            }.show()
        }
        candCard.addView(orientRow)
        candCard.addView(makeInsetDivider(ctx, hairline))

        val countOptions = (3..9).toList()
        val countUnit = getString(R.string.unit__candidate_count)
        val countLabels = countOptions.map { "$it$countUnit" }
        val countRow = makeValueRow(
            ctx = ctx,
            title = getString(R.string.keyboard__hw_candidate_count_title),
            ink = ink,
            ink2 = ink2,
            rippleTint = rippleTint,
            onSubCreated = { countSub = it },
        ) {
            if (!prefs.keyboard.hwKeyboardMode) return@makeValueRow
            val cur = prefs.keyboard.hwCandidateCount
            val idx = countOptions.indexOf(cur).coerceAtLeast(0)
            ModernListDialog.singleChoice(
                ctx,
                getString(R.string.keyboard__hw_candidate_count_title),
                countLabels,
                idx,
            ) { picked ->
                val count = countOptions.getOrElse(picked) { 5 }
                prefs.keyboard.hwCandidateCount = count
                prefs.sync()
                refreshCandidateSummaries(ctx, orientEntries, orientValues)
                Thread({ Hkrime.applyHardwarePageSize(count) }, "hw-page-size").start()
            }.show()
        }
        candCard.addView(countRow)
        candCard.addView(makeInsetDivider(ctx, hairline))

        val commentEntries = ctx.resources.getStringArray(R.array.keyboard__hw_candidate_comment_mode_entries).toList()
        val commentValues = ctx.resources.getStringArray(R.array.keyboard__hw_candidate_comment_mode_values).toList()
        val commentRow = makeValueRow(
            ctx = ctx,
            title = getString(R.string.keyboard__hw_candidate_comment_mode_title),
            ink = ink,
            ink2 = ink2,
            rippleTint = rippleTint,
            onSubCreated = { commentModeSub = it },
        ) {
            if (!prefs.keyboard.hwKeyboardMode) return@makeValueRow
            val cur = prefs.keyboard.hwCandidateCommentMode
            val idx = commentValues.indexOf(cur).coerceAtLeast(0)
            ModernListDialog.singleChoice(
                ctx,
                getString(R.string.keyboard__hw_candidate_comment_mode_title),
                commentEntries,
                idx,
            ) { picked ->
                val v = commentValues.getOrElse(picked) { "auto" }
                prefs.keyboard.hwCandidateCommentMode = v
                prefs.sync()
                refreshCandidateSummaries(ctx, orientEntries, orientValues)
                com.hazukieq.hkrime.ime.core.Trime.getServiceOrNull()?.let { svc ->
                    if (svc.isHardwareKeyboardModeActive) svc.updateComposing()
                }
            }.show()
        }
        candCard.addView(commentRow)
        candCard.addView(makeInsetDivider(ctx, hairline))

        val inlineEntries = ctx.resources.getStringArray(R.array.keyboard__inline_entries).toList()
        val inlineValues = ctx.resources.getStringArray(R.array.keyboard__inline_values).toList()
        val inlineRow = makeValueRow(
            ctx = ctx,
            title = getString(R.string.keyboard__hw_inline_preedit_title),
            ink = ink,
            ink2 = ink2,
            rippleTint = rippleTint,
            onSubCreated = { inlineSub = it },
        ) {
            if (!prefs.keyboard.hwKeyboardMode) return@makeValueRow
            val cur = prefs.keyboard.hwInlinePreeditRaw
            val idx = inlineValues.indexOf(cur).coerceAtLeast(0)
            ModernListDialog.singleChoice(
                ctx,
                getString(R.string.keyboard__hw_inline_preedit_title),
                inlineEntries,
                idx,
            ) { picked ->
                val v = inlineValues.getOrElse(picked) { "preview" }
                prefs.keyboard.hwInlinePreeditRaw = v
                prefs.sync()
                refreshCandidateSummaries(ctx, orientEntries, orientValues)
                com.hazukieq.hkrime.ime.core.Trime.getServiceOrNull()?.let { svc ->
                    if (svc.isHardwareKeyboardModeActive) svc.updateComposing()
                }
            }.show()
        }
        candCard.addView(inlineRow)
        content.addView(candCard)

        // ── Card 3: 快捷键说明（整张卡片）──
        content.addView(makeSectionHeader(ctx, getString(R.string.pref_keyboard__hardware_shortcuts_section), ink2))
        val shortcutCard = makeCard(ctx)
        val shortcuts = listOf(
            Triple("符号与表情悬浮窗", "Ctrl + Shift + ,", getString(R.string.keyboard__hw_shortcut_symbol_summary)),
            Triple("剪切板历史悬浮窗", "Ctrl + Shift + .", getString(R.string.keyboard__hw_shortcut_clipboard_summary)),
            Triple("设置菜单悬浮窗", "Ctrl + Shift + ?", getString(R.string.keyboard__hw_shortcut_menu_summary)),
            Triple("选词、翻页与中英切换", "Shift / ↑↓ / - =", getString(R.string.keyboard__hw_shortcut_editing_summary)),
        )
        shortcuts.forEachIndexed { idx, (name, keys, desc) ->
            if (idx > 0) shortcutCard.addView(makeInsetDivider(ctx, hairline))
            shortcutCard.addView(LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(ctx, 16), dp(ctx, 13), dp(ctx, 16), dp(ctx, 13))
                addView(LinearLayout(ctx).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    addView(TextView(ctx).apply {
                        text = name
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f)
                        setTextColor(ink)
                        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
                    }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                    addView(TextView(ctx).apply {
                        text = keys
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                        setTextColor(accent)
                        typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
                        setPadding(dp(ctx, 8), dp(ctx, 3), dp(ctx, 8), dp(ctx, 3))
                        background = GradientDrawable().apply {
                            cornerRadius = dp(ctx, 8).toFloat()
                            setColor(accentSoft)
                        }
                    })
                })
                addView(TextView(ctx).apply {
                    text = desc
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                    setTextColor(ink2)
                    setLineSpacing(dp(ctx, 3).toFloat(), 1f)
                    setPadding(0, dp(ctx, 5), 0, 0)
                })
            })
        }
        content.addView(shortcutCard)

        refreshCandidateSummaries(ctx, orientEntries, orientValues)
        updateCandidateCardEnabled(prefs.keyboard.hwKeyboardMode)

        return ScrollView(ctx).apply {
            overScrollMode = View.OVER_SCROLL_NEVER
            isVerticalScrollBarEnabled = false
            setBackgroundColor(ContextCompat.getColor(ctx, R.color.modern_bg))
            addView(content)
        }
    }

    private fun refreshCandidateSummaries(
        ctx: Context,
        orientEntries: List<String>,
        orientValues: List<String>,
    ) {
        val prefs = AppPrefs.defaultInstance()
        val oIdx = orientValues.indexOf(prefs.keyboard.hwCandidateOrientation).coerceAtLeast(0)
        orientationSub?.text = orientEntries.getOrElse(oIdx) { "" }

        val unit = getString(R.string.unit__candidate_count)
        countSub?.text = "${prefs.keyboard.hwCandidateCount}$unit"

        val commentEntries = ctx.resources.getStringArray(R.array.keyboard__hw_candidate_comment_mode_entries)
        val commentValues = ctx.resources.getStringArray(R.array.keyboard__hw_candidate_comment_mode_values)
        val cIdx = commentValues.indexOf(prefs.keyboard.hwCandidateCommentMode).coerceAtLeast(0)
        commentModeSub?.text = commentEntries.getOrElse(cIdx) { "" }

        val inlineEntries = ctx.resources.getStringArray(R.array.keyboard__inline_entries)
        val inlineValues = ctx.resources.getStringArray(R.array.keyboard__inline_values)
        val iCur = prefs.keyboard.hwInlinePreeditRaw
        val iIdx = inlineValues.indexOf(iCur).coerceAtLeast(0)
        inlineSub?.text = inlineEntries.getOrElse(iIdx) { "" }
    }

    private fun updateCandidateCardEnabled(enabled: Boolean) {
        candidateCard?.alpha = if (enabled) 1f else 0.45f
    }

    /** 统一 Apple 卡片风格的物理键盘完整使用手册弹窗。 */
    private fun showHardwareManualDialog(ctx: Context) {
        val surface = ContextCompat.getColor(ctx, R.color.modern_surface)
        val ink = ContextCompat.getColor(ctx, R.color.modern_ink)
        val ink2 = ContextCompat.getColor(ctx, R.color.modern_ink2)
        val hairline = ContextCompat.getColor(ctx, R.color.modern_hairline)
        val accent = ContextCompat.getColor(ctx, R.color.modern_accent)
        val night = (ctx.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES
        val rippleTint = if (night) 0x22FFFFFF else 0x14000000

        val dialog = Dialog(ctx).apply {
            requestWindowFeature(Window.FEATURE_NO_TITLE)
        }
        val root = FrameLayout(ctx).apply {
            setOnClickListener { dialog.dismiss() }
        }
        val card = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            isClickable = true
            elevation = 0f
            background = GradientDrawable().apply {
                cornerRadius = dp(ctx, 22).toFloat()
                setColor(surface)
            }
        }
        card.addView(TextView(ctx).apply {
            text = getString(R.string.keyboard__hw_manual_title)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f)
            setTextColor(ink)
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            gravity = Gravity.CENTER
            setPadding(dp(ctx, 20), dp(ctx, 20), dp(ctx, 20), dp(ctx, 14))
        })
        card.addView(View(ctx).apply {
            setBackgroundColor(hairline)
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1)
        })

        val maxBodyHeight = (ctx.resources.displayMetrics.heightPixels * 0.56f)
            .toInt()
            .coerceIn(dp(ctx, 260), dp(ctx, 480))
        val bodyScroll = ScrollView(ctx).apply {
            overScrollMode = View.OVER_SCROLL_NEVER
            addView(TextView(ctx).apply {
                text = getString(R.string.keyboard__hw_manual_content)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
                setTextColor(ink2)
                setLineSpacing(dp(ctx, 4).toFloat(), 1f)
                setTextIsSelectable(true)
                setPadding(dp(ctx, 20), dp(ctx, 14), dp(ctx, 20), dp(ctx, 16))
            })
        }
        card.addView(
            bodyScroll,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, maxBodyHeight),
        )
        card.addView(View(ctx).apply {
            setBackgroundColor(hairline)
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1)
        })
        card.addView(TextView(ctx).apply {
            text = getString(R.string.keyboard__hw_manual_close)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            setTextColor(accent)
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            gravity = Gravity.CENTER
            background = makeRipple(rippleTint)
            isClickable = true
            isFocusable = true
            setOnClickListener { dialog.dismiss() }
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(ctx, 48))
        })

        val cardWidth = minOf(
            ctx.resources.displayMetrics.widthPixels - dp(ctx, 48),
            dp(ctx, 440),
        ).coerceAtLeast(dp(ctx, 280))
        root.addView(
            card,
            FrameLayout.LayoutParams(cardWidth, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                gravity = Gravity.CENTER
                topMargin = dp(ctx, 24)
                bottomMargin = dp(ctx, 24)
            },
        )
        dialog.setContentView(root)
        dialog.window?.apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            setDimAmount(0.4f)
            setElevation(0f)
            setGravity(Gravity.CENTER)
        }
        dialog.setCanceledOnTouchOutside(true)
        dialog.show()
        dialog.window?.setLayout(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT,
        )
    }

    private fun makeClickableRow(
        ctx: Context,
        title: String,
        subtitle: String,
        ink: Int,
        ink2: Int,
        rippleTint: Int,
        onClick: () -> Unit,
    ): View = LinearLayout(ctx).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        minimumHeight = dp(ctx, 58)
        setPadding(dp(ctx, 16), dp(ctx, 12), dp(ctx, 16), dp(ctx, 12))
        background = makeRipple(rippleTint)
        isClickable = true
        isFocusable = true
        addView(LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            addView(TextView(ctx).apply {
                text = title
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 15.5f)
                setTextColor(ink)
            })
            addView(TextView(ctx).apply {
                text = subtitle
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                setTextColor(ink2)
                setPadding(0, dp(ctx, 2), 0, 0)
            })
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        addView(TextView(ctx).apply {
            text = "›"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f)
            setTextColor(ink2)
            setPadding(dp(ctx, 8), 0, 0, 0)
        })
        setOnClickListener { onClick() }
    }

    private fun makeValueRow(
        ctx: Context,
        title: String,
        ink: Int,
        ink2: Int,
        rippleTint: Int,
        onSubCreated: (TextView) -> Unit,
        onClick: () -> Unit,
    ): View {
        val valView = TextView(ctx).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setTextColor(ink2)
            gravity = Gravity.END
        }
        onSubCreated(valView)
        return LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(ctx, 54)
            setPadding(dp(ctx, 16), dp(ctx, 12), dp(ctx, 16), dp(ctx, 12))
            background = makeRipple(rippleTint)
            isClickable = true
            isFocusable = true
            addView(TextView(ctx).apply {
                text = title
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 15.5f)
                setTextColor(ink)
            }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(valView)
            addView(TextView(ctx).apply {
                text = "›"
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f)
                setTextColor(ink2)
                setPadding(dp(ctx, 8), 0, 0, 0)
            })
            setOnClickListener { onClick() }
        }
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
}
