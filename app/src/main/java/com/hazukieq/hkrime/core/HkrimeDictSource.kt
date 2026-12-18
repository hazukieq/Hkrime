package com.hazukieq.hkrime.core

import android.content.Context
import com.hazukieq.hkrime.data.AppPrefs
import java.io.File
import timber.log.Timber

/**
 * App 字典與輔助文本的統一讀取入口。
 * 優先 userDataDir，缺失回退 assets；遞歸展開 import_tables 並去重、限制深度。
 * 字表解析僅使用 YAML 頭結束後本體。進程啟動時載入，部署後須重啟才能重建 App 索引。
 */
object HkrimeDictSource {

    private const val DICT_SUFFIX = ".tsv"
    private const val MAX_IMPORT_DEPTH = 4

    /** 用戶數據目錄（默認 `/sdcard/hkrime`），拿不到就返回 null（例如 prefs 還沒初始化）。 */
    fun userDir(): File? =
        runCatching { File(AppPrefs.defaultInstance().conf.userDataDir) }.getOrNull()

    /** 共享目錄裡的這個詞典文件（優先 `dicts/`，兼容舊根目錄；不存在返回 null）。 */
    fun dictFile(name: String): File? {
        val base = normalizeName(name)
        val root = userDir() ?: return null
        return root.resolve("dicts/$base$DICT_SUFFIX").takeIf { it.isFile }
            ?: root.resolve("$base$DICT_SUFFIX").takeIf { it.isFile }
    }

    private fun openAssetDict(context: Context, base: String) =
        runCatching { context.assets.open("rime/dicts/$base$DICT_SUFFIX") }.getOrNull()
            ?: runCatching { context.assets.open("rime/$base$DICT_SUFFIX") }.getOrNull()

    /** 讀原始行（含 YAML 頭），共享目錄優先、assets 兜底；兩邊都沒有返回 null。 */
    fun rawLines(context: Context, name: String): List<String>? {
        val base = normalizeName(name)
        dictFile(base)?.let { file ->
            runCatching { file.readLines(Charsets.UTF_8) }.getOrNull()?.let { return it }
        }
        return runCatching {
            openAssetDict(context, base)
                ?.bufferedReader(Charsets.UTF_8)
                ?.use { it.readLines() }
        }.getOrNull()
    }

    /** 共享目錄或 assets 中該詞典的字節大小（無法取得時返回 -1L）。 */
    fun dictSizeBytes(context: Context, name: String): Long {
        val base = normalizeName(name)
        dictFile(base)?.let { return it.length() }
        for (assetPath in arrayOf("rime/dicts/$base$DICT_SUFFIX", "rime/$base$DICT_SUFFIX")) {
            val fdLen = runCatching { context.assets.openFd(assetPath).use { it.length } }.getOrNull()
            if (fdLen != null) return fdLen
            val avail = runCatching { context.assets.open(assetPath).use { it.available().toLong() } }.getOrNull()
            if (avail != null) return avail
        }
        return -1L
    }

    /**
     * 流式讀取字典本體（跳過 YAML 頭 `...`），不在內存構造整表 `List<String>`。
     * 若文件字節數超過 [maxBytes]，直接跳過並返回 null，防止數十萬行大詞表撐爆 Java 堆。
     */
    fun <T> useBodyLines(
        context: Context,
        name: String,
        maxBytes: Long = Long.MAX_VALUE,
        block: (Sequence<String>) -> T,
    ): T? {
        val base = normalizeName(name)
        val size = dictSizeBytes(context, base)
        if (size > maxBytes) {
            Timber.i("HkrimeDictSource: skip large dict %s (%d bytes > %d)", base, size, maxBytes)
            return null
        }
        val reader = dictFile(base)?.let { file ->
            runCatching { file.bufferedReader(Charsets.UTF_8) }.getOrNull()
        } ?: openAssetDict(context, base)?.bufferedReader(Charsets.UTF_8) ?: return null
        return runCatching {
            reader.use { r ->
                val headBuf = ArrayList<String>(32)
                var hasHeaderEnd = false
                var line = r.readLine()
                while (line != null && headBuf.size < MAX_HEAD_LINES) {
                    if (line.trim() == "...") {
                        hasHeaderEnd = true
                        break
                    }
                    headBuf.add(line)
                    line = r.readLine()
                }
                val rest = generateSequence { r.readLine() }
                val bodySeq = if (hasHeaderEnd) rest else headBuf.asSequence() + rest
                block(bodySeq)
            }
        }.getOrNull()
    }

