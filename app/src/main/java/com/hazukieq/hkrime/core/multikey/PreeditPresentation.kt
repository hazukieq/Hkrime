package com.hazukieq.hkrime.core.multikey

import com.hazukieq.hkrime.core.panel.PanelSnapshot
import com.hazukieq.hkrime.core.panel.PanelSnapshotCommon
import com.hazukieq.hkrime.core.panel.PhoneticDisplayXlit

/**
 * **Preedit（編碼預覽文本模型）**的單點發布與渲染：只負責計算已選文字 + 具象化讀音串，
 * 不承載 UI 窗口（懸浮窗容器歸屬 `TouchPreeditPopupWindow`），也沒有選詞、撤銷、提交或引擎寫操作。
 *
 * 統一不變量（單一真相模型）：
 * 1. 所有渲染路徑（已確認音節前綴、ONCT 引擎頂點跨度、未覆蓋尾碼）統一產出帶精確 `input` 區間的 [RenderedSpan]，
 *    再由唯一的 [joinSpansWithInputDelimiters] 依 `input` 中真實按鍵邊界決定分隔符（`'` 或 `' '`）：
 *    `'` 僅且必定出現在用戶實際按下分詞鍵的位置（含末尾 `'`），絕不按字母數反推、絕不在確認/退格時與空格反覆橫跳。
 * 2. 每個音節片段經 [materializeSyllableForSpan] 逐鍵對齊 `input[start, end)`，
 *    只展示實際已按鍵位對應的聲母/音節前綴，絕不補出未輸入的韻母或字母。
 */
object PreeditPresentation {
    data class Frame(
        val input: String,
        val rawPreedit: String,
        val text: String,
        val comment: String,
        val inline: String,
        val syllableVertices: List<Int> = emptyList(),
    ) {
        /**
         * 只要原碼與原生已選漢字前綴一致即視為匹配同一輸入上下文：
         * 異步確認/撤銷音節約束期間，`Hkrime.mContext` 的 `rawPreedit` 可能仍滯留上一輪約束的讀音
         * （如從 `m giau` 退格回 `ni hau`），不應因此丟棄已發布的正確快照而回退渲染舊讀音。
         */
        fun matches(code: String, raw: String): Boolean =
            input == code && nativeSelectionPrefix(rawPreedit) == nativeSelectionPrefix(raw)
    }

    private fun nativeSelectionPrefix(preedit: String): String {
        if (preedit.isEmpty()) return ""
        val out = StringBuilder(preedit.length)
        for (ch in preedit) {
            if (ch.code >= 128 && ch != '\u2038') out.append(ch)
        }
        return out.toString()
    }

    private data class RenderedSpan(
        val start: Int,
        val end: Int,
        val text: String,
    )

    private data class State(
        val selected: String = "",
        val frame: Frame? = null,
        val phonetics: List<PhoneticSelection> = emptyList(),
    )

    @Volatile
    private var state = State()

    private data class RenderKey(
        val state: State,
        val raw: String,
        val input: String,
        val engineText: String?,
        val engineComment: String?,
    )

    private data class Cached(val key: RenderKey, val text: String?)

    @Volatile
    private var cached: Cached? = null

    @Synchronized
    fun publish(snapshot: PanelSnapshot, selected: String): Boolean {
        val first = snapshot.barItems.firstOrNull()
        val next = State(
            selected,
            if (snapshot.isEmpty) null else Frame(
                snapshot.input,
                snapshot.rawPreedit,
                first?.text.orEmpty(),
                (first?.inputSpan?.reading?.takeIf { it.isNotEmpty() }
                    ?: first?.engineSpan?.sourceComment
                    ?: first?.comment).orEmpty(),
                snapshot.inlineText,
                first?.engineSpan?.syllableVertices.orEmpty(),
            ),
            snapshot.phonetics,
        )
        val changed = next != state
        state = next
        return changed
    }

    @Synchronized
    fun invalidate(selected: String, phonetics: List<PhoneticSelection> = emptyList()) {
        state = State(selected, phonetics = phonetics)
    }

