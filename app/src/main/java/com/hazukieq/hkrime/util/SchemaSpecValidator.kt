package com.hazukieq.hkrime.util

import com.hazukieq.hkrime.core.Hkrime
import java.io.File
import timber.log.Timber

/**
 * hkrime-core 原生 TOML 方案规范校验器（仅支持 `schemas/<schemaId>.toml`，不再兼容旧版 `.schema.yaml`）。
 *
 * 规范要求：
 * 1. 必须包含 `[schema]` 区块并声明合法 `id` / `name` 与 `layouts`（或由 `paradigm` 推导默认类型）。
 * 2. 必须包含 `[lexicon]` 区块并声明 `sources` 或 `dictionary`。
 * 3. 必须且仅声明以下三种范式之一：`[phonology]`、`[double_pinyin]`、`[table]`。
 */
object SchemaSpecValidator {

    data class ValidationResult(
        val schemaId: String,
        val valid: Boolean,
        val keyboardType: String?,
        val reasons: List<String>,
    ) {
        fun formatMessage(): String =
            if (valid) "" else "拒绝加载不合规方案 $schemaId：${reasons.joinToString("；")}"
    }

    internal data class ParsedSchemaSpec(
        val keyboardType: String? = null,
        val hasSchemaSection: Boolean = false,
        val hasPhonology: Boolean = false,
        val hasTable: Boolean = false,
        val hasDoublePinyin: Boolean = false,
        val hasLexiconSource: Boolean = false,
    )

    /**
     * 校验已由引擎加载的运行时方案元数据。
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
        val lexiconDict = Hkrime.getSchemaValueCached(schemaId, "lexicon/dictionary")?.toString()?.trim()
        return validateParsed(
            schemaId = schemaId,
            spec = ParsedSchemaSpec(
                keyboardType = keyboardType,
                hasSchemaSection = Hkrime.getSchemaValueCached(schemaId, "schema") != null,
                hasPhonology = hasPhonology,
                hasTable = hasTable,
                hasDoublePinyin = hasDoublePinyin,
                hasLexiconSource = !lexiconDict.isNullOrBlank(),
            ),
        )
    }

    /**
     * 从磁盘目录读取 `schemas/<schemaId>.toml` 并校验。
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
        val file = listOfNotNull(userDataDir, sharedDataDir)
            .map { dir -> File(dir, "schemas/$schemaId.toml") }
            .firstOrNull { it.isFile }
            ?: return ValidationResult(
                schemaId = schemaId,
                valid = false,
                keyboardType = null,
                reasons = listOf("找不到方案文件 schemas/$schemaId.toml"),
            )
        val raw = runCatching { file.readText(Charsets.UTF_8) }.getOrNull()
            ?: return ValidationResult(
                schemaId = schemaId,
                valid = false,
                keyboardType = null,
                reasons = listOf("无法读取方案文件 schemas/$schemaId.toml"),
            )
        return validateTomlText(schemaId, raw)
    }

    /**
     * 纯 Kotlin TOML 方案文本校验入口（便于 JVM 单元测试与文件预检，不依赖 JNI）。
     */
    fun validateTomlText(schemaId: String, rawToml: String): ValidationResult {
        val schemaSec = extractSection(rawToml, "schema")
        val phSec = extractSection(rawToml, "phonology")
        val dpSec = extractSection(rawToml, "double_pinyin")
        val tblSec = extractSection(rawToml, "table")
        val lexSec = extractSection(rawToml, "lexicon")

        val layouts = Regex("""(?m)^\s*layouts\s*=\s*\[([^\]]*)\]""")
            .find(schemaSec)?.groupValues?.get(1)
            ?.let { raw -> Regex(""""([^"]*)"""").findAll(raw).map { it.groupValues[1] }.filter { it.isNotEmpty() }.toList() }
            .orEmpty()
        val paradigm = Regex("""(?m)^\s*paradigm\s*=\s*"([^"]*)"""")
            .find(schemaSec)?.groupValues?.get(1).orEmpty()
        val kbType = layouts.firstOrNull() ?: when {
            paradigm == "table" -> "wubi"
            schemaSec.isNotBlank() -> "qwerty"
            else -> null
        }
        val hasSources = Regex("""(?m)^\s*sources\s*=""").containsMatchIn(lexSec) ||
            Regex("""(?m)^\s*dictionary\s*=\s*"[^"]+"""").containsMatchIn(lexSec)

        return validateParsed(
            schemaId = schemaId,
            spec = ParsedSchemaSpec(
                keyboardType = kbType,
                hasSchemaSection = schemaSec.isNotBlank(),
                hasPhonology = phSec.isNotBlank(),
                hasTable = tblSec.isNotBlank(),
                hasDoublePinyin = dpSec.isNotBlank(),
                hasLexiconSource = hasSources,
            ),
        )
    }

    internal fun validateParsed(schemaId: String, spec: ParsedSchemaSpec): ValidationResult {
        val reasons = ArrayList<String>()
        if (!spec.hasSchemaSection) {
            reasons.add("缺少 [schema] 区块声明")
        }
        val type = spec.keyboardType?.trim()?.takeIf { it.isNotEmpty() }
        if (type == null) {
            reasons.add("缺少键盘布局类型声明")
        }
        val paradigmCount = listOf(spec.hasPhonology, spec.hasTable, spec.hasDoublePinyin).count { it }
        if (paradigmCount == 0) {
            reasons.add("缺少核心范式区块（需声明 [phonology]、[double_pinyin] 或 [table]）")
        }
        if (paradigmCount > 1) {
            reasons.add("[phonology]、[double_pinyin] 与 [table] 只能三选一")
        }
        if (!spec.hasLexiconSource) {
            reasons.add("缺少 [lexicon] 词库来源声明")
        }
        return ValidationResult(
            schemaId = schemaId,
            valid = reasons.isEmpty(),
            keyboardType = type,
            reasons = reasons,
        )
    }

    private fun extractSection(toml: String, section: String): String {
        val header = "[$section]"
        val start = Regex("""(?m)^\s*${Regex.escape(header)}\s*$""").find(toml) ?: return ""
        val bodyStart = start.range.last + 1
        val next = Regex("""(?m)^\s*\[[^\]]+\]""").find(toml, bodyStart)
        return if (next != null) toml.substring(bodyStart, next.range.first) else toml.substring(bodyStart)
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
