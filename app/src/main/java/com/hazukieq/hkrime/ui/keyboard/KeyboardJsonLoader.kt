package com.hazukieq.hkrime.ui.keyboard

import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.hazukieq.hkrime.ui.theme.ThemeJsonLoader
import java.io.File

/**
 * 外置用户自定义键盘布局的强类型 JSON 加载器（彻底脱离 librime / YAML）。
 *
 * 读取 `<userDataDir>/keyboards/<name>.json`，支持显式 `rows: [ [ { ... } ] ]` 行式声明、
 * JSON 注释与尾随逗号；返回结构化告警便于定位拼写或规范问题。
 */
object KeyboardJsonLoader {

    data class LoadResult(
        val keyboards: LinkedHashMap<String, KeyboardSpec>,
        val warnings: List<String> = emptyList(),
    )

    @JvmStatic
    fun loadFromDirs(vararg dirs: String?): LoadResult {
        val result = linkedMapOf<String, KeyboardSpec>()
        val warnings = mutableListOf<String>()
        for (dirPath in dirs) {
            if (dirPath.isNullOrBlank()) continue
            val kbDir = File(dirPath, "keyboards")
            if (!kbDir.isDirectory) continue
            val files = kbDir.listFiles { f -> f.isFile && f.name.endsWith(".json", ignoreCase = true) }
                ?.sortedBy { it.name }
                .orEmpty()
            for (f in files) {
                runCatching {
                    val parsed = parseKeyboardJson(f.readText(Charsets.UTF_8), "keyboards/${f.name}")
                    if (parsed.spec != null) {
                        result[parsed.spec.id] = parsed.spec
                    }
                    warnings += parsed.warnings
                }.onFailure {
                    warnings += "keyboards/${f.name}: ${it.message}"
                }
            }
        }
        return LoadResult(result, warnings)
    }

    internal data class SingleParseResult(
        val spec: KeyboardSpec?,
        val warnings: List<String> = emptyList(),
    )

    @JvmStatic
    internal fun parseKeyboardJson(jsonText: String, sourceName: String = "custom.json"): SingleParseResult {
        val rootEl = ThemeJsonLoader.parseLenientElement(jsonText)
        if (!rootEl.isJsonObject) {
            return SingleParseResult(null, listOf("$sourceName: 根节点必须为 JSON 对象"))
        }
        val root = rootEl.asJsonObject
        val warnings = mutableListOf<String>()

        val id = root.optString("id")
        val type = root.optString("type")?.lowercase()
        if (id.isNullOrBlank()) {
            return SingleParseResult(null, listOf("$sourceName: 缺少必填字段 id"))
        }
        if (type.isNullOrBlank() && id != "english" && id != "number") {
            return SingleParseResult(null, listOf("$sourceName: 布局 '$id' 必须声明 keyboard type"))
        }
        val rowsEl = root.get("rows")
        if (rowsEl == null || !rowsEl.isJsonArray || rowsEl.asJsonArray.size() == 0) {
            return SingleParseResult(null, listOf("$sourceName: 布局 '$id' 缺少非空 rows 数组"))
        }

        val rows = ArrayList<KeyRowSpec>()
        for ((rowIdx, rowItem) in rowsEl.asJsonArray.withIndex()) {
            val rowKeysArray: JsonArray?
            var heightWeight = 1f
            when {
                rowItem.isJsonArray -> rowKeysArray = rowItem.asJsonArray
                rowItem.isJsonObject -> {
                    val ro = rowItem.asJsonObject
                    rowKeysArray = ro.get("keys")?.takeIf { it.isJsonArray }?.asJsonArray
                    heightWeight = ro.optFloat("heightWeight", 1f)
                }
                else -> rowKeysArray = null
            }
            if (rowKeysArray == null || rowKeysArray.size() == 0) {
                warnings += "$sourceName: rows[$rowIdx] 为空或格式无效，已跳过"
                continue
            }
            val parsedKeys = ArrayList<KeySpec>()
            for ((colIdx, keyEl) in rowKeysArray.withIndex()) {
                val ks = parseKeyElement(keyEl, "$sourceName#rows[$rowIdx][$colIdx]", warnings)
                if (ks != null) parsedKeys.add(ks)
            }
            if (parsedKeys.isNotEmpty()) {
                rows.add(KeyRowSpec(parsedKeys, heightWeight))
            }
        }

        if (rows.isEmpty()) {
            return SingleParseResult(null, warnings + "$sourceName: 布局 '$id' 没有有效按键行")
        }

        val spec = KeyboardSpec(
            id = id,
            name = root.optString("name") ?: id,
            type = type ?: id,
            asciiMode = root.optInt("asciiMode", 0),
            resetAsciiMode = root.optBoolean("resetAsciiMode", true),
            asciiKeyboard = root.optString("asciiKeyboard") ?: "english",
            fullShape = root.optInt("fullShape", 0),
            horizontalGap = root.optIntOrNull("horizontalGap"),
            verticalGap = root.optIntOrNull("verticalGap"),
            roundCorner = root.optFloatOrNull("roundCorner"),
            syllableSidebar = parseSyllableSidebar(root),
            rows = rows,
        )
        return SingleParseResult(spec, warnings)
    }

