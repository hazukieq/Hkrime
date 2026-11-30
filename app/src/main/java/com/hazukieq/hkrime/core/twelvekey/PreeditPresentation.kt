package com.hazukieq.hkrime.core.twelvekey

import com.hazukieq.hkrime.core.TwelveKeyPreedit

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
    fun publish(snapshot: TwelveKeySnapshot, selected: String): Boolean {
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
                ?: raw.replace("\u2038", "")
        } else {
            val rawTail = PhoneticSelection.rawTail(input, current.phonetics)
            val pending = PhoneticSelection.pending(input, current.phonetics)
            val tailReading = TwelveKeyPreedit.parseComment(frame?.comment ?: engineComment.orEmpty())
                ?.drop(current.phonetics.size)?.joinToString(" ")
            val tail = if (pending.isEmpty()) "" else profile.rewritePreedit(pending, null, tailReading, rawInput = rawTail) ?: pending
            val joined = (current.phonetics.map { it.reading } + listOf(tail).filter { it.isNotEmpty() }).joinToString("'")
            if (pending.isEmpty() && rawTail.contains('\'')) "$joined'" else joined
        }
        val rendered = (current.selected + text).takeIf { it.isNotEmpty() }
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
     * 直接使用 ONCT 引擎透传的逐音节真实按键顶点（`syllableVertices`）具象化 preedit，
     * 无需在 App 侧重新猜测每段消费了几个键；剩余未覆盖尾段仍交由 [MultiKeyProfile.rewritePreedit]。
     */
    private fun renderWithOnctSpans(
        input: String,
        frame: Frame?,
        profile: MultiKeyProfile,
    ): String? {
        if (frame == null || frame.syllableVertices.size < 2 || input.isEmpty()) return null
        val syllables = TwelveKeyPreedit.parseComment(frame.comment) ?: return null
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
            val tailRendered = profile.rewritePreedit(tailInput, null, null, rawInput = tailInput) ?: tailInput
            if (tailRendered.isNotEmpty()) parts.add(tailRendered)
        }
        val joined = parts.joinToString(" ")
        return if (input.contains('\'')) TwelveKeyPreedit.restoreDelimiters(joined, input) ?: joined else joined
    }
}
