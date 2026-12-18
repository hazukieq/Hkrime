package com.hazukieq.hkrime.core.panel

/**
 * 26 鍵直出與碼表面板共用的 preedit 切片、卡片讀音標註與字符分類工具（純邏輯，零引擎依賴）。
 */
internal object DirectPreeditHelper {

    enum class CommentMode {
        /** 多候選共享同一讀音/注釋（如帶重複 `~` 部件後綴的拆字方案、9 鍵共享讀音）。 */
        SHARED_READINGS,
        /** 每個候選自帶唯一補全後綴（如 `ipa_yunlong`、`table_translator` 補全提示）。 */
        COMPLETION_SUFFIX,
        /** 引擎未提供有效 `comment`。 */
        NONE,
    }

    fun classifyCommentMode(candidates: List<CandidateItem>): CommentMode {
        val commented = candidates.mapNotNull {
            PanelSnapshotCommon.cleanComment(it.comment).takeIf { c -> c.isNotEmpty() }
        }
        if (commented.isEmpty()) return CommentMode.NONE
        val hasShared = commented.size >= 2 && commented.toSet().size < commented.size
        return if (hasShared) CommentMode.SHARED_READINGS else CommentMode.COMPLETION_SUFFIX
    }

    /**
     * 當 26 鍵（含雙拼）已部分選詞（如 `rawPreedit = "中华 ren min gong he guo"` 或雙拼
     * `rawPreedit = "我 zhong hua"`）時，剝離已轉出的漢字前綴，保留待選音節串。
     * 同時兼容兩種引擎狀態：
     * - 舊段偏移模式：`consumedEnd > 0`；
     * - `hkrime-core` 剩餘串模式：`input`/`remaining` 已縮減為剩餘編碼（`consumedEnd == 0`），
     *   但 `rawPreedit` 仍保留前導已選漢字（如 `"中 hua"`、`"你好 ma"`）。
     */
    fun pendingPreeditTail(local: EngineLocalState): String {
        val clean = local.rawPreedit.trim().replace("\u2038", "")
        if (clean.isEmpty() || local.remaining.isEmpty()) return clean
        val hasSelectedPrefix = local.consumedEnd > 0 ||
            (local.remaining.any { it.lowercaseChar() in 'a'..'z' || it in '0'..'9' } &&
                normalizeToneBase(clean.first()) !in 'a'..'z' &&
                clean.first() !in '0'..'9')
        if (!hasSelectedPrefix) return clean
        // 剝離前導已選漢字，直接定位到第一個待選拉丁字母/數字；
        // 避免雙拼（如 `woihjm` → `我 chang jian`，剩餘原碼首鍵 `i`）越過 `chang` 誤命中 `jian` 中的 `i`。
        val firstAsciiIdx = clean.indexOfFirst { ch ->
            val base = normalizeToneBase(ch)
            base in 'a'..'z' || base in '0'..'9'
        }
        return if (firstAsciiIdx >= 0) clean.substring(firstAsciiIdx).trim() else clean
    }

    fun formatCardAnnotation(
        item: CandidateItem,
        input: String,
        rawPreedit: String = "",
        fallbackReading: String,
        consumedEnd: Int = 0,
    ): String {
        val raw = PanelSnapshotCommon.cleanComment(item.comment)
        val prefix = matchedDisplaySpan(item, input, rawPreedit, fallbackReading, consumedEnd)
        return when {
            raw.startsWith("~") && prefix.isNotEmpty() -> prefix + raw.removePrefix("~")
            raw.isEmpty() && isEmojiText(item.text) -> "表情"
            raw.isEmpty() && prefix.isNotEmpty() -> prefix
            else -> raw
        }
    }

    fun matchedDisplaySpan(
        item: CandidateItem,
        input: String,
        rawPreedit: String,
        fallbackReading: String,
        consumedEnd: Int = 0,
    ): String {
        val span = item.engineSpan
        if (span != null && input.isNotEmpty()) {
            val s = span.start.coerceIn(0, input.length)
            val e = span.end.coerceIn(s, input.length)
            if (e > s) {
                val baseInput = if (consumedEnd in 1 until input.length && s >= consumedEnd) {
                    input.substring(consumedEnd)
                } else {
                    input
                }
                val relStart = if (consumedEnd in 1 until input.length && s >= consumedEnd) s - consumedEnd else s
                val relEnd = if (consumedEnd in 1 until input.length && s >= consumedEnd) e - consumedEnd else e
                val mapped = slicePreeditByInputSpan(baseInput, rawPreedit, relStart, relEnd)
                if (mapped.isNotEmpty()) return mapped
                return input.substring(s, e)
            }
        }
        return matchedCodeSpan(item, input, fallbackReading)
    }

