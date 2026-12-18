package com.hazukieq.hkrime.core.twelvekey

import android.content.Context
import com.hazukieq.hkrime.core.HkrimeDictSource
import timber.log.Timber
import java.util.HashMap

/**
 * 12 鍵（hakka_jiugong）的 preedit 還原。
 *
 * 這套方案的輸入是「12 鍵碼」（a/e/i/5/4/7/3/8/9/1/y/w），一個碼對應多個字母，
 * 所以 schema 裡的 preedit_format 沒法可靠地反推拼音（a 可能是 a/b/c…）。
 * 這裡改成：用 hakka.dict.yaml 的 700 個音節反推「碼 → 音節」表，再把打進來的碼串
 * 切成最可能的音節串；切不出來就回傳 null，維持原本的 preedit。
 */
object TwelveKeyPreedit {
    private class Entry(val syllable: String, val freq: Int)

    private val table = HashMap<String, Entry>()

    /** 段碼 → 所有匹配音節（精確 + 簡拼前綴），供「分詞後按段選字」使用。 */
    private val codeToSyllables = HashMap<String, MutableList<Entry>>()

    /** 音節 → 該讀音的字（字典順序去重）。 */
    private val syllableToChars = LinkedHashMap<String, MutableList<String>>()

    /** 單字 → 音節（取字典裡第一次出現的讀音），用來在歧義時對齊第一個候選字。 */
    private val charTable = HashMap<String, String>()
    /**
     * 原始聯想計數以首音節與第二音節首字母關聯詞面。
     * 帶讀音條目直接解析；無讀音詞表可用 charTable 反推。面板對外標題仍用具體完整音節。
     */
    private val assocWords = HashMap<String, LinkedHashMap<String, Int>>()

    /**
     * 引擎編譯導出的語音學規格（單一事實源：suffix_only / initial_only_tokens / multigraphs）。
     * 離線 JVM 單測未啟動引擎時默認使用 [com.hazukieq.hkrime.core.multikey.PhonologySpec.DEFAULT_HAKKA]。
     */
    @Volatile
    private var activePhonology: com.hazukieq.hkrime.core.multikey.PhonologySpec =
        com.hazukieq.hkrime.core.multikey.PhonologySpec.DEFAULT_HAKKA

    @JvmStatic
    fun updatePhonology(spec: com.hazukieq.hkrime.core.multikey.PhonologySpec) {
        val next = if (spec.present) spec else com.hazukieq.hkrime.core.multikey.PhonologySpec.DEFAULT_HAKKA
        if (next == activePhonology) return
        activePhonology = next
        tokenCodeCache.clear()
        if (syllableSet.isNotEmpty()) rebuildVariantTrie()
    }

    /**
     * 後綴音節僅允許詞尾，不能作第一段或中間段簡拼。
     */
    internal val SUFFIX_ONLY_SYLLABLES: Set<String>
        get() = activePhonology.suffixOnly.ifEmpty { setOf("r") }

    internal fun isSuffixOnlySyllable(syllable: String): Boolean = activePhonology.isSuffixOnly(syllable)

    /** 客家話音節集合（由主詞典「字→讀音」建立）；詞表解析只認集合內的音節。 */
    private val syllableSet = HashSet<String>()

    /** 音節 → 主詞典詞頻（音節排序用）。 */
    private val syllableFreq = HashMap<String, Int>()
    private val syllableWeightSum = HashMap<String, Long>()

    /** 標準音節集（assets/rime/hakka_syllables.txt）；只用於「整串是否完整音節」判定。 */
    private val standardSyllables = LinkedHashSet<String>()

    /** 標準音節集的碼 → 完整音節（`gia` 不在主詞典但標準集有，`iia` 必須視為完整音節）。 */
    private val standardSyllableCodes = HashSet<String>()
    private val standardNonSuffixCodes = HashSet<String>()

    /**
     * 按第一音節和第二音節建立精確聯想索引，避免每鍵全表掃描或拆分字串。
     */
    @Volatile
    private var assocByFirst: Map<String, Map<String, List<String>>> = emptyMap()

    private class SyllableTrieNode {
        val children = arrayOfNulls<SyllableTrieNode>(26)
        var exactMain: ArrayList<Entry>? = null
        var exactUniverseNonSuffix: Boolean = false
        var exactUniverseAny: Boolean = false
        var isAtomicOnset: Boolean = false
    }

    @Volatile
    private var variantTrieRoot: SyllableTrieNode = SyllableTrieNode()

    @Volatile
    private var validInitialUnits: Set<String> = emptySet()

    @Volatile
    private var syllablesByInitialMap: Map<String, List<String>> = emptyMap()

    // [hkrime] 會話動態按鍵句柄映射（handleChar -> 鍵面音素集合，零 schema xlit 硬編碼）
    @Volatile
    private var activeTokenBindings: Map<Char, List<String>> = emptyMap()
    @Volatile
    private var sortedTokenAtoms: List<Pair<String, Char>> = emptyList()
    @Volatile
    private var tokenLettersByHandle: Map<Char, String> = emptyMap()
    @Volatile
    private var tokenCodeCache: java.util.concurrent.ConcurrentHashMap<String, String> =
        java.util.concurrent.ConcurrentHashMap()

    internal fun updateTokenBindings(bindings: Map<Char, List<String>>) {
        com.hazukieq.hkrime.core.multikey.MultiKeyTokenBindings.update(bindings)
        if (bindings.isEmpty()) {
            if (activeTokenBindings.isEmpty()) return
            activeTokenBindings = emptyMap()
            sortedTokenAtoms = emptyList()
            tokenLettersByHandle = emptyMap()
            tokenCodeCache = java.util.concurrent.ConcurrentHashMap()
            return
        }
        val copy = LinkedHashMap<Char, List<String>>(bindings.size)
        val atomsList = ArrayList<Pair<String, Char>>(bindings.size * 3)
        val lettersMap = HashMap<Char, String>(bindings.size * 2)
        bindings.forEach { (handle, rawTokens) ->
            val clean = rawTokens.filter { it.isNotEmpty() }.distinct()
            if (clean.isNotEmpty()) {
                copy[handle] = clean
                lettersMap[handle] = clean.joinToString("")
                clean.forEach { tok -> atomsList.add(tok to handle) }
            }
        }
        if (copy == activeTokenBindings) return
        // 多字母聲母單元（th / nz / ng）必須優先於單字母（t / n）
        atomsList.sortWith(compareByDescending<Pair<String, Char>> { it.first.length }.thenBy { it.first })
        activeTokenBindings = copy
        sortedTokenAtoms = atomsList
        tokenLettersByHandle = lettersMap
        tokenCodeCache = java.util.concurrent.ConcurrentHashMap()
    }

    internal fun hasTokenBindings(): Boolean = activeTokenBindings.isNotEmpty()

    internal fun tokenBindingsSnapshot(): Map<Char, List<String>> = activeTokenBindings

    internal fun isBoundHandle(c: Char): Boolean = c in activeTokenBindings

    internal fun fallbackTokenLetter(codeChar: Char): String {
        val tokens = activeTokenBindings[codeChar] ?: return codeChar.toString()
        val vowels = TwelveKeyTuning.VOWEL_LETTERS
        return tokens.firstOrNull { it.length == 1 && it[0] in vowels } ?: tokens.first()
    }

    private fun tokensForHandle(c: Char): List<String> =
        activeTokenBindings[c] ?: listOf(c.toString())

    private fun spellingVariants(syllable: String): List<String> = listOf(syllable)

    private fun matchStepsNextChars(
        variant: String,
        steps: List<List<String>>,
        stepIdx: Int,
        pos: Int,
        exact: Boolean,
        outNext: MutableSet<Char>?,
    ): Boolean {
        if (stepIdx == steps.size) {
            if (exact) return pos == variant.length
            if (pos < variant.length) {
                outNext?.add(variant[pos])
                return true
            }
            return false
        }
        var any = false
        for (tok in steps[stepIdx]) {
            if (tok.isEmpty()) continue
            if (pos > 0 && (tok.length > 1 || isInitialOnlyToken(tok))) continue
            if (variant.startsWith(tok, pos)) {
                if (pos > 0 && variant.substring(0, pos + tok.length) in activePhonology.initialOnlyTokens) continue
                if (matchStepsNextChars(variant, steps, stepIdx + 1, pos + tok.length, exact, outNext)) {
                    any = true
                    if (exact) return true
                }
            }
        }
        return any
    }

    private fun matchesStepsExact(syllable: String, steps: List<List<String>>): Boolean =
        spellingVariants(syllable).any { v -> matchStepsNextChars(v, steps, 0, 0, exact = true, null) }

    private fun prefixStepNextChars(syllable: String, steps: List<List<String>>): Set<Char> {
        val next = LinkedHashSet<Char>(2)
        spellingVariants(syllable).forEach { v ->
            matchStepsNextChars(v, steps, 0, 0, exact = false, next)
        }
        return next
    }

    /** 由引擎 `phonology.constraints.initial_only_tokens` 聲明的聲母專用 token（如客語 `nz`/`ng`/`th`），僅允許音節首、嚴禁作韻尾。 */
    private fun isInitialOnlyToken(tok: String): Boolean = activePhonology.isInitialOnlyToken(tok)

    private fun encodeByBindings(syllable: String): String {
        tokenCodeCache[syllable]?.let { return it }
        val s = canonicalSpelling(syllable)
        val atoms = sortedTokenAtoms
        val sb = StringBuilder(s.length)
        var i = 0
        while (i < s.length) {
            var matchedHandle: Char? = null
            var matchedLen = 1
            for ((tok, handle) in atoms) {
                if (i > 0 && isInitialOnlyToken(tok)) continue
                if (s.startsWith(tok, i)) {
                    matchedHandle = handle
                    matchedLen = tok.length
                    break
                }
            }
            sb.append(matchedHandle ?: '?')
            i += matchedLen
        }
        val encoded = sb.toString()
        tokenCodeCache[syllable] = encoded
        return encoded
    }

    /**
     * 碼位 → 該鍵能作音節首字母的字母（**非末鍵**版，已排除元音與後綴 `r`）。
     *
     * 給面板 `INITIAL_COMBO` 源用：`ia8` 每鍵各取一個首字母組成「g·b / h·c…」通配組合，
     * 再按組合去詞表找具體讀音（行標題仍是 `gang bung` 這種真音節）。
     * 用 [TwelveKeyTuning.INITIAL_COMBO_PATTERN_LIMIT] 封頂組合數，避免 2^k 爆炸。
     */
    @Volatile
    private var initialUnitsByCode: Map<Char, List<String>> = emptyMap()

    /** 同 [initialUnitsByCode]，但**允許末鍵**貢獻後綴音節首字母（`r`）。 */
    @Volatile
    private var initialUnitsByCodeLast: Map<Char, List<String>> = emptyMap()

