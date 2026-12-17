package com.hazukieq.hkrime.core.panel

import com.hazukieq.hkrime.core.Rime
import com.hazukieq.hkrime.core.SentenceSchema
import com.hazukieq.hkrime.core.multikey.MultiKeyProfile
import com.hazukieq.hkrime.core.multikey.MultiKeyTokenBindings
import com.hazukieq.hkrime.data.AppPrefs
import com.hazukieq.hkrime.util.DiagLog
import timber.log.Timber
import java.io.File
import java.util.concurrent.Executors

/**
 * 端側雙語統一輕量神經精排器（INT8 2 層 GRU + 9 維特徵 Fusion MLP）：
 * - 模型文件完全本地熱加載（`<userDataDir>/models/hkrime_bilingual_lm.bin`），絕不打進公開 APK；
 * - 無模型文件或開關關閉時零開銷自動降級回純 librime；
 * - 維護純內存 24 字滾動上下文（遇句末標點或切換輸入框自動清空），只精排多鍵短中碼（2..8 鍵）候選條，
 *   專治 9 鍵/12 鍵 2..4 鍵純首拼消歧與 `de→的`/`wo→我`/`ge→个` 衝突。
 */
object NeuralLmReranker {
    const val MODEL_REL_PATH = "models/hkrime_bilingual_lm.bin"
    private const val MAX_CONTEXT_CHARS = 24
    private const val MAX_RERANK_SINGLE_CHAR_CANDS = 6
    private const val MAX_RERANK_WORD_CANDS = 8
    private const val CONTEXT_IDLE_RESET_MS = 20_000L
    private const val UNDO_RETRY_WINDOW_MS = 8_000L
    private const val SENTENCE_END_PUNCT = "。！？!?；;\n\r"

    private val loaderExec = Executors.newSingleThreadExecutor { r ->
        Thread(r, "hkrime-neural-lm").apply { isDaemon = true }
    }

    @Volatile
    private var loaded: Boolean = false

    @Volatile
    private var attemptedPath: String? = null