    /**
     * 非 26 鍵模糊方案（如 9 鍵拼音 `t9`）的 preedit 具體化，與 12 鍵保持一致語義：
     * 僅按首候選讀音具體化**已輸入碼位**，絕不補出未輸入的韻母或音節。
     * 例：`646 5` + `min jian` → `min j`；`6 4` + `ni hao` → `n h`；`64 426` + `ni hao` → `ni hao`。
     */
    @JvmStatic
    fun materializeSegmentedPreedit(rawSegment: String, comment: String): String {
        val cleanComment = comment.trim()
        if (cleanComment.isEmpty() || cleanComment.startsWith("~")) return rawSegment
        val rawChunks = rawSegment.trim().split(Regex("[\\s']+")).filter { it.isNotEmpty() }
        val commentTokens = cleanComment.split(Regex("[\\s']+")).filter { it.isNotEmpty() }
        if (rawChunks.isEmpty() || commentTokens.isEmpty()) return rawSegment

        val sb = StringBuilder(rawSegment.length)
        for (i in rawChunks.indices) {
            if (i > 0) sb.append(' ')
            val chunk = rawChunks[i]
            val token = commentTokens.getOrNull(i)
            if (token != null) {
                val takeLen = chunk.length.coerceAtMost(token.length)
                sb.append(token, 0, takeLen)
                if (chunk.length > token.length) {
                    sb.append(chunk, token.length, chunk.length)
                }
            } else {
                sb.append(chunk)
            }
        }
        return sb.toString()
    }

    fun render(raw: String?, input: String, engineText: String? = null, engineComment: String? = null): String? {
        val current = state
        if (raw.isNullOrEmpty()) return current.selected.takeIf { it.isNotEmpty() }
        val key = RenderKey(current, raw, input, engineText, engineComment)
        cached?.takeIf { it.key == key }?.let { return it.text }
        val frame = current.frame?.takeIf { it.matches(input, raw) }
        val effectiveRaw = frame?.rawPreedit?.takeIf { it.isNotEmpty() } ?: raw
        val profile = MultiKeyProfile.active
        val text = if (current.phonetics.isEmpty()) {
            renderWithOnctSpans(input, frame, profile)
                ?: profile.rewritePreedit(effectiveRaw, frame?.text ?: engineText, frame?.comment ?: engineComment, rawInput = input)
                    ?.let { if (hasRawTokenLeak(it)) renderReadableCode(input, profile) else it }
                ?: renderReadableCode(input, profile).ifEmpty { effectiveRaw.replace("\u2038", "") }
        } else {
            renderConfirmed(input, current.phonetics, frame, engineComment, profile)
        }
        val displayText = PhoneticDisplayXlit.applyActive(text)
        val rendered = (current.selected + displayText).takeIf { it.isNotEmpty() }
        cached = Cached(key, rendered)
        return rendered
    }

    fun preview(raw: String, input: String): String {
        val current = state
        val frame = current.frame?.takeIf { it.matches(input, raw) }
        return if (frame != null && frame.inline.isNotEmpty()) current.selected + frame.inline
        else render(raw, input).orEmpty()
    }

    /**
     * 供嵌入式「首選詞」預覽直接取當前已發布快照的 `已選文字 + 首選詞`。
     * 若新按鍵的異步快照尚未到達（`frame.input != input`），返回 `null` 表示暫緩更新，
     * 避免在快照落地前的瞬間把輸入框內預覽清空閃爍。
     */
    fun currentPreviewOrNull(input: String): String? {
        val current = state
        if (input.isEmpty()) return current.selected
        val frame = current.frame?.takeIf { it.input == input } ?: return null
        return when {
            frame.inline.isNotEmpty() -> current.selected + frame.inline
            frame.text.isNotEmpty() -> current.selected + frame.text
            else -> current.selected
        }
    }

    /**
     * 返回當前 preedit 文本中「已確認音節」的字元區間 `[start, end)`，用於懸浮編碼條加下劃線區分已確認與未確認段。
     * 無已確認音節或與當前文本不匹配時返回 null。
     */
    fun confirmedUnderlineRange(rendered: String): Pair<Int, Int>? {
        val current = state
        if (current.phonetics.isEmpty() || rendered.isEmpty()) return null
        val confirmedInput = current.phonetics.joinToString("") { it.code }
        val spans = buildConfirmedSpans(current.phonetics)
        val confirmedPart = PhoneticDisplayXlit.applyActive(
            joinSpansWithInputDelimiters(confirmedInput, spans, includeTrailingDelimiter = false),
        )
        if (confirmedPart.isEmpty()) return null
        val start = current.selected.length
        val end = start + confirmedPart.length
        if (end > rendered.length) return null
        return if (rendered.regionMatches(start, confirmedPart, 0, confirmedPart.length)) {
            start to end
        } else {
            null
        }
    }

