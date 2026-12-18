package com.hazukieq.hkrime.core

import com.hazukieq.hkrime.data.AppPrefs
import java.io.File

/**
 * Android App-side schema metadata & mobile layout resolver.
 *
 * Cleanly separates mobile-only UI/keyboard declarations (`keyboard/type`,
 * `keyboard/default`, `keyboard/compatible_types`, `table/rail_mode`, selected
 * schema persistence) from the pure decoding engine (`hkrime-core` `.toml`).
 */
internal object AppSchemaConfig {

    private const val PREF_SELECTED_SCHEMAS = "hkrime_selected_schemas_csv"

    fun resolveDataDirs(userDir: String = "", sharedDir: String = ""): List<String> {
        val dirs = ArrayList<String>(4)
        if (userDir.isNotEmpty()) dirs.add(userDir)
        if (sharedDir.isNotEmpty() && sharedDir != userDir) dirs.add(sharedDir)
        if (dirs.isEmpty()) {
            runCatching {
                val conf = AppPrefs.defaultInstance().conf
                if (conf.userDataDir.isNotEmpty()) dirs.add(conf.userDataDir)
                if (conf.sharedDataDir.isNotEmpty() && conf.sharedDataDir != conf.userDataDir) {
                    dirs.add(conf.sharedDataDir)
                }
            }
        }
        return dirs
    }

    fun loadSelectedSchemaIds(): List<String> {
        val raw = runCatching {
            AppPrefs.defaultInstance().shared.getString(PREF_SELECTED_SCHEMAS, "")
        }.getOrNull().orEmpty()
        if (raw.isBlank()) return emptyList()
        return raw.split(',').map { it.trim() }.filter { it.isNotEmpty() }
    }

    fun saveSelectedSchemaIds(ids: List<String>) {
        runCatching {
            AppPrefs.defaultInstance().shared.edit()
                .putString(PREF_SELECTED_SCHEMAS, ids.joinToString(","))
                .apply()
        }
    }

    private fun readFile(dirs: List<String>, relPath: String): String? {
        val file = dirs.map { File(it, relPath) }.firstOrNull { it.isFile } ?: return null
        return runCatching { file.readText(Charsets.UTF_8) }.getOrNull()
    }

    private fun extractSection(toml: String, section: String): String {
        val header = "[$section]"
        val start = toml.indexOf(header)
        if (start < 0) return ""
        val bodyStart = start + header.length
        val next = Regex("""(?m)^\[[^\]]+\]""").find(toml, bodyStart)
        return if (next != null) toml.substring(bodyStart, next.range.first) else toml.substring(bodyStart)
    }