    // ---- 只讀診斷（性能門禁 PerfGate / 單測用）----
    fun debugSyllableCount(): Int = table.size
    fun debugCodeCount(): Int = codeToSyllables.size
    fun debugCharFreqCount(): Int = charFreq.size
    fun debugCharRankCount(): Int = charRank.size
    fun debugAssocReady(): Boolean = assocReady

    /** 詞表索引是否已就緒（詞表在後台線程載入，沒就緒時面板只是暫時沒有聯想詞行）。 */
    @Volatile
    private var assocReady = false

    /** 聯想詞索引版本：後台載入完成後 +1，輸入法用它讓候選快照緩存失效。 */
    @Volatile
    var assocGeneration: Int = 0
        private set

    /**
     * 單字 → 通用頻度（由詞表統計生成，見 assets/rime/hakka_char_freq.txt）。
     *
     * 展開面板「音節 → 漢字」列表用來把常用字排前、生僻字排後；詞典本身沒有 weight，
     * 只能靠詞表統計的出現次數當代理指標。
     */
    private val charFreq = HashMap<String, Int>()

    /**
     * 單字 → 權威字頻（來自 rime-ice 的《通用規範漢字表》8105 字表語料權重，
     * 見 assets/rime/hakka_char_rank.txt）。
     *
     * 詞表統計在客家話詞表裡覆蓋不全，且同為生僻字時次序也不可靠；
     * 這裡用「已發布的高頻字表」當硬排序依據：不在 8105 字表裡的字權重為 0（視為生僻）。
     */
    private val charRank = HashMap<Int, Int>()

    /**
     * 單字 → 綜合通用頻度分（0..10000），見 [generalScore]。
     *
     * 由兩份表各自換算成百分位後取較大值：在**任一**領域裡常見的字都排在前面
     * （客家話詞表覆蓋不到的普通話常用字、8105 表覆蓋不到的方言字都不會被埋掉）。
     */
    private val generalScores = HashMap<Int, Int>()

    /** 單次 `syllablesForSegment` 的默認總上限（集中在 [TwelveKeyTuning.MAX_SYLLABLES_TOTAL]）。 */
    private const val MAX_SYLLABLES_TOTAL = TwelveKeyTuning.MAX_SYLLABLES_TOTAL

    private val initStarted = java.util.concurrent.atomic.AtomicBoolean(false)
    @Volatile
    var isCoreReady: Boolean = false
        private set
    private val coreLatch = java.util.concurrent.CountDownLatch(1)

    /** 異步在後台線程載入固定標準音節集與單字表（優先命中指紋二進制緩存），絕不阻塞主線程冷啟動。 */
    fun initAsync(context: Context) {
        if (!initStarted.compareAndSet(false, true)) return
        val appContext = context.applicationContext
        Thread({
            try {
                runCatching { loadCore(appContext) }
                    .onFailure { Timber.w(it, "TwelveKeyPreedit: load dict failed") }
            } finally {
                isCoreReady = true
                coreLatch.countDown()
            }
        }, "twelvekey-init").apply {
            isDaemon = true
            start()
        }
    }

    /** 同步載入（僅供明確需要同步就緒的調用方或測試使用）。 */
    fun init(context: Context) {
        if (!initStarted.compareAndSet(false, true)) return
        val appContext = context.applicationContext
        try {
            runCatching { loadCore(appContext) }
                .onFailure { Timber.w(it, "TwelveKeyPreedit: load dict failed") }
        } finally {
            isCoreReady = true
            coreLatch.countDown()
        }
    }

    /** 後台候選構建線程調用：若字表仍在異步載入中則短暫等待完成，避免並發讀到半初始化表。 */
    fun awaitCoreReady(timeoutMs: Long = 1500L) {
        if (isCoreReady || !initStarted.get()) return
        runCatching {
            coreLatch.await(timeoutMs, java.util.concurrent.TimeUnit.MILLISECONDS)
        }
    }

    private const val CORE_CACHE_FILE = "twelvekey_core_v2.bin"
    private const val CORE_CACHE_MAGIC = 0x484B5043 // "HKPC"
    private const val CORE_CACHE_VERSION = 4

    private fun coreCacheFingerprint(context: Context): String {
        val sb = StringBuilder(256)
        sb.append("v").append(CORE_CACHE_VERSION).append('|')
        sb.append(HkrimeDictSource.describe(context, MAIN_DICT)).append('|')
        val prefs = runCatching { com.hazukieq.hkrime.data.AppPrefs.defaultInstance().conf }.getOrNull()
        val dirs = listOfNotNull(prefs?.userDataDir, prefs?.sharedDataDir).distinct()
        val names = listOf(
            "$MAIN_DICT.tsv",
            "hakka_char_freq.txt",
            "hakka_char_rank.txt",
            "hakka_syllables.txt",
            "hakka_words.tsv",
        )
        for (name in names) {
            var matched = false
            for (dir in dirs) {
                val layered = java.io.File(dir, "dicts/$name")
                val f = if (layered.isFile) layered else java.io.File(dir, name)
                if (f.isFile) {
                    sb.append(name).append(':').append(f.length()).append(':').append(f.lastModified()).append('|')
                    matched = true
                    break
                }
            }
            if (!matched) sb.append(name).append(":asset|")
        }
        return sb.toString()
    }

    private fun tryLoadCoreCache(context: Context, fingerprint: String): HashMap<String, Int>? {
        val cacheFile = java.io.File(context.cacheDir, CORE_CACHE_FILE)
        if (!cacheFile.isFile) return null
        val t0 = System.nanoTime()
        return try {
            java.io.DataInputStream(java.io.BufferedInputStream(java.io.FileInputStream(cacheFile), 32768)).use { dis ->
                if (dis.readInt() != CORE_CACHE_MAGIC || dis.readInt() != CORE_CACHE_VERSION) return null
                if (dis.readUTF() != fingerprint) return null
                val countsSize = dis.readInt()
                val counts = HashMap<String, Int>((countsSize * 4) / 3 + 1)
                repeat(countsSize) {
                    counts[dis.readUTF()] = dis.readInt()
                }
                val s2cSize = dis.readInt()
                syllableToChars.clear()
                repeat(s2cSize) {
                    val syl = dis.readUTF()
                    val n = dis.readInt()
                    val list = ArrayList<String>(n)
                    repeat(n) { list.add(dis.readUTF()) }
                    syllableToChars[syl] = list
                }
                val ctSize = dis.readInt()
                charTable.clear()
                repeat(ctSize) {
                    charTable[dis.readUTF()] = dis.readUTF()
                }
                val cfSize = dis.readInt()
                charFreq.clear()
                repeat(cfSize) {
                    charFreq[dis.readUTF()] = dis.readInt()
                }
                val crSize = dis.readInt()
                charRank.clear()
                repeat(crSize) {
                    charRank[dis.readInt()] = dis.readInt()
                }
                val ssSize = dis.readInt()
                standardSyllables.clear()
                repeat(ssSize) {
                    standardSyllables.add(dis.readUTF())
                }
                val swSize = dis.readInt()
                syllableWeightSum.clear()
                repeat(swSize) {
                    syllableWeightSum[dis.readUTF()] = dis.readLong()
                }
                Timber.i(
                    "TwelveKeyPreedit: binary cache hit (%d KB) in %dms",
                    cacheFile.length() / 1024,
                    (System.nanoTime() - t0) / 1_000_000,
                )
                counts
            }
        } catch (t: Throwable) {
            Timber.w(t, "TwelveKeyPreedit: binary cache corrupt, rebuilding")
            syllableToChars.clear()
            charTable.clear()
            charFreq.clear()
            charRank.clear()
            standardSyllables.clear()
            runCatching { cacheFile.delete() }
            null
        }
    }

    private fun saveCoreCache(context: Context, fingerprint: String, counts: Map<String, Int>) {
        val cacheFile = java.io.File(context.cacheDir, CORE_CACHE_FILE)
        val tmpFile = java.io.File(context.cacheDir, "$CORE_CACHE_FILE.tmp")
        runCatching {
            java.io.DataOutputStream(java.io.BufferedOutputStream(java.io.FileOutputStream(tmpFile), 32768)).use { dos ->
                dos.writeInt(CORE_CACHE_MAGIC)
                dos.writeInt(CORE_CACHE_VERSION)
                dos.writeUTF(fingerprint)
                dos.writeInt(counts.size)
                for ((k, v) in counts) {
                    dos.writeUTF(k)
                    dos.writeInt(v)
                }
                dos.writeInt(syllableToChars.size)
                for ((syl, list) in syllableToChars) {
                    dos.writeUTF(syl)
                    dos.writeInt(list.size)
                    for (ch in list) dos.writeUTF(ch)
                }
                dos.writeInt(charTable.size)
                for ((k, v) in charTable) {
                    dos.writeUTF(k)
                    dos.writeUTF(v)
                }
                dos.writeInt(charFreq.size)
                for ((k, v) in charFreq) {
                    dos.writeUTF(k)
                    dos.writeInt(v)
                }
                dos.writeInt(charRank.size)
                for ((k, v) in charRank) {
                    dos.writeInt(k)
                    dos.writeInt(v)
                }
                dos.writeInt(standardSyllables.size)
                for (s in standardSyllables) dos.writeUTF(s)
                dos.writeInt(syllableWeightSum.size)
                for ((k, v) in syllableWeightSum) {
                    dos.writeUTF(k)
                    dos.writeLong(v)
                }
            }
            if (!tmpFile.renameTo(cacheFile)) {
                tmpFile.copyTo(cacheFile, overwrite = true)
                tmpFile.delete()
            }
        }.onFailure {
            runCatching { tmpFile.delete() }
            Timber.w(it, "TwelveKeyPreedit: save binary cache failed")
        }
    }

