package com.hazukieq.hkrime.core.multikey

import com.hazukieq.hkrime.core.Hkrime
import com.hazukieq.hkrime.core.HkrimeEngineExecutor
import com.hazukieq.hkrime.core.panel.EngineLocalState
import com.hazukieq.hkrime.core.panel.PanelSnapshot
import com.hazukieq.hkrime.core.panel.PanelSnapshotCommon
import com.hazukieq.hkrime.core.panel.PanelTuning
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import timber.log.Timber

/**
 * 客語 12 鍵專屬橋接接口：由調用方在 `InputPipeline.HAKKA_12KEY` 下注入，
 * 確保 `core/multikey` 與非客語 9 鍵/動態多鍵鏈路對 `core/twelvekey` 零依賴。
 */
interface Hakka12KeyHooks {
    suspend fun awaitReady()
    fun assocGeneration(): Int
    fun syncTokenBindings(bindings: Map<Char, List<String>>)
    fun buildSnapshot(
        local: EngineLocalState,
        limit: Int,
        segmentAnchor: Char?,
        segmented: Boolean,
        wantGroups: Boolean,
        phonetics: List<PhoneticSelection>,
        preFetchedSnapshot: List<Array<String>>?,
        preFetchedInlinePrefix: String?,
    ): PanelSnapshot
}

/**
 * 通用多鍵快照控制器（服務 9 鍵拼音、動態多鍵與客語 12 鍵）。
 * refresh 在 Default 線程持 ENGINE_LOCK 讀取狀態與構建，Main 發布；
 * generation 丟棄過期結果；候選條枚舉 64、面板 600；快照帶 contextKey 供點擊校驗。
 */
