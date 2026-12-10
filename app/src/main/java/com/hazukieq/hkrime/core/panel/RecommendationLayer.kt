package com.hazukieq.hkrime.core.panel

import com.hazukieq.hkrime.core.Rime
import com.hazukieq.hkrime.core.multikey.CandidateSelection

/**
 * App 側唯一推薦代理人（Recommendation Layer）。
 *
 * 職責邊界：
 * - 所有核心語言學推薦（詞典、用戶詞庫、動態 Bigram、KenLM/.gram 語言模型、引擎級神經精排、確認態全圖剪枝重算）
 *   全部由 Native librime 引擎原生完成；
 * - 本層不自造假詞、不覆蓋引擎主序，負責兩種輸入狀態的邊界編排與分流：
 *   1. [normal]：多鍵常規態（全碼置頂 + 條末單字補位 + 長句前綴保底分流 + 面板 30 詞 10 字分檔 + 0 候選單字兜底）；
 *   2. [confirmed]：多鍵確認態三區明確混排（第一區最多 12 個引擎真詞 → 第二區 16 個首段常用單字 → 第三區長尾與 OpenCC）。
 */
internal object RecommendationLayer {

    private const val BAR_ITEMS = PanelTuning.BAR_ITEMS
    private const val FIRST_SCREEN_BAR_ITEMS = PanelTuning.FIRST_SCREEN_BAR_ITEMS
    private const val FIRST_SEGMENT_CHARS = PanelTuning.FIRST_SEGMENT_CHARS
    private const val CONFIRM_ZONE1_WORD_LIMIT = 12
    private const val CONFIRM_SINGLE_SYLLABLE_WORD_LIMIT = 4
    private const val CONFIRM_ZONE2_CHAR_LIMIT = 16

    data class Result(
        val barEntries: List<CandidateItem>,
        val recommend: List<CandidateItem>,
    )

    /** 路徑 A：多鍵常規態（1 主 + 3 輕輔助）。 */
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
        val barWithPrefix = if (mapFallbackLetters && prefixCandidates.isNotEmpty()) {
            injectPrefixSentences(barEntries, prefixCandidates, remaining, BAR_ITEMS, maxInject = 2, minGapChars = 2)
        } else {
            barEntries
        }
        val rerankedBar = if (mapFallbackLetters) {
            NeuralLmReranker.rerankBar(barWithPrefix, remaining)
        } else {
            barWithPrefix
        }
        val bestBarSentence = rerankedBar.firstOrNull { it.text.length >= 5 }
        val barStaggered = if (mapFallbackLetters && bestBarSentence != null) {
            buildStaggeredPrefixes(bestBarSentence, remaining, inputBinder, maxCuts = 2)
        } else {
            emptyList()
        }
        val finalBar = if (bestBarSentence != null && barStaggered.isNotEmpty()) {
            val rest = limitLongSentences(rerankedBar.filterNot { it.text == bestBarSentence.text }, maxLongSentences = 0)
            (listOf(bestBarSentence) + barStaggered + rest).distinctBy { it.text }.take(BAR_ITEMS)
        } else {
            limitLongSentences(rerankedBar, maxLongSentences = 1).take(BAR_ITEMS)
        }