    private fun loadCore(context: Context) {
        val fingerprint = coreCacheFingerprint(context)
        val cachedCounts = tryLoadCoreCache(context, fingerprint)
        if (cachedCounts != null && cachedCounts.isNotEmpty()) {
            finishLoading(cachedCounts)
            return
        }
        // 主詞典優先從實際用戶目錄讀取，缺失時回退 assets。
        val t0 = System.nanoTime()
        var counts = loadDictLines(HkrimeDictSource.body(context, MAIN_DICT).asSequence())
        if (counts.isEmpty()) {
            // 共享目錄那份讀到了卻解析不出音節（文件半截/格式壞了）：退回 APK 內置字典，
            // 否則段組/讀音/聯想詞會整片消失，比「看不到新詞」糟得多。
            Timber.e("TwelveKeyPreedit: shared dict unusable, falling back to assets")
            runCatching {
                val stream = runCatching { context.assets.open("rime/dicts/$MAIN_DICT.tsv") }.getOrNull()
                    ?: context.assets.open("rime/$MAIN_DICT.tsv")
                stream.bufferedReader(Charsets.UTF_8)
                    .use { r -> counts = loadDictLines(r.readLines().asSequence()) }
            }.onFailure { Timber.w(it, "TwelveKeyPreedit: assets dict fallback failed") }
        }
        Timber.i(
            "TwelveKeyPreedit: dict=%s lines=%d load=%dms",
            HkrimeDictSource.describe(context, MAIN_DICT),
            counts.size,
            (System.nanoTime() - t0) / 1_000_000,
        )
        // 通用字頻（可選資源，缺失不影響主流程）
        runCatching {
            HkrimeDictSource.textLines(context, "hakka_char_freq.txt")?.let { lines ->
                loadCharFreqLines(lines.asSequence())
            }
            Timber.i("TwelveKeyPreedit: charFreq=%d", charFreq.size)
        }.onFailure { Timber.w(it, "TwelveKeyPreedit: load char freq failed") }

        // 權威字頻（可選資源；缺失時退回只用詞表統計）
        runCatching {
            HkrimeDictSource.textLines(context, "hakka_char_rank.txt")?.let { lines ->
                loadCharRankLines(lines.asSequence())
            }
            Timber.i("TwelveKeyPreedit: charRank=%d", charRank.size)
        }.onFailure { Timber.w(it, "TwelveKeyPreedit: load char rank failed") }

        // 固定標準音節集（權威音集 hakka_syllables.txt）：不再靠詞典動態猜測合法音節，
        // 確保標準集內全部音節固定可用；主詞典與進口詞典僅補充單字表與字頻排序。
        runCatching {
            HkrimeDictSource.textLines(context, "hakka_syllables.txt")?.let { lines ->
                loadStandardSyllableLines(lines.asSequence())
            }
            Timber.i("TwelveKeyPreedit: fixedStandardSyllables=%d", standardSyllables.size)
        }.onFailure { Timber.w(it, "TwelveKeyPreedit: load standard syllables failed") }

        // 進口詞典（尤其 hakka_words）的單字讀音並入單字表
        runCatching {
            val names = HkrimeDictSource.namesWithImports(context, SCHEMA_ID)
                .filter { it != MAIN_DICT && it != "hakka_general" }
            val allowed = standardSyllables
            var merged = 0
            names.forEach { name ->
                val extra = HkrimeDictSource.useBodyLines(context, name, maxBytes = MAX_IMPORT_DICT_BYTES) { seq ->
                    loadDictLines(seq.take(MAX_APP_WORD_LINES))
                } ?: return@forEach
                merged++
                extra.forEach { (syllable, count) ->
                    if (allowed.isEmpty() || syllable in allowed) {
                        counts[syllable] = (counts[syllable] ?: 0) + count
                    }
                }
            }
            Timber.i("TwelveKeyPreedit: merged imports=%d/%d", merged, names.size)
        }.onFailure { Timber.w(it, "TwelveKeyPreedit: merge import dicts failed") }

        // 以固定標準音節集為最終音節邊界：標準集內全部音節固定保留，非標準拼寫自動排除。
        if (standardSyllables.isNotEmpty()) {
            val fixedCounts = HashMap<String, Int>((standardSyllables.size * 4) / 3 + 1)
            for (syl in standardSyllables) {
                fixedCounts[syl] = counts[syl] ?: 1
            }
            counts = fixedCounts
        }
        finishLoading(counts)
        if (counts.isNotEmpty()) {
            saveCoreCache(context, fingerprint, counts)
        }
    }

    /** 客語方案 ID 與主單字表（`hakka_chars.tsv`）。 */
    private const val SCHEMA_ID = "hakka"
    private const val MAIN_DICT = "hakka_chars"

    /** App 側流式掃描進口詞典的單文件大小上限（1 MB）；超過即視為引擎側大詞表，避免 OOM 與 GC 卡死。 */
    internal const val MAX_IMPORT_DICT_BYTES = 1L * 1024 * 1024

    /** App 側所有進口詞典合計最多解析條目上限，防止多張中型詞表疊加撐爆 Java 堆。 */
    internal const val MAX_APP_WORD_LINES = 30_000

    internal fun loadDictLines(lines: Sequence<String>): HashMap<String, Int> {
        val counts = HashMap<String, Int>()
        lines.forEach { raw ->
            if (raw.isBlank() || raw.startsWith("#")) return@forEach
            val tab = raw.indexOf('\t')
            if (tab < 0) return@forEach
            val ch = raw.substring(0, tab).trim()
            // 只取讀音欄與權重欄（`char\tsyl\tweight`），累加每個音節的詞典總權重供左列同鍵長排序。
            val restParts = raw.substring(tab + 1).split('\t')
            val syllable = restParts[0].trim()
            val entryWeight = restParts.getOrNull(1)?.trim()?.toLongOrNull() ?: 1L
            if (ch.length == 1) {
                charTable.putIfAbsent(ch, syllable)
                val chars = syllableToChars.getOrPut(syllable) { ArrayList() }
                if (!chars.contains(ch)) chars.add(ch)
            }
            if (syllable.isNotEmpty() && syllable.all { it in 'a'..'z' }) {
                counts[syllable] = (counts[syllable] ?: 0) + 1
                if (ch.length == 1) {
                    syllableWeightSum[syllable] = (syllableWeightSum[syllable] ?: 0L) + entryWeight
                }
            }
        }
        return counts
    }

    internal fun loadCharFreqLines(lines: Sequence<String>) {
        lines.forEach { raw ->
            if (raw.isEmpty() || raw.startsWith("#")) return@forEach
            val tab = raw.indexOf('\t')
            if (tab <= 0) return@forEach
            val ch = raw.substring(0, tab)
            val v = raw.substring(tab + 1).trim().toIntOrNull() ?: return@forEach
            if (ch.length == 1) charFreq[ch] = v
        }
    }

    internal fun loadCharRankLines(lines: Sequence<String>) {
        lines.forEach { raw ->
            if (raw.isEmpty() || raw.startsWith("#")) return@forEach
            val tab = raw.indexOf('\t')
            if (tab <= 0) return@forEach
            val ch = raw.substring(0, tab)
            val v = raw.substring(tab + 1).trim().toIntOrNull() ?: return@forEach
            // 8105 表含 205 個擴展 B 區字（UTF-16 佔兩個 char），按碼點存取
            if (ch.isNotEmpty() && Character.codePointCount(ch, 0, ch.length) == 1) {
                charRank[ch.codePointAt(0)] = v
            }
        }
    }

    /**
     * 詞表行 → 兩字詞聯想索引（測試可單獨餵 fixture）。
     *
     * 只收「長度 2、全 CJK」的詞；讀音取 [charTable] 的單字首讀音，缺失就跳過。
     */
    internal fun loadWordLines(lines: Sequence<String>) {
        lines.forEach { raw ->
            val line = raw.trim().removeSuffix("\r")
            if (line.isEmpty() || line.startsWith("#")) return@forEach
            val tab = line.indexOf('\t')
            val word = (if (tab >= 0) line.substring(0, tab) else line).trim()
            if (word.isEmpty()) return@forEach
            // 帶權重詞條僅第二欄是讀音，避免把第三欄權重拼入音節。
            val reading = if (tab >= 0) line.substring(tab + 1).split('\t')[0].trim() else ""
            // 純詞表的多字詞（3~6 個 CJK）逐字反推首讀音，建首字母組合索引。
            // 兩字詞仍走 assocWords 的聯想索引；這裡只補組合行需要的長詞。
            val syllables = if (reading.isNotEmpty()) {
                reading.split(' ', '\u3000')
                    .map { it.trim() }
                    .filter { it.isNotEmpty() && it.all(Char::isLetter) }
            } else {
                if (word.length < 2) return@forEach
                val r1 = charTable[word.substring(0, 1)] ?: return@forEach
                val r2 = charTable[word.substring(1, 2)] ?: return@forEach
                listOf(r1, r2)
            }
            // 此處按詞長過濾至少兩音節條目；面板分檔另以 reading token 數判斷。
            if (syllables.size < 2) return@forEach
            // 只認**客家話音節集合**裡的音節：目錄裡可能還有 luna_pinyin 這類別的方案詞表
            // （`例行 → li xing`），把它們當音節用會讓面板長出根本不是客家話的聯想行。
            // 主詞典沒載入（syllableSet 為空，例如單測只餵詞表）時跳過校驗。
            if (syllableSet.isNotEmpty() && syllables.any { it !in syllableSet }) return@forEach
            val r1 = syllables[0]
            val r2 = syllables[1]
            if (r1.isEmpty() || r2.isEmpty()) return@forEach
            // 漢字詞收 2~4 字；其它詞條依含字元與顯式讀音條件過濾。
            val cjkOnly = word.all { isCjk(it) }
            if (cjkOnly && word.length !in 2..4) return@forEach
            if (!cjkOnly && word.length !in 1..16) return@forEach
            val key = "$r1|$r2"
            val bucket = assocWords.getOrPut(key) { LinkedHashMap() }
            bucket[word] = (bucket[word] ?: 0) + 1
        }
    }

    /**
     * 讀音 → 完整碼串（`lin gi jit dung` → `5i4ii8i9e34i`）。
     *
     * 供索引與診斷使用；實際消費範圍由候選綁定的原碼跨度決定。
     */
    internal fun codeOfReading(reading: String): String {
        val tokens = reading.split(' ', '\u3000').filter { it.isNotEmpty() }
        if (tokens.isEmpty()) return ""
        val sb = StringBuilder()
        tokens.forEach { token ->
            val code = codeOf(token)
            if (code.isEmpty()) return ""
            sb.append(code)
        }
        return sb.toString()
    }

    /**
     * 單測用：清空已載入的詞表資料（聯想索引）。
     */
    internal fun clearWordDataForTest() {
        assocWords.clear()
        assocByFirst = emptyMap()
        assocReady = false
    }

    /** 詞表載入完後把索引整理成「按熱度降序」的列表，避免每次查詢都排序。 */
    internal fun finishWordIndex() {
        assocWords.values.forEach { bucket ->
            // 先按熱度取有限候選，再對保留結果按字典序顯示。
            val sorted = bucket.entries
                .sortedWith(compareByDescending<Map.Entry<String, Int>> { it.value }.thenBy { it.key })
                .map { it.key }
            bucket.clear()
            sorted.forEachIndexed { i, word -> bucket[word] = sorted.size - i }
        }
        // 建查詢索引：第一音節 → (第二音節 → 已排序詞列表)；先建好再整體替換，
        // 避免後台線程寫、按鍵線程讀同一個 Map 造成併發修改。
        val index = HashMap<String, LinkedHashMap<String, List<String>>>()
        assocWords.forEach { (key, bucket) ->
            val sep = key.indexOf('|')
            if (sep <= 0 || sep >= key.length - 1) return@forEach
            val first = key.substring(0, sep)
            val second = key.substring(sep + 1)
            if (second.isEmpty()) return@forEach
            index.getOrPut(first) { LinkedHashMap() }[second] = bucket.keys.toList()
        }
        assocByFirst = index
        assocReady = index.isNotEmpty()
        assocGeneration++
    }

