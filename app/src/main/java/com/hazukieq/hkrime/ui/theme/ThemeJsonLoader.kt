package com.hazukieq.hkrime.ui.theme

import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.google.gson.stream.JsonReader
import java.io.File
import java.io.StringReader

/**
 * 纯本地强类型 JSON 主题加载器（彻底脱离 librime C++ / YAML）。
 *
 * 支持从用户目录读取可选自定义主题：
 * - `<userDataDir>/theme.json`（覆盖全局 metrics / defaultScheme / 自定义 schemes）
 * - `<userDataDir>/themes/<name>.json`（按文件追加或覆盖配色方案）
 *
 * 支持 JSON 注释与尾随逗号，任何字段错误会记录结构化告警而不崩溃。
 */
object ThemeJsonLoader {

    data class LoadedThemeBundle(
        val defaultScheme: String,
        val metrics: ThemeMetrics,
        val schemes: LinkedHashMap<String, ThemeScheme>,
        val warnings: List<String> = emptyList(),
    ) {
        fun resolveScheme(
            schemeId: String?,
            darkMode: Boolean,
            context: android.content.Context? = null,
            followLightPairing: Boolean = true,
        ): ThemeScheme {
            val requested = schemeId?.takeIf { it.isNotBlank() } ?: defaultScheme
            if (requested == "md3") {
                return ThemeTokens.resolveMd3Scheme(context, darkMode)
            }
            val base = schemes[requested] ?: schemes[defaultScheme] ?: ThemeTokens.APPLE_LIGHT
            if (darkMode) {
                val explicitDark = base.darkScheme.takeIf { it.isNotBlank() && it != base.id }
                    ?.let { schemes[it] }
                if (explicitDark != null) return explicitDark
                // 未显式适配深色配色时，自动从当前浅色主题派生深色色板
                return ThemeTokens.deriveDarkScheme(base)
            }
            if (followLightPairing) {
                val explicitLight = base.lightScheme.takeIf { it.isNotBlank() && it != base.id }
                    ?.let { schemes[it] }
                if (explicitLight != null) return explicitLight
            }
            return base
        }

        fun compileTokens(
            schemeId: String?,
            darkMode: Boolean,
            context: android.content.Context? = null,
        ): ThemeTokens = ThemeTokens.compile(resolveScheme(schemeId, darkMode, context), metrics)
    }

    @JvmStatic
    fun loadFromDirs(vararg dirs: String?): LoadedThemeBundle {
        val schemes = ThemeTokens.builtinSchemes()
        var metrics = ThemeMetrics()
        var defaultScheme = ThemeTokens.APPLE_LIGHT.id
        val warnings = mutableListOf<String>()

        for (dirPath in dirs) {
            if (dirPath.isNullOrBlank()) continue
            val root = File(dirPath)
            if (!root.isDirectory) continue

            val mainFile = File(root, "theme.json")
            if (mainFile.isFile) {
                runCatching {
                    val parsed = parseThemeJson(mainFile.readText(Charsets.UTF_8), mainFile.name)
                    parsed.metrics?.let { metrics = it }
                    parsed.defaultScheme?.let { defaultScheme = it }
                    for ((id, scheme) in parsed.schemes) {
                        schemes[id] = scheme
                    }
                    warnings += parsed.warnings
                }.onFailure {
                    warnings += "${mainFile.name}: ${it.message}"
                }
            }

            val themesDir = File(root, "themes")
            if (themesDir.isDirectory) {
                val files = themesDir.listFiles { f -> f.isFile && f.name.endsWith(".json", ignoreCase = true) }
                    ?.sortedBy { it.name }
                    .orEmpty()
                for (f in files) {
                    runCatching {
                        val parsed = parseThemeJson(f.readText(Charsets.UTF_8), "themes/${f.name}")
                        for ((id, scheme) in parsed.schemes) {
                            schemes[id] = scheme
                        }
                        warnings += parsed.warnings
                    }.onFailure {
                        warnings += "themes/${f.name}: ${it.message}"
                    }
                }
            }
        }

        return LoadedThemeBundle(
            defaultScheme = if (schemes.containsKey(defaultScheme)) defaultScheme else ThemeTokens.APPLE_LIGHT.id,
            metrics = metrics,
            schemes = schemes,
            warnings = warnings,
        )
    }