    private fun parseSyllableSidebar(root: JsonObject): SyllableSidebarSpec? {
        val el = root.get("syllableSidebar") ?: root.get("syllable_sidebar") ?: return null
        if (el.isJsonPrimitive && el.asJsonPrimitive.isBoolean) {
            return if (el.asBoolean) SyllableSidebarSpec(enabled = true) else null
        }
        if (el.isJsonObject) {
            val obj = el.asJsonObject
            val enabled = obj.optBoolean("enabled", true)
            if (!enabled) return null
            var startRow = obj.optInt("startRow", obj.optInt("start_row", 0))
            var endRow = obj.optInt("endRow", obj.optInt("end_row", 2))
            val rowsArr = obj.get("rows")?.takeIf { it.isJsonArray }?.asJsonArray
            if (rowsArr != null && rowsArr.size() >= 2) {
                runCatching {
                    startRow = rowsArr[0].asInt
                    endRow = rowsArr[1].asInt
                }
            }
            return SyllableSidebarSpec(
                enabled = true,
                startRow = startRow.coerceAtLeast(0),
                endRow = endRow.coerceAtLeast(startRow.coerceAtLeast(0)),
            )
        }
        return null
    }

    private fun parseKeyElement(
        el: JsonElement,
        path: String,
        warnings: MutableList<String>,
    ): KeySpec? {
        // 简写字符串：如 "q"、"space"、"BackSpace"
        if (el.isJsonPrimitive && el.asJsonPrimitive.isString) {
            val s = el.asString
            if (s.isEmpty()) return null
            return KeySpec(click = s)
        }
        if (!el.isJsonObject) {
            warnings += "$path: 按键项必须为字符串或对象"
            return null
        }
        val obj = el.asJsonObject
        val role = KeyRole.fromName(obj.optString("role")) ?: KeyRole.PRIMARY
        val weight = obj.optFloat("weight", 1f).coerceAtLeast(0.05f)
        if (role == KeyRole.SPACER) {
            return KeySpec(weight = weight, role = KeyRole.SPACER)
        }
        val atoms = parseAtoms(obj.get("atoms"))
        return KeySpec(
            label = obj.optString("label"),
            atoms = atoms,
            click = obj.optString("click"),
            longClick = obj.optString("long") ?: obj.optString("longClick"),
            composing = obj.optString("composing"),
            hint = obj.optString("hint"),
            weight = weight,
            role = role,
            textSize = obj.optIntOrNull("textSize"),
            sendBindings = obj.optBoolean("sendBindings", true),
        )
    }

    private fun parseAtoms(el: JsonElement?): List<String> {
        if (el == null || el.isJsonNull) return emptyList()
        if (el.isJsonArray) {
            return el.asJsonArray.mapNotNull { item ->
                item.takeIf { it.isJsonPrimitive }?.asString?.trim()?.takeIf { it.isNotEmpty() }
            }
        }
        if (el.isJsonPrimitive && el.asJsonPrimitive.isString) {
            return el.asString.split(',', ' ').map { it.trim() }.filter { it.isNotEmpty() }
        }
        return emptyList()
    }

    private fun JsonObject.optString(key: String): String? =
        get(key)?.takeIf { it.isJsonPrimitive }?.asString?.trim()?.takeIf { it.isNotEmpty() }

    private fun JsonObject.optInt(key: String, default: Int): Int =
        optIntOrNull(key) ?: default

    private fun JsonObject.optIntOrNull(key: String): Int? =
        get(key)?.takeIf { it.isJsonPrimitive }?.let { runCatching { it.asInt }.getOrNull() }

    private fun JsonObject.optFloat(key: String, default: Float): Float =
        optFloatOrNull(key) ?: default

    private fun JsonObject.optFloatOrNull(key: String): Float? =
        get(key)?.takeIf { it.isJsonPrimitive }?.let { runCatching { it.asFloat }.getOrNull() }

    private fun JsonObject.optBoolean(key: String, default: Boolean): Boolean =
        get(key)?.takeIf { it.isJsonPrimitive }?.let { runCatching { it.asBoolean }.getOrNull() } ?: default
}
