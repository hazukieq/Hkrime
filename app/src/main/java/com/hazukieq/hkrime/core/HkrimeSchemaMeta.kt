package com.hazukieq.hkrime.core

import com.hazukieq.hkrime.data.KeyboardLayoutResolver
import java.io.BufferedReader
import java.io.File
import java.io.FileReader
import java.io.FileWriter
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import timber.log.Timber

/**
 * 方案配置內存緩存、鍵盤類型/兼容布局解析、以及物理鍵盤每頁候選數（`menu/page_size`）補丁管理。
 * 從 [Hkrime] 抽離，避免 JNI 門面類混雜配置解析與磁盤 I/O 邏輯。
 */
internal object HkrimeSchemaMeta {
    private val CACHE_NULL = Any()
    private val schemaRootCache = ConcurrentHashMap<String, Any>()
    private val schemaValueCache = ConcurrentHashMap<String, Any>()
    private val schemaKeyboardTypeCache = ConcurrentHashMap<String, String>()

    @Volatile
    var activeMultiKeyKeyboardOverride: Boolean? = null

    @Volatile
    private var lastAppliedHardwarePageSize: Int = -1

    @Volatile
    private var lastAppliedHardwarePageSchema: String? = null

    fun clearCache() {
        schemaRootCache.clear()
        schemaValueCache.clear()
        schemaKeyboardTypeCache.clear()
    }

    private fun lookupPathInMap(root: Map<*, *>, key: String): Any? {
        if (key.isEmpty()) return root
        var cur: Any? = root
        var start = 0
        val len = key.length
        while (start <= len) {
            val slash = key.indexOf('/', start)
            val seg = if (slash < 0) key.substring(start) else key.substring(start, slash)
            if (seg.isNotEmpty()) {
                val map = cur as? Map<*, *> ?: return null
                cur = map[seg] ?: return null
            }
            if (slash < 0) break
            start = slash + 1
        }
        return cur
    }

    /**
     * 帶整檔內存緩存的方案配置讀取：每個 `schemaId` 整個進程週期內僅調用一次 `RimeSchemaOpen`
     * 拉取完整根 Map，所有子路徑在 JVM 內存 O(1) 解析。
     */
    fun getSchemaValueCached(schemaId: String?, key: String?): Any? {
        if (schemaId.isNullOrEmpty() || schemaId == ".default" || key == null) return null
        val cacheKey = "$schemaId\u0000$key"
        val cached = schemaValueCache[cacheKey]
        if (cached != null) {
            return if (cached === CACHE_NULL) null else cached
        }
        var root = schemaRootCache[schemaId]
        if (root == null) {
            var loaded: Any? = null
            synchronized(Hkrime.ENGINE_LOCK) {
                try {
                    loaded = Hkrime.schema_get_value(schemaId, "")
                } catch (e: Exception) {
                    Timber.w(e, "schema_get_value root failed: %s", schemaId)
                }
            }
            root = if (loaded is Map<*, *>) loaded!! else CACHE_NULL
            if (schemaRootCache.size >= 32) {
                clearCache()
            }
            schemaRootCache[schemaId] = root
        }

        val value: Any? = if (root is Map<*, *>) {
            lookupPathInMap(root, key)
        } else {
            synchronized(Hkrime.ENGINE_LOCK) {
                try {
                    Hkrime.schema_get_value(schemaId, key)
                } catch (e: Exception) {
                    Timber.w(e, "schema_get_value failed: %s/%s", schemaId, key)
                    null
                }
            }
        }
        schemaValueCache[cacheKey] = value ?: CACHE_NULL
        return value
    }

    fun sentenceSchema(schemaId: String?): SentenceSchema? {
        if (schemaId.isNullOrBlank() || schemaId == ".default") return null
        val root = getSchemaValueCached(schemaId, "") as? Map<*, *> ?: return null
        return SentenceSchema.from(schemaId, root)
    }

    fun getSchemaKeyboardType(schemaId: String?): String {
        if (schemaId.isNullOrEmpty() || schemaId == ".default") {
            return KeyboardLayoutResolver.TYPE_QWERTY
        }
        schemaKeyboardTypeCache[schemaId]?.let { return it }
        val declared = getSchemaValueCached(schemaId, "keyboard/type")?.toString()
        val resolved = KeyboardLayoutResolver.inferSchemaType(schemaId, declared)
        schemaKeyboardTypeCache[schemaId] = resolved
        return resolved
    }