    internal data class PartialTheme(
        val defaultScheme: String? = null,
        val metrics: ThemeMetrics? = null,
        val schemes: LinkedHashMap<String, ThemeScheme> = linkedMapOf(),
        val warnings: List<String> = emptyList(),
    )

    @JvmStatic
    internal fun parseLenientElement(jsonText: String): JsonElement {
        val cleaned = stripTrailingCommas(jsonText)
        val reader = JsonReader(StringReader(cleaned)).apply { isLenient = true }
        return JsonParser.parseReader(reader)
    }

    /** 去除字符串字面量之外、紧邻 `}` 或 `]` 的尾随逗号，容错用户手写 JSON。 */
    private fun stripTrailingCommas(src: String): String {
        val sb = StringBuilder(src.length)
        var inString = false
        var escaped = false
        var i = 0
        while (i < src.length) {
            val c = src[i]
            if (inString) {
                sb.append(c)
                if (escaped) {
                    escaped = false
                } else if (c == '\\') {
                    escaped = true
                } else if (c == '"') {
                    inString = false
                }
                i++
                continue
            }
            if (c == '"') {
                inString = true
                sb.append(c)
                i++
                continue
            }
            if (c == ',') {
                var j = i + 1
                while (j < src.length && src[j].isWhitespace()) j++
                if (j < src.length && (src[j] == '}' || src[j] == ']')) {
                    i++
                    continue
                }
            }
            sb.append(c)
            i++
        }
        return sb.toString()
    }

    @JvmStatic
    internal fun parseThemeJson(jsonText: String, sourceName: String = "theme.json"): PartialTheme {
        val rootEl = parseLenientElement(jsonText)
        if (!rootEl.isJsonObject) {
            return PartialTheme(warnings = listOf("$sourceName: 根节点必须为 JSON 对象"))
        }
        val root = rootEl.asJsonObject
        val warnings = mutableListOf<String>()

        val defaultScheme = root.optString("defaultScheme") ?: root.optString("color_scheme")
        val metrics = root.optObject("metrics")?.let { parseMetrics(it) }
        val schemes = linkedMapOf<String, ThemeScheme>()

        // 支持多方案对象 `schemes: { "my_light": { ... } }`
        root.optObject("schemes")?.let { schemesObj ->
            for ((id, el) in schemesObj.entrySet()) {
                if (!el.isJsonObject) {
                    warnings += "$sourceName: schemes.$id 必须为对象"
                    continue
                }
                parseScheme(id, el.asJsonObject, "$sourceName#schemes.$id", warnings)?.let {
                    schemes[id] = it
                }
            }
        }

        // 也支持单文件单方案格式（根节点直接写 id + palette）
        val singleId = root.optString("id")
        if (singleId != null && (root.has("palette") || root.has("canvas"))) {
            parseScheme(singleId, root, sourceName, warnings)?.let {
                schemes[singleId] = it
            }
        }

        return PartialTheme(
            defaultScheme = defaultScheme,
            metrics = metrics,
            schemes = schemes,
            warnings = warnings,
        )
    }

    private fun parseMetrics(obj: JsonObject): ThemeMetrics {
        val d = ThemeMetrics()
        return ThemeMetrics(
            heightPortrait = obj.optInt("heightPortrait", obj.optInt("height", d.heightPortrait)),
            heightLandscape = obj.optInt("heightLandscape", obj.optInt("heightLand", d.heightLandscape)),
            gapX = obj.optInt("gapX", d.gapX),
            gapY = obj.optInt("gapY", d.gapY),
            cornerRadius = obj.optFloat("cornerRadius", d.cornerRadius),
            keyTextSize = obj.optInt("keyTextSize", d.keyTextSize),
            longTextSize = obj.optInt("longTextSize", d.longTextSize),
            symbolTextSize = obj.optInt("symbolTextSize", d.symbolTextSize),
            candidateHeight = obj.optInt("candidateHeight", d.candidateHeight),
            candidateTextSize = obj.optInt("candidateTextSize", d.candidateTextSize),
            candidatePadding = obj.optInt("candidatePadding", d.candidatePadding),
            candidateSpacing = obj.optFloat("candidateSpacing", d.candidateSpacing),
            commentTextSize = obj.optInt("commentTextSize", d.commentTextSize),
            commentHeight = obj.optInt("commentHeight", d.commentHeight),
            commentOnTop = obj.optBoolean("commentOnTop", d.commentOnTop),
        )
    }