class MultiKeyController(
    private val scope: CoroutineScope,
    private val onSnapshot: (PanelSnapshot) -> Unit,
    private val hakka12KeyHooks: Hakka12KeyHooks? = null,
) {

    var snapshot: PanelSnapshot = PanelSnapshot.EMPTY
        private set

    @Volatile var phonetics: List<PhoneticSelection> = emptyList()
        set(value) {
            if (field == value) return
            field = value.toList()
            generation++
            refreshJob?.cancel()
        }

    @Volatile private var pendingRestore: Pair<String, List<PhoneticSelection>>? = null

    fun scheduleRestore(code: String, confirmed: List<PhoneticSelection>) {
        phonetics = confirmed
        pendingRestore = code to confirmed.toList()
    }

    /** 必須在 ENGINE_LOCK 內調用；在按鍵或後台枚舉前把待重放的碼串與約束落到引擎。 */
    fun flushPendingRestoreLocked() {
        val pending = pendingRestore ?: return
        pendingRestore = null
        val (code, confirmed) = pending
        val constraint = PhoneticSelection.constraint(confirmed)
        val prevConstraint = Hkrime.getProperty(InitialDisambiguation.PROPERTY).orEmpty()
        val sameTokenInput = code.isNotEmpty() && code == Hkrime.getInput() &&
            (Hkrime.isMultiKeySpeller() || MultiKeyTokenBindings.isActive())
        if (prevConstraint != constraint) {
            Hkrime.setProperty(InitialDisambiguation.PROPERTY, constraint)
        }
        if (!sameTokenInput || prevConstraint == constraint) {
            replayEngineCodeLocked(code, hakka12KeyHooks)
        }
    }

    var segmentAnchor: Char? = null
    var segmentMode: Boolean = false

    private var optionsVersion = 0

    fun invalidateForOptions() {
        optionsVersion++
        generation++
        refreshJob?.cancel()
    }

    fun invalidateForEngine() {
        pendingRestore = null
        engineVersion++
        generation++
        refreshJob?.cancel()
    }

    private var engineVersion = 0

    private val snapshots = object :
        LinkedHashMap<String, PanelSnapshot>(CACHE_CAPACITY, 0.75f, true) {
        override fun removeEldestEntry(
            eldest: MutableMap.MutableEntry<String, PanelSnapshot>?,
        ): Boolean = size > CACHE_CAPACITY
    }

    private inline fun <T> cacheLookup(key: String, block: (PanelSnapshot?) -> T): T =
        synchronized(snapshots) { block(snapshots[key]) }

    private fun cachePut(key: String, value: PanelSnapshot) {
        synchronized(snapshots) { snapshots[key] = value }
    }

    private fun assocTag(profile: MultiKeyProfile): String =
        if (profile == MultiKeyProfile.Hakka12Key) "|a" + (hakka12KeyHooks?.assocGeneration() ?: 0) else ""

    private fun logTag(profile: MultiKeyProfile): String = when (profile) {
        MultiKeyProfile.Hakka12Key -> "hakka12"
        MultiKeyProfile.Mandarin9Key -> "p9key"
        else -> "multikey"
    }

    private fun fastCacheKey(
        profile: MultiKeyProfile,
        remaining: String,
        full: Boolean,
        constraint: String,
        loadAll: Boolean = false,
    ): String =
        "f|p${profile.id}|$remaining|${if (full) (if (loadAll) "all" else "full") else "bar"}" +
            (if (segmentAnchor == null) "" else "|a" + segmentAnchor!!.code) +
            (if (segmentMode) "|seg" else "") +
            "|h$constraint|o$optionsVersion|e$engineVersion${assocTag(profile)}"

    fun lookupCached(
        remaining: String,
        confirmed: List<PhoneticSelection>,
        full: Boolean,
    ): PanelSnapshot? {
        if (remaining.isEmpty()) return null
        val profile = MultiKeyProfile.active
        val constraint = PhoneticSelection.constraint(confirmed)
        val key = fastCacheKey(profile, remaining, full, constraint)
        return cacheLookup(key) { it }
    }

    private var generation = 0
    private var refreshJob: Job? = null

    fun refresh(immediate: Boolean = false, full: Boolean = false, loadAll: Boolean = false) {
        val gen = ++generation
        refreshJob?.cancel()
        refreshJob = scope.launch(HkrimeEngineExecutor.dispatcher) {
            if (!immediate) delay(DEBOUNCE_MS)
            val activeAtStart = MultiKeyProfile.active
            // 只有客語 12 鍵才等待客語詞典索引就緒；9 鍵拼音與動態多鍵零等待、零觸達客語字表。
            if (activeAtStart == MultiKeyProfile.Hakka12Key) {
                hakka12KeyHooks?.awaitReady()
            }
            val result = run {
                var offLockFetch: Triple<EngineLocalState, String, String>? = null
                var offLockLimit = 0
                var offLockRaw: List<Array<String>>? = null
                var offLockPrefix = ""
                var offLockConfirmed: List<PhoneticSelection> = emptyList()
                var offLockProfile: MultiKeyProfile = activeAtStart

                val immediateResult = synchronized(ENGINE_LOCK) {
                    runCatching {
                        flushPendingRestoreLocked()
                        val profile = MultiKeyProfile.active
                        val confirmed = phonetics
                        val constraint = PhoneticSelection.constraint(confirmed)
                        if (Hkrime.getProperty(InitialDisambiguation.PROPERTY).orEmpty() != constraint) {
                            Hkrime.setProperty(InitialDisambiguation.PROPERTY, constraint)
                        }
                        val local = EngineLocalState.read()
                        if (local.isEmpty) {
                            Triple(local, PanelSnapshot.EMPTY, false)
                        } else {
                            val key = PanelSnapshotCommon.cacheKey(
                                local = local,
                                profileId = profile.id,
                                full = full,
                                segmentAnchor = segmentAnchor,
                                segmented = segmentMode,
                            ) + (if (full && loadAll) "|all" else "") +
                                "|h" + constraint + "|o" + optionsVersion + "|e" + engineVersion +
                                assocTag(profile)
                            val fKey = fastCacheKey(profile, local.remaining, full, constraint, full && loadAll)
                            val cached = cacheLookup(key) { it } ?: cacheLookup(fKey) { it }
                            val limit = when {
                                !full -> BAR_CANDIDATES
                                loadAll -> PanelTuning.CONFIRM_ALL_LIMIT
                                confirmed.isNotEmpty() -> PanelTuning.CONFIRM_RECOMMEND_LIMIT
                                else -> PanelTuning.MAX_CANDIDATES
                            }
                            if (cached != null) {
                                Timber.d("%s:build %s cached=true ms=0.0", logTag(profile), key.replace('\u0000', '|'))
                                Triple(local, cached, true)
                            } else {
                                val probeMore = full && confirmed.isNotEmpty() &&
                                    limit >= PanelTuning.CONFIRM_RECOMMEND_LIMIT &&
                                    limit < PanelTuning.CONFIRM_ALL_LIMIT
                                val fetchLimit = if (probeMore) limit + 1 else limit
                                offLockRaw = runCatching { Hkrime.candidatesSnapshot(fetchLimit) }.getOrNull()
                                offLockPrefix = runCatching { Hkrime.getCompositionPrefix() }.getOrDefault("")
                                offLockLimit = limit
                                offLockConfirmed = confirmed
                                offLockProfile = profile
                                offLockFetch = Triple(local, key, fKey)
                                null
                            }
                        }
                    }.getOrNull()
                }
                if (immediateResult != null) {
                    immediateResult
                } else if (offLockFetch != null) {
                    val (local, key, fKey) = offLockFetch!!
                    if (gen != generation) return@launch
                    val t0 = System.nanoTime()
                    val profile = offLockProfile
                    val built = if (profile == MultiKeyProfile.Hakka12Key && hakka12KeyHooks != null) {
                        hakka12KeyHooks.buildSnapshot(
                            local = local,
                            limit = offLockLimit,
                            segmentAnchor = segmentAnchor,
                            segmented = segmentMode,
                            wantGroups = full,
                            phonetics = offLockConfirmed,
                            preFetchedSnapshot = offLockRaw,
                            preFetchedInlinePrefix = offLockPrefix,
                        )
                    } else {
                        MultiKeySnapshotBuilder.build(
                            local = local,
                            maxCandidates = offLockLimit,
                            wantGroups = full,
                            phonetics = offLockConfirmed,
                            preFetchedSnapshot = offLockRaw,
                            preFetchedInlinePrefix = offLockPrefix,
                            profile = profile,
                        )
                    }
                    Timber.d(
                        "%s:build %s cached=false ms=%.1f",
                        logTag(profile),
                        key.replace('\u0000', '|'),
                        (System.nanoTime() - t0) / 1e6,
                    )
                    if (built.hasCandidates) {
                        cachePut(key, built)
                        cachePut(fKey, built)
                    }
                    Triple(local, built, true)
                } else {
                    null
                }
            } ?: return@launch
            if (gen != generation) return@launch
            val (local, built, _) = result
            withContext(Dispatchers.Main.immediate) {
                if (gen != generation) return@withContext
                if (full && snapshot.groups.isEmpty() && built.barEntries.isNotEmpty() &&
                    snapshot.contextKey == contextKey(local) &&
                    snapshot.phonetics == built.phonetics
                ) {
                    val prev = snapshot.barEntries.take(12).map { it.text }
                    val now = built.barEntries.take(12).map { it.text }
                    if (prev != now) {
                        com.hazukieq.hkrime.util.DiagLog.d(
                            "bar",
                            "drift limited=${prev} full=${now}",
                        )
                    }
                }
                val t = System.nanoTime()
                if (local.isEmpty) emit(PanelSnapshot.EMPTY) else emit(built)
                val emitMs = (System.nanoTime() - t) / 1e6
                if (emitMs > 20.0) Timber.w("%s:emit %.1fms", logTag(MultiKeyProfile.active), emitMs)
            }
        }
    }

    fun reset() {
        generation++
        refreshJob?.cancel()
        emit(PanelSnapshot.EMPTY)
    }

    fun contextKey(local: EngineLocalState): String =
        CandidateSelection.contextKey(local.contextKey, engineVersion, optionsVersion)

    private fun emit(next: PanelSnapshot) {
        val published = if (next.isEmpty) next else next.copy(
            contextKey = CandidateSelection.contextKey(next.contextKey, engineVersion, optionsVersion),
        )
        snapshot = published
        onSnapshot(published)
        if (next.hasCandidates) fallbackRetryCount = 0
        if (!next.isEmpty && !next.hasCandidates) scheduleFallbackRetry()
    }

    private var fallbackRetryJob: Job? = null
    private var fallbackRetryCount = 0

    private fun scheduleFallbackRetry() {
        if (fallbackRetryCount >= MAX_FALLBACK_RETRIES) return
        fallbackRetryCount++
        fallbackRetryJob?.cancel()
        val gen = generation
        fallbackRetryJob = scope.launch {
            delay(FALLBACK_RETRY_MS)
            if (gen != generation) return@launch
            if (!Hkrime.isComposing()) return@launch
            refresh(immediate = true)
        }
    }

    companion object {
        private const val BAR_CANDIDATES = PanelTuning.BAR_CANDIDATES
        val ENGINE_LOCK: Any = Hkrime.ENGINE_LOCK
        private const val CACHE_CAPACITY = 24
        private const val FALLBACK_RETRY_MS = 90L
        private const val MAX_FALLBACK_RETRIES = 3
        private const val DEBOUNCE_MS = 120L
        private const val IDLE_WARMUP_THRESHOLD_MS = 60_000L
        @Volatile private var lastWindowHiddenMs: Long = 0L
        @Volatile private var lastWarmupMs: Long = 0L

        @JvmStatic
        fun noteWindowHidden() {
            lastWindowHiddenMs = android.os.SystemClock.elapsedRealtime()
        }

        /**
         * 冷喚醒定向預熱：僅在鍵盤隱藏閒置超過 60s 後、於後台 `hkrime-engine` 單線程輕觸詞典只讀索引頁，
         * 避免息屏/切應用後首鍵在主線程撞上 mmap Major Page Fault；不修改 Context、不整文件 madvise。
         */
        @JvmStatic
        fun warmupAfterIdle() {
            val now = android.os.SystemClock.elapsedRealtime()
            val hiddenAt = lastWindowHiddenMs
            if (hiddenAt <= 0L || (now - hiddenAt) < IDLE_WARMUP_THRESHOLD_MS) return
            if ((now - lastWarmupMs) < IDLE_WARMUP_THRESHOLD_MS) return
            lastWarmupMs = now
            HkrimeEngineExecutor.post {
                runCatching {
                    synchronized(ENGINE_LOCK) {
                        if (!Hkrime.isComposing()) {
                            Hkrime.query_syllable_chars("a", 1)
                        }
                    }
                }
            }
        }

        /** 在 ENGINE_LOCK 內按當前 speller 類型（Token-Set 句柄 / 傳統鍵碼）重放待選原碼。 */
        fun replayEngineCodeLocked(code: String, hakkaHooks: Hakka12KeyHooks? = null) {
            if (Hkrime.isMultiKeySpeller() || MultiKeyTokenBindings.isActive()) {
                if (code.isEmpty()) Hkrime.clearComposition() else Hkrime.setTokenInput(code)
                val bindings = Hkrime.getTokenBindings()
                MultiKeyTokenBindings.update(bindings)
                if (MultiKeyProfile.active == MultiKeyProfile.Hakka12Key) {
                    hakkaHooks?.syncTokenBindings(bindings)
                }
            } else {
                Hkrime.clearComposition()
                if (code.isNotEmpty()) Hkrime.onText(code)
                Hkrime.getContexts()
            }
        }
    }
}