        val recommend = if (wantGroups) {
            buildStaggeredRecommend(
                ordered = ordered,
                bestSentence = bestBarSentence,
                fallbackChars = fallbackChars,
                remaining = remaining,
                inputBinder = inputBinder,
                mapFallbackLetters = mapFallbackLetters,
            )
        } else {
            emptyList()
        }
        return Result(barEntries = finalBar, recommend = recommend)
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
        remaining: String = "",
        inputBinder: CandidateSelection.InputBinder? = null,
    ): Result {
        // 1) 短中碼（2..8 鍵）走端側 NeuralLM 精排（selectEligibleSlots 已守衛長句不二次重排）。
        val rerankedEngine = if (engineWords.size >= 2) {
            NeuralLmReranker.rerankBar(engineWords, remaining, codeLenOverride = codeLength)
        } else {
            engineWords
        }
        val rerankedBar = if (barEngineWords.size >= 2) {
            NeuralLmReranker.rerankBar(barEngineWords, remaining, codeLenOverride = codeLength)
        } else {
            barEngineWords
        }
        // 2) 先收束 >=5 字長句為唯一最優 1 條，再做三區分檔，避免 4 個槽位被重複長句佔滿並在事後刪空。
        val compactedEngine = limitLongSentences(rerankedEngine, maxLongSentences = 1)
        val compactedBar = limitLongSentences(rerankedBar, maxLongSentences = 1)

        fun injectConfirmedStaggered(tiered: List<CandidateItem>, maxCuts: Int): List<CandidateItem> {
            if (remaining.isEmpty() || inputBinder == null) return tiered
            val best = tiered.firstOrNull { it.text.length >= 5 } ?: return tiered
            val cuts = buildStaggeredPrefixes(best, remaining, inputBinder, maxCuts = maxCuts)
            if (cuts.isEmpty()) return tiered
            val bestIdx = tiered.indexOfFirst { it.text == best.text }
            if (bestIdx < 0) return tiered
            val head = tiered.subList(0, bestIdx + 1)
            val tail = tiered.subList(bestIdx + 1, tiered.size)
            return (head + cuts + tail).distinctBy { it.text }
        }

        val recommend = if (wantGroups) {
            injectConfirmedStaggered(
                tierConfirmed(compactedEngine, firstChars, confirmedExactEnd, codeLength, exactCount),
                maxCuts = 3,
            )
        } else {
            emptyList()
        }
        val bar = injectConfirmedStaggered(
            tierConfirmed(compactedBar, firstChars, confirmedExactEnd, codeLength, exactCount),
            maxCuts = 2,
        ).take(BAR_ITEMS)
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
                if (l1Count >= 1) break
                if (addZone1(item)) l1Count++
            }
            val exactZone1Cap = if (exactCount >= 5) 1 else CONFIRM_ZONE1_WORD_LIMIT
            var exactAdded = 0
            for (item in exactWords) {
                if (exactAdded >= exactZone1Cap) break
                if (addZone1(item)) exactAdded++
            }
            // 長句確認態下，首句後最多留 3 個不同長度的前綴詞，緊接著立刻露出一行首段單字（不用翻屏、不用去左列點音節）
            val prefixCap = if (exactCount >= 5) 3 else CONFIRM_ZONE1_WORD_LIMIT
            var prefixAdded = 0
            for (item in sortedPrefixMulti) {
                if (prefixAdded >= prefixCap) break
                if (addZone1(item)) prefixAdded++
            }

            return (zone1 + sortedPrefixMulti + exactWords + overAll + firstChars + tailNonWords)
                .distinctBy { it.text }
        }

        // 1 確切音節（如 zu / dun / de）或純聲母確認態：
        // - 僅當單音節已覆蓋全部剩餘碼（無多音節半組合詞）時，直接連續按字頻列出全部單字；
        // - 後方仍有剩餘尾碼或純聲母確認態時，保持前 4 詞 → 16 單字 → 其餘半組合詞 → 剩餘單字，不讓單字牆壓掉半組合詞。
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
        if (exactCount == 1 && confirmedExactEnd >= codeLength && codeLength > 0) {
            return (leadingEngineChars + mergedChars + engineMulti + engineOthers)
                .distinctBy { it.text }
        }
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

    private const val SENTENCE_SEGMENTS_PROPERTY = "hkrime_sentence_segments"

    internal data class WordSegment(val text: String, val keySpan: Int)

    /** 解析引擎導出的 Top-5 整句真實 Viterbi 詞邊界（`text|w1:len1,w2:len2,...`）。 */
    internal fun parseSentenceSegments(raw: String?, sentenceText: String): List<WordSegment> {
        if (raw.isNullOrBlank() || sentenceText.isEmpty()) return emptyList()
        for (line in raw.lineSequence()) {
            val sep = line.indexOf('|')
            if (sep <= 0) continue
            if (line.substring(0, sep) != sentenceText) continue
            val parts = line.substring(sep + 1).split(',')
            val out = ArrayList<WordSegment>(parts.size)
            for (part in parts) {
                val colon = part.lastIndexOf(':')
                if (colon <= 0) return emptyList()
                val word = part.substring(0, colon)
                val span = part.substring(colon + 1).toIntOrNull() ?: return emptyList()
                if (word.isEmpty() || span <= 0) return emptyList()
                out.add(WordSegment(word, span))
            }
            return if (out.size >= 2) out else emptyList()
        }
        return emptyList()
    }

    /**
     * 嚴格沿引擎真實 Viterbi 詞邊界（絕不劈詞、絕不按字數硬截）挑選自然階梯前綴：
     * - 最多 1 條自然「前半句」（>= 5 字、最接近整句 55% 位置的真實詞邊界，不連佔多整行）；
     * - 最多 2 條「首詞短語」（2~4 字的真實詞邊界，如「中国成功」「中国」，同行並排）。
     * 每個前綴直接繼承引擎精確原碼跨度 [CandidateSelection.InputSpan]，點擊即安全消費、支持 DEL 撤回。
     */
    internal fun buildStaggeredPrefixes(
        bestSentence: CandidateItem,
        remaining: String,
        inputBinder: CandidateSelection.InputBinder,
        maxCuts: Int = 3,
        segmentsRaw: String? = runCatching { Rime.getProperty(SENTENCE_SEGMENTS_PROPERTY) }.getOrNull(),
    ): List<CandidateItem> {
        val text = bestSentence.text
        val n = text.length
        if (n < 5) return emptyList()
        val segments = parseSentenceSegments(segmentsRaw, text)
        if (segments.size < 2) return emptyList()

        val reading = bestSentence.inputSpan?.reading?.ifBlank { bestSentence.comment } ?: bestSentence.comment
        val syls = reading.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
        val hasSyls = syls.size == n

        // 累積所有真實詞邊界前綴（不含整句本身）
        data class BoundaryPrefix(val prefixText: String, val charLen: Int, val keyEnd: Int)
        val allBoundaries = ArrayList<BoundaryPrefix>(segments.size - 1)
        val sb = StringBuilder(n)
        var cumKey = 0
        for (i in 0 until segments.size - 1) {
            val seg = segments[i]
            sb.append(seg.text)
            cumKey += seg.keySpan
            if (sb.length >= 2 && cumKey in 2 until remaining.length) {
                allBoundaries.add(BoundaryPrefix(sb.toString(), sb.length, cumKey))
            }
        }
        if (allBoundaries.isEmpty()) return emptyList()

        val chosen = ArrayList<BoundaryPrefix>(maxCuts)
        // 1) 最多 1 條自然「前半句」（>= 5 字、最接近 0.55 * n）
        val targetMid = n * 0.55
        val bestHalf = allBoundaries
            .filter { it.charLen >= 5 }
            .minByOrNull { kotlin.math.abs(it.charLen - targetMid) }
        if (bestHalf != null && chosen.size < maxCuts) {
            chosen.add(bestHalf)
        }
        // 2) 最多 2 條首詞/短語（2~4 字，按長度降序，如「中国成功」「中国」）
        val shortOnes = allBoundaries
            .filter { it.charLen in 2..4 }
            .sortedByDescending { it.charLen }
        for (bp in shortOnes) {
            if (chosen.size >= maxCuts) break
            if (chosen.none { it.charLen == bp.charLen }) {
                chosen.add(bp)
            }
        }

        return chosen.map { bp ->
            val prefixReading = if (hasSyls) {
                syls.subList(0, bp.charLen).joinToString(" ")
            } else {
                remaining.substring(0, bp.keyEnd)
            }
            val rawItem = CandidateItem(
                text = bp.prefixText,
                comment = prefixReading,
                index = -1,
                inputSpan = InputCodeSpan(
                    code = remaining,
                    end = bp.keyEnd,
                    reading = prefixReading,
                ),
            )
            // 優先使用引擎精確詞邊界 span（不依賴二次猜測）
            if (rawItem.inputSpan != null) rawItem else inputBinder.bind(rawItem)
        }
    }

    /**
     * 展開面板常規態「1 條最優整句 + 1 條自然半句 + 首詞短語 + 首音節對齊單字 + 其餘短詞與單字」編排：
     * - 整句置頂第 1 位，絕不被無關二字雜詞擠下；
     * - 嚴格按引擎真實詞邊界出 1 條自然半句 + 1~2 條首詞短語（絕不劈詞）；
     * - 單字區優先對齊最優整句的首音節（如 `zung` 先出「中/終/種/眾」），再補同鍵高頻單字，
     *   確保迫切選單字時在首屏即可一眼點中，無需點左列或翻屏。
     */
    private fun buildStaggeredRecommend(
        ordered: List<CandidateItem>,
        bestSentence: CandidateItem?,
        fallbackChars: List<CandidateItem>,
        remaining: String,
        inputBinder: CandidateSelection.InputBinder,
        mapFallbackLetters: Boolean,
    ): List<CandidateItem> {
        val base = recommendWords(ordered, fallbackChars)
        if (bestSentence == null || bestSentence.text.length < 5) return base

        val staggered = if (mapFallbackLetters) {
            buildStaggeredPrefixes(bestSentence, remaining, inputBinder, maxCuts = 3)
        } else {
            emptyList()
        }
        val bestFirstSyl = (bestSentence.inputSpan?.reading?.ifBlank { bestSentence.comment } ?: bestSentence.comment)
            .trim()
            .substringBefore(' ')
            .lowercase()
        val allChars = (base.filter { it.text.length == 1 } + fallbackChars.filter { it.text.length == 1 })
            .distinctBy { it.text }
        val alignedChars = if (bestFirstSyl.isNotEmpty()) {
            val matched = allChars.filter { c ->
                val r = (c.inputSpan?.reading?.ifBlank { c.comment } ?: c.comment).trim().lowercase()
                r == bestFirstSyl
            }
            val others = allChars.filterNot { c ->
                val r = (c.inputSpan?.reading?.ifBlank { c.comment } ?: c.comment).trim().lowercase()
                r == bestFirstSyl
            }
            matched + others
        } else {
            allChars
        }
        val shortWords = base.filter { it.text.length in 2..4 }
        return (listOf(bestSentence) + staggered + shortWords + alignedChars)
            .distinctBy { it.text }
    }

    /**
     * 長句（>= 5 字）精簡約束（全方案通用）：
     * 引擎內部已完成 N-best + NeuralLM 精排，展示層對 >= 5 字的長句只保留模型判定最優的
     * [maxLongSentences] 條（默認 1 條），避免多條僅差 1~2 字的長句霸屏，讓 4/3/2 字短詞與單字形成長短階梯。
     */
    internal fun limitLongSentences(
        items: List<CandidateItem>,
        maxLongSentences: Int = 1,
    ): List<CandidateItem> {
        var longKept = 0
        val out = ArrayList<CandidateItem>(items.size)
        for (item in items) {
            if (item.text.length >= 5) {
                if (longKept >= maxLongSentences) continue
                longKept++
            }
            out.add(item)
        }
        return out
    }

    /** 展開面板常規態推薦分檔：30 詞（2 字 / 3 字 / 4+ 字各 10，不足順補）+ 10 單字；
     *  >= 5 字長句僅保留最優 1 條，4 字詞保留成語/四字詞，與 3/2 字詞形成長短階梯。 */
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

        limitLongSentences(CandidateRanking.fullBarOrder(engineCandidates), maxLongSentences = 1).forEach { item ->
            when {
                CandidateRanking.isWordLike(item.text) ||
                    (item.text.length >= 2 && item.comment.isNotBlank() && item.text.any { it.isLetter() }) -> addWord(item)
                CandidateRanking.isSingleCjkChar(item.text) -> addChar(item)
            }
        }
        val bucket4Plus = ArrayList<CandidateItem>(PanelTuning.RECOMMEND_WORDS_FOUR_PLUS)
        val bucket3 = ArrayList<CandidateItem>(PanelTuning.RECOMMEND_WORDS_THREE)
        val bucket2 = ArrayList<CandidateItem>(PanelTuning.RECOMMEND_WORDS_TWO)
        val overflow = ArrayList<CandidateItem>(wordCandidates.size)
        wordCandidates.forEach { item ->
            when {
                item.text.length >= 4 -> {
                    if (bucket4Plus.size < PanelTuning.RECOMMEND_WORDS_FOUR_PLUS) bucket4Plus.add(item)
                    else overflow.add(item)
                }
                item.text.length == 3 -> {
                    if (bucket3.size < PanelTuning.RECOMMEND_WORDS_THREE) bucket3.add(item)
                    else overflow.add(item)
                }
                else -> {
                    if (bucket2.size < PanelTuning.RECOMMEND_WORDS_TWO) bucket2.add(item)
                    else overflow.add(item)
                }
            }
        }
        val words = ArrayList<CandidateItem>(PanelTuning.RECOMMEND_WORDS)
        words.addAll(bucket4Plus)
        words.addAll(bucket3)
        words.addAll(bucket2)
        if (words.size < PanelTuning.RECOMMEND_WORDS && overflow.isNotEmpty()) {
            // 某檔不足時，餘量亦按字長由長到短（同長保引擎原序）順補，維持清晰半組合詞階梯。
            val sortedOverflow = overflow.sortedByDescending { it.text.length }
            for (item in sortedOverflow) {
                if (words.size >= PanelTuning.RECOMMEND_WORDS) break
                words.add(item)
            }
            words.sortByDescending { it.text.length }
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

    /** 多音節候選條首屏內全無單字時，在首屏末尾補最多 4 個首段單字，不擠掉首候選，後方保留可滾動長尾詞。 */
    private fun withFirstSegmentChars(
        bar: List<CandidateItem>,
        ranked: List<CandidateItem>,
        remaining: String,
        firstSegmentSyllables: Set<String>,
    ): List<CandidateItem> {
        if (remaining.isEmpty() || bar.isEmpty()) return bar
        if (bar.take(FIRST_SCREEN_BAR_ITEMS).any { it.text.length == 1 }) return bar
        if (firstSegmentSyllables.isEmpty() || ranked.none { it.text.length == 1 }) return bar
        val chars = ranked.asSequence()
            .filter { it.text.length == 1 }
            .filter { it.comment.trim().substringBefore(' ') in firstSegmentSyllables }
            .distinctBy { it.text }
            .take(FIRST_SEGMENT_CHARS)
            .toList()
        if (chars.isEmpty()) return bar
        val headLimit = (FIRST_SCREEN_BAR_ITEMS - chars.size).coerceAtLeast(1)
        val head = bar.take(headLimit)
        val tail = if (bar.size > headLimit) bar.subList(headLimit, bar.size) else emptyList()
        val merged = (head + chars + tail)
            .distinctBy { it.text }
            .take(BAR_ITEMS)
        return if (merged.firstOrNull()?.text == bar.first().text) merged else bar
    }
}