    private fun isCjk(ch: Char): Boolean {
        val code = ch.code
        return code in 0x3400..0x4DBF || code in 0x4E00..0x9FFF
    }

    /**
     * 第一段固定音節，第二段按首字母集合選具體音節。
     * 每讀音最多 limitPerReading 詞，先按熱度取 maxReadings 行，再按讀音顯示。
     */
    fun associatedByReading(
        syllable: String,
        initials: Collection<Char>,
        limitPerReading: Int = 6,
        maxReadings: Int = 4,
    ): List<Pair<String, List<String>>> {
        if (initials.isEmpty() || !assocReady) return emptyList()
        val bySecond = assocByFirst[syllable] ?: return emptyList()
        val rows = ArrayList<Pair<String, List<String>>>(bySecond.size)
        bySecond.forEach { (second, words) ->
            if (second.isEmpty() || second[0] !in initials) return@forEach
            // 先按熱度取前 N 條，再按詞面字典序顯示
            rows.add(second to words.take(limitPerReading).sorted())
        }
        // 先按熱度截斷到 maxReadings，再按讀音字典序顯示。
        val chosen = rows.sortedByDescending { it.second.size }.take(maxReadings)
        return chosen.sortedBy { it.first }
    }

    /**
     * 計算碼位可覆蓋的音節數，供面板選擇普通 16 或豐富鍵 24 的音節配額。
     */
    fun syllableCountForCode(code: String): Int {
        if (code.isEmpty()) return 0
        if (hasTokenBindings()) {
            val steps = code.map { tokensForHandle(it) }
            val seen = HashSet<String>()
            var n = 0
            for (node in walkSteps(steps)) {
                collectSubtreeUnique(node, seen) { n++ }
            }
            return n
        }
        var n = 0
        codeToSyllables.forEach { (syllableCode, list) ->
            if (syllableCode == code || syllableCode.startsWith(code)) n += list.size
        }
        return n
    }

    /** 碼段的所有可能「下一個音節首字母」（去重、保持輪轉順序），用於決定列哪幾行聯想詞。 */
    fun initialsForPrefix(code: String, limit: Int = 2): List<Char> {
        if (code.isEmpty()) return emptyList()
        if (hasTokenBindings()) {
            val steps = code.map { tokensForHandle(it) }
            val weightByInitial = LinkedHashMap<Char, Int>()
            val seen = HashSet<String>()
            for (node in walkSteps(steps)) {
                collectSubtreeUnique(node, seen) { e ->
                    val initial = e.syllable.firstOrNull() ?: return@collectSubtreeUnique
                    weightByInitial[initial] = (weightByInitial[initial] ?: 0) + e.freq
                }
            }
            return weightByInitial.entries
                .sortedByDescending { it.value }
                .map { it.key }
                .take(limit)
        }
        // 按「音節首字母」聚合前綴匹配到的音節（按詞典字數加權排序）；不要從
        // syllablesForSegment 前 N 條裡找——那種取法可能前 8 條全是同一首字母。
        val weightByInitial = LinkedHashMap<Char, Int>()
        codeToSyllables.forEach { (syllableCode, list) ->
            // 包含精確碼命中的首字母，確保單碼完整音節參與候選。
            if (syllableCode.length < code.length || !syllableCode.startsWith(code)) return@forEach
            list.forEach { entry ->
                val initial = entry.syllable.firstOrNull() ?: return@forEach
                weightByInitial[initial] = (weightByInitial[initial] ?: 0) + entry.freq
            }
        }
        return weightByInitial.entries
            .sortedByDescending { it.value }
            .map { it.key }
            .take(limit)
    }

    /**
     * 音節的首字母單元：`th`/`ng`/`nz` 是**組合聲母**（引擎也按整段簡拼），不得拆成 t/h。
     * 其餘音節取首字母；元音開頭的音節回傳元音本身（由調用方排除）。
     */
    internal fun initialUnit(syllable: String): String = when {
        syllable.isEmpty() -> ""
        syllable.startsWith("th") -> "th"
        syllable.startsWith("ng") -> "ng"
        syllable.startsWith("nz") -> "nz"
        else -> syllable.first().toString()
    }

    /** 由音節集合重建「碼位 → 可作首字母的單元」索引（[finishLoading] 後呼叫一次）。 */
    private fun rebuildInitialLetters() {
        val normal = HashMap<Char, MutableSet<String>>()
        val last = HashMap<Char, MutableSet<String>>()
        val vowels = TwelveKeyTuning.VOWEL_LETTERS
        val validInitials = HashSet<String>(32)
        syllableSet.forEach { syllable ->
            val unit = initialUnit(syllable)
            if (unit.isEmpty()) return@forEach
            validInitials.add(unit)
            if (unit.length == 1 && unit[0] in vowels) return@forEach
            val suffixOnly = isSuffixOnlySyllable(syllable)
            val code = codeOf(syllable).firstOrNull() ?: return@forEach
            if (!suffixOnly) normal.getOrPut(code) { LinkedHashSet() }.add(unit)
            last.getOrPut(code) { LinkedHashSet() }.add(unit)
        }
        validInitialUnits = validInitials
        initialUnitsByCode = normal.mapValues { it.value.sorted() }
        initialUnitsByCodeLast = last.mapValues { it.value.sorted() }
    }

    /**
     * 返回輸入前綴已完成的音節，如 8e99 的 ze/zet。
     * 供聯想查詢精確定位第二音節，未命中時由調用方回退首字母查詢。
     */
    internal fun syllablesCompletingPrefix(code: String): List<String> {
        if (code.isEmpty()) return emptyList()
        val bestKeyLen = HashMap<String, Int>()
        fun record(syllable: String, consumedKeys: Int) {
            val prev = bestKeyLen[syllable]
            if (prev == null || consumedKeys > prev) {
                bestKeyLen[syllable] = consumedKeys
            }
        }
        if (hasTokenBindings()) {
            val steps = code.map { tokensForHandle(it) }
            val maxLen = minOf(6, steps.size)
            fun walkPrefix(idx: Int, node: SyllableTrieNode) {
                if (idx > 0) {
                    node.exactMain?.forEach { e ->
                        if (e.syllable in syllableSet) record(e.syllable, idx)
                    }
                }
                if (idx >= maxLen) return
                for (tok in steps[idx]) {
                    val next = stepTrieNode(node, tok) ?: continue
                    walkPrefix(idx + 1, next)
                }
            }
            walkPrefix(0, variantTrieRoot)
        } else {
            codeToSyllables.forEach { (syllableCode, list) ->
                if (syllableCode.isEmpty() || !code.startsWith(syllableCode)) return@forEach
                list.forEach { entry -> record(entry.syllable, syllableCode.length) }
            }
        }
        if (bestKeyLen.isEmpty()) return emptyList()
        // 音節推進列排序模式（設置項 `keyboard__left_rail_syllable_sort`，不關聯當前首位聯想詞）：
        // 主序固定按消費鍵長由長到短倒序（4→3→2→1）；同鍵長內部：
        // - `weight`（默認）：按該音節單字詞典總權重（sum_weight）降序 → 收錄字數降序 → 字母序；
        // - `alpha`：按字母序（`a→z`）排列。
        val sortMode = com.hazukieq.hkrime.core.multikey.MultiKeyProfile.currentSyllableSortMode()
        val comparator = if (sortMode == "alpha") {
            compareByDescending<Map.Entry<String, Int>> { it.value }
                .thenBy { it.key }
        } else {
            compareByDescending<Map.Entry<String, Int>> { it.value }
                .thenByDescending { entry -> syllableWeightSum[entry.key] ?: 0L }
                .thenByDescending { entry -> syllableFreq[entry.key] ?: 0 }
                .thenBy { it.key }
        }
        return bestKeyLen.entries.sortedWith(comparator).map { it.key }
    }

    /**
     * 解析完整音節 [syllable] 在 [effectiveCode] 開頭消耗的精確原碼鍵數。
     * 與 [syllablesCompletingPrefix] 同口徑走完整前綴集合，不受分段兜底上限（limit=2/quota）截斷。
     */
    internal fun exactCodeLengthForSyllable(syllable: String, effectiveCode: String): Int? {
        if (syllable.isEmpty() || effectiveCode.isEmpty() || syllable !in syllableSet) return null
        val segLen = effectiveCode.indexOfFirst { it == '\'' || it.isWhitespace() }
            .let { if (it < 0) effectiveCode.length else it }
        if (segLen <= 0) return null
        if (hasTokenBindings()) {
            val steps = (0 until segLen).map { tokensForHandle(effectiveCode[it]) }
            val maxLen = minOf(6, steps.size)
            fun matchAt(idx: Int, node: SyllableTrieNode): Int? {
                if (idx > 0 && node.exactMain?.any { it.syllable == syllable } == true) {
                    return idx
                }
                if (idx >= maxLen) return null
                for (tok in steps[idx]) {
                    val next = stepTrieNode(node, tok) ?: continue
                    matchAt(idx + 1, next)?.let { return it }
                }
                return null
            }
            return matchAt(0, variantTrieRoot)
        }
        val seg = effectiveCode.substring(0, segLen)
        val exact = codeOf(syllable)
        if (exact.isNotEmpty() && seg.startsWith(exact)) return exact.length
        codeToSyllables.forEach { (syllableCode, list) ->
            if (syllableCode.isNotEmpty() && seg.startsWith(syllableCode) && list.any { it.syllable == syllable }) {
                return syllableCode.length
            }
        }
        return null
    }

    /** 首字母集合 → 這些字母打頭的全部音節（字典序、去重）。
     *
     * 面板聯想行（`ASSOC`）用：每個音節只由「該音節首字母」約束，元音不固定。
     * 與 `tools/panel_probe.py` 的 `syllables_by_initials()` 同口徑。
     */
    internal fun syllablesByInitials(initials: Collection<String>): List<String> {
        if (initials.isEmpty()) return emptyList()
        val map = syllablesByInitialMap
        if (initials.size == 1 && map.isNotEmpty()) {
            return map[initials.first()].orEmpty()
        }
        val out = ArrayList<String>()
        val seen = HashSet<String>()
        initials.forEach { initial ->
            val list = map[initial] ?: syllableSet.filter { initialUnit(it) == initial }.sorted()
            list.forEach { syllable ->
                if (seen.add(syllable)) out.add(syllable)
            }
        }
        return out
    }

