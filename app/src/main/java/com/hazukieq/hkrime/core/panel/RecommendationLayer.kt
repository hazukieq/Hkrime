package com.hazukieq.hkrime.core.panel

import com.hazukieq.hkrime.core.multikey.CandidateSelection

/**
 * App 側唯一推薦代理人（Recommendation Layer）。
 *
 * 職責邊界：
 * - 所有核心語言學推薦（詞典、用戶詞庫、動態 Bigram、200 萬 Gram、方言先驗、確認態全圖剪枝重算）
 *   全部由 Native librime 引擎原生完成；
 * - 本層絕不自造假詞、絕不喧賓奪主覆蓋引擎主序，僅負責三種模式的邊界編排與三區展示分流：
 *   1. [engineOnly]：關閉 App 算法，100% 透傳引擎原序；
 *   2. [normal]：12 鍵常規態（全碼置頂 + 條末單字補位 + 長句前綴保底分流 + 面板 30 詞 10 字分檔 + 0 候選單字兜底）；
 *   3. [confirmed]：12 鍵確認態三區明確混排（第一區最多 12 個引擎真詞 → 第二區 16 個首段常用單字 → 第三區長尾與 OpenCC）。
 */
internal object RecommendationLayer {

    private const val BAR_ITEMS = PanelTuning.BAR_ITEMS
    private const val FIRST_SEGMENT_CHARS = PanelTuning.FIRST_SEGMENT_CHARS
    private const val CONFIRM_ZONE1_WORD_LIMIT = 12
    private const val CONFIRM_SINGLE_SYLLABLE_WORD_LIMIT = 4
    private const val CONFIRM_ZONE2_CHAR_LIMIT = 16

    data class Result(
        val barEntries: List<CandidateItem>,
        val recommend: List<CandidateItem>,
    )

    /** 路徑 A：純引擎直出模式（零 App 編排介入）。 */
    fun engineOnly(candidates: List<CandidateItem>, wantGroups: Boolean): Result = Result(
        barEntries = candidates.take(BAR_ITEMS),
        recommend = if (wantGroups) candidates else emptyList(),
    )

    /** 路徑 B：12 鍵常規態（1 主 + 3 輕輔助）。 */
    fun normal(
        ordered: List<CandidateItem>,
        barOrdered: List<CandidateItem>,
        fallbackChars: List<CandidateItem>,
        prefixCandidates: List<CandidateItem>,
        remaining: String,
        inputBinder: CandidateSelection.InputBinder,
        wantGroups: Boolean,
        mapFallbackLetters: Boolean,
        firstSegmentSyllables: Set<String> = emptySet(),
    ): Result {
        val barCandidates = if (mapFallbackLetters) {
            CandidateRanking.preferCompleteFirst(barOrdered.map(inputBinder::bind), remaining)
        } else {
            barOrdered
        }
        val barEntries = if (ordered.isEmpty() && fallbackChars.isNotEmpty()) {
            fallbackChars.take(BAR_ITEMS)
        } else {
            withFirstSegmentChars(
                CandidateRanking.rankBar(barCandidates, BAR_ITEMS),
                barCandidates,
                remaining,
                firstSegmentSyllables,
            )
        }
        val recommend = if (wantGroups) recommendWords(ordered, fallbackChars) else emptyList()
        val barWithPrefix = if (mapFallbackLetters && prefixCandidates.isNotEmpty()) {
            injectPrefixSentences(barEntries, prefixCandidates, remaining, BAR_ITEMS, maxInject = 2, minGapChars = 2)
        } else {
            barEntries
        }
        val finalBar = if (mapFallbackLetters) {
            NeuralLmReranker.rerankBar(barWithPrefix, remaining)
        } else {
            barWithPrefix
        }
        val recommendWithPrefix = if (mapFallbackLetters && prefixCandidates.isNotEmpty()) {
            injectPrefixSentences(recommend, prefixCandidates, remaining, recommend.size + 4, maxInject = 4, minGapChars = 1)
        } else {
            recommend
        }
        return Result(barEntries = finalBar, recommend = recommendWithPrefix)
    }

    /**
     * 路徑 C：12 鍵拼音確認態（引擎全圖剪枝原生重算為主，App 只做三區明確混排與首段單字補位）：
     * - 第一區（最多 12 個引擎多字真詞，!openccModified && isWordLike）：
     *   - >=2 確切音節：引擎全碼/超長（≤2）→ 引擎精確全確認真詞 → 引擎前綴多字真詞（按跨度降序）；
     *   - 1 確切音節或純聲母：引擎多字真詞原序。
     * - 第二區（最多 16 個）：首段常用單字。
     * - 第三區（長尾）：其餘多字詞、OpenCC 顏文字/帶釋義單字與其餘生僻單字。
     */
    fun confirmed(
        engineWords: List<CandidateItem>,
        barEngineWords: List<CandidateItem>,
        firstChars: List<CandidateItem>,
        confirmedExactEnd: Int,
        codeLength: Int,
        exactCount: Int,
        wantGroups: Boolean,
    ): Result {
        val recommend = if (wantGroups) {
            tierConfirmed(engineWords, firstChars, confirmedExactEnd, codeLength, exactCount)
        } else {
            emptyList()
        }
        val bar = tierConfirmed(barEngineWords, firstChars, confirmedExactEnd, codeLength, exactCount)
            .take(BAR_ITEMS)
        return Result(barEntries = bar, recommend = recommend)
    }