    /** 只讀字典本體（跳過 YAML 頭），這是字表/詞表解析真正要的部分。 */
    fun body(context: Context, name: String): List<String> {
        val lines = rawLines(context, name) ?: return emptyList()
        return lines.subList(bodyStart(lines), lines.size)
    }

    /**
     * `name` 自己 + 它 `import_tables` 展開出的所有詞典名（先導入、後本體）。
     *
     * 只返回「確實存在」的表：共享目錄或 assets 任一處能讀到。順序穩定、按名字去重。
     */
    fun namesWithImports(context: Context, name: String): List<String> {
        val out = LinkedHashSet<String>()
        collectNames(context, name, 0, HashSet(), out)
        return out.toList()
    }

    private fun collectNames(
        context: Context,
        name: String,
        depth: Int,
        visited: MutableSet<String>,
        out: MutableSet<String>,
    ) {
        val base = normalizeName(name)
        if (depth > MAX_IMPORT_DEPTH || !visited.add(base)) return
        // First try matching `<base>.toml` `[lexicon].sources` for clean TOML schema wiring
        val tomlLines = readTomlLines(context, base)
        if (tomlLines != null) {
            val sources = parseTomlSources(tomlLines)
            sources.forEach { out.add(it) }
            if (sources.isNotEmpty()) return
        }
        val head = readHead(context, base) ?: return
        parseImports(head).forEach { collectNames(context, it, depth + 1, visited, out) }
        out.add(base)
    }

    private fun readTomlLines(context: Context, schemaId: String): List<String>? {
        val root = userDir()
        val file = root?.resolve("schemas/$schemaId.toml")?.takeIf { it.isFile }
        if (file != null) {
            return runCatching { file.readLines(Charsets.UTF_8) }.getOrNull()
        }
        return runCatching {
            context.assets.open("rime/schemas/$schemaId.toml")
                .bufferedReader(Charsets.UTF_8)
                .use { it.readLines() }
        }.getOrNull()
    }

    /**
     * 只讀 YAML 頭（到 `...` 為止，最多 [MAX_HEAD_LINES] 行），用來展開 `import_tables`。
     *
     * 用戶詞典本體可能有幾萬行，展開導入表時沒必要全讀。
     */
    private fun readHead(context: Context, name: String): List<String>? {
        val base = normalizeName(name)
        val reader = dictFile(base)?.let { file ->
            runCatching { file.bufferedReader(Charsets.UTF_8) }.getOrNull()
        } ?: openAssetDict(context, base)?.bufferedReader(Charsets.UTF_8) ?: return null
        return runCatching {
            reader.use { r ->
                val out = ArrayList<String>(32)
                var line = r.readLine()
                while (line != null && out.size < MAX_HEAD_LINES) {
                    out.add(line)
                    if (line.trim() == "...") break
                    line = r.readLine()
                }
                out
            }
        }.getOrNull()
    }

    private const val MAX_HEAD_LINES = 200

    /** 共享目錄優先讀一個**輔助文本文件**（如 `hakka_syllables.txt`），優先 `dicts/`，回退根目錄與 assets。 */
    fun textLines(context: Context, fileName: String): List<String>? {
        val root = userDir()
        (root?.resolve("dicts/$fileName")?.takeIf { it.isFile }
            ?: root?.resolve(fileName)?.takeIf { it.isFile })?.let { file ->
            runCatching { file.readLines(Charsets.UTF_8) }.getOrNull()?.let { return it }
        }
        for (assetPath in arrayOf("app/$fileName", "rime/dicts/$fileName", "rime/$fileName")) {
            runCatching {
                context.assets.open(assetPath).bufferedReader(Charsets.UTF_8).use { it.readLines() }
            }.getOrNull()?.let { return it }
        }
        return null
    }