    /**
     * 某個碼位能作音節首字母的字母（排除元音；後綴 `r` 只在 [isLast] 時出現）。
     *
     * 與 `tools/panel_probe.py` 的 `key_initial_letters()` 同口徑；首字母集合取自
     * 客家話音節集合（主詞典），不讀任何外部資產。
     */
    internal fun keyInitialUnits(codeChar: Char, isLast: Boolean): List<String> {
        if (hasTokenBindings()) {
            val tokens = activeTokenBindings[codeChar]
            if (tokens != null) {
                val vowels = TwelveKeyTuning.VOWEL_LETTERS
                val out = LinkedHashSet<String>(tokens.size)
                tokens.forEach { tok ->
                    if (tok.isEmpty()) return@forEach
                    if (tok.length == 1 && tok[0] in vowels) return@forEach
                    if (!isLast && isSuffixOnlySyllable(tok)) return@forEach
                    if (tok in validInitialUnits || syllableSet.any { initialUnit(it) == tok }) out.add(tok)
                }
                return out.sorted()
            }
        }
        return (if (isLast) initialUnitsByCodeLast else initialUnitsByCode)[codeChar] ?: emptyList()
    }

    /**
     * 每鍵取一個音節首字母的笛卡爾積（`ia8` → `(g|h)(z|j)` 4 組）。
     *
     * [TwelveKeyTuning.INITIAL_COMBO_PATTERN_LIMIT] 是**組合數**上限，不是鍵數上限：
     * `5i4a57` 6 鍵恰好 64 組仍生成，7 鍵以上通常超限 → 整組不生成。
     * 任一鍵沒有任何可用首字母（純元音鍵、`0` 等）也整組不生成。
     */
    internal fun initialCombos(codes: String, initial: String? = null): List<List<String>> {
        val clean = codes.replace("'", "")
        if (clean.isEmpty()) return emptyList()
        var combos: List<List<String>> = listOf(emptyList())
        for ((index, ch) in clean.withIndex()) {
            val units = keyInitialUnits(ch, isLast = index == clean.lastIndex)
                .filter { index != 0 || initial == null || it == initial }
            if (units.isEmpty()) return emptyList()
            combos = combos.flatMap { prefix -> units.map { prefix + it } }
            if (combos.size > TwelveKeyTuning.INITIAL_COMBO_PATTERN_LIMIT) return emptyList()
        }
        return combos
    }

    /** 一個召回首字母模式：純簡拼（每音節一個首字母單元）或「簡拼 + 最後一個完整音節」。 */
    internal data class InitialPattern(val initials: List<String>, val tail: String? = null) {
        val isHybrid: Boolean get() = tail != null
        val key: String get() = initials.joinToString("|") + (tail?.let { "|$it" } ?: "")
    }

    /**
     * 前段各鍵提供一個音節首字母，最後碼段必須是完整音節。
     * 枚舉各切法，完整性由 isSingleSyllable / exact 音節集合判定。
     */
    internal fun initialHybridPatterns(codes: String, initial: String? = null): List<InitialPattern> {
        val clean = codes.replace("'", "")
        if (clean.length < 2) return emptyList()
        val out = ArrayList<InitialPattern>()
        for (k in 1 until clean.length) {
            val suffix = clean.substring(k)
            if (!isSingleSyllable(suffix)) continue
            var prefixes: List<List<String>> = listOf(emptyList())
            var ok = true
            for (i in 0 until k) {
                val letters = keyInitialUnits(clean[i], isLast = false)
                    .filter { i != 0 || initial == null || it == initial }
                if (letters.isEmpty()) { ok = false; break }
                prefixes = prefixes.flatMap { p -> letters.map { p + it } }
                if (prefixes.size > TwelveKeyTuning.INITIAL_COMBO_PATTERN_LIMIT) { ok = false; break }
            }
            if (!ok) continue
            val tails = syllablesForSegment(
                suffix,
                1_000_000,
                exactOnly = true,
                totalLimit = 1_000_000,
                allowSuffixOnly = true,
            )
            for (pre in prefixes) {
                for (tail in tails) out.add(InitialPattern(pre, tail))
            }
        }
        return out
    }

    /**
     * 首字母組合規則 = 純簡拼組合 + 簡拼+完整音節（總數封頂；與腳本同口徑）。
     *
     * 兩類**交錯**排列，不做「純組合全在前」：純詞表的長詞（三/四字）靠純組合就能出詞，
     * 若把它們排滿 [TwelveKeyTuning.INITIAL_COMBO_MAX_ROWS] 行，簡拼+完整音節（如 `b|cam`）
     * 就永遠輪不到，學習詞/長音節聯想會被吞掉。
     */
    internal fun initialPatterns(codes: String, initial: String? = null): List<InitialPattern> {
        val pure = initialCombos(codes, initial).map { InitialPattern(it) }
        val hybrids = initialHybridPatterns(codes, initial)
        val all = ArrayList<InitialPattern>(pure.size + hybrids.size)
        val max = maxOf(pure.size, hybrids.size)
        for (i in 0 until max) {
            if (i < pure.size) all.add(pure[i])
            if (i < hybrids.size) all.add(hybrids[i])
        }
        return if (all.size > TwelveKeyTuning.INITIAL_COMBO_PATTERN_LIMIT) {
            all.subList(0, TwelveKeyTuning.INITIAL_COMBO_PATTERN_LIMIT)
        } else {
            all
        }
    }

    /** 詞典行載入後統一收尾：音節次數 → code 表。 */
    internal fun finishLoading(counts: HashMap<String, Int>) {
        // 可重入：測試會在不同測試類別各自載入一次資源；這裡先把派生表清空再重建，
        // 避免同一個碼位的音節被重複 append（會讓「輪轉取 limit 個」變少）。
        table.clear()
        codeToSyllables.clear()
        // 運行時音節集合取主詞典 counts.keys；標準集資產僅約束腳本與測試。
        syllableSet.clear()
        syllableSet.addAll(counts.keys)
        syllableFreq.clear()
        syllableFreq.putAll(counts)
        counts.forEach { (syllable, freq) ->
            val code = codeOf(syllable)
            val old = table[code]
            if (old == null || old.freq < freq) table[code] = Entry(syllable, freq)
            codeToSyllables.getOrPut(code) { ArrayList() }.add(Entry(syllable, freq))
        }
        buildGeneralScores()
        rebuildInitialLetters()
        rebuildVariantTrie()
        Timber.i("TwelveKeyPreedit: syllables=%d codes=%d scores=%d", counts.size, table.size, generalScores.size)
    }

    private fun insertVariantToTrie(root: SyllableTrieNode, variant: String, entry: Entry?, inUniverse: Boolean, nonSuffix: Boolean) {
        if (variant.isEmpty()) return
        var cur = root
        for (i in 0 until variant.length) {
            val ch = variant[i]
            if (ch !in 'a'..'z') return
            val idx = ch - 'a'
            var next = cur.children[idx]
            if (next == null) {
                next = SyllableTrieNode()
                cur.children[idx] = next
            }
            cur = next
        }
        if (entry != null) {
            val list = cur.exactMain ?: ArrayList<Entry>(2).also { cur.exactMain = it }
            if (list.none { it.syllable == entry.syllable }) list.add(entry)
        }
        if (inUniverse) {
            cur.exactUniverseAny = true
            if (nonSuffix) cur.exactUniverseNonSuffix = true
        }
    }

    private fun rebuildVariantTrie() {
        val root = SyllableTrieNode()
        syllableFreq.forEach { (syll, freq) ->
            val entry = Entry(syll, freq)
            val nonSuffix = !isSuffixOnlySyllable(syll)
            val inUniverse = syll in syllableSet || syll in standardSyllables
            for (v in spellingVariants(syll)) {
                insertVariantToTrie(root, v, entry, inUniverse, nonSuffix)
            }
        }
        syllableSet.forEach { syll ->
            if (syll !in syllableFreq) {
                val entry = Entry(syll, 0)
                val nonSuffix = !isSuffixOnlySyllable(syll)
                for (v in spellingVariants(syll)) {
                    insertVariantToTrie(root, v, entry, inUniverse = true, nonSuffix = nonSuffix)
                }
            }
        }
        standardSyllables.forEach { syll ->
            if (syll !in syllableFreq && syll !in syllableSet) {
                val nonSuffix = !isSuffixOnlySyllable(syll)
                for (v in spellingVariants(syll)) {
                    insertVariantToTrie(root, v, entry = null, inUniverse = true, nonSuffix = nonSuffix)
                }
            }
        }
        for (tok in activePhonology.initialOnlyTokens) {
            if (tok.isEmpty()) continue
            var cur = root
            var valid = true
            for (i in 0 until tok.length) {
                val ch = tok[i]
                if (ch !in 'a'..'z') {
                    valid = false
                    break
                }
                val idx = ch - 'a'
                cur = cur.children[idx] ?: SyllableTrieNode().also { cur.children[idx] = it }
            }
            if (valid) cur.isAtomicOnset = true
        }
        variantTrieRoot = root
        val byInit = HashMap<String, MutableList<String>>(32)
        syllableSet.forEach { syll ->
            byInit.getOrPut(initialUnit(syll)) { ArrayList() }.add(syll)
        }
        syllablesByInitialMap = byInit.mapValues { (_, list) -> list.sorted() }
    }

    private fun stepTrieNode(node: SyllableTrieNode, tok: String): SyllableTrieNode? {
        if (node !== variantTrieRoot && (tok.length > 1 || isInitialOnlyToken(tok))) return null
        var cur: SyllableTrieNode = node
        for (i in 0 until tok.length) {
            val ch = tok[i]
            if (ch !in 'a'..'z') return null
            cur = cur.children[ch - 'a'] ?: return null
        }
        if (node !== variantTrieRoot && cur.isAtomicOnset) return null
        return cur
    }

    private fun walkSteps(steps: List<List<String>>): List<SyllableTrieNode> {
        if (steps.isEmpty()) return emptyList()
        val out = ArrayList<SyllableTrieNode>(8)
        fun walk(idx: Int, node: SyllableTrieNode) {
            if (idx == steps.size) {
                out.add(node)
                return
            }
            for (tok in steps[idx]) {
                val next = stepTrieNode(node, tok) ?: continue
                walk(idx + 1, next)
            }
        }
        walk(0, variantTrieRoot)
        return out
    }

    private fun collectSubtreeUnique(node: SyllableTrieNode, seen: HashSet<String>, onEntry: (Entry) -> Unit) {
        node.exactMain?.forEach { e ->
            if (seen.add(e.syllable)) onEntry(e)
        }
        for (child in node.children) {
            if (child != null) collectSubtreeUnique(child, seen, onEntry)
        }
    }

    /** 拼音 → 12 鍵碼（有動態會話句柄時走會話映射，離線單測走默認鍵碼表）。 */
    internal fun codeOf(syllable: String): String {
        if (hasTokenBindings()) return encodeByBindings(syllable)
        var s = if (syllable.endsWith("w")) syllable.dropLast(1) + "u" else syllable
        s = when {
            s.startsWith("nz") -> "y" + s.substring(2)
            s.startsWith("th") -> "w" + s.substring(2)
            s.startsWith("ng") -> "1" + s.substring(2)
            else -> s
        }
        val sb = StringBuilder(s.length)
        for (c in s) {
            sb.append(
                when (c) {
                    'a', 'b', 'c' -> 'a'
                    'd', 'e', 'f' -> 'e'
                    'g', 'h', 'i' -> 'i'
                    'k', 'l' -> '5'
                    'm', 'n', 'o' -> '4'
                    'p', 's' -> '7'
                    'u', 'v', 'r' -> '3'
                    'z', 'j' -> '8'
                    'q', 't' -> '9'
                    else -> c
                }
            )
        }
        return sb.toString()
    }

