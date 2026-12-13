package com.hazukieq.hkrime.setup

import android.content.Context
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.os.Bundle
import android.text.TextUtils
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.annotation.StringRes
import androidx.core.content.ContextCompat
import androidx.core.os.bundleOf
import androidx.fragment.app.Fragment
import com.hazukieq.hkrime.R
import com.hazukieq.hkrime.util.InputMethodUtils

/**
 * 引导页碎片：
 * - 第 0..2 页为全原生矢量绘制的宣传卡片 + 标题与说明（全分辨率清晰渲染，原生适配深浅色）；
 * - 第 3 页为「三步快速启用」实时状态卡片 + 合规隐私与数据采集说明。
 */
class SetupFragment : Fragment() {

    private var stepViews: List<StepRowViews> = emptyList()

    private class StepRowViews(
        val step: SetupPage,
        val badge: TextView,
        val action: TextView,
    )

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?,
    ): View {
        val pageIndex = requireArguments().getInt(ARG_PAGE, 0)
        return when (pageIndex) {
            0 -> buildShowcasePage(
                hero = buildGramHero(requireContext()),
                titleRes = R.string.setup__hero1_title,
                subtitleRes = R.string.setup__hero1_subtitle,
            )
            1 -> buildShowcasePage(
                hero = buildKeyboardHero(requireContext()),
                titleRes = R.string.setup__hero2_title,
                subtitleRes = R.string.setup__hero2_subtitle,
            )
            2 -> buildShowcasePage(
                hero = buildCustomizeHero(requireContext()),
                titleRes = R.string.setup__hero3_title,
                subtitleRes = R.string.setup__hero3_subtitle,
            )
            else -> buildChecklistPage()
        }
    }

    override fun onResume() {
        super.onResume()
        sync()
    }

    override fun onDestroyView() {
        stepViews = emptyList()
        super.onDestroyView()
    }

    fun sync() {
        val ctx = context ?: return
        if (stepViews.isEmpty()) return
        val night = isNight()
        val accent = 0xFF007AFF.toInt()
        val green = 0xFF34C759.toInt()
        val accentBg = if (night) 0x330A84FF else 0x1A007AFF
        val greenBg = if (night) 0x3330D158 else 0x1A34C759

        stepViews.forEachIndexed { idx, row ->
            val done = row.step.isDone(ctx)
            row.badge.apply {
                text = if (done) "\u2713" else (idx + 1).toString()
                setTextColor(if (done) Color.WHITE else accent)
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(if (done) green else accentBg)
                }
            }
            row.action.apply {
                text = if (done) {
                    getString(R.string.setup__step_done)
                } else {
                    when (row.step) {
                        SetupPage.Storage -> getString(R.string.setup__action_grant)
                        SetupPage.Enable -> getString(R.string.setup__action_enable)
                        SetupPage.Select -> getString(R.string.setup__action_select)
                    }
                }
                setTextColor(if (done) green else accent)
                background = GradientDrawable().apply {
                    cornerRadius = dp(999).toFloat()
                    setColor(if (done) greenBg else accentBg)
                }
            }
        }
        (activity as? SetupActivity)?.refreshBottomAction()
    }

    private fun buildShowcasePage(
        hero: View,
        @StringRes titleRes: Int,
        @StringRes subtitleRes: Int,
    ): View {
        val ctx = requireContext()
        val root = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(20), dp(4), dp(20), dp(12))
        }

        root.addView(
            hero,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { bottomMargin = dp(26) },
        )

        root.addView(
            TextView(ctx).apply {
                text = getString(titleRes)
                textSize = 25f
                typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
                setTextColor(ContextCompat.getColor(ctx, R.color.modern_ink))
                gravity = Gravity.CENTER
                letterSpacing = 0.01f
            },
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { bottomMargin = dp(10) },
        )

        root.addView(
            TextView(ctx).apply {
                text = getString(subtitleRes)
                textSize = 14.5f
                setTextColor(ContextCompat.getColor(ctx, R.color.modern_ink2))
                gravity = Gravity.CENTER
                setLineSpacing(dp(4).toFloat(), 1f)
                setPadding(dp(6), 0, dp(6), 0)
            },
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ),
        )
        return root
    }

    // -------------------------------------------------------------------------
    // Native Hero 1: KenLM + Neural LM 方言整句解码与端侧神经精排
    // -------------------------------------------------------------------------
    private fun buildGramHero(ctx: Context): View {
        val night = isNight()
        val container = heroContainer(
            ctx,
            if (night) intArrayOf(0xFF1A2436.toInt(), 0xFF1B1933.toInt())
            else intArrayOf(0xFFF0F6FF.toInt(), 0xFFE6E4FF.toInt()),
        )

        container.addView(topPill(ctx, "KenLM + Neural LM · 整句解码与端侧精排", 0xFF1D4ED8.toInt()))

        container.addView(
            sentenceCard(ctx, "nga gam ken tin gi he", "我敢肯定其系", listOf("我敢肯定", "我敢")),
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                .apply { topMargin = dp(14) },
        )
        container.addView(
            sentenceCard(ctx, "ngai den ha r zu zon quk ka qe", "吾等下儿著转屋家矣", listOf("吾等下儿")),
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                .apply { topMargin = dp(10) },
        )

        val metrics = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
        val accentPurple = if (night) 0xFFA78BFA.toInt() else 0xFF6D28D9.toInt()
        val items = listOf(
            Triple("KenLM", "内置整句模型", 0xFF007AFF.toInt()),
            Triple("INT8 GRU", "端侧神经精排", accentPurple),
            Triple("离线自学习", "本地隐私保护", ContextCompat.getColor(ctx, R.color.modern_ink)),
        )
        items.forEachIndexed { idx, (value, label, valueColor) ->
            val tile = subCard(ctx, 14).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                setPadding(dp(6), dp(11), dp(6), dp(11))
            }
            tile.addView(
                TextView(ctx).apply {
                    text = value
                    textSize = 15.5f
                    typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
                    setTextColor(valueColor)
                    maxLines = 1
                },
            )
            tile.addView(
                TextView(ctx).apply {
                    text = label
                    textSize = 10.5f
                    setTextColor(ContextCompat.getColor(ctx, R.color.modern_ink2))
                    setPadding(0, dp(2), 0, 0)
                    maxLines = 1
                },
            )
            metrics.addView(
                tile,
                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    if (idx > 0) marginStart = dp(8)
                },
            )
        }
        container.addView(
            metrics,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                .apply { topMargin = dp(12) },
        )
        return container
    }

    private fun sentenceCard(ctx: Context, code: String, best: String, alts: List<String>): View {
        val card = subCard(ctx, 16).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(11), dp(14), dp(12))
        }
        card.addView(
            TextView(ctx).apply {
                text = code
                textSize = 12f
                typeface = Typeface.MONOSPACE
                setTextColor(if (isNight()) 0xFF60A5FA.toInt() else 0xFF2563EB.toInt())
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            },
        )
        val row = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(7), 0, 0)
        }
        row.addView(
            TextView(ctx).apply {
                text = best
                textSize = 14.5f
                typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
                setTextColor(Color.WHITE)
                setPadding(dp(12), dp(5), dp(12), dp(5))
                background = GradientDrawable().apply {
                    cornerRadius = dp(10).toFloat()
                    setColor(0xFF007AFF.toInt())
                }
                maxLines = 1
            },
        )
        alts.forEach { alt ->
            row.addView(
                TextView(ctx).apply {
                    text = alt
                    textSize = 13f
                    setTextColor(ContextCompat.getColor(ctx, R.color.modern_ink))
                    maxLines = 1
                },
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ).apply { marginStart = dp(10) },
            )
        }
        card.addView(row)
        return card
    }

    // -------------------------------------------------------------------------
    // Native Hero 2: 12 键 / 26 键 / 实体键盘
    // -------------------------------------------------------------------------
    private fun buildKeyboardHero(ctx: Context): View {
        val night = isNight()
        val ink = ContextCompat.getColor(ctx, R.color.modern_ink)
        val ink2 = ContextCompat.getColor(ctx, R.color.modern_ink2)
        val container = heroContainer(
            ctx,
            if (night) intArrayOf(0xFF1D2238.toInt(), 0xFF151A2C.toInt())
            else intArrayOf(0xFFEEF2FF.toInt(), 0xFFDCE7FB.toInt()),
        )

        container.addView(topPill(ctx, "12 键 · 26 键 · 物理键盘无缝切换", 0xFF3730A3.toInt()))

        // 实体键盘悬浮候选条
        val floatBar = subCard(ctx, 14).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), dp(9), dp(12), dp(9))
        }
        floatBar.addView(
            TextView(ctx).apply {
                text = "中"
                textSize = 12.5f
                typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
                setTextColor(Color.WHITE)
                gravity = Gravity.CENTER
                background = GradientDrawable().apply {
                    cornerRadius = dp(7).toFloat()
                    setColor(0xFF007AFF.toInt())
                }
            },
            LinearLayout.LayoutParams(dp(24), dp(24)).apply { marginEnd = dp(10) },
        )
        listOf(
            Triple("1. 我敢肯定其系", 0xFF007AFF.toInt(), true),
            Triple("2. 我敢肯定", ink, false),
            Triple("3. 我敢", ink2, false),
        ).forEachIndexed { idx, (label, color, bold) ->
            floatBar.addView(
                TextView(ctx).apply {
                    text = label
                    textSize = 12.5f
                    typeface = Typeface.create(Typeface.DEFAULT, if (bold) Typeface.BOLD else Typeface.NORMAL)
                    setTextColor(color)
                    maxLines = 1
                },
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ).apply { if (idx > 0) marginStart = dp(10) },
            )
        }
        container.addView(
            floatBar,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                .apply { topMargin = dp(12) },
        )

        // 12 键展开面板示意
        val panel = subCard(ctx, 16).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(dp(10), dp(10), dp(10), dp(10))
        }
        val leftCol = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        val sylBg = if (night) 0xFF2C2C2E.toInt() else 0xFFF1F5F9.toInt()
        listOf("推荐", "sin", "pin", "man").forEachIndexed { idx, s ->
            val active = idx == 0
            leftCol.addView(
                TextView(ctx).apply {
                    text = s
                    textSize = 11.5f
                    typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
                    gravity = Gravity.CENTER
                    setTextColor(if (active) Color.WHITE else ink2)
                    setPadding(dp(4), dp(5), dp(4), dp(5))
                    background = GradientDrawable().apply {
                        cornerRadius = dp(8).toFloat()
                        setColor(if (active) 0xFF007AFF.toInt() else sylBg)
                    }
                },
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                    .apply { if (idx > 0) topMargin = dp(5) },
            )
        }
        panel.addView(leftCol, LinearLayout.LayoutParams(dp(58), ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginEnd = dp(8) })

        val rightGrid = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        val gridRows = listOf(
            listOf("平板", "新兵", "心板"),
            listOf("平板电脑", "信版", "平"),
            listOf("新", "心", "信"),
        )
        val cellBg = if (night) 0xFF2C2C2E.toInt() else 0xFFF8FAFC.toInt()
        val cellStroke = if (night) 0xFF3A3A3C.toInt() else 0xFFE2E8F0.toInt()
        val firstBg = if (night) 0xFF1A2D45.toInt() else 0xFFEFF6FF.toInt()
        val firstStroke = if (night) 0xFF2B4C7E.toInt() else 0xFFBFDBFE.toInt()
        gridRows.forEachIndexed { r, cols ->
            val rowLayout = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
            cols.forEachIndexed { c, word ->
                val isFirst = r == 0 && c == 0
                rowLayout.addView(
                    TextView(ctx).apply {
                        text = word
                        textSize = 12.5f
                        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
                        gravity = Gravity.CENTER
                        maxLines = 1
                        setTextColor(if (isFirst) 0xFF007AFF.toInt() else ink)
                        setPadding(dp(4), dp(7), dp(4), dp(7))
                        background = GradientDrawable().apply {
                            cornerRadius = dp(8).toFloat()
                            setColor(if (isFirst) firstBg else cellBg)
                            setStroke(dp(1), if (isFirst) firstStroke else cellStroke)
                        }
                    },
                    LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                        if (c > 0) marginStart = dp(6)
                    },
                )
            }
            rightGrid.addView(
                rowLayout,
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                    .apply { if (r > 0) topMargin = dp(6) },
            )
        }
        panel.addView(rightGrid, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        container.addView(
            panel,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                .apply { topMargin = dp(10) },
        )

        val modes = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
        listOf("客语 12 / 26 键", "雾凇 9 / 26 键", "桌面悬浮窗").forEachIndexed { idx, m ->
            val chip = subCard(ctx, 11).apply {
                gravity = Gravity.CENTER
                setPadding(dp(4), dp(8), dp(4), dp(8))
            }
            chip.addView(
                TextView(ctx).apply {
                    text = m
                    textSize = 11f
                    typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
                    setTextColor(ink)
                    maxLines = 1
                },
            )
            modes.addView(
                chip,
                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    if (idx > 0) marginStart = dp(7)
                },
            )
        }
        container.addView(
            modes,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                .apply { topMargin = dp(10) },
        )
        return container
    }

    // -------------------------------------------------------------------------
    // Native Hero 3: 苹果风主题与自由定制
    // -------------------------------------------------------------------------
    private fun buildCustomizeHero(ctx: Context): View {
        val night = isNight()
        val ink = ContextCompat.getColor(ctx, R.color.modern_ink)
        val container = heroContainer(
            ctx,
            if (night) intArrayOf(0xFF182534.toInt(), 0xFF1A2033.toInt())
            else intArrayOf(0xFFF0F9FF.toInt(), 0xFFE0E7FF.toInt()),
        )

        container.addView(topPill(ctx, "Theme v5.1 · Schema v2 · 开源可定制", 0xFF0369A1.toInt()))

        val themeRow = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
        themeRow.addView(
            miniThemeCard(ctx, "经典浅色", 0xFFD1D3D9.toInt(), Color.WHITE, 0xFF1C1C1E.toInt(), 0xFF007AFF.toInt(), true),
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f),
        )
        themeRow.addView(
            miniThemeCard(ctx, "深邃暗黑", 0xFF1C1C1E.toInt(), 0xFF48484A.toInt(), 0xFFF2F2F7.toInt(), 0xFF0A84FF.toInt(), false),
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = dp(8) },
        )
        themeRow.addView(
            miniThemeCard(ctx, "柔和雾蓝", 0xFFDDE5F0.toInt(), 0xFFF8FAFC.toInt(), 0xFF1E293B.toInt(), 0xFF3B82F6.toInt(), false),
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = dp(8) },
        )
        container.addView(
            themeRow,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                .apply { topMargin = dp(14) },
        )

        val featureCard = subCard(ctx, 16).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(12), dp(14), dp(12))
        }
        val tagBg = if (night) 0xFF1A2D45.toInt() else 0xFFEFF6FF.toInt()
        val rows = listOf(
            Triple(0xFF007AFF.toInt(), "快捷内嵌面板 · 方案与配色秒切", "零跳转"),
            Triple(0xFF34C759.toInt(), "OpenCC 简繁转换 · 剪贴板短语", "全内置"),
            Triple(0xFF5856D6.toInt(), "Config Studio 可视化配置工坊", "免手写"),
        )
        rows.forEachIndexed { idx, (dotColor, title, tag) ->
            val r = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            r.addView(
                View(ctx).apply {
                    background = GradientDrawable().apply {
                        shape = GradientDrawable.OVAL
                        setColor(dotColor)
                    }
                },
                LinearLayout.LayoutParams(dp(8), dp(8)).apply { marginEnd = dp(9) },
            )
            r.addView(
                TextView(ctx).apply {
                    text = title
                    textSize = 12.5f
                    typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
                    setTextColor(ink)
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                },
                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(8) },
            )
            r.addView(
                TextView(ctx).apply {
                    text = tag
                    textSize = 10.5f
                    typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
                    setTextColor(0xFF007AFF.toInt())
                    setPadding(dp(8), dp(3), dp(8), dp(3))
                    background = GradientDrawable().apply {
                        cornerRadius = dp(999).toFloat()
                        setColor(tagBg)
                    }
                },
            )
            featureCard.addView(
                r,
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                    .apply { if (idx > 0) topMargin = dp(10) },
            )
        }
        container.addView(
            featureCard,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                .apply { topMargin = dp(12) },
        )
        return container
    }

    private fun miniThemeCard(
        ctx: Context,
        name: String,
        bgColor: Int,
        keyColor: Int,
        textColor: Int,
        accentColor: Int,
        selected: Boolean,
    ): View {
        val card = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(7), dp(8), dp(7), dp(8))
            background = GradientDrawable().apply {
                cornerRadius = dp(14).toFloat()
                setColor(bgColor)
                if (selected) setStroke(dp(2), accentColor)
                else setStroke(dp(1), if (isNight()) 0xFF38383A.toInt() else 0x22000000)
            }
        }
        val keyRows = listOf(
            listOf("Q", "W", "E"),
            listOf("A", "S", "D"),
            listOf("中", "空", "↵"),
        )
        keyRows.forEachIndexed { r, keys ->
            val row = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
            keys.forEachIndexed { c, label ->
                val isAcc = r == 2 && c == 2
                row.addView(
                    TextView(ctx).apply {
                        text = label
                        textSize = 9.5f
                        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
                        gravity = Gravity.CENTER
                        setTextColor(if (isAcc) Color.WHITE else textColor)
                        background = GradientDrawable().apply {
                            cornerRadius = dp(5).toFloat()
                            setColor(if (isAcc) accentColor else keyColor)
                        }
                    },
                    LinearLayout.LayoutParams(0, dp(22), 1f).apply {
                        if (c > 0) marginStart = dp(4)
                    },
                )
            }
            card.addView(
                row,
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                    .apply { if (r > 0) topMargin = dp(4) },
            )
        }
        card.addView(
            TextView(ctx).apply {
                text = name
                textSize = 11f
                typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
                gravity = Gravity.CENTER
                setTextColor(textColor)
                setPadding(0, dp(6), 0, 0)
            },
        )
        return card
    }

    private fun heroContainer(ctx: Context, gradientColors: IntArray): LinearLayout =
        LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(18), dp(16), dp(18))
            background = GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                gradientColors,
            ).apply {
                cornerRadius = dp(24).toFloat()
                setStroke(dp(1), if (isNight()) 0x22FFFFFF else 0x1A007AFF)
            }
        }

    private fun subCard(ctx: Context, radiusDp: Int): LinearLayout =
        LinearLayout(ctx).apply {
            background = GradientDrawable().apply {
                cornerRadius = dp(radiusDp).toFloat()
                setColor(ContextCompat.getColor(ctx, R.color.modern_surface))
                if (isNight()) setStroke(dp(1), 0xFF323236.toInt())
            }
            elevation = dp(1).toFloat()
        }

    private fun topPill(ctx: Context, text: String, lightTextColor: Int): TextView =
        TextView(ctx).apply {
            this.text = text
            textSize = 11.5f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            setTextColor(if (isNight()) 0xFF93C5FD.toInt() else lightTextColor)
            setPadding(dp(12), dp(5), dp(12), dp(5))
            background = GradientDrawable().apply {
                cornerRadius = dp(999).toFloat()
                setColor(if (isNight()) 0xCC1E293B.toInt() else 0xE6FFFFFF.toInt())
                setStroke(dp(1), if (isNight()) 0x3360A5FA else 0x26007AFF)
            }
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            )
        }

    // -------------------------------------------------------------------------
    // Page 4: 三步快速启用 + 隐私与数据采集说明
    // -------------------------------------------------------------------------
    private fun buildChecklistPage(): View {
        val ctx = requireContext()
        val night = isNight()
        val cardColor = ContextCompat.getColor(ctx, R.color.modern_surface)
        val ink = ContextCompat.getColor(ctx, R.color.modern_ink)
        val ink2 = ContextCompat.getColor(ctx, R.color.modern_ink2)

        val scroll = ScrollView(ctx).apply {
            isFillViewport = true
            overScrollMode = View.OVER_SCROLL_NEVER
        }
        val column = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(22), dp(8), dp(22), dp(16))
        }

        val icon = ImageView(ctx).apply {
            setImageResource(R.mipmap.ic_app_icon)
            contentDescription = getString(R.string.trime_app_name)
        }
        column.addView(
            icon,
            LinearLayout.LayoutParams(dp(64), dp(64)).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                bottomMargin = dp(16)
            },
        )

        column.addView(
            TextView(ctx).apply {
                text = getString(R.string.setup__checklist_title)
                textSize = 25f
                typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
                setTextColor(ink)
                gravity = Gravity.CENTER
            },
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { bottomMargin = dp(8) },
        )

        column.addView(
            TextView(ctx).apply {
                text = getString(R.string.setup__checklist_subtitle)
                textSize = 14.5f
                setTextColor(ink2)
                gravity = Gravity.CENTER
            },
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { bottomMargin = dp(22) },
        )

        val rows = ArrayList<StepRowViews>(3)
        val specs = listOf(
            Triple(SetupPage.Storage, R.string.setup__storage_title, R.string.setup__storage_desc),
            Triple(SetupPage.Enable, R.string.setup__enable_ime, R.string.setup__enable_desc),
            Triple(SetupPage.Select, R.string.setup__select_ime, R.string.setup__select_desc),
        )

        specs.forEach { (step, titleRes, descRes) ->
            val card = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(16), dp(14), dp(14), dp(14))
                isClickable = true
                isFocusable = true
                val shape = GradientDrawable().apply {
                    cornerRadius = dp(16).toFloat()
                    setColor(cardColor)
                }
                val rippleColor = if (night) 0x26FFFFFF else 0x12000000
                background = RippleDrawable(ColorStateList.valueOf(rippleColor), shape, null)
                setOnClickListener { handleStepClick(step) }
            }

            val badge = TextView(ctx).apply {
                gravity = Gravity.CENTER
                textSize = 14f
                typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            }
            card.addView(badge, LinearLayout.LayoutParams(dp(30), dp(30)).apply { marginEnd = dp(14) })

            val textCol = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
            textCol.addView(
                TextView(ctx).apply {
                    text = getString(titleRes)
                    textSize = 15.5f
                    typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
                    setTextColor(ink)
                },
            )
            textCol.addView(
                TextView(ctx).apply {
                    text = getString(descRes)
                    textSize = 12.5f
                    setTextColor(ink2)
                    setPadding(0, dp(2), 0, 0)
                },
            )
            card.addView(
                textCol,
                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginEnd = dp(10)
                },
            )

            val action = TextView(ctx).apply {
                gravity = Gravity.CENTER
                textSize = 13f
                typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
                setPadding(dp(12), dp(6), dp(12), dp(6))
            }
            card.addView(
                action,
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ),
            )

            column.addView(
                card,
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ).apply { bottomMargin = dp(10) },
            )
            rows.add(StepRowViews(step, badge, action))
        }

        // 隐私与数据采集说明卡片（符合国内《个保法》与 Google Play 显著披露要求）
        val privacyBg = if (night) 0xFF1C2430.toInt() else 0xFFEAF3FF.toInt()
        val privacyInk = if (night) 0xFFD0E4FF.toInt() else 0xFF1D4ED8.toInt()
        val privacyCard = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(15), dp(12), dp(15), dp(12))
            isClickable = true
            isFocusable = true
            val shape = GradientDrawable().apply {
                cornerRadius = dp(14).toFloat()
                setColor(privacyBg)
            }
            val rippleColor = if (night) 0x26FFFFFF else 0x14007AFF
            background = RippleDrawable(ColorStateList.valueOf(rippleColor), shape, null)
            setOnClickListener { (activity as? SetupActivity)?.showPrivacyPolicyDialog() }
        }
        privacyCard.addView(
            TextView(ctx).apply {
                text = getString(R.string.setup__privacy_title)
                textSize = 13.5f
                typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
                setTextColor(privacyInk)
            },
        )
        privacyCard.addView(
            TextView(ctx).apply {
                text = getString(R.string.setup__privacy_summary)
                textSize = 12f
                setTextColor(ink2)
                setLineSpacing(dp(2).toFloat(), 1f)
                setPadding(0, dp(4), 0, dp(6))
            },
        )
        privacyCard.addView(
            TextView(ctx).apply {
                text = getString(R.string.setup__privacy_link)
                textSize = 12.5f
                typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
                setTextColor(0xFF007AFF.toInt())
            },
        )
        column.addView(
            privacyCard,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(4) },
        )

        stepViews = rows
        scroll.addView(column)
        sync()
        return scroll
    }

    private fun handleStepClick(step: SetupPage) {
        val ctx = context ?: return
        when (step) {
            SetupPage.Storage -> (activity as? SetupActivity)?.requestStoragePermission()
            SetupPage.Enable -> InputMethodUtils.showImeEnablerActivity(ctx)
            SetupPage.Select -> InputMethodUtils.showImePicker(ctx)
        }
    }

    private fun isNight(): Boolean =
        (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES

    private fun dp(v: Number): Int =
        (v.toFloat() * resources.displayMetrics.density + 0.5f).toInt()

    companion object {
        private const val ARG_PAGE = "page_index"
        const val TOTAL_PAGES = 4

        fun newInstance(pageIndex: Int): SetupFragment = SetupFragment().apply {
            arguments = bundleOf(ARG_PAGE to pageIndex)
        }
    }
}
