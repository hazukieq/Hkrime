package com.hazukieq.hkrime.core.panel

import com.hazukieq.hkrime.core.multikey.MultiKeyProfile

import com.hazukieq.hkrime.core.Rime
import com.hazukieq.hkrime.core.multikey.InitialDisambiguation
import com.hazukieq.hkrime.core.multikey.PhoneticSelection

/**
 * 展開面板三路模式：徹底隔離「客語 12 鍵」「非客語多鍵（如 9 鍵拼音）」「直出方案（如 26 鍵、五筆、音標）」，
 * 防止客語 12 鍵專屬邏輯（如首音節折疊、客語單字表、孤單聯想）誤入其它方案。
 */
enum class PanelMode {
    HAKKA_12KEY,
    MULTI_KEY,
    DIRECT,
}

/** 左列展示組（由 [PanelNavigation] 從快照 [SyllableGroup] 投影，供通用面板 UI 渲染）。 */
data class PanelDisplayGroup(
    val reading: String,
    val items: List<CandidateItem>,
    val segment: Int,
    val targetEnd: Int = -1,
    val railFilter: String? = null,
)

/**
 * 直出方案（26 鍵等）與非客語多鍵方案共用的 1:1 左列投影：
 * 嚴格保留構建器產出的分組標題與條目順序，絕不走客語 12 鍵的「多音節折疊到首音節」規則。
 */
internal fun directDisplayGroups(groups: List<SyllableGroup>): List<PanelDisplayGroup> =
    groups.map { PanelDisplayGroup(it.reading, it.items, it.segment, it.targetEnd, it.railFilter) }

/**
 * 三路快照構建器共用的引擎本地狀態（不依賴任何方案或詞庫）。
 * segmentsKey 用於區分「input 不變但分段變了」（如 26 鍵部分選詞後推進到下一音節）。
 */
data class EngineLocalState(
    val input: String,
    val consumedEnd: Int,
    val remaining: String,
    val segmentsKey: String,
    val rawPreedit: String = "",
) {
    val contextKey: String get() = input + "\u0000" + consumedEnd + "\u0000" + segmentsKey + "\u0000" + rawPreedit
    val isEmpty: Boolean get() = input.isEmpty()

    companion object {
        /** 只讀引擎 input / segments / remaining，不做候選枚舉；調用方需持 ENGINE_LOCK。 */
        fun read(): EngineLocalState {
            val input = runCatching { Rime.RimeGetInput() }.getOrNull().orEmpty()
            if (input.isEmpty() || !runCatching { Rime.isComposing() }.getOrDefault(false)) {
                return EngineLocalState("", 0, "", "")
            }
            val segs = runCatching { Rime.getRimeCompositionSegments() }.getOrNull() ?: IntArray(0)
            val consumedEnd = consumedEndOf(segs, input)
            return EngineLocalState(
                input = input,
                consumedEnd = consumedEnd,
                remaining = remainingOf(input, consumedEnd),
                segmentsKey = segs.joinToString(","),
                rawPreedit = Rime.getRawPreedit().orEmpty(),
            )
        }

        internal fun consumedEndOf(segs: IntArray, input: String): Int {
            var end = 0
            var i = 0
            while (i + 2 < segs.size) {
                val segEnd = segs[i + 1]
                val status = segs[i + 2]
                if (status >= 2 && segEnd > end) end = segEnd
                i += 3
            }
            return end.coerceIn(0, input.length)
        }

        internal fun remainingOf(input: String, consumedEnd: Int): String =
            if (consumedEnd in 1 until input.length) input.substring(consumedEnd) else input
    }
}

/**
 * 三路快照構建器共用的純字符串 / 通用多鍵輔助函數，不含任何客語詞庫或 12 鍵專屬假設。
 */
object PanelSnapshotCommon {

    private val WHITESPACE_REGEX = Regex("\\s+")
    private val COMMENT_SEP = Regex("[\\s\u3000]+")
    private const val CARET_MARK = "\u2038"

    /** 清理引擎 comment：去首尾空白並過濾純省略號占位。 */
    fun cleanComment(raw: String?): String =
        raw?.trim()?.takeIf { it.isNotEmpty() && it != "…" }.orEmpty()

    /** 把引擎 comment 解析為音節 token 列表（剝除全角方括號，不依賴任何方案詞典）。 */
    fun parseComment(comment: String?): List<String>? {
        if (comment.isNullOrEmpty()) return null
        val cleaned = if ('\uFF3B' in comment || '\uFF3D' in comment) {
            comment.replace("\uFF3B", "").replace("\uFF3D", "")
        } else {
            comment
        }
        val text = cleaned.trim()
        if (text.isEmpty()) return null
        if ('\u3000' !in text && '\t' !in text && '\n' !in text && "  " !in text) {
            return text.split(' ').ifEmpty { null }
        }
        return text.split(COMMENT_SEP).filter { it.isNotEmpty() }.ifEmpty { null }
    }