    private fun buildConfirmedSpans(phonetics: List<PhoneticSelection>): List<RenderedSpan> {
        val spans = ArrayList<RenderedSpan>(phonetics.size)
        var cursor = 0
        for (sel in phonetics) {
            val end = cursor + sel.code.length
            spans.add(RenderedSpan(cursor, end, sel.reading))
            cursor = end
        }
        return spans
    }

    private fun renderConfirmed(
        input: String,
        phonetics: List<PhoneticSelection>,
        frame: Frame?,
        engineComment: String?,
        profile: MultiKeyProfile,
    ): String {
        val confirmedSpans = buildConfirmedSpans(phonetics)
        val confirmedEnd = confirmedSpans.lastOrNull()?.end ?: 0
        val pending = PhoneticSelection.pending(input, phonetics)
        if (pending.isEmpty()) {
            return joinSpansWithInputDelimiters(input, confirmedSpans)
        }
        val tailStart = confirmedEnd.coerceAtMost(input.length)
        // 優先使用 ONCT 頂點中落於 tailStart 之後的片段（天然攜帶每段精確按鍵邊界）
        val onctTailSpans = extractOnctTailSpans(input, tailStart, frame, profile)
        if (onctTailSpans != null) {
            return joinSpansWithInputDelimiters(input, confirmedSpans + onctTailSpans)
        }
        val tailReading = PanelSnapshotCommon.parseComment(frame?.comment ?: engineComment.orEmpty())
            ?.drop(phonetics.size)?.joinToString(" ")
        val rewritten = profile.rewritePreedit(pending, null, tailReading, rawInput = pending)
        val tailText = if (rewritten != null && !hasRawTokenLeak(rewritten)) {
            rewritten
        } else {
            joinSpansWithInputDelimiters(pending, decodeTailSpans(pending, 0, profile))
        }
        if (tailText.isEmpty()) {
            return joinSpansWithInputDelimiters(input, confirmedSpans)
        }
        val allSpans = confirmedSpans + RenderedSpan(tailStart, input.length, tailText)
        return joinSpansWithInputDelimiters(input, allSpans)
    }

    private fun extractOnctTailSpans(
        input: String,
        tailStart: Int,
        frame: Frame?,
        profile: MultiKeyProfile,
    ): List<RenderedSpan>? {
        if (frame == null || frame.syllableVertices.size < 2) return null
        val syllables = PanelSnapshotCommon.parseComment(frame.comment) ?: return null
        val verts = frame.syllableVertices
        if (verts.size != syllables.size + 1 || verts.first() != 0 || verts.last() > input.length) return null
        // 尋找第一個覆蓋起點 >= tailStart（或跳過前導分詞符後對齊）的 ONCT 音節
        var firstTailIdx = -1
        var effectiveStart = tailStart
        while (effectiveStart < input.length && (input[effectiveStart] == '\'' || input[effectiveStart].isWhitespace())) {
            effectiveStart++
        }
        for (i in syllables.indices) {
            if (verts[i] == tailStart || verts[i] == effectiveStart) {
                firstTailIdx = i
                break
            }
        }
        if (firstTailIdx < 0) return null
        val spans = ArrayList<RenderedSpan>(syllables.size - firstTailIdx + 2)
        for (i in firstTailIdx until syllables.size) {
            val s = verts[i]
            val e = verts[i + 1]
            if (e <= s || e > input.length) return null
            val piece = materializeSyllableForSpan(input.substring(s, e), syllables[i], profile)
            if (piece.isEmpty()) return null
            spans.add(RenderedSpan(s, e, piece))
        }
        val coveredEnd = verts.last()
        if (coveredEnd < input.length) {
            spans.addAll(decodeTailSpans(input, coveredEnd, profile))
        }
        return spans.takeIf { it.isNotEmpty() }
    }