    /** 單鍵碼 → 該鍵覆蓋的字母（有動態會話句柄時直讀按鍵音素集）。 */
    internal fun keyLetters(c: Char): String {
        if (hasTokenBindings()) {
            tokenLettersByHandle[c]?.let { return it }
        }
        return when (c) {
            'a' -> "abc"
            'e' -> "def"
            'i' -> "ghi"
            '5' -> "kl"
            '4' -> "mn"
            '7' -> "ps"
            '9' -> "qt"
            '3' -> "vur"
            '8' -> "zj"
            '1' -> "ng"
            'w' -> "th"
            'y' -> "nz"
            else -> c.toString()
        }
    }

    /**
     * 段碼 → 可能音節（例如 `5` → ke/le/ko…），精確碼優先，其次簡拼前綴；按字典頻次降序。
     * 給「分詞後按段選字」用（見 [com.hazukieq.hkrime.core.twelvekey.TwelveKeySnapshotBuilder]）。
     */
    fun syllablesForSegment(
        code: String,
        limit: Int = 12,
        exactOnly: Boolean = false,
        totalLimit: Int = MAX_SYLLABLES_TOTAL,
        allowSuffixOnly: Boolean = false,
        initial: String? = null,
    ): List<String> {
        if (code.isEmpty()) return emptyList()
        // 後綴音節（`r`）只在「這一段就是輸入的結尾」時才允許；見 [SUFFIX_ONLY_SYLLABLES]。
        fun allowed(e: Entry): Boolean = (allowSuffixOnly || !isSuffixOnlySyllable(e.syllable)) &&
            (initial == null || initialUnit(e.syllable) == initial)
        val exact = ArrayList<Entry>()
        val prefix = ArrayList<Pair<Char, Entry>>()
        if (hasTokenBindings()) {
            val steps = code.map { tokensForHandle(it) }
            val exactSeen = HashSet<String>()
            val reached = walkSteps(steps)
            for (node in reached) {
                node.exactMain?.forEach { e ->
                    if (allowed(e) && exactSeen.add(e.syllable)) exact.add(e)
                }
            }
            if (!exactOnly) {
                for (cIdx in 0 until 26) {
                    val nextChar = ('a' + cIdx)
                    val charSeen = HashSet<String>()
                    for (node in reached) {
                        val child = node.children[cIdx] ?: continue
                        collectSubtreeUnique(child, charSeen) { e ->
                            if (allowed(e)) prefix.add(nextChar to e)
                        }
                    }
                }
            }
        } else {
            codeToSyllables.forEach { (syllableCode, list) ->
                when {
                    syllableCode == code -> exact.addAll(list.filter(::allowed))
                    !exactOnly && syllableCode.length > code.length && syllableCode.startsWith(code) ->
                        list.filter(::allowed).forEach { prefix.add(syllableCode[code.length] to it) }
                }
            }
        }
        // 同頻時按音節字典序（不能用插入順序，HashMap 的迭代順序不可依賴；
        // 腳本 `panel_probe.py` 用同一 key，golden 才能逐行一致）。
        val exactSorted = exact.sortedWith(compareByDescending<Entry> { it.freq }.thenBy { it.syllable })
        // 前綴命中要同時滿足兩件事：
        // 1) 「下一個碼位」多樣：`w`（th 鍵）要能給 than（下一個 a）/ the（下一個 e）…
        // 2) 「音節首字母」多樣：`i`（ghi 鍵）要 g/h/i 交替，不能整批 g 系。
        // 所以做兩級桶：外層 next-code，內層 syllable-initial，兩層輪轉。
        val outer = LinkedHashMap<Char, LinkedHashMap<Char, MutableList<Entry>>>()
        prefix.forEach { (nextCode, e) ->
            val initial = e.syllable.firstOrNull() ?: '?'
            outer.getOrPut(nextCode) { LinkedHashMap() }
                .getOrPut(initial) { ArrayList() }
                .add(e)
        }
        outer.values.forEach { inner ->
            inner.values.forEach { list ->
                list.sortWith(compareByDescending<Entry> { it.freq }.thenBy { it.syllable })
            }
        }
        // 桶按最高頻降序、同頻按 next-code 排；桶內按首字母，與腳本排序鍵一致。
        val order = outer.entries
            .sortedWith(
                compareByDescending<Map.Entry<Char, LinkedHashMap<Char, MutableList<Entry>>>> { entry ->
                    entry.value.values.maxOfOrNull { it.first().freq } ?: 0
                }.thenBy { it.key }
            )
            .map { it.value }
        // limit 是每個首字母的音節配額，總數另受 MAX_SYLLABLES_TOTAL 限制。
        val distinctExact = exactSorted.map { it.syllable }.distinct()
        val totalCap = maxOf(limit, minOf(limit * order.size, totalLimit))
        val diversified = ArrayList<Entry>()
        val perInitialSeen = HashMap<Char, Int>()
        // 每個首字母的名額：多首字母按 limit 均分；單首字母鍵（`w` = th*，全為 t）放寬至 totalCap，
        // 避免只取滿 limit 就提前截斷後續 next-code 桶（如 than 被截掉）。
        val distinctInitials = order.flatMapTo(HashSet()) { it.keys }.size.coerceAtLeast(1)
        val perInitialCap = if (distinctInitials == 1) totalCap else limit
        var round = 0
        while (diversified.size + distinctExact.size < totalCap &&
            order.any { inner -> inner.values.any { it.size > round } }
        ) {
            order.forEach { inner ->
                inner.entries.sortedBy { it.key }.forEach { (initial, list) ->
                    if (round < list.size && (perInitialSeen[initial] ?: 0) < perInitialCap &&
                        diversified.size + distinctExact.size < totalCap
                    ) {
                        diversified.add(list[round])
                        perInitialSeen[initial] = (perInitialSeen[initial] ?: 0) + 1
                    }
                }
            }
            round++
        }
        // 讀音按字典序顯示，精確碼音節固定在前。
        return (distinctExact + diversified.map { it.syllable }
            .distinct()
            .sorted())
            .distinct()
            .take(maxOf(limit, totalCap))
    }

    /**
     * 把碼串切成「第一個音節碼 + 其餘碼」，都必須能切出完整音節才返回（否則 null）。
     *
     * 用途：多音節輸入但引擎只給詞組候選時，展開面板要補一組「第一個音節的單字」；
     * 點單字上屏後把 [second] 重新餵回引擎繼續輸入。
     */
    /**
     * 由長到短找完整首音節的切法，最多 limit 種；
     * 純簡拼無完整切法時回退第一碼位與剩餘碼，保留不同合法首段入口。
     */
    /** 整串碼剛好是一個音節（`we` = the、`nz` = ngin…）：這種情況不該再拆段。 */
    internal fun isKnownSyllable(syllable: String): Boolean = syllable in syllableSet

    internal fun exactSyllables(code: String): List<String> =
        if (hasTokenBindings()) {
            if (code.isEmpty()) emptyList()
            else {
                val steps = code.map { tokensForHandle(it) }
                val out = LinkedHashSet<String>()
                for (node in walkSteps(steps)) {
                    node.exactMain?.forEach { e ->
                        if (e.syllable in syllableSet) out.add(e.syllable)
                    }
                }
                out.sorted()
            }
        } else {
            codeToSyllables[code].orEmpty().map { it.syllable }
        }

    fun isSingleSyllable(codes: String): Boolean =
        if (hasTokenBindings()) exactSyllables(codes).isNotEmpty()
        else codeToSyllables.containsKey(codes)

    /**
     * 載入標準音節集，用於進口詞典過濾與完整音節判定，不擴大運行時集合。
     */
    internal fun loadStandardSyllableLines(lines: Sequence<String>) {
        standardSyllables.clear()
        standardSyllableCodes.clear()
        standardNonSuffixCodes.clear()
        lines.forEach { raw ->
            val syllable = raw.trim()
            if (syllable.isEmpty() || syllable.startsWith("#")) return@forEach
            standardSyllables.add(syllable)
            val code = codeOf(syllable)
            standardSyllableCodes.add(code)
            if (!isSuffixOnlySyllable(syllable)) standardNonSuffixCodes.add(code)
        }
        rebuildVariantTrie()
    }

    /** 標準音節集快照（只讀；測試與診斷用）。 */
    internal fun standardSyllablesSnapshot(): Set<String> = standardSyllables

    /** 運行時與標準音節的聯集能否完整覆蓋碼串；r 僅允許末段。 */
    internal fun hasFullSyllable(code: String): Boolean {
        val clean = code.replace("'", "")
        if (clean.isEmpty()) return false
        val reachable = BooleanArray(clean.length + 1)
        reachable[0] = true
        if (hasTokenBindings()) {
            val steps = clean.map { tokensForHandle(it) }
            val root = variantTrieRoot
            fun dfs(pos: Int, stepIdx: Int, node: SyllableTrieNode) {
                if (stepIdx > 0) {
                    val end = pos + stepIdx
                    if (node.exactUniverseAny && (end == clean.length || node.exactUniverseNonSuffix)) {
                        reachable[end] = true
                    }
                }
                if (pos + stepIdx >= clean.length || stepIdx >= 6) return
                for (tok in steps[pos + stepIdx]) {
                    val next = stepTrieNode(node, tok) ?: continue
                    dfs(pos, stepIdx + 1, next)
                }
            }
            for (start in clean.indices) {
                if (reachable[start]) dfs(start, 0, root)
            }
            return reachable[clean.length]
        }
        for (start in clean.indices) {
            if (!reachable[start]) continue
            for (length in 1..minOf(6, clean.length - start)) {
                val end = start + length
                val part = clean.substring(start, end)
                val runtime = codeToSyllables[part].orEmpty().any {
                    end == clean.length || !isSuffixOnlySyllable(it.syllable)
                }
                val standard = part in standardSyllableCodes &&
                    (end == clean.length || part in standardNonSuffixCodes)
                if (runtime || standard) reachable[end] = true
            }
        }
        return reachable[clean.length]
    }

    fun splitHeads(codes: String, limit: Int = 2): List<Pair<String, String>> {
        if (codes.length < 2) return emptyList()
        val out = ArrayList<Pair<String, String>>()
        val maxHead = minOf(codes.length - 1, 5)
        for (k in maxHead downTo 1) {
            val head = codes.substring(0, k)
            val single = decodeSingle(head) ?: continue
            if (single.size == 1) {
                out.add(head to codes.substring(k))
                if (out.size >= limit) break
            }
        }
        if (out.isEmpty()) out.add(codes.substring(0, 1) to codes.substring(1))
        return out
    }

