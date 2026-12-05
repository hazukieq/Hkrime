package com.hazukieq.hkrime.ui.theme

import android.content.Context
import android.graphics.Color
import android.os.Build
import androidx.core.content.ContextCompat
import androidx.core.graphics.ColorUtils

/**
 * 强类型键盘与候选窗度量规格（单位：dp / sp）。
 */
data class ThemeMetrics(
    val heightPortrait: Int = 258,
    val heightLandscape: Int = 200,
    val gapX: Int = 5,
    val gapY: Int = 8,
    val cornerRadius: Float = 8.5f,
    val keyTextSize: Int = 21,
    val longTextSize: Int = 16,
    val symbolTextSize: Int = 10,
    val candidateHeight: Int = 38,
    val candidateTextSize: Int = 19,
    val candidatePadding: Int = 11,
    val candidateSpacing: Float = 0.5f,
    val commentTextSize: Int = 11,
    val commentHeight: Int = 14,
    val commentOnTop: Boolean = true,
)

/**
 * 强类型语义色板：一套主题只需定义 9 个核心语义色，其余细粒度色值由 [ThemeTokens] 自动推导。
 */
data class ThemePalette(
    val canvas: Int,
    val bar: Int,
    val preedit: Int,
    val border: Int,
    val key: Int,
    val functional: Int,
    val accent: Int,
    val accentInk: Int,
    val ink: Int,
    val secondaryInk: Int,
)

/**
 * 命名配色方案定义（含浅深色配对）。
 */
data class ThemeScheme(
    val id: String,
    val name: String,
    val lightScheme: String,
    val darkScheme: String,
    val palette: ThemePalette,
)

/**
 * 编译后的不可变主题 Token 集合：
 * 供纯 Canvas [KeyboardView]、候选栏、悬浮窗与四个子面板共享，
 * 切换浅深色/配色时仅替换此对象并 invalidate，零重建键盘布局。
 */