    fun getSchemaCompatibleKeyboardTypes(schemaId: String?): List<String> {
        val out = ArrayList<String>()
        out.add(getSchemaKeyboardType(schemaId))
        if (!schemaId.isNullOrEmpty() && schemaId != ".default") {
            val v = getSchemaValueCached(schemaId, "keyboard/compatible_types")
            if (v is List<*>) {
                for (item in v) {
                    if (item != null) {
                        val t = KeyboardLayoutResolver.normalizeType(item.toString())
                        if (!out.contains(t)) out.add(t)
                    }
                }
            }
        }
        return out
    }

    fun isMultiKeySpeller(): Boolean {
        if (Hkrime.isHardwareModeActive()) return false
        val schemaId = Hkrime.getSchemaId()
        val v = getSchemaValueCached(schemaId, "speller/multi_key")
        if (v is Boolean) return v
        if (v != null) return v.toString().toBoolean()
        val pm = getSchemaValueCached(schemaId, "phonology/constraints/multi_key")
        if (pm is Boolean) return pm
        if (pm != null) {
            val s = pm.toString().trim()
            if (s.equals("true", ignoreCase = true)) return true
            if (s.equals("false", ignoreCase = true)) return false
        }
        if (getSchemaValueCached(schemaId, "phonology") != null) {
            activeMultiKeyKeyboardOverride?.let { return it }
            val kb = getSchemaValueCached(schemaId, "keyboard/type")
            if (kb != null) {
                val t = kb.toString().trim()
                return t == "12key" || t == "9key"
            }
        }
        return false
    }

    fun isTwelveKeySchema(): Boolean {
        if (Hkrime.isHardwareModeActive()) return false
        activeMultiKeyKeyboardOverride?.let { return it }
        return KeyboardLayoutResolver.capabilitiesOf(getSchemaKeyboardType(Hkrime.getSchemaId()))
            .useTwelveKeySession
    }

    fun applyHardwarePageSize(pageSize: Int) {
        if (Hkrime.isOnMessage()) return
        val clamped = pageSize.coerceIn(3, 9)
        com.hazukieq.hkrime.core.nativeengine.HkCoreEngineAdapter.setPageSize(clamped)
        synchronized(Hkrime.ENGINE_LOCK) {
            if (!Hkrime.isEngineReady()) return
            val schemaId = Hkrime.getSchemaId()
            if (schemaId.isEmpty() || schemaId == ".default") return
            if (clamped == lastAppliedHardwarePageSize && schemaId == lastAppliedHardwarePageSchema) {
                return
            }
            lastAppliedHardwarePageSize = clamped
            lastAppliedHardwarePageSchema = schemaId
            if (patchCompiledPageSize(schemaId, clamped)) {
                Hkrime.select_schema("nill")
                Hkrime.select_schema(schemaId)
                Hkrime.getContexts()
            }
        }
    }

    private fun patchCompiledPageSize(schemaId: String, pageSize: Int): Boolean {
        val file = File("${Hkrime.get_user_data_dir()}${File.separator}build", "$schemaId.schema.yaml")
        if (!file.exists()) return false
        return try {
            val sb = StringBuilder()
            var changed = false
            val sep = System.lineSeparator()
            BufferedReader(FileReader(file)).use { br ->
                var line: String?
                while (br.readLine().also { line = it } != null) {
                    val cur = line!!
                    if (!changed && cur.trim().startsWith("page_size:")) {
                        val colon = cur.indexOf(':')
                        val trimmedVal = cur.substring(colon + 1).trim()
                        if (pageSize.toString() == trimmedVal) return false
                        sb.append(cur, 0, colon + 1).append(' ').append(pageSize).append(sep)
                        changed = true
                    } else {
                        sb.append(cur).append(sep)
                    }
                }
            }
            if (!changed) return false
            val tmpFile = File(file.parentFile, "${file.name}.tmp")
            FileWriter(tmpFile).use { it.write(sb.toString()) }
            if (!tmpFile.renameTo(file)) {
                FileWriter(file).use { it.write(sb.toString()) }
                tmpFile.delete()
            }
            true
        } catch (e: IOException) {
            Timber.w(e, "patchCompiledPageSize failed for %s", schemaId)
            false
        }
    }
}