    private fun isRealMultiWord(item: CandidateItem): Boolean =
        !item.openccModified && CandidateRanking.isWordLike(item.text)

    private fun tierConfirmed(
        engineWords: List<CandidateItem>,
        firstChars: List<CandidateItem>,
        confirmedExactEnd: Int,
        codeLength: Int,
        exactCount: Int,
    ): List<CandidateItem> {
        val headChars = firstChars.take(CONFIRM_ZONE2_CHAR_LIMIT)
        val tailChars = firstChars.drop(CONFIRM_ZONE2_CHAR_LIMIT)

        if (exactCount >= 2 && confirmedExactEnd > 0) {
            val overFull = ArrayList<CandidateItem>()
            val overLong = ArrayList<CandidateItem>()
            val exactWords = ArrayList<CandidateItem>()
            val prefixMultiWords = ArrayList<CandidateItem>()
            val tailNonWords = ArrayList<CandidateItem>()
            for (w in engineWords) {
                if (!isRealMultiWord(w)) {
                    tailNonWords.add(w)
                    continue
                }
                val end = w.inputSpan?.end ?: 0
                when {
                    end >= codeLength && end > confirmedExactEnd -> overFull.add(w)
                    end > confirmedExactEnd -> overLong.add(w)
                    end == confirmedExactEnd -> exactWords.add(w)
                    else -> prefixMultiWords.add(w)
                }
            }
            val sortedPrefixMulti = prefixMultiWords.sortedByDescending { it.inputSpan?.end ?: 0 }
            val overAll = overFull + overLong

            val zone1 = ArrayList<CandidateItem>(CONFIRM_ZONE1_WORD_LIMIT)
            val seen = HashSet<String>(CONFIRM_ZONE1_WORD_LIMIT * 2)
            fun addZone1(item: CandidateItem): Boolean {
                if (zone1.size >= CONFIRM_ZONE1_WORD_LIMIT) return false
                if (!seen.add(item.text)) return false
                zone1.add(item)
                return true
            }

            var l1Count = 0
            for (item in overAll) {
                if (l1Count >= 2) break
                if (addZone1(item)) l1Count++
            }
            for (item in exactWords) {
                if (!addZone1(item)) break
            }
            for (item in sortedPrefixMulti) {
                if (!addZone1(item)) break
            }

            return (zone1 + headChars + exactWords + sortedPrefixMulti + overAll + tailChars + tailNonWords)
                .distinctBy { it.text }
        }

        // 1 確切音節（如 de / ge）或純聲母確認態：
        // 1) 若引擎原生已將高頻單字（如「的」「个」）排在首部，直接保留其原生高順位，不強行壓到多字詞後面；
        // 2) 其餘多字詞只佔前 4 格，緊接著立刻展示首段常用單字（確保候選條第一屏一眼可選到高頻單字）；
        // 3) OpenCC 顏文字/帶釋義條目仍保留在最末長尾區。
        val isCleanSingleChar: (CandidateItem) -> Boolean = {
            !it.openccModified && CandidateRanking.isSingleCjkChar(it.text)
        }
        val leadingEngineChars = engineWords.takeWhile(isCleanSingleChar)
        val restEngine = engineWords.drop(leadingEngineChars.size)
        val engineMulti = ArrayList<CandidateItem>(restEngine.size)
        val engineSingleChars = ArrayList<CandidateItem>()
        val engineOthers = ArrayList<CandidateItem>()
        for (item in restEngine) {
            when {
                isRealMultiWord(item) -> engineMulti.add(item)
                isCleanSingleChar(item) -> engineSingleChars.add(item)
                else -> engineOthers.add(item)
            }
        }
        val mergedChars = (engineSingleChars + firstChars).distinctBy { it.text }
        val mergedHeadChars = mergedChars.take(CONFIRM_ZONE2_CHAR_LIMIT)
        val mergedTailChars = mergedChars.drop(CONFIRM_ZONE2_CHAR_LIMIT)
        return (
            leadingEngineChars +
                engineMulti.take(CONFIRM_SINGLE_SYLLABLE_WORD_LIMIT) +
                mergedHeadChars +
                engineMulti.drop(CONFIRM_SINGLE_SYLLABLE_WORD_LIMIT) +
                mergedTailChars +
                engineOthers
            ).distinctBy { it.text }
    }

