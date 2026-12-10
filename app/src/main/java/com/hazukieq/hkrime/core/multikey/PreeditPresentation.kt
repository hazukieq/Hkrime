package com.hazukieq.hkrime.core.multikey

import com.hazukieq.hkrime.core.panel.PanelSnapshot
import com.hazukieq.hkrime.core.panel.PanelSnapshotCommon

/**
 * **Preedit（編碼預覽文本模型）**的單點發布與渲染：只負責計算已選文字 + 具象化讀音串，
 * 不承載 UI 窗口（懸浮窗容器歸屬 `TouchPreeditPopupWindow`），也沒有選詞、撤銷、提交或引擎寫操作。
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
        fun matches(code: String, raw: String): Boolean = input == code && rawPreedit == raw
    }

    private data class State(val selected: String = "", val frame: Frame? = null,
        val phonetics: List<PhoneticSelection> = emptyList())
    @Volatile private var state = State()
    private data class RenderKey(val state: State, val raw: String, val input: String,
        val engineText: String?, val engineComment: String?)
    private data class Cached(val key: RenderKey, val text: String?)
    @Volatile private var cached: Cached? = null

    @Synchronized
    fun publish(snapshot: PanelSnapshot, selected: String): Boolean {
        val first = snapshot.barItems.firstOrNull()
        val next = State(selected, if (snapshot.isEmpty) null else Frame(
            snapshot.input, snapshot.rawPreedit, first?.text.orEmpty(), (first?.inputSpan?.reading?.takeIf { it.isNotEmpty() }
                ?: first?.engineSpan?.sourceComment ?: first?.comment).orEmpty(), snapshot.inlineText,
            first?.engineSpan?.syllableVertices.orEmpty(),
        ), snapshot.phonetics)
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
        val profile = MultiKeyProfile.active
        val text = if (current.phonetics.isEmpty()) {
            renderWithOnctSpans(input, frame, profile)
                ?: profile.rewritePreedit(raw, frame?.text ?: engineText, frame?.comment ?: engineComment, rawInput = input)
                    ?.let { if (hasRawTokenLeak(it)) renderReadableCode(input, profile) else it }
                ?: renderReadableCode(input, profile).ifEmpty { raw.replace("\u2038", "") }
        } else {
            val rawTail = PhoneticSelection.rawTail(input, current.phonetics)
            val pending = PhoneticSelection.pending(input, current.phonetics)
            val tailReading = PanelSnapshotCommon.parseComment(frame?.comment ?: engineComment.orEmpty())
                ?.drop(current.phonetics.size)?.joinToString(" ")
            val tail = if (pending.isEmpty()) "" else {
                val rewritten = profile.rewritePreedit(pending, null, tailReading, rawInput = rawTail)
                if (rewritten != null && !hasRawTokenLeak(rewritten)) rewritten else renderReadableCode(pending, profile)
            }
            val joined = (current.phonetics.map { it.reading } + listOf(tail).filter { it.isNotEmpty() }).joinToString("'")
            if (pending.isEmpty() && rawTail.contains('\'')) "$joined'" else joined
        }
        val displayText = com.hazukieq.hkrime.core.panel.PhoneticDisplayXlit.applyActive(text)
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
        val confirmedPart = current.phonetics.joinToString("'") { it.reading }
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

    /**
     * 直接使用 ONCT 引擎透传的逐音节真实按键顶点（`syllableVertices`）具象化 preedit，
     * 无需在 App 侧重新猜测每段消费了几个键；剩余未覆盖尾段仍交由 [MultiKeyProfile.rewritePreedit]。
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
        val parts = ArrayList<String>(syllables.size + 1)
        for (i in syllables.indices) {
            val s = verts[i]
            val e = verts[i + 1]
            if (e <= s || e > input.length) return null
            val keyCount = input.substring(s, e).count { it != '\'' && !it.isWhitespace() }
            if (keyCount <= 0) return null
            val syl = syllables[i]
            val piece = if (keyCount == 1 && syl.length > 1) {
                val init = profile.initialUnit(syl)
                if (init.isNotEmpty() && init.length < syl.length) init else syl
            } else {
                syl
            }
            parts.add(piece)
        }
        val coveredEnd = verts.last()
        if (coveredEnd < input.length) {
            val tailInput = input.substring(coveredEnd)
            val rewritten = profile.rewritePreedit(tailInput, null, null, rawInput = tailInput)
            val tailRendered = if (rewritten != null && !hasRawTokenLeak(rewritten)) {
                rewritten
            } else {
                renderReadableCode(tailInput, profile)
            }
            if (tailRendered.isNotEmpty()) parts.add(tailRendered)
        }
        val joined = parts.joinToString(" ")
        return if (input.contains('\'')) PanelSnapshotCommon.restoreDelimiters(joined, input) ?: joined else joined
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
        val out = ArrayList<String>(code.length)
        var cursor = 0
        while (cursor < code.length) {
            val ch = code[cursor]
            if (ch == '\'' || ch.isWhitespace()) {
                cursor++
                continue
            }
            val slice = code.substring(cursor)
            val span = profile.decodeSpans(slice)?.firstOrNull()
            if (span != null && span.first.isNotEmpty() && span.second.isNotEmpty()) {
                out.add(span.second)
                cursor += span.first.length
                continue
            }
            val isLast = cursor == code.lastIndex
            val unit = profile.keyInitialUnits(ch, isLast = isLast).firstOrNull()
                ?: profile.exactSyllables(ch.toString()).firstOrNull()?.let { syl ->
                    val init = profile.initialUnit(syl)
                    init.ifEmpty { syl.take(1) }
                }
                ?: profile.fallbackLetter(ch)
            out.add(unit)
            cursor++
        }
        val joined = out.joinToString(" ")
        return if (code.contains('\'')) PanelSnapshotCommon.restoreDelimiters(joined, code) ?: joined else joined
    }
}