    fun splitFirstSyllable(codes: String): Pair<String, String>? {
        if (codes.length < 2) return null
        val total = decode(codes)?.split(' ')?.size ?: 0
        if (total == 0) {
            // 純簡拼無完整切法時取第一碼與剩餘碼，單字組將首碼展開成具體音節。
            return codes.substring(0, 1) to codes.substring(1)
        }
        if (total < 2) return null
        for (i in 1 until codes.length) {
            val head = codes.substring(0, i)
            val tail = codes.substring(i)
            val headSyllables = decodeSingle(head) ?: continue
            val tailSyllables = decode(tail)?.split(' ') ?: continue
            if (headSyllables.size == 1 && headSyllables.size + tailSyllables.size == total) {
                return head to tail
            }
        }
        return null
    }

    /**
     * 音節對應字按字典順序返回；按常用度顯示時再調 rankChars。
     * 段組傳 SEGMENT_CHARS_LIMIT，避免任意小上限截斷可選字。
     */
    fun charsForSyllable(
        syllable: String,
        limit: Int = com.hazukieq.hkrime.core.twelvekey.TwelveKeyTuning.SEGMENT_CHARS_LIMIT,
    ): List<String> =
        syllableToChars[syllable]?.take(limit) ?: emptyList()

    /**
     * 單字的綜合通用頻度分（0..10000）：詞表統計與權威字頻各取百分位，取較大值。
     *
     * 為什麼取 max：兩份表的「領域」不同 —— 客家話詞表覆蓋方言常用字（佢/冇/唔），
     * 權威字頻覆蓋普通話高頻字與生僻字分級（婼/姞 權重極低）；只要在任一表裡高頻，
     * 就不該被排到後面。
     */
    fun generalScore(text: String): Int =
        if (text.isEmpty()) 0 else generalScores[text.codePointAt(0)] ?: 0

    private fun buildGeneralScores() {
        fun percentile(values: List<Pair<Int, Int>>): Map<Int, Int> {
            if (values.isEmpty()) return emptyMap()
            val ordered = values.sortedByDescending { it.second }
            val size = ordered.size
            val out = HashMap<Int, Int>(size)
            ordered.forEachIndexed { rank, entry ->
                out[entry.first] = (size - rank) * 10000 / size
            }
            return out
        }

        val byFreq = percentile(charFreq.entries.map { it.key.codePointAt(0) to it.value })
        val byRank = percentile(charRank.entries.map { it.key to it.value })
        for ((cp, score) in byFreq) generalScores[cp] = score
        for ((cp, score) in byRank) {
            val old = generalScores[cp] ?: 0
            if (score > old) generalScores[cp] = score
        }
    }

    /**
     * 碼串按明確分隔符逐段解碼；切不出完整音節的段保留原碼。
     * 分詞鍵插入的引號代表音節邊界，不能濾掉後重新合併。
     */
    fun decode(preedit: String?, hint: String? = null): String? {
        if (preedit.isNullOrBlank() || table.isEmpty()) return null
        val raw = preedit.filter { it.code < 128 }
        if (raw.any { it == '\'' || it.isWhitespace() }) {
            val parts = raw.split(MULTI_DELIMITER).filter { it.isNotEmpty() }
            if (parts.size <= 1) return null
            val segs = ArrayList<String>()
            for (part in parts) {
                val decoded = decodeSingle(part)
                if (decoded != null) segs.addAll(decoded) else segs.add(part)
            }
            return if (segs.isEmpty()) null else segs.joinToString(" ")
        }
        val single = decodeSingle(raw) ?: return null
        // 歧義時對齊「第一條候選字」的讀音：凝好 → ngin hau，而不是 ngin gau
        if (hint.isNullOrEmpty() || hint.length != single.size) return single.joinToString(" ")
        val aligned = single.toMutableList()
        for (i in aligned.indices) {
            val s = charTable[hint.substring(i, i + 1)] ?: continue
            if (codeOf(s) == codeOf(aligned[i])) aligned[i] = s
        }
        return aligned.joinToString(" ")
    }

    fun rewrite(
        preedit: String?,
        hint: String? = null,
        preferred: String? = null,
        rawInput: String? = null,
    ): String? {
        if (preedit.isNullOrEmpty() || table.isEmpty()) return null
        // `‸`(U+2038) 是 librime 的光標標記，不屬於前綴也不屬於碼段，先整串剝掉再切。
        val clean = preedit.replace(CARET_MARK, "")
        if (clean.isEmpty()) return null
        var split = clean.length
        while (split > 0 && clean[split - 1].code < 128) split--
        if (split == clean.length) return null          // 尾端沒有碼段：已選完
        val prefix = clean.substring(0, split)
        val codes = if (hasTokenBindings() && !rawInput.isNullOrEmpty()) rawInput else clean.substring(split)
        // 去掉 librime 的分段分隔符（`5i34i wa4`），但記錄用戶顯式按下的分詞鍵 `'` 位置。
        val cleanCodes = codes.replace(CODE_SEPARATORS, "")
        val quotePositions = collectQuotePositions(rawInput, codes, cleanCodes.length)
        val engine = parseComment(preferred)
        if (engine != null) {
            val coverage = resolveCoveredWithOffsets(cleanCodes, engine)
            if (coverage != null) {
                val out = StringBuilder()
                for (i in coverage.second.indices) {
                    val (endPos, seg) = coverage.second[i]
                    if (i > 0) {
                        val prevEnd = coverage.second[i - 1].first
                        out.append(if (prevEnd in quotePositions) '\'' else ' ')
                    }
                    out.append(seg)
                    if (i == coverage.second.lastIndex && endPos < cleanCodes.length) {
                        out.append(if (endPos in quotePositions) '\'' else ' ')
                    }
                }
                val tail = cleanCodes.substring(coverage.first)
                if (tail.isNotEmpty()) {
                    if (hasTokenBindings()) {
                        out.append(decodeTokenTailWithQuotes(tail, coverage.first, quotePositions))
                    } else {
                        out.append(formatTailWithQuotes(tail, coverage.first, quotePositions))
                    }
                } else if (cleanCodes.length in quotePositions) {
                    out.append('\'')
                }
                return prefix + out.toString()
            }
            if (hasTokenBindings()) {
                return prefix + decodeTokenTailWithQuotes(cleanCodes, 0, quotePositions)
            }
            return prefix + formatTailWithQuotes(cleanCodes, 0, quotePositions)
        }
        if (quotePositions.isNotEmpty()) {
            return prefix + decodeSegmentsWithQuotes(cleanCodes, quotePositions, hint)
        }
        return decodeWithPartialTail(codes, hint)?.split(' ')?.joinToString(" ") {
            if (it.isNotEmpty() && (it.all { ch -> ch in CODE_LETTERS } || hasTokenBindings())) codeLetters(it) else it
        }?.let { prefix + it }
    }

    /**
     * 收集用戶顯式按下的分詞鍵 `'` 在 [cleanLen] 碼串中的偏移位置（含末尾 `'`，偏移 = cleanLen）。
     * 優先從 librime 原始輸入 [rawInput] 讀取（因為 librime 的 preedit 常把 `'` 替換成空格），
     * 缺失時回退讀取 [codes] 本身。
     */
    private fun collectQuotePositions(rawInput: String?, codes: String, cleanLen: Int): Set<Int> {
        val source = if (!rawInput.isNullOrEmpty() && rawInput.indexOf('\'') >= 0) rawInput else codes
        if (source.indexOf('\'') < 0) return emptySet()
        // 若 rawInput 比當前剩餘碼長（前面已選中若干字），只看尾端對齊 cleanLen 的區間。
        val totalNonSep = source.count { it != '\'' && !it.isWhitespace() }
        val skip = (totalNonSep - cleanLen).coerceAtLeast(0)
        val positions = HashSet<Int>()
        var seen = 0
        for (ch in source) {
            when {
                ch == '\'' -> if (seen >= skip) positions.add(seen - skip)
                ch.isWhitespace() -> Unit
                else -> seen++
            }
        }
        return positions
    }

    private fun formatTailWithQuotes(tail: String, baseOffset: Int, quotePositions: Set<Int>): String {
        if (quotePositions.isEmpty()) return tail
        val out = StringBuilder(tail.length + quotePositions.size)
        for (i in tail.indices) {
            if (i > 0 && (baseOffset + i) in quotePositions) out.append('\'')
            out.append(tail[i])
        }
        if ((baseOffset + tail.length) in quotePositions) out.append('\'')
        return out.toString()
    }

    /** Token-Set 模式下解碼候選未覆蓋到的尾碼，避免原碼句柄字母（A/B/C…）直接裸露進 preedit。 */
    private fun decodeTokenTailWithQuotes(
        tail: String,
        baseOffset: Int,
        quotePositions: Set<Int>,
    ): String {
        val cuts = quotePositions
            .map { it - baseOffset }
            .filter { it in 1 until tail.length }
            .sorted()
        val parts = ArrayList<String>(cuts.size + 1)
        var start = 0
        for (cut in cuts) {
            parts.add(tail.substring(start, cut))
            start = cut
        }
        if (start < tail.length) parts.add(tail.substring(start))
        val decoded = parts.joinToString("'") { part ->
            val rawOrDecoded = decodeOne(part, null) ?: part
            rawOrDecoded.split(' ').joinToString(" ") { seg ->
                if (seg.isNotEmpty() && seg.any { isBoundHandle(it) }) {
                    seg.map { ch -> if (isBoundHandle(ch)) fallbackTokenLetter(ch) else ch.toString() }
                        .joinToString("")
                } else {
                    seg
                }
            }
        }
        return if ((baseOffset + tail.length) in quotePositions) "$decoded'" else decoded
    }

    private fun decodeSegmentsWithQuotes(
        cleanCodes: String,
        quotePositions: Set<Int>,
        hint: String?,
    ): String {
        val cuts = quotePositions.filter { it in 1 until cleanCodes.length }.sorted()
        val parts = ArrayList<String>()
        var start = 0
        for (cut in cuts) {
            parts.add(cleanCodes.substring(start, cut))
            start = cut
        }
        if (start < cleanCodes.length) parts.add(cleanCodes.substring(start))
        val decoded = parts.joinToString("'") { part ->
            decodeWithPartialTail(part, if (parts.size == 1) hint else null)
                ?.split(' ')
                ?.joinToString(" ") {
                    if (it.isNotEmpty() && (it.all { ch -> ch in CODE_LETTERS } || hasTokenBindings())) codeLetters(it) else it
                }
                ?: codeLetters(part)
        }
        return if (cleanCodes.length in quotePositions) "$decoded'" else decoded
    }

    /**
     * 非 12 鍵方案（如 26 鍵）：把 librime preedit 中被 `speller/delimiter: " '"` 轉成空格的
     * 用戶分詞鍵 `'` 還原回 `'`。未按分詞鍵的自動分隔空格保持不變。
     */
    @JvmStatic
    fun restoreDelimiters(preedit: String?, rawInput: String?): String? =
        com.hazukieq.hkrime.core.panel.PanelSnapshotCommon.restoreDelimiters(preedit, rawInput)