    /** 展開面板常規態推薦分檔：30 詞（2 字 / 3 字 / 4+ 字各 10，不足順補）+ 10 單字。 */
    internal fun recommendWords(
        engineCandidates: List<CandidateItem>,
        fallbackChars: List<CandidateItem> = emptyList(),
    ): List<CandidateItem> {
        val seen = HashSet<String>()
        val wordCandidates = ArrayList<CandidateItem>(PanelTuning.RECOMMEND_WORDS * 2)
        val chars = ArrayList<CandidateItem>(PanelTuning.RECOMMEND_CHARS)

        fun addWord(item: CandidateItem) {
            if (item.text.isEmpty() || !seen.add(item.text)) return
            wordCandidates.add(item)
        }

        fun addChar(item: CandidateItem) {
            if (item.text.length != 1 || !seen.add(item.text)) return
            if (chars.size < PanelTuning.RECOMMEND_CHARS) chars.add(item)
        }

        CandidateRanking.fullBarOrder(engineCandidates).forEach { item ->
            when {
                CandidateRanking.isWordLike(item.text) ||
                    (item.text.length >= 2 && item.comment.isNotBlank() && item.text.any { it.isLetter() }) -> addWord(item)
                CandidateRanking.isSingleCjkChar(item.text) -> addChar(item)
            }
        }
        val quotas = intArrayOf(
            PanelTuning.RECOMMEND_WORDS_TWO,
            PanelTuning.RECOMMEND_WORDS_THREE,
            PanelTuning.RECOMMEND_WORDS_FOUR_PLUS,
        )
        val picked = IntArray(3)
        val words = ArrayList<CandidateItem>(PanelTuning.RECOMMEND_WORDS)
        val overflow = ArrayList<CandidateItem>(wordCandidates.size)
        wordCandidates.forEach { item ->
            val bucket = when (item.text.length) {
                2 -> 0
                3 -> 1
                else -> if (item.text.length >= 4) 2 else 0
            }
            if (picked[bucket] < quotas[bucket]) {
                picked[bucket]++
                words.add(item)
            } else {
                overflow.add(item)
            }
        }
        var extra = 0
        while (words.size < PanelTuning.RECOMMEND_WORDS && extra < overflow.size) {
            words.add(overflow[extra++])
        }
        fallbackChars.forEach(::addChar)
        return words + chars
    }

    /** 長句前綴成句保底：不搶佔 #0，重綁 inputSpan 確保可點擊截斷；候選條與面板分層配額。 */
    internal fun injectPrefixSentences(
        base: List<CandidateItem>,
        prefixes: List<CandidateItem>,
        remaining: String,
        limit: Int,
        maxInject: Int = 2,
        minGapChars: Int = 2,
    ): List<CandidateItem> {
        if (prefixes.isEmpty() || base.isEmpty() || maxInject <= 0) return base
        val existing = base.mapTo(HashSet(base.size)) { it.text }
        val candidates = prefixes.filter { item ->
            val span = item.inputSpan
            item.text.length >= 2 &&
                item.text !in existing &&
                span != null &&
                span.end in 3 until remaining.length &&
                span.reading.isNotBlank()
        }.sortedByDescending { it.inputSpan!!.end }
        if (candidates.isEmpty()) return base

        val picked = ArrayList<CandidateItem>(maxInject)
        for (item in candidates) {
            val prev = picked.lastOrNull()
            if (prev != null && minGapChars > 1) {
                val gap = prev.text.length - item.text.length
                if (gap < minGapChars) continue
            }
            val span = item.inputSpan!!
            picked.add(
                item.copy(
                    index = -1,
                    engineSpan = null,
                    restCode = remaining.substring(span.end),
                    inputSpan = InputCodeSpan(code = remaining, end = span.end, reading = span.reading),
                ),
            )
            if (picked.size >= maxInject) break
        }
        if (picked.isEmpty()) return base
        val merged = ArrayList<CandidateItem>(base.size + picked.size)
        merged.add(base[0])
        merged.addAll(picked)
        for (i in 1 until base.size) merged.add(base[i])
        return if (merged.size > limit) merged.subList(0, limit) else merged
    }

    /** 多音節候選條內全無單字時，僅在末尾補最多 4 個首段單字，不擠掉首候選。 */
    private fun withFirstSegmentChars(
        bar: List<CandidateItem>,
        ranked: List<CandidateItem>,
        remaining: String,
        firstSegmentSyllables: Set<String>,
    ): List<CandidateItem> {
        if (remaining.isEmpty() || bar.isEmpty() || bar.any { it.text.length == 1 }) return bar
        if (firstSegmentSyllables.isEmpty() || ranked.none { it.text.length == 1 }) return bar
        val chars = ranked.asSequence()
            .filter { it.text.length == 1 }
            .filter { it.comment.trim().substringBefore(' ') in firstSegmentSyllables }
            .distinctBy { it.text }
            .take(FIRST_SEGMENT_CHARS)
            .toList()
        if (chars.isEmpty()) return bar
        val merged = (bar.take((BAR_ITEMS - chars.size).coerceAtLeast(1)) + chars)
            .distinctBy { it.text }
            .take(BAR_ITEMS)
        return if (merged.firstOrNull()?.text == bar.first().text) merged else bar
    }
}