    private const val SCORE_CACHE_MAX = 64
    private val scoreCacheLock = Any()
    private val scoreCache = object : LinkedHashMap<String, FloatArray>(SCORE_CACHE_MAX + 1, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, FloatArray>?): Boolean =
            size > SCORE_CACHE_MAX
    }

    @JvmStatic
    fun invalidateScoreCache() {
        clearScoreCache()
    }

    private fun clearScoreCache() {
        synchronized(scoreCacheLock) { scoreCache.clear() }
    }

    private val ctxLock = Any()
    private data class Route(val schema: SentenceSchema, val langId: Int)
    @Volatile private var route: Route? = null

    internal fun activateSchema(schema: SentenceSchema?, mandarin: Boolean) {
        val next = schema?.let { Route(it, it.languageSlot(mandarin)) }
        synchronized(ctxLock) {
            if (route == next) return
            resetContextLocked()
            route = next
        }
        clearScoreCache()
    }

    private val contextBuf = StringBuilder(MAX_CONTEXT_CHARS + 8)
    private var lastActivityMs: Long = 0L

    private data class PendingUndoTrack(
        val text: String,
        val prefixBefore: String,
        val commitTimeMs: Long,
        var remainingChars: Int,
    )
    private var lastCommitTrack: PendingUndoTrack? = null
    private var undoneLoser: PendingUndoTrack? = null

    @JvmStatic
    fun isEnabled(): Boolean = runCatching {
        AppPrefs.defaultInstance().keyboard.neuralRerankerEnabled
    }.getOrDefault(true)

    /** 後台異步嘗試熱加載本地個人模型（若已加載同路徑則跳過）。 */
    @JvmStatic
    fun ensureLoadedAsync(userDataDir: String? = null) {
        if (!isEnabled()) return
        val dir = userDataDir?.takeIf { it.isNotBlank() && it != "." }
            ?: runCatching { Rime.get_user_data_dir() }.getOrNull()
                ?.takeIf { it.isNotBlank() && it != "." && File(it).isDirectory }
            ?: "/sdcard/hkrime"
        val file = File(dir, MODEL_REL_PATH)
        val path = file.absolutePath
        if (loaded && attemptedPath == path) return
        if (!file.isFile || file.length() < 1024L) return
        attemptedPath = path
        loaderExec.execute {
            val t0 = System.nanoTime()
            val ok = runCatching { Rime.neural_lm_load(path) }.getOrDefault(false)
            loaded = ok
            clearScoreCache()
            val ms = (System.nanoTime() - t0) / 1_000_000.0
            Timber.i("neural-lm: load ok=%s ms=%.1f path=%s", ok, ms, path)
        }
    }

    @JvmStatic
    fun onCommitText(text: CharSequence?) {
        if (text.isNullOrEmpty()) return
        val s = text.toString()
        val now = System.currentTimeMillis()
        val langId: Int
        val prefixBefore: String
        var undoLoserToRepair: PendingUndoTrack? = null
        synchronized(ctxLock) {
            langId = route?.langId ?: return
            if (lastActivityMs > 0L && now - lastActivityMs > CONTEXT_IDLE_RESET_MS) {
                resetContextLocked()
            }
            lastActivityMs = now
            prefixBefore = contextBuf.toString()

            // Detect undo-and-retry: user deleted the previous commit completely within
            // UNDO_RETRY_WINDOW_MS and immediately committed a different CJK word/char.
            val undone = undoneLoser
            if (undone != null && now - undone.commitTimeMs <= UNDO_RETRY_WINDOW_MS) {
                if (isCleanCjk(s) && s != undone.text && kotlin.math.abs(s.length - undone.text.length) <= 1) {
                    undoLoserToRepair = undone
                }
                undoneLoser = null
            }

            if (isCleanCjk(s) && s.length <= 8) {
                lastCommitTrack = PendingUndoTrack(
                    text = s,
                    prefixBefore = prefixBefore,
                    commitTimeMs = now,
                    remainingChars = s.length,
                )
            } else {
                lastCommitTrack = null
            }

            for (ch in s) {
                if (ch in SENTENCE_END_PUNCT) {
                    contextBuf.setLength(0)
                } else if (isCjkChar(ch)) {
                    contextBuf.append(ch)
                }
            }
            if (contextBuf.length > MAX_CONTEXT_CHARS) {
                contextBuf.delete(0, contextBuf.length - MAX_CONTEXT_CHARS)
            }
        }
        // 將本次上屏文本切分為連續 CJK 子句寫入 C++ 持久化 Neural Continuous Cache（異步不阻塞 UI）
        if (loaded && isEnabled()) {
            val repair = undoLoserToRepair
            if (repair != null) {
                clearScoreCache()
                loaderExec.execute {
                    runCatching {
                        Rime.neural_lm_record_correction(
                            langId,
                            repair.prefixBefore,
                            s,
                            repair.text,
                            1.6f,
                        )
                    }
                }
            }
            val runs = extractCjkRuns(s)
            if (runs.isNotEmpty()) {
                clearScoreCache()
                loaderExec.execute {
                    var ctx = prefixBefore
                    for (run in runs) {
                        val entry = if (run.length <= 12) run else run.substring(0, 8)
                        runCatching { Rime.neural_lm_record_commit(langId, ctx, entry) }
                        // 長句同時記錄前 4 字句首短語，便於後續以同詞開頭造句時命中短時記憶
                        if (run.length in 6..12) {
                            runCatching { Rime.neural_lm_record_commit(langId, ctx, run.substring(0, 4)) }
                        }
                        ctx = (ctx + run).takeLast(MAX_CONTEXT_CHARS)
                    }
                }
            }
        }
    }

    /**
     * 顯式跳過 Top-1 糾錯信號（同跨度下用戶沒有選首候選，而是主動選了後方的候選）：
     * 異步上報給 C++ 雙通道在線自修復層（字級 bias_delta + 上下文級糾錯對記憶）。
     */
    @JvmStatic
    fun onCandidatePicked(
        pickedText: String,
        topCandidateText: String?,
        sameSpan: Boolean,
        extraPrefix: String = "",
    ) {
        val active = route ?: return
        if (!loaded || !isEnabled() || !sameSpan) return
        if (topCandidateText.isNullOrEmpty() || pickedText == topCandidateText) return
        if (!isCleanCjk(pickedText) || !isCleanCjk(topCandidateText)) return
        if (pickedText.length > 12 || topCandidateText.length > 12) return
        val prefix = buildString(MAX_CONTEXT_CHARS) {
            append(currentPrefix(active) ?: return)
            for (ch in extraPrefix) {
                if (isCjkChar(ch)) append(ch)
            }
        }.takeLast(MAX_CONTEXT_CHARS)
        clearScoreCache()
        loaderExec.execute {
            runCatching {
                Rime.neural_lm_record_correction(active.langId, prefix, pickedText, topCandidateText, 1.0f)
            }
        }
    }

    internal fun extractCjkRuns(text: String): List<String> {
        val runs = ArrayList<String>()
        val sb = StringBuilder()
        for (ch in text) {
            if (isCjkChar(ch)) {
                sb.append(ch)
            } else {
                if (sb.length >= 2) runs.add(sb.toString())
                sb.setLength(0)
            }
        }
        if (sb.length >= 2) runs.add(sb.toString())
        return runs
    }

    @JvmStatic
    fun onBackspace() {
        val now = System.currentTimeMillis()
        synchronized(ctxLock) {
            if (route == null) return
            if (contextBuf.isNotEmpty()) {
                contextBuf.setLength(contextBuf.length - 1)
            }
            val track = lastCommitTrack
            if (track != null) {
                if (now - track.commitTimeMs > UNDO_RETRY_WINDOW_MS) {
                    lastCommitTrack = null
                } else {
                    track.remainingChars -= 1
                    if (track.remainingChars <= 0) {
                        undoneLoser = track.copy(commitTimeMs = now)
                        lastCommitTrack = null
                    }
                }
            }
        }
    }

    @JvmStatic
    fun onEditorBoundary() {
        synchronized(ctxLock) { resetContextLocked() }
    }

    private fun resetContextLocked() {
        contextBuf.setLength(0)
        lastCommitTrack = null
        undoneLoser = null
        lastActivityMs = 0L
    }

    internal fun currentPrefix(): String = currentPrefix(route).orEmpty()

    private fun currentPrefix(active: Route?): String? {
        val now = System.currentTimeMillis()
        return synchronized(ctxLock) {
            if (active == null || active !== route) return null
            if (lastActivityMs > 0L && now - lastActivityMs > CONTEXT_IDLE_RESET_MS) {
                resetContextLocked()
            }
            contextBuf.toString()
        }
    }

    /**
     * 篩選可參與本次神經精排的候選下標（嚴格同跨度 / 同字長分層鎖定）：
     * - 以首位乾淨 CJK 候選為錨點 [anchor]；
     * - 若 [anchor] 帶有原碼跨度 [CandidateSelection.InputSpan]，僅允許與 [anchor] 擁有相同跨度 `end` 的候選參與競爭，
     *   嚴禁短跨度單字/短詞（如 span=3 單字）憑單步概率擠掉全碼多字首選（如 span=8 三字詞）而導致候選條與 preedit 錯位；
     * - 短中碼（`cleanLen <= 8` 且錨點 <= 4 字）要求同字長 `t.length == anchorLen`；
     * - 長句（`cleanLen > 8` 或錨點 >= 5 字）允許同跨度下 `±1` 字長內參與 Top-5 N-best 精排。
     */
    internal fun selectEligibleSlots(
        barEntries: List<CandidateItem>,
        cleanLen: Int,
    ): List<Int> {
        if (cleanLen < 2 || barEntries.size < 2) return emptyList()
        val anchorIdx = barEntries.indexOfFirst { item ->
            !item.openccModified && item.text.isNotEmpty() && item.text.all(::isCjkChar)
        }
        if (anchorIdx < 0) return emptyList()
        val anchor = barEntries[anchorIdx]
        val anchorLen = anchor.text.length
        val anchorSpanEnd = anchor.inputSpan?.end
        val isLongSentence = cleanLen > 8 || anchorLen >= 5
        // 長句已在 C++ ScriptTranslator 內以真實 Poet+KenLM 權重與 NeuralLM 聯合精排，
        // App 層僅精排短中碼同音字/詞（2..8 鍵），避免二次重排覆蓋真實引擎分差。
        if (isLongSentence) return emptyList()
        val maxCands = if (anchorLen == 1) MAX_RERANK_SINGLE_CHAR_CANDS else MAX_RERANK_WORD_CANDS
        val minChars = anchorLen
        val maxChars = anchorLen

        val eligibleSlots = ArrayList<Int>(maxCands)
        for (i in anchorIdx until barEntries.size) {
            if (eligibleSlots.size >= maxCands) break
            val item = barEntries[i]
            if (item.openccModified) continue
            val t = item.text
            if (t.length !in minChars..maxChars || !t.all(::isCjkChar)) continue
            if (anchorSpanEnd != null && item.inputSpan?.end != anchorSpanEnd) continue
            eligibleSlots.add(i)
        }
        return eligibleSlots
    }

    /**
     * 對多鍵候選條進行端側神經精排（僅在同跨度 / 同字長同音候選間重排，絕不跨跨度調換順序）：
     * - 僅重排乾淨 CJK（非 OpenCC），其餘條目（符號/顏文字）原位不動；
     * - 若未加載模型或原生庫不可用（如 JVM 單測），零開銷原樣返回。
     */
    internal fun rerankBar(
        barEntries: List<CandidateItem>,
        remaining: String,
        codeLenOverride: Int = -1,
    ): List<CandidateItem> {
        val active = route ?: return barEntries
        if (!loaded || !isEnabled()) return barEntries
        val cleanLen = if (codeLenOverride > 0) {
            codeLenOverride
        } else {
            remaining.count { it != '\'' && !it.isWhitespace() }
        }
        val eligibleSlots = selectEligibleSlots(barEntries, cleanLen)
        if (eligibleSlots.size < 2) return barEntries

        val isLongSentence = cleanLen > 8 || barEntries[eligibleSlots[0]].text.length >= 5
        val texts = ArrayList<String>(eligibleSlots.size)
        val matchTypes = ArrayList<Int>(eligibleSlots.size)
        val isUserFlags = ArrayList<Int>(eligibleSlots.size)
        for (idx in eligibleSlots) {
            val item = barEntries[idx]
            val t = item.text
            texts.add(t)
            val isAbbrev = !isLongSentence && t.length >= 2 && cleanLen <= t.length
            matchTypes.add(if (isAbbrev) 1 else 0)
            isUserFlags.add(if (item.isUserPhrase) 1 else 0)
        }

        val langId = active.langId
        val prefix = currentPrefix(active) ?: return barEntries
        // 無上文（句首/孤立詞）時字級 GRU 缺乏上下文，僅靠假排名特徵反而會打亂 librime 真實詞頻；
        // 僅在已有上文語境時啟用短中碼精排，整句則完全交由引擎級 NeuralSentenceRescorer（真實 Poet 分差）。
        if (prefix.isEmpty()) return barEntries

        val keyAmbiguity = activeKeyAmbiguity()

        val cacheKey = buildString(128) {
            append(langId).append('|').append(prefix).append('|').append(keyAmbiguity.toBits())
            for (i in texts.indices) {
                append('|').append(texts[i]).append(':').append(matchTypes[i]).append(':').append(isUserFlags[i])
            }
        }

        val t0 = System.nanoTime()
        val cached = synchronized(scoreCacheLock) { scoreCache[cacheKey] }
        val scores = cached ?: runCatching {
            Rime.neural_lm_score_candidates(
                langId,
                prefix,
                texts.toTypedArray(),
                matchTypes.toIntArray(),
                isUserFlags.toIntArray(),
                keyAmbiguity,
            )
        }.getOrNull()?.also { fresh ->
            if (fresh.size == eligibleSlots.size) {
                synchronized(scoreCacheLock) { scoreCache[cacheKey] = fresh }
            }
        } ?: return barEntries
        if (active !== route || scores.size != eligibleSlots.size) return barEntries

        val rankedOrder = eligibleSlots.indices.sortedWith(
            compareByDescending<Int> { scores[it] }.thenBy { it },
        )
        val out = barEntries.toMutableList()
        for (pos in eligibleSlots.indices) {
            out[eligibleSlots[pos]] = barEntries[eligibleSlots[rankedOrder[pos]]]
        }
        val ms = (System.nanoTime() - t0) / 1_000_000.0
        if (DiagLog.verbose) {
            DiagLog.d(
                "neural-lm",
                "rerank lang=$langId code=$remaining k=${eligibleSlots.size} top=${out[eligibleSlots[0]].text} ms=${"%.2f".format(ms)}",
            )
        }
        return out
    }

    /** 由運行時按鍵映射動態計算單鍵平均歧義度（1.0=26 鍵，~2.0=14 鍵，~2.5=12 鍵，~3.25=9 鍵）。 */
    private fun activeKeyAmbiguity(): Float {
        if (MultiKeyTokenBindings.isActive()) {
            val vals = MultiKeyTokenBindings.snapshot().values
            if (vals.isNotEmpty()) {
                var sum = 0
                for (v in vals) sum += v.size
                return (sum.toFloat() / vals.size).coerceIn(1.0f, 5.0f)
            }
        }
        val profile = MultiKeyProfile.active
        var sum = 0
        var cnt = 0
        for (ch in profile.codeKeys) {
            if (ch == '\'') continue
            val len = profile.keyLetters(ch).length
            if (len > 0) {
                sum += len
                cnt++
            }
        }
        return if (cnt > 0) (sum.toFloat() / cnt).coerceIn(1.0f, 5.0f) else 1.0f
    }

    private fun isCleanCjk(s: String): Boolean = s.isNotEmpty() && s.all(::isCjkChar)

    private fun isCjkChar(ch: Char): Boolean {
        val cp = ch.code
        return cp in 0x3400..0x9FFF || cp in 0xF900..0xFAFF
    }
}