    /**
     * 直接使用 ONCT 引擎透傳的逐音節真實按鍵頂點（`syllableVertices`）具象化 preedit，
     * 逐鍵對齊每段讀音並嚴格依 `input` 真實按鍵邊界保留分詞鍵 `'`。
     */
    private fun renderWithOnctSpans(
        input: String,
        frame: Frame?,
        profile: MultiKeyProfile,
    ): String? {
        if (frame == null || frame.syllableVertices.size < 2 || input.isEmpty()) return null
        val syllables = PanelSnapshotCommon.parseComment(frame.comment) ?: return null
        val verts = frame.syllableVertices
        if (verts.size != syllables.size + 1) return null
        if (verts.first() != 0 || verts.last() > input.length) return null
        val spans = ArrayList<RenderedSpan>(syllables.size + 2)
        for (i in syllables.indices) {
            val s = verts[i]
            val e = verts[i + 1]
            if (e <= s || e > input.length) return null
            val spanInput = input.substring(s, e)
            if (spanInput.none { it != '\'' && !it.isWhitespace() }) return null
            val piece = materializeSyllableForSpan(spanInput, syllables[i], profile)
            spans.add(RenderedSpan(s, e, piece))
        }
        val coveredEnd = verts.last()
        if (coveredEnd < input.length) {
            spans.addAll(decodeTailSpans(input, coveredEnd, profile))
        }
        return joinSpansWithInputDelimiters(input, spans)
    }

    /**
     * 將單個候選音節 [syllable] 嚴格按實際輸入鍵位 [spanInput] 具象化，絕不洩漏未輸入的韻母。
     * 例：`AD`（`A=ng, D=a/b/c`）對齊 `ngai` → `nga`（絕不補出 `i`）；`J` 對齊 `ngai` → `ng`。
     */
    internal fun materializeSyllableForSpan(
        spanInput: String,
        syllable: String,
        profile: MultiKeyProfile,
    ): String {
        val keys = spanInput.filter { it != '\'' && !it.isWhitespace() }
        if (keys.isEmpty() || syllable.isEmpty()) return syllable
        var pos = 0
        var allMatched = true
        for (kIdx in keys.indices) {
            if (pos >= syllable.length) break
            val tokens = tokensForKey(keys[kIdx], profile)
            var bestLen = 0
            for (tok in tokens) {
                if (tok.isEmpty()) continue
                if (pos > 0 && isInitialOnlyToken(tok)) continue
                if (syllable.startsWith(tok, pos) && tok.length > bestLen) {
                    bestLen = tok.length
                }
            }
            if (bestLen > 0) {
                pos += bestLen
            } else if (kIdx == 0 && pos == 0) {
                val init = profile.initialUnit(syllable)
                if (init.isNotEmpty()) {
                    pos = init.length
                } else {
                    allMatched = false
                    break
                }
            } else {
                allMatched = false
                break
            }
        }
        if (allMatched && pos > 0) {
            return syllable.substring(0, pos.coerceAtMost(syllable.length))
        }
        return if (keys.length == 1 && syllable.length > 1) {
            profile.initialUnit(syllable).takeIf { it.isNotEmpty() && it.length < syllable.length } ?: syllable
        } else {
            syllable
        }
    }

    private fun tokensForKey(key: Char, profile: MultiKeyProfile): List<String> {
        MultiKeyTokenBindings.snapshot()[key]?.let { if (it.isNotEmpty()) return it }
        val result = ArrayList<String>(4)
        for (unit in profile.keyInitialUnits(key, isLast = false)) {
            if (unit.isNotEmpty() && unit !in result) result.add(unit)
        }
        for (ch in profile.keyLetters(key)) {
            val s = ch.toString()
            if (s !in result) result.add(s)
        }
        return result
    }

    private fun isInitialOnlyToken(tok: String): Boolean = tok.length > 1 && tok != "ng"