data class ThemeTokens(
    val schemeId: String,
    val schemeName: String,
    val isDark: Boolean,
    val palette: ThemePalette,
    val metrics: ThemeMetrics,
    val keyPressed: Int,
    val functionalPressed: Int,
    val accentPressed: Int,
    val keyLipShadow: Int,
    val keyTopHighlight: Int,
    val openccAccent: Int,
) {
    /**
     * 导出兼容旧 [Config] 色键查询的扁平色表，使候选栏、悬浮窗、展开面板与四个子面板自动同步。
     */
    fun toLegacyColorMap(): Map<String, Int> = linkedMapOf(
        "keyboard_back_color" to palette.canvas,
        "root_background" to palette.canvas,
        "back_color" to palette.bar,
        "candidate_background" to palette.bar,
        "text_back_color" to palette.preedit,
        "hilited_back_color" to palette.preedit,
        "hilited_candidate_back_color" to palette.bar,
        "border_color" to palette.border,
        "key_border_color" to palette.border,
        "candidate_separator_color" to palette.border,
        "shadow_color" to Color.TRANSPARENT,
        "key_back_color" to palette.key,
        "long_text_back_color" to palette.key,
        "key_text_color" to palette.ink,
        "key_symbol_color" to palette.secondaryInk,
        "off_key_back_color" to palette.functional,
        "off_key_text_color" to palette.ink,
        "on_key_back_color" to palette.accent,
        "on_key_text_color" to palette.accentInk,
        "hilited_key_back_color" to palette.accent,
        "hilited_key_text_color" to palette.accentInk,
        "hilited_key_symbol_color" to palette.accentInk,
        "hilited_off_key_back_color" to functionalPressed,
        "hilited_off_key_text_color" to palette.ink,
        "hilited_on_key_back_color" to accentPressed,
        "hilited_on_key_text_color" to palette.accentInk,
        "preview_back_color" to palette.key,
        "preview_text_color" to palette.ink,
        "candidate_text_color" to palette.ink,
        "hilited_candidate_text_color" to palette.accent,
        "comment_text_color" to palette.secondaryInk,
        "hilited_comment_text_color" to palette.secondaryInk,
        "text_color" to palette.secondaryInk,
        "label_color" to palette.secondaryInk,
        "hilited_text_color" to palette.accent,
        "hilited_label_color" to palette.accent,
    )

    companion object {
        private fun blendArgb(c1: Int, c2: Int, ratio: Float): Int {
            val inv = 1f - ratio
            val a = ((c1 ushr 24) * inv + (c2 ushr 24) * ratio).toInt().coerceIn(0, 255)
            val r = (((c1 shr 16) and 0xFF) * inv + ((c2 shr 16) and 0xFF) * ratio).toInt().coerceIn(0, 255)
            val g = (((c1 shr 8) and 0xFF) * inv + ((c2 shr 8) and 0xFF) * ratio).toInt().coerceIn(0, 255)
            val b = ((c1 and 0xFF) * inv + (c2 and 0xFF) * ratio).toInt().coerceIn(0, 255)
            return (a shl 24) or (r shl 16) or (g shl 8) or b
        }

        @JvmStatic
        fun compile(scheme: ThemeScheme, metrics: ThemeMetrics = ThemeMetrics()): ThemeTokens {
            val p = scheme.palette
            val dark = luminance(p.canvas) < 0.4
            val keyPressed = if (dark) {
                blendArgb(p.key, 0xFFFFFFFF.toInt(), 0.16f)
            } else {
                blendArgb(p.key, 0xFF000000.toInt(), 0.08f)
            }
            val funcPressed = if (dark) {
                p.key
            } else {
                0xFFFFFFFF.toInt()
            }
            val accentPressed = blendArgb(p.accent, 0xFF000000.toInt(), 0.16f)
            val lipShadow = if (dark) {
                (115 shl 24)
            } else {
                (46 shl 24)
            }
            val topHighlight = 0
            val opencc = if (dark) 0xFFFBBF24.toInt() else 0xFFD97706.toInt()
            return ThemeTokens(
                schemeId = scheme.id,
                schemeName = scheme.name,
                isDark = dark,
                palette = p,
                metrics = metrics,
                keyPressed = keyPressed,
                functionalPressed = funcPressed,
                accentPressed = accentPressed,
                keyLipShadow = lipShadow,
                keyTopHighlight = topHighlight,
                openccAccent = opencc,
            )
        }

        /** Classic Apple 浅色（默认）。 */
        @JvmField
        val APPLE_LIGHT = ThemeScheme(
            id = "default",
            name = "苹果浅色",
            lightScheme = "default",
            darkScheme = "dark",
            palette = ThemePalette(
                canvas = 0xFFD2D5DC.toInt(),
                bar = 0xFFF2F3F7.toInt(),
                preedit = 0xFFFFFFFF.toInt(),
                border = 0xFFD8DCE3.toInt(),
                key = 0xFFFFFFFF.toInt(),
                functional = 0xFFB6BCC8.toInt(),
                accent = 0xFF007AFF.toInt(),
                accentInk = 0xFFFFFFFF.toInt(),
                ink = 0xFF141519.toInt(),
                secondaryInk = 0xFF727680.toInt(),
            ),
        )

        /** Classic Apple 深色。 */
        @JvmField
        val APPLE_DARK = ThemeScheme(
            id = "dark",
            name = "苹果深色",
            lightScheme = "default",
            darkScheme = "dark",
            palette = ThemePalette(
                canvas = 0xFF1A1A1E.toInt(),
                bar = 0xFF232328.toInt(),
                preedit = 0xFF2C2C32.toInt(),
                border = 0xFF34343B.toInt(),
                key = 0xFF4C4C52.toInt(),
                functional = 0xFF313137.toInt(),
                accent = 0xFF0A84FF.toInt(),
                accentInk = 0xFFFFFFFF.toInt(),
                ink = 0xFFF5F5F7.toInt(),
                secondaryInk = 0xFF9898A0.toInt(),
            ),
        )

        /** 暖纸护眼（未显式配对深色，深色模式自动派生暖炭深色）。 */
        @JvmField
        val WARM_PAPER = ThemeScheme(
            id = "classic",
            name = "暖纸护眼",
            lightScheme = "classic",
            darkScheme = "",
            palette = ThemePalette(
                canvas = 0xFFEAE6DC.toInt(),
                bar = 0xFFF3EFE6.toInt(),
                preedit = 0xFFFAF7F0.toInt(),
                border = 0xFFD5CFC2.toInt(),
                key = 0xFFFAF7F0.toInt(),
                functional = 0xFFD6CFC0.toInt(),
                accent = 0xFF2E7D64.toInt(),
                accentInk = 0xFFFFFFFF.toInt(),
                ink = 0xFF2C2924.toInt(),
                secondaryInk = 0xFF7A7468.toInt(),
            ),
        )

        /** 樱花浅粉（深色模式自动派生柔粉暗夜配色）。 */
        @JvmField
        val SAKURA = ThemeScheme(
            id = "sakura",
            name = "樱花浅粉",
            lightScheme = "sakura",
            darkScheme = "",
            palette = ThemePalette(
                canvas = 0xFFFCEEF2.toInt(),
                bar = 0xFFFDF5F7.toInt(),
                preedit = 0xFFFFFFFF.toInt(),
                border = 0xFFF0CFD9.toInt(),
                key = 0xFFFFFFFF.toInt(),
                functional = 0xFFF5D9E2.toInt(),
                accent = 0xFFD85C84.toInt(),
                accentInk = 0xFFFFFFFF.toInt(),
                ink = 0xFF3A242B.toInt(),
                secondaryInk = 0xFF9E7482.toInt(),
            ),
        )

        /** 抹茶青绿（深色模式自动派生深林抹茶配色）。 */
        @JvmField
        val MATCHA = ThemeScheme(
            id = "matcha",
            name = "抹茶青绿",
            lightScheme = "matcha",
            darkScheme = "",
            palette = ThemePalette(
                canvas = 0xFFE8F0E8.toInt(),
                bar = 0xFFF2F7F2.toInt(),
                preedit = 0xFFFFFFFF.toInt(),
                border = 0xFFCADBC9.toInt(),
                key = 0xFFFFFFFF.toInt(),
                functional = 0xFFD6E5D6.toInt(),
                accent = 0xFF3D8B55.toInt(),
                accentInk = 0xFFFFFFFF.toInt(),
                ink = 0xFF1F3322.toInt(),
                secondaryInk = 0xFF5F7A63.toInt(),
            ),
        )

        /** 谷歌经典白蓝（Gboard 风格：极简冷白底 + 纯白主键 + Google Blue 浅蓝功能键与钴蓝回车）。 */
        @JvmField
        val CLASSIC_BLUE = ThemeScheme(
            id = "classic_blue",
            name = "经典白蓝",
            lightScheme = "classic_blue",
            darkScheme = "",
            palette = ThemePalette(
                canvas = 0xFFEFF3F8.toInt(),
                bar = 0xFFF7F9FC.toInt(),
                preedit = 0xFFFFFFFF.toInt(),
                border = 0xFFDCE3EE.toInt(),
                key = 0xFFFFFFFF.toInt(),
                functional = 0xFFD3E3FD.toInt(),
                accent = 0xFF1A73E8.toInt(),
                accentInk = 0xFFFFFFFF.toInt(),
                ink = 0xFF1F1F1F.toInt(),
                secondaryInk = 0xFF5F6368.toInt(),
            ),
        )

        /** GitHub Primer 风格（#F6F8FA 浅灰底 + #FFFFFF 键帽 + #EAEEF2 功能键 + GitHub 标志绿回车 #1F883D）。 */
        @JvmField
        val GITHUB = ThemeScheme(
            id = "github",
            name = "GitHub",
            lightScheme = "github",
            darkScheme = "",
            palette = ThemePalette(
                canvas = 0xFFF6F8FA.toInt(),
                bar = 0xFFFFFFFF.toInt(),
                preedit = 0xFFFFFFFF.toInt(),
                border = 0xFFD0D7DE.toInt(),
                key = 0xFFFFFFFF.toInt(),
                functional = 0xFFEAEEF2.toInt(),
                accent = 0xFF1F883D.toInt(),
                accentInk = 0xFFFFFFFF.toInt(),
                ink = 0xFF1F2328.toInt(),
                secondaryInk = 0xFF656D76.toInt(),
            ),
        )

        /** MD3 主题色默认静态兜底（Android 12+ 运行时会自动替换为系统壁纸动态 Monet 莫奈取色）。 */
        @JvmField
        val MD3_FALLBACK = ThemeScheme(
            id = "md3",
            name = "MD3 主题色",
            lightScheme = "md3",
            darkScheme = "",
            palette = ThemePalette(
                canvas = 0xFFECEFF6.toInt(),
                bar = 0xFFF4F6FB.toInt(),
                preedit = 0xFFFFFFFF.toInt(),
                border = 0xFFD5DCE8.toInt(),
                key = 0xFFFFFFFF.toInt(),
                functional = 0xFFDCE3F0.toInt(),
                accent = 0xFF3B608F.toInt(),
                accentInk = 0xFFFFFFFF.toInt(),
                ink = 0xFF1A1C20.toInt(),
                secondaryInk = 0xFF5A6170.toInt(),
            ),
        )

        /**
         * 在 Android 12+ (API 31+) 上实时读取系统 Material You (MD3) 动态主题色；
         * 低版本系统优雅回退至 [MD3_FALLBACK]（深色模式自动派生）。
         */
        @JvmStatic
        fun resolveMd3Scheme(context: Context?, darkMode: Boolean): ThemeScheme {
            if (context == null || Build.VERSION.SDK_INT < Build.VERSION_CODES.S) {
                return if (darkMode) deriveDarkScheme(MD3_FALLBACK) else MD3_FALLBACK
            }
            return runCatching {
                val c = { resId: Int -> ContextCompat.getColor(context, resId) }
                val palette = if (darkMode) {
                    val accent = c(android.R.color.system_accent1_200)
                    ThemePalette(
                        canvas = c(android.R.color.system_neutral1_900),
                        bar = c(android.R.color.system_neutral2_900),
                        preedit = c(android.R.color.system_neutral1_800),
                        border = c(android.R.color.system_neutral2_700),
                        key = c(android.R.color.system_neutral1_700),
                        functional = c(android.R.color.system_neutral2_800),
                        accent = accent,
                        accentInk = c(android.R.color.system_accent1_800),
                        ink = c(android.R.color.system_neutral1_50),
                        secondaryInk = c(android.R.color.system_neutral2_300),
                    )
                } else {
                    ThemePalette(
                        canvas = c(android.R.color.system_neutral2_100),
                        bar = c(android.R.color.system_neutral1_50),
                        preedit = Color.WHITE,
                        border = c(android.R.color.system_neutral2_200),
                        key = Color.WHITE,
                        functional = c(android.R.color.system_accent2_100),
                        accent = c(android.R.color.system_accent1_600),
                        accentInk = Color.WHITE,
                        ink = c(android.R.color.system_neutral1_900),
                        secondaryInk = c(android.R.color.system_neutral2_600),
                    )
                }
                ThemeScheme(
                    id = "md3",
                    name = "MD3 主题色",
                    lightScheme = "md3",
                    darkScheme = "",
                    palette = palette,
                )
            }.getOrElse {
                if (darkMode) deriveDarkScheme(MD3_FALLBACK) else MD3_FALLBACK
            }
        }

        /** 纯 Kotlin 相对亮度计算（不依赖 android.graphics.Color，JVM 单测可直接运行）。 */
        @JvmStatic
        fun luminance(argb: Int): Double {
            fun linear(ch: Int): Double {
                val s = ch / 255.0
                return if (s <= 0.03928) s / 12.92 else Math.pow((s + 0.055) / 1.055, 2.4)
            }
            val r = (argb ushr 16) and 0xFF
            val g = (argb ushr 8) and 0xFF
            val b = argb and 0xFF
            return 0.2126 * linear(r) + 0.7152 * linear(g) + 0.0722 * linear(b)
        }

        private fun rgbToHsl(argb: Int): FloatArray {
            val r = ((argb ushr 16) and 0xFF) / 255f
            val g = ((argb ushr 8) and 0xFF) / 255f
            val b = (argb and 0xFF) / 255f
            val max = maxOf(r, g, b)
            val min = minOf(r, g, b)
            val d = max - min
            val l = (max + min) / 2f
            var h = 0f
            val s = if (d == 0f) {
                0f
            } else {
                h = when (max) {
                    r -> ((g - b) / d + (if (g < b) 6f else 0f)) * 60f
                    g -> ((b - r) / d + 2f) * 60f
                    else -> ((r - g) / d + 4f) * 60f
                }
                d / (1f - kotlin.math.abs(2f * l - 1f))
            }
            return floatArrayOf(h, s.coerceIn(0f, 1f), l.coerceIn(0f, 1f))
        }

        private fun hslToRgb(h: Float, s: Float, l: Float): Int {
            val c = (1f - kotlin.math.abs(2f * l - 1f)) * s
            val x = c * (1f - kotlin.math.abs(((h / 60f) % 2f) - 1f))
            val m = l - c / 2f
            val (r1, g1, b1) = when {
                h < 60f -> Triple(c, x, 0f)
                h < 120f -> Triple(x, c, 0f)
                h < 180f -> Triple(0f, c, x)
                h < 240f -> Triple(0f, x, c)
                h < 300f -> Triple(x, 0f, c)
                else -> Triple(c, 0f, x)
            }
            val r = ((r1 + m) * 255f + 0.5f).toInt().coerceIn(0, 255)
            val g = ((g1 + m) * 255f + 0.5f).toInt().coerceIn(0, 255)
            val b = ((b1 + m) * 255f + 0.5f).toInt().coerceIn(0, 255)
            return (0xFF shl 24) or (r shl 16) or (g shl 8) or b
        }

        /**
         * 当主题未显式配置适配深色配色时，根据浅色主题的主色调（Accent + Canvas）
         * 在 HSL 空间自动生成高对比度、带微弱主题色温的 Apple 质感深色色板。
         */
        @JvmStatic
        fun deriveDarkPalette(light: ThemePalette): ThemePalette {
            if (luminance(light.canvas) < 0.4) {
                return light
            }
            val accentHsl = rgbToHsl(light.accent)
            val hue = accentHsl[0]
            val sat = accentHsl[1]
            val tintSat = (sat * 0.24f).coerceIn(0.04f, 0.16f)

            val darkCanvas = hslToRgb(hue, tintSat, 0.11f)
            val darkBar = hslToRgb(hue, tintSat, 0.14f)
            val darkPreedit = hslToRgb(hue, (tintSat * 1.1f).coerceAtMost(0.18f), 0.17f)
            val darkBorder = hslToRgb(hue, tintSat, 0.25f)
            val darkKey = hslToRgb(hue, tintSat, 0.31f)
            val darkFunc = hslToRgb(hue, (tintSat * 1.15f).coerceAtMost(0.19f), 0.21f)

            val darkAccentL = accentHsl[2].coerceIn(0.60f, 0.72f)
            val darkAccentS = (sat * 0.92f).coerceIn(0.35f, 0.85f)
            val darkAccent = hslToRgb(hue, darkAccentS, darkAccentL)
            val darkAccentInk = if (luminance(darkAccent) > 0.55) {
                0xFF141416.toInt()
            } else {
                0xFFFFFFFF.toInt()
            }

            return ThemePalette(
                canvas = darkCanvas,
                bar = darkBar,
                preedit = darkPreedit,
                border = darkBorder,
                key = darkKey,
                functional = darkFunc,
                accent = darkAccent,
                accentInk = darkAccentInk,
                ink = 0xFFF5F5F7.toInt(),
                secondaryInk = 0xFF98989D.toInt(),
            )
        }

        @JvmStatic
        fun deriveDarkScheme(light: ThemeScheme): ThemeScheme =
            light.copy(palette = deriveDarkPalette(light.palette))

        @JvmStatic
        fun builtinSchemes(): LinkedHashMap<String, ThemeScheme> = linkedMapOf(
            APPLE_LIGHT.id to APPLE_LIGHT,
            APPLE_DARK.id to APPLE_DARK,
            WARM_PAPER.id to WARM_PAPER,
            SAKURA.id to SAKURA,
            MATCHA.id to MATCHA,
            CLASSIC_BLUE.id to CLASSIC_BLUE,
            GITHUB.id to GITHUB,
            MD3_FALLBACK.id to MD3_FALLBACK,
        )
    }
}