    /** `hakka_zon` / `hakka_zon.tsv` / legacy `hakka_zon.dict.yaml` 都歸一到相對不帶後綴路徑。 */
    internal fun normalizeName(name: String): String {
        val relative = name.trim().trim('"', '\'')
            .removeSuffix(".dict.yaml")
            .removeSuffix(DICT_SUFFIX)
        // import_tables / lexicon.sources 可引用 cn_dicts/...；必須保留相對子目錄。
        if (relative.startsWith('/') || relative.split('/').any { it == ".." }) return ""
        return relative.split('/').filter { it.isNotEmpty() && it != "." }.joinToString("/")
    }

    /** 字典本體的起始行號：YAML 頭以單獨一行 `...` 結束；沒有 `...` 時視為整份都是本體。 */
    internal fun bodyStart(lines: List<String>): Int {
        val end = lines.indexOfFirst { it.trim() == "..." }
        return if (end < 0) 0 else end + 1
    }

    /** 從 `<schema>.toml` 的 `[lexicon] sources` 提取詞源列表（支持 `{ file = "...", ... }` 與純字符串）。 */
    internal fun parseTomlSources(lines: List<String>): List<String> {
        val text = lines.joinToString("\n")
        val lxMatch = Regex("""(?ms)^\[lexicon\]\s*(.*?)(?=^\[[^\]]+\]|\z)""").find(text)
            ?: return emptyList()
        val block = lxMatch.groupValues[1]
        val srcMatch = Regex("""(?ms)^\s*sources\s*=\s*\[(.*?)\]""").find(block)
            ?: return emptyList()
        val body = srcMatch.groupValues[1]
        val out = ArrayList<String>()
        Regex("""file\s*=\s*"([^"]+)"""").findAll(body).forEach { m ->
            val name = normalizeName(m.groupValues[1])
            if (name.isNotEmpty()) out.add(name)
        }
        if (out.isEmpty()) {
            Regex(""""([^"]+)"""").findAll(body).forEach { m ->
                val name = normalizeName(m.groupValues[1])
                if (name.isNotEmpty()) out.add(name)
            }
        }
        return out.distinct()
    }
    internal fun parseImports(lines: List<String>): List<String> {
        val limit = bodyStart(lines).let { if (it == 0) lines.size else it }
        val out = ArrayList<String>()
        var i = 0
        while (i < limit) {
            val line = lines[i].substringBefore('#').trim()
            if (!line.startsWith("import_tables")) {
                i++
                continue
            }
            val inline = line.substringAfter(':', "").trim()
            if (inline.isNotEmpty()) {
                // inline：`[a, b]` 或 `a, b`
                inline.trim('[', ']', ' ')
                    .split(',')
                    .map { normalizeName(it) }
                    .filter { it.isNotEmpty() }
                    .forEach { out.add(it) }
                i++
                continue
            }
            // block：後續以 `- ` 開頭的行
            i++
            while (i < limit) {
                val item = lines[i].substringBefore('#').trim()
                if (item.isEmpty()) {
                    i++
                    continue
                }
                if (!item.startsWith("-")) break
                val name = normalizeName(item.removePrefix("-").trim())
                if (name.isNotEmpty()) out.add(name)
                i++
            }
        }
        return out.distinct()
    }

    /** 診斷用：這次到底讀的是共享目錄還是內置 assets（寫進日誌方便排查「改了為啥沒生效」）。 */
    fun describe(context: Context, name: String): String {
        val base = normalizeName(name)
        dictFile(base)?.let { return "file:${it.path}" }
        return "assets:rime/$base$DICT_SUFFIX"
    }
}
