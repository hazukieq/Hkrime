package com.hazukieq.hkrime.core.panel

import com.hazukieq.hkrime.core.Hkrime
import com.hazukieq.hkrime.core.multikey.CandidateSelection

/**
 * App 側唯一推薦代理人（Recommendation Layer）。
 *
 * 職責邊界：
 * - 所有核心語言學推薦（詞典、用戶詞庫、動態 Bigram、KenLM/.gram 語言模型、引擎級神經精排、確認態全圖剪枝重算）
 *   全部由 Native librime 引擎原生完成；
 * - 本層不自造假詞、不覆蓋引擎主序，負責兩種輸入狀態的邊界編排與分流：
 *   [normal] 與 [confirmed] 共用 [recommendWords]；面板配額不改動條內候選。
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
        val bestBarSentence = rerankedBar.firstOrNull()?.takeIf { it.text.length >= 5 }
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
            val bound = ordered.map(inputBinder::bind)
            val base = recommendWords(bound, fallbackChars, remaining, preferred = finalBar.firstOrNull())
            val panel = withPanelPrefixes(base, remaining, inputBinder)
            if (mapFallbackLetters && bound.none { it.covers(remaining) }) {
                injectPrefixSentences(panel, prefixCandidates, remaining, panel.size + 4, 4, 1)
            } else panel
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
        val compactedBar = limitLongSentences(rerankedBar, maxLongSentences = 1)
        val recommend = if (wantGroups) {
            val single = exactCount == 1 && confirmedExactEnd == codeLength && codeLength > 0
            val base = recommendWords(
                rerankedEngine, firstChars, remaining, confirmed = true, single = single,
                exactEnd = confirmedExactEnd.takeIf { exactCount >= 2 },
                preferred = rerankedBar.firstOrNull(),
                charLimit = maxOf(PanelTuning.RECOMMEND_CHARS, engineWords.size),
            )
            withPanelPrefixes(base, remaining, inputBinder)
        } else {
            emptyList()
        }
        val bar = withPanelPrefixes(
            tierConfirmed(compactedBar, firstChars, confirmedExactEnd, codeLength, exactCount),
            remaining, inputBinder, maxCuts = 2,
        ).take(BAR_ITEMS)
        return Result(barEntries = bar, recommend = recommend)
    }

    /**
     * 26 鍵音碼 / 雙拼與外設鍵盤共用的線性候選條編排：
     * - 嚴格保留引擎（userdb 調頻 + KenLM + 動態 Bigram）主序，絕不按「詞區 / 單字區」強制分區，
     *   確保用戶多次選中單字（如 `了`）後立即按引擎調頻置前；
     * - 淘汰未覆蓋全碼的半截拼句，對 >= 5 字長句限流至 1 條；
     * - 接入端側 [NeuralLmReranker.rerankBar]（短中碼同跨度精排與在線糾錯自修復）；
     * - 將 OpenCC 顏文字/非正文符號沉底，按正文去重。
     */
    internal fun directBar(
        displayFlat: List<CandidateItem>,
        remaining: String,
        consumedEnd: Int = 0,
        limit: Int = BAR_ITEMS,
    ): List<CandidateItem> {
        if (displayFlat.isEmpty() || limit <= 0) return emptyList()
        val main = ArrayList<CandidateItem>(displayFlat.size)
        val extras = ArrayList<CandidateItem>()
        val seen = HashSet<String>(displayFlat.size * 2)
        for (item in displayFlat) {
            val text = item.text
            if (text.isBlank()) continue
            if (item.isSentence && !item.covers(remaining, consumedEnd)) continue
            if (!seen.add(text)) continue
            if (item.openccModified && CandidateRanking.hasNonTextSymbol(text)) {
                extras.add(item)
            } else {
                main.add(item)
            }
        }
        val compacted = limitLongSentences(main, maxLongSentences = 1)
        val reranked = if (compacted.size >= 2) {
            NeuralLmReranker.rerankBar(compacted, remaining)
        } else {
            compacted
        }
        val merged = if (extras.isEmpty()) reranked else reranked + extras
        return if (merged.size > limit) merged.subList(0, limit) else merged
    }

    /**
     * 路徑 B：26 鍵音碼 / 雙拼展開區統一編排（與多鍵共用 [recommendWords]）：
     * - 固定候選條走 [directBar] 嚴格保留引擎調頻序 + 長句限流（≤1）+ 端側神經精排；
     * - 展開面板走 [recommendWords] 統一分流：覆蓋全碼整句（≤2，≥5 字最多 1）→ 詞典真詞（按字長配額）
     *   → 首音節對齊單字 → OpenCC 顏文字沉底；
     * - 單音節或已激活左列首音節過濾（`single = true`）時單字置頂；點擊「全部」或單字全量加載時放開單字上限。
     */
    fun direct(
        displayFlat: List<CandidateItem>,
        remaining: String,
        consumedEnd: Int = 0,
        single: Boolean = false,
        maxCandidates: Int = PanelTuning.CONFIRM_RECOMMEND_LIMIT,
    ): Result {
        val bar = directBar(displayFlat, remaining, consumedEnd, BAR_ITEMS)
        if (displayFlat.isEmpty()) return Result(barEntries = bar, recommend = emptyList())
        val charLimit = if (maxCandidates > PanelTuning.CONFIRM_RECOMMEND_LIMIT) {
            maxCandidates
        } else {
            PanelTuning.RECOMMEND_CHARS
        }
        val arranged = recommendWords(
            engineCandidates = displayFlat,
            remaining = remaining,
            confirmed = false,
            single = single,
            preferred = bar.firstOrNull(),
            consumedEnd = consumedEnd,
            detectAbbrevSpan = false,
            charLimit = charLimit,
        )
        val recommend = arranged.ifEmpty { directBar(displayFlat, remaining, consumedEnd, maxCandidates) }
        return Result(barEntries = bar, recommend = recommend)
    }

    private fun isRealMultiWord(item: CandidateItem): Boolean =
        CandidateRanking.isWordLike(item.text) &&
            (!item.openccModified || !CandidateRanking.hasNonTextSymbol(item.text))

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

            val zone1 = ArrayList<CandidateItem>(CONFIRM_ZONE1_WORD_LIMIT)
            val seen = HashSet<String>(CONFIRM_ZONE1_WORD_LIMIT * 2)
            fun addZone1(item: CandidateItem): Boolean {
                if (zone1.size >= CONFIRM_ZONE1_WORD_LIMIT) return false
                if (!seen.add(item.text)) return false
                zone1.add(item)
                return true
            }

            // 第一區：僅取最多 2 條真正覆蓋全碼的整句（絕不把半截超長 overLong 垃圾如「月影天也/月影天」放進首區），
            // 緊接著放精確匹配用戶已確認跨度的真詞（exactWords）與少量前綴詞；
            // 第二區緊接首段常用單字（16 個），第三區放其餘精確詞/前綴詞/剩餘單字/長尾。
            val overFullCap = if (exactCount >= 5) 1 else 2
            var l1Count = 0
            for (item in overFull) {
                if (l1Count >= overFullCap) break
                if (addZone1(item)) l1Count++
            }
            val exactZone1Cap = if (exactCount >= 5) 1 else CONFIRM_ZONE1_WORD_LIMIT
            var exactAdded = 0
            for (item in exactWords) {
                if (exactAdded >= exactZone1Cap) break
                if (addZone1(item)) exactAdded++
            }
            // 長句確認態下，首句後最多留 3 個不同長度的前綴詞，緊接著立刻露出一行首段單字（不用翻屏、不用去左列點音節）
            val prefixCap = if (exactCount >= 5) 3 else 4
            var prefixAdded = 0
            for (item in sortedPrefixMulti) {
                if (prefixAdded >= prefixCap) break
                if (addZone1(item)) prefixAdded++
            }

            val headChars = firstChars.take(CONFIRM_ZONE2_CHAR_LIMIT)
            val tailChars = firstChars.drop(CONFIRM_ZONE2_CHAR_LIMIT)
            return (zone1 + headChars + exactWords + sortedPrefixMulti + tailChars + tailNonWords)
                .distinctBy { it.text }
        }

        // 1 確切音節（如 zu / dun / de）或純聲母確認態：
        // - 僅當單音節已覆蓋全部剩餘碼（無多音節半組合詞）時，直接連續按字頻列出全部單字；
        // - 後方仍有剩餘尾碼或純聲母確認態時，保持前 4 詞 → 16 單字 → 其餘半組合詞 → 剩餘單字，不讓單字牆壓掉半組合詞。
        val isCleanSingleChar: (CandidateItem) -> Boolean = {
            CandidateRanking.isSingleCjkChar(it.text)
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
        // 以引擎 QuerySyllableChars 的權威字頻序（firstChars）為主序，同字優先保留 engineSpan，
        // 避免長句窗口截斷或 OpenCC 濾波導致某個高頻單字缺席 engineSingleChars 後被甩到列表最底。
        val engineCharByText = engineSingleChars.associateBy { it.text }
        val mergedChars = (firstChars.map { engineCharByText[it.text] ?: it } + engineSingleChars)
            .distinctBy { it.text }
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
        segmentsRaw: String? = runCatching { Hkrime.getProperty(SENTENCE_SEGMENTS_PROPERTY) }.getOrNull(),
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

    private fun withPanelPrefixes(
        items: List<CandidateItem>,
        remaining: String,
        binder: CandidateSelection.InputBinder?,
        maxCuts: Int = 3,
    ): List<CandidateItem> {
        if (remaining.isEmpty() || binder == null) return items
        val best = items.firstOrNull()?.takeIf { it.text.length >= 5 } ?: return items
        val cuts = buildStaggeredPrefixes(best, remaining, binder, maxCuts)
        return if (cuts.isEmpty()) items else (listOf(best) + cuts + items.drop(1)).distinctBy { it.text }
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
            if (item.isSentence && item.text.codePointCount(0, item.text.length) >= 5) {
                if (longKept >= maxLongSentences) continue
                longKept++
            }
            out.add(item)
        }
        return out
    }

    private fun CandidateItem.covers(code: String, consumedEnd: Int = 0): Boolean =
        inputSpan?.let { it.matches(code) && it.end == code.length }
            ?: engineSpan?.let { code.isNotEmpty() && it.end >= consumedEnd + code.length }
            ?: false

    /** 共用展開區。先驗證來源與跨度，再去重，避免被淘汰的半句遮住同文真詞。 */
    internal fun recommendWords(
        engineCandidates: List<CandidateItem>,
        fallbackChars: List<CandidateItem> = emptyList(),
        remaining: String = "",
        confirmed: Boolean = false,
        single: Boolean = false,
        exactEnd: Int? = null,
        preferred: CandidateItem? = null,
        consumedEnd: Int = 0,
        detectAbbrevSpan: Boolean = !confirmed,
        charLimit: Int = PanelTuning.RECOMMEND_CHARS,
    ): List<CandidateItem> {
        val sentences = ArrayList<CandidateItem>()
        val words = ArrayList<CandidateItem>()
        val abbrevs = ArrayList<CandidateItem>()
        val chars = linkedMapOf<String, CandidateItem>()
        val extras = ArrayList<CandidateItem>()
        var minEnd = Int.MAX_VALUE
        var abbreviated = false
        for (item in engineCandidates) {
            val text = item.text
            if (text.isBlank()) continue
            val end = item.inputSpan?.end ?: item.engineSpan?.end
            if (detectAbbrevSpan && end != null && end > 0) {
                if (minEnd != Int.MAX_VALUE && end > minEnd + 1) abbreviated = true
                minEnd = minOf(minEnd, end)
            }
            val length = text.codePointCount(0, text.length)
            when {
                item.isSentence -> if (item.covers(remaining, consumedEnd)) sentences.add(item)
                item.openccModified && CandidateRanking.hasNonTextSymbol(text) -> extras.add(item)
                length == 1 -> if (Character.isLetter(text.codePointAt(0))) {
                    chars.putIfAbsent(text, item)
                } else {
                    extras.add(item)
                }
                // 舊版無來源欄，只在多音節確認後沿用原有的跨度分區。
                item.sourceType == null && exactEnd != null && end != null && end > exactEnd ->
                    if (item.covers(remaining, consumedEnd)) sentences.add(item)
                item.sourceType != null && !item.isDictionaryPhrase -> continue
                item.sourceType == null && !CandidateRanking.isWordLike(text) &&
                    (item.comment.isBlank() || text.none { it.isLetter() }) -> continue
                length >= 5 -> if (item.covers(remaining, consumedEnd) || item.sourceType == null) sentences.add(item)
                abbreviated -> abbrevs.add(item)
                else -> words.add(item)
            }
        }

        val head = ArrayList<CandidateItem>()
        val seen = HashSet<String>()
        var longKept = false
        val preferredIndex = sentences.indexOfFirst { it.text == preferred?.text }
        if (preferredIndex > 0) sentences.add(0, sentences.removeAt(preferredIndex))
        for (item in sentences) {
            if (head.size >= PanelTuning.RECOMMEND_SENTENCES) break
            val long = item.text.codePointCount(0, item.text.length) >= 5
            if ((long && longKept) || !seen.add(item.text)) continue
            head.add(item)
            longKept = longKept || long
        }
        val limits = intArrayOf(0, 0, PanelTuning.RECOMMEND_WORDS_TWO,
            PanelTuning.RECOMMEND_WORDS_THREE, PanelTuning.RECOMMEND_WORDS_FOUR_PLUS)
        var count = 0
        for (item in words.ifEmpty { abbrevs }) {
            if (count == PanelTuning.RECOMMEND_WORDS) break
            val n = item.text.codePointCount(0, item.text.length)
            if (limits[n] == 0 || !seen.add(item.text)) continue
            limits[n]--
            head.add(item)
            count++
        }

        val orderedChars = if (confirmed) {
            fallbackChars.map { chars[it.text] ?: it } + chars.values
        } else chars.values + fallbackChars
        fun reading(item: CandidateItem) = item.inputSpan?.reading?.ifBlank { item.comment } ?: item.comment
        val first = head.firstOrNull()?.let { reading(it).trim().substringBefore(' ') }.orEmpty()
        val aligned = if (first.isBlank() || single) orderedChars else {
            val (same, rest) = orderedChars.partition { reading(it).trim().equals(first, ignoreCase = true) }
            same + rest
        }
        val singles = aligned.asSequence().filter { seen.add(it.text) }.take(charLimit).toList()
        val main = if (single) singles + head else head + singles
        return if (extras.isEmpty()) main else main + extras.filter { seen.add(it.text) }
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