    private fun parseScheme(
        id: String,
        obj: JsonObject,
        path: String,
        warnings: MutableList<String>,
    ): ThemeScheme? {
        val base = ThemeTokens.builtinSchemes()[id] ?: ThemeTokens.APPLE_LIGHT
        val pObj = obj.optObject("palette") ?: obj
        val name = obj.optString("name") ?: base.name
        val lightScheme = obj.optString("lightScheme") ?: id
        val darkScheme = obj.optString("darkScheme") ?: ""

        val canvas = parseColorField(pObj, "canvas", base.palette.canvas, path, warnings)
        val bar = parseColorField(pObj, "bar", base.palette.bar, path, warnings)
        val preedit = parseColorField(pObj, "preedit", bar, path, warnings)
        val border = parseColorField(pObj, "border", base.palette.border, path, warnings)
        val key = parseColorField(pObj, "key", base.palette.key, path, warnings)
        val functional = parseColorField(pObj, "functional", base.palette.functional, path, warnings)
        val accent = parseColorField(pObj, "accent", base.palette.accent, path, warnings)
        val accentInk = parseColorField(pObj, "accentInk", base.palette.accentInk, path, warnings)
        val ink = parseColorField(pObj, "ink", base.palette.ink, path, warnings)
        val secondaryInk = parseColorField(pObj, "secondaryInk", base.palette.secondaryInk, path, warnings)

        return ThemeScheme(
            id = id,
            name = name,
            lightScheme = lightScheme,
            darkScheme = darkScheme,
            palette = ThemePalette(
                canvas = canvas,
                bar = bar,
                preedit = preedit,
                border = border,
                key = key,
                functional = functional,
                accent = accent,
                accentInk = accentInk,
                ink = ink,
                secondaryInk = secondaryInk,
            ),
        )
    }

    private fun parseColorField(
        obj: JsonObject,
        field: String,
        fallback: Int,
        path: String,
        warnings: MutableList<String>,
    ): Int {
        val raw = obj.optString(field) ?: return fallback
        return parseHexColor(raw) ?: run {
            warnings += "$path.$field: 无效颜色值 '$raw'"
            fallback
        }
    }

    /** 纯 JVM 可测的十六进制颜色解析（支持 `#RRGGBB`、`#AARRGGBB`、`0xAARRGGBB`）。 */
    @JvmStatic
    fun parseHexColor(raw: String): Int? {
        val s = raw.trim()
        val hex = when {
            s.startsWith("#") -> s.substring(1)
            s.startsWith("0x", ignoreCase = true) -> s.substring(2)
            else -> return null
        }
        return when (hex.length) {
            6 -> hex.toLongOrNull(16)?.let { (0xFF000000L or it).toInt() }
            8 -> hex.toLongOrNull(16)?.toInt()
            else -> null
        }
    }

    private fun JsonObject.optString(key: String): String? =
        get(key)?.takeIf { it.isJsonPrimitive }?.asString?.trim()?.takeIf { it.isNotEmpty() }

    private fun JsonObject.optObject(key: String): JsonObject? =
        get(key)?.takeIf { it.isJsonObject }?.asJsonObject

    private fun JsonObject.optInt(key: String, default: Int): Int =
        get(key)?.takeIf { it.isJsonPrimitive }?.let { runCatching { it.asInt }.getOrNull() } ?: default

    private fun JsonObject.optFloat(key: String, default: Float): Float =
        get(key)?.takeIf { it.isJsonPrimitive }?.let { runCatching { it.asFloat }.getOrNull() } ?: default

    private fun JsonObject.optBoolean(key: String, default: Boolean): Boolean =
        get(key)?.takeIf { it.isJsonPrimitive }?.let { runCatching { it.asBoolean }.getOrNull() } ?: default
}