    /** 把以空白分隔的讀音串切為音節 token 列表（通用於任何拼音/音節方案）。 */
    fun splitReadingTokens(reading: String): List<String> =
        reading.trim().takeIf { it.isNotEmpty() }
            ?.split(WHITESPACE_REGEX)
            ?.filter { it.isNotEmpty() }
            ?: emptyList()

    /**
     * 通用多鍵快照緩存鍵（不依賴客語 12 鍵）。
     */
    fun cacheKey(
        local: EngineLocalState,
        profileId: String = MultiKeyProfile.active.id,
        full: Boolean,
        segmentAnchor: Char? = null,
        segmented: Boolean = false,
        appRankingEnabled: Boolean = true,
    ): String =
        local.contextKey +
            "|p" + profileId +
            (if (full) "|full" else "|bar") +
            (if (segmentAnchor == null) "" else "|a" + segmentAnchor.code) +
            (if (segmented) "|seg" else "") + "|r" + (if (appRankingEnabled) "1" else "0")

    /**
     * 把 librime preedit 中被 `speller/delimiter: " '"` 轉成空格的用戶分詞鍵 `'` 還原回 `'`。
     * 純字符串對齊，不依賴任何方案或詞庫。
     */
    @JvmStatic
    fun restoreDelimiters(preedit: String?, rawInput: String?): String? {
        if (preedit.isNullOrEmpty() || rawInput.isNullOrEmpty() || rawInput.indexOf('\'') < 0) {
            return preedit
        }
        val clean = preedit.replace(CARET_MARK, "")
        var split = clean.length
        while (split > 0 && clean[split - 1].code < 128) split--
        val prefix = clean.substring(0, split)
        val tail = clean.substring(split)
        val nonSepLen = tail.count { it != '\'' && !it.isWhitespace() }
        val quotePositions = collectQuotePositions(rawInput, nonSepLen)
        if (quotePositions.isEmpty()) return preedit

        val out = StringBuilder(tail.length + 2)
        var nonSepIdx = 0
        var i = 0
        while (i < tail.length) {
            val ch = tail[i]
            if (ch == '\'' || ch.isWhitespace()) {
                out.append(if (nonSepIdx in quotePositions) '\'' else ch)
                i++
                while (i < tail.length && tail[i].isWhitespace()) i++
            } else {
                out.append(ch)
                nonSepIdx++
                i++
            }
        }
        if (nonSepLen in quotePositions && (out.isEmpty() || out.last() != '\'')) {
            out.append('\'')
        }
        return prefix + out.toString()
    }

    private fun collectQuotePositions(rawInput: String, targetNonSepLen: Int): Set<Int> {
        val rawNonSep = rawInput.count { it != '\'' && !it.isWhitespace() }
        val drop = (rawNonSep - targetNonSepLen).coerceAtLeast(0)
        val positions = HashSet<Int>()
        var seen = 0
        for (ch in rawInput) {
            if (ch == '\'') {
                if (seen >= drop) positions.add(seen - drop)
            } else if (!ch.isWhitespace()) {
                seen++
            }
        }
        return positions
    }

    /**
     * 通用多鍵左列字母：有待確認碼就列待確認首鍵的合法首拼；否則列最後一段（簡拼）可切換的首拼。
     * 實際字符集合由當前 [com.hazukieq.hkrime.core.multikey.MultiKeyProfile.active] 決定。
     */
    fun phoneticLetterChoices(code: String, phonetics: List<PhoneticSelection>): List<String> {
        val pending = PhoneticSelection.pending(code, phonetics)
        if (pending.isNotEmpty()) return InitialDisambiguation.choices(pending)
        val last = phonetics.lastOrNull() ?: return InitialDisambiguation.choices(code)
        if (!last.initialOnly) return emptyList()
        return InitialDisambiguation.choices(last.code)
    }

    /** 通用多鍵選中態：只有「原碼已到尾、最後一段是簡拼」時才高亮字母（可切換）。 */
    fun phoneticSelectedLetter(code: String, phonetics: List<PhoneticSelection>): String? {
        val last = phonetics.lastOrNull() ?: return null
        if (!last.initialOnly) return null
        if (PhoneticSelection.pending(code, phonetics).isNotEmpty()) return null
        return last.reading
    }
}
