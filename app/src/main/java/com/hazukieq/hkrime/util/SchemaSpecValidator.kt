package com.hazukieq.hkrime.util

import com.hazukieq.hkrime.core.Hkrime
import java.io.File
import timber.log.Timber

/**
 * hkrime v2 方案规范校验器（严格拒绝旧版 Hkrime 方案，不向旧规范妥协）。
 *
 * v2 规范要求：
 * 1. 必须显式声明 `keyboard/type`（`12key` / `9key` / `qwerty`）。
 * 2. 必须声明 `lexicon/dictionary`。
 * 3. 必须声明以下两种范式之一：
 *    - 音码范式：`phonology:`（由 ONCT 结构化音位槽解码器原生解码）
 *    - 码表范式：`table:`（如 `ipa_yunlong` 国际音标）
 * 4. 源码 YAML 严禁包含已废除的桌面端旧块：`speller:`、`engine:`、`switches:`、`translator:`、`reverse_lookup:`。
 */
object SchemaSpecValidator {

    private val MULTI_KEY_TYPES = setOf("12key", "9key")
    private val FORBIDDEN_LEGACY_SECTIONS = setOf(
        "speller",
        "engine",
        "switches",
        "translator",
        "reverse_lookup",
    )

    data class ValidationResult(
        val schemaId: String,
        val valid: Boolean,
        val keyboardType: String?,
        val reasons: List<String>,
    ) {
        fun formatMessage(): String =
            if (valid) "" else "拒绝加载旧版/不合规方案 $schemaId：${reasons.joinToString("；")}"
    }

    internal data class ParsedSchemaSpec(
        val keyboardType: String? = null,
        val hasPhonology: Boolean = false,
        val hasTable: Boolean = false,
        val hasDoublePinyin: Boolean = false,
        val phonologyMultiKey: String? = null,
        val lexiconDictionary: String? = null,
        val forbiddenSections: Set<String> = emptySet(),
    )

    /**
     * 校验已由 librime 加载并经 SchemaCompiler 编译的运行时方案配置。
     */
    @JvmStatic
    fun validateLoadedSchema(schemaId: String): ValidationResult {
        if (schemaId.isBlank() || schemaId == ".default") {
            return ValidationResult(schemaId, valid = false, keyboardType = null, reasons = listOf("方案 ID 无效"))
        }
        val keyboardType = Hkrime.getSchemaValueCached(schemaId, "keyboard/type")?.toString()?.trim()
        val hasPhonology = Hkrime.getSchemaValueCached(schemaId, "phonology") != null
        val hasTable = Hkrime.getSchemaValueCached(schemaId, "table") != null
        val hasDoublePinyin = Hkrime.getSchemaValueCached(schemaId, "double_pinyin") != null
        val phonologyMultiKey = Hkrime.getSchemaValueCached(schemaId, "phonology/constraints/multi_key")?.toString()?.trim()
        val lexiconDict = Hkrime.getSchemaValueCached(schemaId, "lexicon/dictionary")?.toString()?.trim()
        return validateParsed(
            schemaId = schemaId,
            spec = ParsedSchemaSpec(
                keyboardType = keyboardType,
                hasPhonology = hasPhonology,
                hasTable = hasTable,
                hasDoublePinyin = hasDoublePinyin,
                phonologyMultiKey = phonologyMultiKey,
                lexiconDictionary = lexiconDict,
            ),
        )
    }