    private fun hasDelimiterAtBoundary(
        input: String,
        prevStart: Int,
        prevEnd: Int,
        curStart: Int,
        curEnd: Int,
    ): Boolean {
        val safePrevStart = prevStart.coerceIn(0, input.length)
        val safePrevEnd = prevEnd.coerceIn(safePrevStart, input.length)
        val safeCurStart = curStart.coerceIn(0, input.length)
        val safeCurEnd = curEnd.coerceIn(safeCurStart, input.length)
        // 1. 前段尾部包含顯式分詞符（如 ONCT 邊 [0, 4) = "ADE'"）
        var i = safePrevEnd - 1
        while (i >= safePrevStart && input[i].isWhitespace()) i--
        if (i >= safePrevStart && input[i] == '\'') return true
        // 2. 兩段間隙包含顯式分詞符
        for (k in safePrevEnd until safeCurStart) {
            if (input[k] == '\'') return true
        }
        // 3. 後段頭部包含顯式分詞符（如 PhoneticSelection.code = "'C"）
        var j = safeCurStart
        while (j < safeCurEnd && input[j].isWhitespace()) j++
        if (j < safeCurEnd && input[j] == '\'') return true
        return false
    }

    private fun joinSpansWithInputDelimiters(
        input: String,
        spans: List<RenderedSpan>,
        includeTrailingDelimiter: Boolean = true,
    ): String {
        if (spans.isEmpty()) return ""
        val sb = StringBuilder(input.length * 2)
        for (i in spans.indices) {
            val cur = spans[i]
            if (cur.text.isEmpty()) continue
            if (sb.isNotEmpty() && i > 0) {
                val prev = spans[i - 1]
                val hasQuote = hasDelimiterAtBoundary(input, prev.start, prev.end, cur.start, cur.end)
                sb.append(if (hasQuote) '\'' else ' ')
            }
            sb.append(cur.text)
        }
        if (includeTrailingDelimiter && sb.isNotEmpty() && sb.last() != '\'' &&
            input.trimEnd { it.isWhitespace() }.endsWith('\'')
        ) {
            sb.append('\'')
        }
        return sb.toString()
    }

    private fun decodeTailSpans(
        input: String,
        startOffset: Int,
        profile: MultiKeyProfile,
    ): List<RenderedSpan> {
        val spans = ArrayList<RenderedSpan>()
        var cursor = startOffset.coerceIn(0, input.length)
        while (cursor < input.length) {
            val ch = input[cursor]
            if (ch == '\'' || ch.isWhitespace()) {
                cursor++
                continue
            }
            val nextSep = input.indexOfAny(charArrayOf('\'', ' ', '\t'), cursor)
                .let { if (it < 0) input.length else it }
            val slice = input.substring(cursor, nextSep)
            val span = profile.decodeSpans(slice)?.firstOrNull()
            val piece: String
            val step: Int
            if (span != null && span.first.isNotEmpty() && span.second.isNotEmpty()) {
                piece = span.second
                step = span.first.length
            } else {
                val isLast = cursor == input.lastIndex
                piece = profile.keyInitialUnits(ch, isLast = isLast).firstOrNull()
                    ?: profile.exactSyllables(ch.toString()).firstOrNull()?.let { syl ->
                        val init = profile.initialUnit(syl)
                        init.ifEmpty { syl.take(1) }
                    }
                    ?: profile.fallbackLetter(ch)
                step = 1
            }
            spans.add(RenderedSpan(cursor, cursor + step, piece))
            cursor += step
        }
        return spans
    }

    /** 檢測是否殘留未具象化的多鍵抽象大寫鍵位（A..L 或動態 token 句柄）。 */
    private fun hasRawTokenLeak(text: String): Boolean =
        text.any { it in 'A'..'L' || MultiKeyTokenBindings.isBoundHandle(it) }

    /**
     * 純展示級尾碼具象化（不造假候選）：
     * 將引擎尚未覆蓋的未閉合尾碼貪心切出合法音節，無法閉合的殘鍵映射為該鍵對應的小寫首拼/聲母，
     * 避免 preedit 裸露看不懂的大寫鍵位（A..L）或數字原碼。
     */
    internal fun renderReadableCode(code: String, profile: MultiKeyProfile = MultiKeyProfile.active): String {
        if (code.isEmpty()) return ""
        return joinSpansWithInputDelimiters(code, decodeTailSpans(code, 0, profile))
    }
}