    private fun extractString(block: String, key: String): String? =
        Regex("""(?m)^\s*${Regex.escape(key)}\s*=\s*"([^"]*)"""").find(block)?.groupValues?.get(1)

    private fun extractBool(block: String, key: String): Boolean? =
        Regex("""(?m)^\s*${Regex.escape(key)}\s*=\s*(true|false)""")
            .find(block)?.groupValues?.get(1)?.toBooleanStrictOrNull()

    private fun extractStringList(block: String, key: String): List<String> {
        val raw = Regex("""(?m)^\s*${Regex.escape(key)}\s*=\s*\[([^\]]*)\]""")
            .find(block)?.groupValues?.get(1) ?: return emptyList()
        return Regex(""""([^"]*)"""").findAll(raw)
            .map { it.groupValues[1] }
            .filter { it.isNotEmpty() }
            .toList()
    }

    private fun toJsonArray(items: List<String>): String =
        items.joinToString(prefix = "[", postfix = "]") { "\"$it\"" }

    /** Exports `[phonology]` from `<schemaId>.toml` as flat JSON for [com.hazukieq.hkrime.core.multikey.PhonologySpec]. */
    fun phonologySpecJson(schemaId: String, userDir: String = "", sharedDir: String = ""): String {
        if (schemaId.isEmpty() || schemaId == ".default") return ""
        val dirs = resolveDataDirs(userDir, sharedDir)
        val toml = readFile(dirs, "schemas/$schemaId.toml") ?: return ""
        val ph = extractSection(toml, "phonology")
        if (ph.isBlank()) return ""
        val multigraphs = extractStringList(ph, "multigraph_initials")
        val initialOnly = extractStringList(ph, "initial_only_tokens")
        val singles = extractStringList(ph, "single_initials")
        val zeroVowels = extractStringList(ph, "zero_vowels")
        val syllabic = extractStringList(ph, "syllabic_consonants")
        val suffixOnly = extractStringList(ph, "suffix_only")
        val abbrevMode = extractString(ph, "abbrev_mode") ?: "initial"
        val abbrevZero = extractBool(ph, "abbrev_include_zero_vowels") ?: false
        return buildString {
            append("{\"present\":true")
            append(",\"multigraphs\":").append(toJsonArray(multigraphs))
            append(",\"singles\":").append(toJsonArray(singles))
            append(",\"zeroVowels\":").append(toJsonArray(zeroVowels))
            append(",\"syllabicConsonants\":").append(toJsonArray(syllabic))
            append(",\"suffixOnly\":").append(toJsonArray(suffixOnly))
            append(",\"initialOnlyTokens\":").append(toJsonArray(initialOnly))
            append(",\"abbrevEnabled\":").append(abbrevMode != "none")
            append(",\"abbrevIncludeZeroVowels\":").append(abbrevZero)
            append(",\"toneMode\":\"none\",\"toneRepresentation\":\"suffix\"}")
        }
    }

    /**
     * Resolves schema metadata combining pure decoding fields from `<schemaId>.toml`
     * with mobile-only keyboard layout declarations from `<schemaId>.schema.yaml` (if present).
     */
    fun getSchemaValue(
        schemaId: String?,
        key: String?,
        userDir: String = "",
        sharedDir: String = "",
    ): Any? {
        if (schemaId.isNullOrEmpty() || schemaId == ".default") return null
        val dirs = resolveDataDirs(userDir, sharedDir)
        val toml = readFile(dirs, "schemas/$schemaId.toml") ?: return null
        val yaml = readFile(dirs, "schemas/$schemaId.schema.yaml")

        val schemaSec = extractSection(toml, "schema")
        val phSec = extractSection(toml, "phonology")
        val dpSec = extractSection(toml, "double_pinyin")
        val tblSec = extractSection(toml, "table")
        val lexSec = extractSection(toml, "lexicon")

        val name = extractString(schemaSec, "name") ?: schemaId
        val script = extractString(schemaSec, "script") ?: "hans"
        val paradigm = extractString(schemaSec, "paradigm") ?: "phonology"
        val sentence = extractBool(lexSec, "sentence") ?: (paradigm != "table")
        val primaryDict = Regex("""file\s*=\s*"([^"]+)"""").find(lexSec)?.groupValues?.get(1)
            ?.substringAfterLast('/')
            ?.removeSuffix(".tsv")
            ?.takeIf { it.isNotEmpty() }
            ?: schemaId

        // Mobile-only keyboard declarations belong to App side (read from mobile schema yaml or sensible defaults)
        var kbType: String? = null
        var kbDefault: String? = null
        var compatTypes: List<String> = emptyList()
        var railMode: String? = null
        if (yaml != null) {
            kbType = Regex("""(?m)^\s*type:\s*([a-zA-Z0-9_]+)""").find(yaml)?.groupValues?.get(1)
            kbDefault = Regex("""(?m)^\s*default:\s*([a-zA-Z0-9_]+)""").find(yaml)?.groupValues?.get(1)
            val rawCompat = Regex("""(?m)^\s*compatible_types:\s*\[([^\]]*)\]""").find(yaml)?.groupValues?.get(1)
            if (rawCompat != null) {
                compatTypes = rawCompat.split(',').map { it.trim().trim('"', '\'') }.filter { it.isNotEmpty() }
            }
            railMode = Regex("""(?m)^\s*rail_mode:\s*([a-zA-Z0-9_]+)""").find(yaml)?.groupValues?.get(1)
        }
        if (kbType == null) {
            kbType = when {
                schemaId == "hakka" -> "12key"
                paradigm == "table" && schemaId.contains("stroke") -> "stroke"
                paradigm == "table" -> "wubi"
                else -> "qwerty"
            }
        }
        if (compatTypes.isEmpty()) {
            compatTypes = when {
                schemaId == "hakka" -> listOf("12key", "qwerty", "physic")
                schemaId == "rime_ice" -> listOf("qwerty", "9key", "physic")
                paradigm == "phonology" -> listOf(kbType, "qwerty", "physic").distinct()
                else -> listOf(kbType, "physic").distinct()
            }
        }

        val kbMap = hashMapOf<String, Any?>("type" to kbType, "compatible_types" to compatTypes)
        if (!kbDefault.isNullOrEmpty()) kbMap["default"] = kbDefault

        val root = hashMapOf<String, Any?>(
            "schema" to hashMapOf<String, Any?>("schema_id" to schemaId, "name" to name, "paradigm" to paradigm),
            "keyboard" to kbMap,
            "lexicon" to hashMapOf<String, Any?>(
                "dictionary" to primaryDict,
                "script" to script,
                "sentence" to sentence,
            ),
        )
        if (phSec.isNotBlank()) {
            root["phonology"] = hashMapOf<String, Any?>(
                "present" to true,
                "delimiter" to (extractString(phSec, "delimiter") ?: "'"),
            )
        }
        if (dpSec.isNotBlank()) {
            root["double_pinyin"] = hashMapOf<String, Any?>("present" to true)
        }
        if (tblSec.isNotBlank()) {
            val tblMap = hashMapOf<String, Any?>(
                "present" to true,
                "alphabet" to (extractString(tblSec, "alphabet") ?: "abcdefghijklmnopqrstuvwxyz"),
                "delimiter" to (extractString(tblSec, "delimiter") ?: ""),
            )
            extractBool(tblSec, "auto_select")?.let { tblMap["auto_select"] = it }
            (extractBool(tblSec, "completion") ?: extractBool(tblSec, "enable_completion"))?.let {
                tblMap["enable_completion"] = it
                tblMap["completion"] = it
            }
            Regex("""(?m)^\s*max_code_length\s*=\s*(\d+)""").find(tblSec)?.groupValues?.get(1)
                ?.toIntOrNull()?.let { tblMap["max_code_length"] = it }
            if (!railMode.isNullOrEmpty()) tblMap["rail_mode"] = railMode
            root["table"] = tblMap
        }

        if (key.isNullOrEmpty()) return root
        var cur: Any? = root
        for (part in key.split('/')) {
            cur = (cur as? Map<*, *>)?.get(part) ?: return null
        }
        return cur
    }
}