    /**
     * 从磁盘目录读取 `<schemaId>.schema.yaml`（支持 `__include:` 继承）并按严格 v2 规范校验。
     */
    @JvmStatic
    fun validateSchemaFiles(
        userDataDir: File?,
        sharedDataDir: File?,
        schemaId: String,
    ): ValidationResult {
        if (schemaId.isBlank() || schemaId == ".default") {
            return ValidationResult(schemaId, valid = false, keyboardType = null, reasons = listOf("方案 ID 无效"))
        }
        val resolver: (String) -> String? = { fileName ->
            val cleanName = fileName.trim()
            val candidateUser = userDataDir?.let { dir ->
                File(dir, "schemas/$cleanName").takeIf { it.isFile }
                    ?: File(dir, cleanName).takeIf { it.isFile }
            }
            val candidateShared = sharedDataDir?.let { dir ->
                File(dir, "schemas/$cleanName").takeIf { it.isFile }
                    ?: File(dir, cleanName).takeIf { it.isFile }
            }
            runCatching { (candidateUser ?: candidateShared)?.readText(Charsets.UTF_8) }.getOrNull()
        }
        // hkrime-core native TOML schemas are validated directly by the C++ core parser.
        val tomlText = resolver("$schemaId.toml")
        if (tomlText != null) {
            val kbType = Regex("""(?m)^\s*type\s*=\s*"([^"]*)"""").find(tomlText)?.groupValues?.get(1)
            return ValidationResult(
                schemaId = schemaId,
                valid = true,
                keyboardType = kbType,
                reasons = emptyList(),
            )
        }
        val rootText = resolver("$schemaId.schema.yaml")
            ?: return ValidationResult(
                schemaId = schemaId,
                valid = false,
                keyboardType = null,
                reasons = listOf("找不到方案文件 $schemaId.schema.yaml"),
            )
        return validateYamlText(schemaId, rootText, resolver)
    }

    /**
     * 纯 Kotlin YAML 校验入口（便于 JVM 单元测试与文件预检，不依赖 JNI）。
     */
    fun validateYamlText(
        schemaId: String,
        rawYaml: String,
        resolver: ((String) -> String?)? = null,
    ): ValidationResult {
        val parsed = parseYamlSpec(rawYaml, resolver, HashSet())
        return validateParsed(schemaId, parsed)
    }

    internal fun validateParsed(schemaId: String, spec: ParsedSchemaSpec): ValidationResult {
        val reasons = ArrayList<String>()
        val type = spec.keyboardType?.trim()?.takeIf { it.isNotEmpty() }
        if (type == null) {
            reasons.add("缺少显式 keyboard/type 声明")
        }

        if (spec.forbiddenSections.isNotEmpty()) {
            val bad = spec.forbiddenSections.sorted().joinToString(", ")
            reasons.add("包含已废除的旧版桌面端配置块：$bad（请迁移至 v2 声明式规范）")
        }

        val paradigmCount = listOf(spec.hasPhonology, spec.hasTable, spec.hasDoublePinyin).count { it }
        if (paradigmCount == 0) {
            reasons.add("缺少核心范式声明（需声明 phonology: 音码、double_pinyin: 双拼或 table: 码表）")
        }
        if (paradigmCount > 1) {
            reasons.add("phonology:、double_pinyin: 与 table: 只能三选一")
        }
        if (spec.lexiconDictionary.isNullOrBlank()) {
            reasons.add("缺少 lexicon/dictionary 声明")
        }

        val isMultiKeyType = type != null && type in MULTI_KEY_TYPES
        if (isMultiKeyType) {
            if (!spec.hasPhonology) {
                reasons.add("多键方案($type)必须声明 phonology:")
            } else {
                val pm = spec.phonologyMultiKey?.trim()
                if (pm.equals("false", ignoreCase = true)) {
                    reasons.add("多键方案($type)禁止设置 phonology/constraints/multi_key: false")
                }
            }
        }

        return ValidationResult(
            schemaId = schemaId,
            valid = reasons.isEmpty(),
            keyboardType = type,
            reasons = reasons,
        )
    }

    private fun parseYamlSpec(
        rawYaml: String,
        resolver: ((String) -> String?)?,
        visited: MutableSet<String>,
    ): ParsedSchemaSpec {
        val lines = rawYaml.lines()
        var merged = ParsedSchemaSpec()

        for (rawLine in lines) {
            val trimmed = rawLine.trim()
            if (trimmed.isEmpty() || trimmed.startsWith("#")) continue
            val indent = rawLine.indexOfFirst { !it.isWhitespace() }.let { if (it < 0) 0 else it }
            if (indent == 0 && trimmed.startsWith("__include:")) {
                val target = unquoteScalar(trimmed.substringAfter(':').trim())
                val fileName = target.substringBefore(":/").trim()
                if (fileName.isNotEmpty() && resolver != null && visited.add(fileName)) {
                    val parentYaml = resolver(fileName)
                    if (!parentYaml.isNullOrBlank()) {
                        merged = parseYamlSpec(parentYaml, resolver, visited)
                    }
                }
            }
        }

        var keyboardType = merged.keyboardType
        var hasPhonology = merged.hasPhonology
        var hasTable = merged.hasTable
        var hasDoublePinyin = merged.hasDoublePinyin
        var phonologyMultiKey = merged.phonologyMultiKey
        var lexiconDictionary = merged.lexiconDictionary
        val forbidden = merged.forbiddenSections.toMutableSet()

        var section: String? = null
        var sectionIndent = -1
        var phonologySubkey: String? = null
        var phonologySubIndent = -1

        for (rawLine in lines) {
            val noLeading = rawLine.trimStart()
            if (noLeading.isEmpty() || noLeading.startsWith("#")) continue
            val indent = rawLine.length - noLeading.length

            if (indent == 0) {
                phonologySubkey = null
                phonologySubIndent = -1
                if (!noLeading.startsWith("-")) {
                    val colon = noLeading.indexOf(':')
                    if (colon > 0) {
                        val key = noLeading.substring(0, colon).trim()
                        section = key
                        sectionIndent = indent
                        when {
                            key == "phonology" -> hasPhonology = true
                            key == "table" -> hasTable = true
                            key == "double_pinyin" -> hasDoublePinyin = true
                            key in FORBIDDEN_LEGACY_SECTIONS -> forbidden.add(key)
                        }
                    } else {
                        section = null
                    }
                } else {
                    section = null
                }
                continue
            }

            if (section == "keyboard" && indent > sectionIndent) {
                val colon = noLeading.indexOf(':')
                if (colon > 0) {
                    val key = noLeading.substring(0, colon).trim()
                    if (key == "type") {
                        keyboardType = unquoteScalar(noLeading.substring(colon + 1))
                    }
                }
                continue
            }

            if (section == "lexicon" && indent > sectionIndent) {
                val colon = noLeading.indexOf(':')
                if (colon > 0 && !noLeading.startsWith("-")) {
                    val key = noLeading.substring(0, colon).trim()
                    if (key == "dictionary") {
                        lexiconDictionary = unquoteScalar(noLeading.substring(colon + 1))
                    }
                }
                continue
            }

            if (section == "phonology" && indent > sectionIndent) {
                if (phonologySubkey != null && indent <= phonologySubIndent && !noLeading.startsWith("-")) {
                    phonologySubkey = null
                    phonologySubIndent = -1
                }
                val colon = noLeading.indexOf(':')
                if (colon > 0 && !noLeading.startsWith("-")) {
                    val key = noLeading.substring(0, colon).trim()
                    val rawVal = noLeading.substring(colon + 1)
                    if (phonologySubkey == "constraints" && key == "multi_key") {
                        phonologyMultiKey = unquoteScalar(rawVal)
                    } else if (phonologySubkey == null) {
                        phonologySubkey = key
                        phonologySubIndent = indent
                    }
                }
            }
        }

        return ParsedSchemaSpec(
            keyboardType = keyboardType,
            hasPhonology = hasPhonology,
            hasTable = hasTable,
            hasDoublePinyin = hasDoublePinyin,
            phonologyMultiKey = phonologyMultiKey,
            lexiconDictionary = lexiconDictionary,
            forbiddenSections = forbidden,
        )
    }

    private fun unquoteScalar(raw: String): String {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return ""
        val first = trimmed[0]
        if (first == '\'' || first == '"') {
            val end = trimmed.indexOf(first, startIndex = 1)
            if (end > 0) return trimmed.substring(1, end)
        }
        val commentIdx = findUnquotedCommentStart(trimmed)
        val noComment = if (commentIdx >= 0) trimmed.substring(0, commentIdx) else trimmed
        return noComment.trim()
    }

    private fun findUnquotedCommentStart(s: String): Int {
        for (i in s.indices) {
            if (s[i] == '#' && (i == 0 || s[i - 1].isWhitespace())) {
                return i
            }
        }
        return -1
    }

    /** 辅助日志输出：记录并返回结果，便于调用处一行拦截。 */
    @JvmStatic
    fun logAndCheckLoaded(schemaId: String): ValidationResult {
        val res = validateLoadedSchema(schemaId)
        if (!res.valid) {
            Timber.w("SchemaSpecValidator: %s", res.formatMessage())
        }
        return res
    }
}