    fun slicePreeditByInputSpan(
        input: String,
        rawPreedit: String,
        start: Int,
        end: Int,
    ): String {
        if (rawPreedit.isBlank() || start < 0 || end <= start || end > input.length) return ""
        val cleanPreedit = rawPreedit.trim()
        if (start == 0 && end == input.length) return cleanPreedit
        val preeditNoSpace = cleanPreedit.filter { it != ' ' && it != '\'' && it != '\u200B' }
        val inputNoSpace = input.filter { it != ' ' && it != '\'' }
        if (preeditNoSpace.length == inputNoSpace.length && preeditNoSpace.indices.all {
                normalizeToneBase(preeditNoSpace[it]) != inputNoSpace[it].lowercaseChar()
            }
        ) {
            return sliceIgnoringSpaces(cleanPreedit, start, end)
        }
        var inIdx = 0
        var outStart = -1
        var outEnd = -1
        var i = 0
        while (i < cleanPreedit.length && inIdx < input.length) {
            val ch = cleanPreedit[i]
            if (ch == ' ' || ch == '\'' || ch == '\u200B') {
                i++
                continue
            }
            while (inIdx < input.length && isToneInputSymbol(input[inIdx])) {
                inIdx++
                if (inIdx == end && outStart >= 0) {
                    outEnd = i
                    return cleanPreedit.substring(outStart, outEnd).trim()
                }
            }
            if (inIdx >= input.length) break
            val normPreedit = normalizeToneBase(ch)
            val normInput = input[inIdx].lowercaseChar()
            if (normPreedit != normInput && !(normPreedit == 'u' && normInput == 'v')) return ""
            if (inIdx >= start && outStart < 0) outStart = i
            inIdx++
            while (inIdx < input.length && isToneInputSymbol(input[inIdx])) {
                if (inIdx == end) {
                    outEnd = i + 1
                    return cleanPreedit.substring(outStart, outEnd).trim()
                }
                inIdx++
            }
            if (inIdx >= end && outStart >= 0) {
                outEnd = i + 1
                break
            }
            i++
        }
        if (outStart < 0 || outEnd <= outStart) return ""
        return cleanPreedit.substring(outStart, outEnd).trim()
    }

    private fun sliceIgnoringSpaces(text: String, start: Int, end: Int): String {
        var idx = 0
        var outStart = -1
        var outEnd = -1
        for (i in text.indices) {
            val ch = text[i]
            if (ch == ' ' || ch == '\'' || ch == '\u200B') continue
            if (idx == start) outStart = i
            idx++
            if (idx == end) {
                outEnd = i + 1
                break
            }
        }
        return if (outStart >= 0 && outEnd > outStart) text.substring(outStart, outEnd).trim() else ""
    }

    fun isToneInputSymbol(ch: Char): Boolean = ch in "-;/<,\\."

    fun normalizeToneBase(ch: Char): Char = when (ch.lowercaseChar()) {
        'ā', 'á', 'ǎ', 'à' -> 'a'
        'ē', 'é', 'ě', 'è', 'ê' -> 'e'
        'ī', 'í', 'ǐ', 'ì' -> 'i'
        'ō', 'ó', 'ǒ', 'ò' -> 'o'
        'ū', 'ú', 'ǔ', 'ù', 'ǖ', 'ǘ', 'ǚ', 'ǜ', 'ü' -> 'u'
        else -> ch.lowercaseChar()
    }

    private fun matchedCodeSpan(item: CandidateItem, input: String, fallback: String): String {
        val span = item.engineSpan
        if (span != null && input.isNotEmpty()) {
            val s = span.start.coerceIn(0, input.length)
            val e = span.end.coerceIn(s, input.length)
            if (e > s) return input.substring(s, e)
        }
        return fallback
    }

    fun isEmojiText(text: String): Boolean {
        if (text.isEmpty()) return false
        var i = 0
        while (i < text.length) {
            val cp = text.codePointAt(i)
            // 僅匹配真正的 Emoji 區段（U+1F000..U+1FAFF、U+2600..U+27BF、U+FE0F），
            // 絕不把 CJK 擴展 B/C/D/E/F 區生僻漢字（U+20000+）誤判為表情。
            if (cp in 0x1F000..0x1FAFF || cp in 0x2600..0x27BF || cp == 0xFE0F) return true
            i += Character.charCount(cp)
        }
        return false
    }
}