    /** 對齊已輸入碼位；簡拼和半截拼音只展示已匹配部分，未輸入的音節不補全。 */
    private fun resolveCovered(codes: String, engine: List<String>?): Pair<Int, List<String>>? =
        resolveCoveredWithOffsets(codes, engine)?.let { it.first to it.second.map { p -> p.second } }

    private fun resolveCoveredWithOffsets(
        codes: String,
        engine: List<String>?,
    ): Pair<Int, List<Pair<Int, String>>>? {
        if (engine.isNullOrEmpty() || codes.isEmpty()) return null
        data class Match(val end: Int, val shown: List<Pair<Int, String>>, val complete: Int)
        val memo = HashMap<Pair<Int, Int>, Match>()
        fun align(index: Int, pos: Int): Match {
            if (index >= engine.size || pos >= codes.length) return Match(pos, emptyList(), 0)
            return memo.getOrPut(index to pos) {
                val syllable = engine[index]
                var best = Match(pos, emptyList(), 0)
                fun consider(length: Int, text: String, complete: Boolean) {
                    val endPos = pos + length
                    val next = align(index + 1, endPos)
                    val result = Match(next.end, listOf(endPos to text) + next.shown, next.complete + if (complete) 1 else 0)
                    if (compareValuesBy(result, best, { it.end }, { it.shown.size }, { it.complete }) > 0) best = result
                }
                if (hasTokenBindings()) {
                    // Token-Set 模式下直接用每個按鍵的候選 token 集對齊音節前綴：
                    // 同一音節（如 `zung`）無論用戶按 `z+u+n+g`（4 鍵）還是 `z+u+ng`（3 鍵）都能精確對齊，
                    // 不會因 `codeOf("zung")` 貪心把 `-ng` 壓成 1 鍵而截斷後續音節對齊。
                    fun matchTokenSteps(step: Int, strOffset: Int) {
                        if (pos + step >= codes.length || strOffset >= syllable.length) return
                        val tokens = tokensForHandle(codes[pos + step])
                        for (tok in tokens) {
                            if (strOffset > 0 && isInitialOnlyToken(tok)) continue
                            if (tok.isNotEmpty() && syllable.startsWith(tok, strOffset)) {
                                val nextStrOffset = strOffset + tok.length
                                val nextStep = step + 1
                                consider(nextStep, syllable.substring(0, nextStrOffset), nextStrOffset == syllable.length)
                                if (nextStrOffset < syllable.length) {
                                    matchTokenSteps(nextStep, nextStrOffset)
                                }
                            }
                        }
                    }
                    matchTokenSteps(0, 0)
                } else {
                    val full = codeOf(syllable)
                    val letters = Regex("^(ng|th|nz)|.").findAll(syllable).map { it.value }.toList()
                    if (letters.size == full.length) {
                        var length = 0
                        while (length < full.length && pos + length < codes.length && codes[pos + length] == full[length]) {
                            length++
                            consider(length, letters.take(length).joinToString(""), length == full.length)
                        }
                    }
                }
                val alias = decodeSpans(codes.substring(pos))?.firstOrNull()
                if (alias != null && alias.first.length > 1 && isSpellingAlias(syllable, alias.second)) {
                    consider(alias.first.length, alias.second, true)
                }
                best
            }
        }
        val matched = align(0, 0)
        return matched.takeIf { it.end > 0 }?.let { it.end to it.shown }
    }

    /**
     * 兩個讀音是否只是 schema 的 derive 規則造成的拼寫別名（`cw` ↔ `cu`、`gap` ↔ `gat` …），
     * 而不是兩個不同的音節（`than` vs `the`）。別名才可以把 comment 換成本地解碼讀音。
     */
    internal fun isSpellingAlias(a: String, b: String): Boolean {
        if (a.isEmpty() || b.isEmpty()) return false
        return canonicalSpelling(a) == canonicalSpelling(b)
    }

    /** 把 `w$→u` 等 schema 歸一拼寫映射到同一形（只用於別名判定）。 */
    private fun canonicalSpelling(syllable: String): String =
        if (syllable.endsWith("w")) syllable.dropLast(1) + "u" else syllable

    /** librime preedit 的光標標記 `‸`(U+2038)。 */
    private const val CARET_MARK = "\u2038"

    /** preedit 裡的分段分隔符（librime 的 `5i34i wa4`、分詞鍵產生的 `'`）——不是用戶按下的鍵。 */
    private val CODE_SEPARATORS = Regex("[\\s']")

    /**
     * 碼位 → 拼音字母（與 `TwelveKeySnapshotBuilder.FALLBACK_LETTERS` 同一套；
     * 那份是 `private`，這裡保留一份並由 `rewriteMapsPartialTailCodeToLetters` 用例釘住語義）。
     */
    private val CODE_LETTERS = mapOf(
        '3' to "u", '1' to "ng", 'w' to "th", 'y' to "nz",
        '4' to "m", '5' to "k", '7' to "p", '8' to "z", '9' to "q",
    )

    private fun codeLetters(code: String) = buildString {
        if (hasTokenBindings()) {
            for (ch in code) append(if (isBoundHandle(ch)) fallbackTokenLetter(ch) else ch.toString())
        } else {
            for (ch in code) append(CODE_LETTERS[ch] ?: ch.toString())
        }
    }

    /**
     * 碼串 → 拼音（本地兜底）。librime 的 preedit 會用空格分隔「已消費前綴 / 半截碼」（`5i34i w`），
     * 所以逐段解碼；某一段切不出完整音節時退一步：找「最長可解碼頭部」，
     * 剩下半截碼逐位翻成鍵盤字母（`5i34i w` → `kiung th`），而不是回落原始碼字元。
     */
    private fun decodeWithPartialTail(codes: String, hint: String?): String? {
        val parts = codes.trim().split(MULTI_DELIMITER).filter { it.isNotEmpty() }
        if (parts.isEmpty()) return null
        return parts.joinToString(" ") { part -> decodeOne(part, hint) ?: part }
    }

    private fun decodeOne(code: String, hint: String?): String? {
        decode(code, hint)?.let { return it }
        for (cut in code.length - 1 downTo 1) {
            val head = decode(code.substring(0, cut), hint) ?: continue
            return "$head ${code.substring(cut)}"
        }
        return null
    }

    /** 候選 comment → 音節列表（剝掉 `［…］` 包裝；空/無 comment 回 null）。 */
    /**
     * 提取 librime preedit 的已選前綴：僅保留非 ASCII 且不是光標標記的文字。
     */
    fun compositionPrefix(preedit: String?): String {
        if (preedit.isNullOrEmpty()) return ""
        val out = StringBuilder(preedit.length)
        for (ch in preedit) {
            if (ch.code >= 128 && ch != CARET_MARK[0]) out.append(ch)
        }
        return out.toString()
    }

    internal fun parseComment(comment: String?): List<String>? =
        com.hazukieq.hkrime.core.panel.PanelSnapshotCommon.parseComment(comment)

    private val MULTI_DELIMITER = Regex("[\u0027\\s]+")

    /** 單段碼串 → 音節列表；切不出完整音節回傳 null。 */
    internal fun decodeSingle(input: String): List<String>? = decodeSpans(input)?.map { it.second }

    /**
     * 單段碼解碼為碼跨度與音節；無法切成完整音節時返回 null。
     * 跨度僅協助覆蓋判斷，不能用推測讀音替代首選 comment。
     */
    internal fun decodeSpans(input: String): List<Pair<String, String>>? {
        if (input.isEmpty()) return null
        val n = input.length
        // 先比「音節數量少」，再比「詞頻高」：避免被 ngh/mi 這類高頻短音節切碎
        val bestSeg = IntArray(n + 1) { Int.MAX_VALUE }
        val bestFreq = IntArray(n + 1) { 0 }
        val prev = IntArray(n + 1) { -1 }
        val pick = arrayOfNulls<String>(n + 1)
        bestSeg[0] = 0
        val steps = if (hasTokenBindings()) input.map { tokensForHandle(it) } else null
        val root = variantTrieRoot
        for (i in 0 until n) {
            if (bestSeg[i] == Int.MAX_VALUE) continue
            val maxLen = minOf(6, n - i)
            if (steps != null) {
                val bestByLen = arrayOfNulls<Entry>(maxLen + 1)
                fun dfsDecode(stepOffset: Int, node: SyllableTrieNode) {
                    if (stepOffset > 0) {
                        node.exactMain?.forEach { e ->
                            if (!isSuffixOnlySyllable(e.syllable) || i + stepOffset == n) {
                                val cur = bestByLen[stepOffset]
                                if (cur == null || e.freq > cur.freq) bestByLen[stepOffset] = e
                            }
                        }
                    }
                    if (stepOffset >= maxLen) return
                    for (tok in steps[i + stepOffset]) {
                        val next = stepTrieNode(node, tok) ?: continue
                        dfsDecode(stepOffset + 1, next)
                    }
                }
                dfsDecode(0, root)
                for (len in 1..maxLen) {
                    val entry = bestByLen[len] ?: continue
                    val seg = bestSeg[i] + 1
                    val freq = bestFreq[i] + entry.freq
                    val better = seg < bestSeg[i + len] ||
                        (seg == bestSeg[i + len] && freq > bestFreq[i + len])
                    if (better) {
                        bestSeg[i + len] = seg
                        bestFreq[i + len] = freq
                        prev[i + len] = i
                        pick[i + len] = entry.syllable
                    }
                }
            } else {
                for (len in 1..maxLen) {
                    val entry = table[input.substring(i, i + len)] ?: continue
                    // 兒化後綴 `r` 只能落在整串的最後（見 [SUFFIX_ONLY_SYLLABLES]）。
                    if (isSuffixOnlySyllable(entry.syllable) && i + len != n) continue
                    val seg = bestSeg[i] + 1
                    val freq = bestFreq[i] + entry.freq
                    val better = seg < bestSeg[i + len] ||
                        (seg == bestSeg[i + len] && freq > bestFreq[i + len])
                    if (better) {
                        bestSeg[i + len] = seg
                        bestFreq[i + len] = freq
                        prev[i + len] = i
                        pick[i + len] = entry.syllable
                    }
                }
            }
        }
        // 整串切不出完整音節（只按了聲母鍵的簡拼，如 kl → "5"）：
        // 不回寫，保持 librime 給的原編碼 preedit。
        if (bestSeg[n] == Int.MAX_VALUE) {
            return null
        }
        val out = ArrayList<Pair<String, String>>()
        var p = n
        while (p > 0) {
            val q = prev[p]
            if (q < 0) return null
            out.add(input.substring(q, p) to (pick[p] ?: return null))
            p = q
        }
        out.reverse()
        return out
    }
}
