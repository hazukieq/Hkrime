package com.hazukieq.hkrime.util

import android.text.InputType
import android.view.inputmethod.EditorInfo
import com.hazukieq.hkrime.data.AppPrefs
import timber.log.Timber
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStreamWriter
import java.nio.charset.StandardCharsets
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

/**
 * 持續記錄用戶實際提交的中文/客語自然句子到本地語料檔（`<userDataDir>/corpus/sentences.tsv`），
 * 供後續重新訓練與校正 `hakka-zh-hans.gram` 語言模型。
 *
 * 設計約束：
 * 1. **隱私保護**：自動跳過密碼、數字、電話、信箱、網址及 `IME_FLAG_NO_PERSONALIZED_LEARNING` 輸入框，
 *    並過濾含 6 位以上連續數字的內容（避免記錄手機號、驗證碼、證件號）。
 * 2. **完整成句**：跨多次上屏（如逐段選詞）在同一輸入框與時間窗內自動拼成整句；
 *    遇到句末標點（`。！？!?；;\n`）、送出/換行、切換輸入框或鍵盤收起時落盤。
 * 3. **退格同步**：非組字狀態下退格會同步刪去緩衝末尾字元，避免打錯立即刪掉的字污染語料。
 * 4. **零主線程 I/O**：所有磁碟寫入統一走單一後台 daemon 線程，不阻塞按鍵響應。
 */
object SentenceCorpusRecorder {

    private const val MAX_FILE_BYTES = 10L * 1024 * 1024
    private const val HEADER = "# timestamp\tschema\tsentence\n"

    private val isoFormat = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", Locale.US)

    private val ioExecutor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "hkrime-corpus-writer").apply { isDaemon = true }
    }

    private val lock = Any()
    private val buffer = SentenceBuffer(onEmit = ::enqueueWrite)

    private fun isEnabled(): Boolean =
        runCatching { AppPrefs.defaultInstance().keyboard.recordSentencesEnabled }.getOrDefault(true)

    @JvmStatic
    fun isSensitiveField(info: EditorInfo?): Boolean {
        info ?: return false
        if ((info.imeOptions and EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING) != 0) return true
        val inputType = info.inputType
        if (inputType == InputType.TYPE_NULL) return false
        val cls = inputType and InputType.TYPE_MASK_CLASS
        if (cls == InputType.TYPE_CLASS_NUMBER ||
            cls == InputType.TYPE_CLASS_PHONE ||
            cls == InputType.TYPE_CLASS_DATETIME
        ) {
            return true
        }
        if (cls == InputType.TYPE_CLASS_TEXT) {
            val variation = inputType and InputType.TYPE_MASK_VARIATION
            if (variation == InputType.TYPE_TEXT_VARIATION_PASSWORD ||
                variation == InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD ||
                variation == InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD ||
                variation == InputType.TYPE_TEXT_VARIATION_URI ||
                variation == InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS ||
                variation == InputType.TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS
            ) {
                return true
            }
        }
        return false
    }

    private fun editorKey(info: EditorInfo?): String =
        if (info == null) "" else "${info.packageName.orEmpty()}#${info.fieldId}#${info.inputType}"

    @JvmStatic
    fun onCommitText(text: CharSequence?, editorInfo: EditorInfo?, schemaId: String?) {
        if (text.isNullOrEmpty() || !isEnabled()) return
        if (isSensitiveField(editorInfo)) {
            synchronized(lock) { buffer.discard() }
            return
        }
        val key = editorKey(editorInfo)
        val schema = schemaId.orEmpty().ifBlank { "unknown" }
        synchronized(lock) {
            buffer.append(text.toString(), key, schema, System.currentTimeMillis())
        }
    }

    @JvmStatic
    fun onBackspace() {
        if (!isEnabled()) return
        synchronized(lock) {
            buffer.backspace()
        }
    }

    @JvmStatic
    fun onEditorBoundary() {
        synchronized(lock) {
            buffer.flush()
        }
    }

    private fun enqueueWrite(schema: String, sentence: String, timestampMs: Long) {
        val ts = synchronized(isoFormat) { isoFormat.format(Date(timestampMs)) }
        val line = "$ts\t$schema\t$sentence\n"
        ioExecutor.execute {
            writeLine(line)
        }
    }

    private fun writeLine(line: String) {
        runCatching {
            val userDir = AppPrefs.defaultInstance().conf.userDataDir
            if (userDir.isBlank()) return
            val dir = File(userDir, "corpus")
            if (!dir.exists() && !dir.mkdirs()) return
            val file = File(dir, "sentences.tsv")
            if (file.exists() && file.length() >= MAX_FILE_BYTES) {
                val backup = File(dir, "sentences.1.tsv")
                if (backup.exists()) backup.delete()
                file.renameTo(backup)
            }
            val needHeader = !file.exists() || file.length() == 0L
            OutputStreamWriter(FileOutputStream(file, true), StandardCharsets.UTF_8).use { writer ->
                if (needHeader) writer.write(HEADER)
                writer.write(line)
            }
        }.onFailure {
            Timber.w(it, "SentenceCorpusRecorder: write failed")
        }
    }

    /**
     * 純 JVM 可測試的句子緩衝與過濾核心。
     */
    internal class SentenceBuffer(
        private val idleTimeoutMs: Long = 20_000L,
        private val maxBufferChars: Int = 120,
        private val onEmit: (schema: String, sentence: String, timestampMs: Long) -> Unit,
    ) {
        private val sb = StringBuilder()
        private var currentEditorKey = ""
        private var currentSchema = "unknown"
        private var lastAppendMs = 0L
        private var lastEmittedSentence = ""

        fun append(text: String, editorKey: String, schema: String, nowMs: Long) {
            if (sb.isNotEmpty() &&
                (editorKey != currentEditorKey || (lastAppendMs > 0L && nowMs - lastAppendMs > idleTimeoutMs))
            ) {
                flush(lastAppendMs.takeIf { it > 0L } ?: nowMs)
            }
            currentEditorKey = editorKey
            currentSchema = schema
            lastAppendMs = nowMs

            for (ch in text) {
                if (isSentenceDelimiter(ch)) {
                    flush(nowMs)
                } else {
                    sb.append(ch)
                    if (sb.length >= maxBufferChars) {
                        flush(nowMs)
                    }
                }
            }
        }

        fun backspace() {
            val len = sb.length
            if (len == 0) return
            val cp = Character.codePointBefore(sb, len)
            sb.setLength(len - Character.charCount(cp))
        }

        fun discard() {
            sb.setLength(0)
        }

        fun flush(nowMs: Long = lastAppendMs.takeIf { it > 0L } ?: System.currentTimeMillis()) {
            if (sb.isEmpty()) return
            val cleaned = cleanSentence(sb.toString())
            sb.setLength(0)
            if (cleaned == null) return
            if (cleaned == lastEmittedSentence) return
            lastEmittedSentence = cleaned
            onEmit(currentSchema, cleaned, nowMs)
        }

        companion object {
            private val LONG_DIGITS_RE = Regex("\\d{6,}")
            private val WHITESPACE_RE = Regex("[\\t\\r\\n]+")

            private fun isSentenceDelimiter(ch: Char): Boolean =
                ch == '\n' || ch == '\r' || ch == '。' || ch == '！' || ch == '？' ||
                    ch == '!' || ch == '?' || ch == '；' || ch == ';'

            private fun isCjkCodePoint(cp: Int): Boolean =
                (cp in 0x3400..0x9FFF) || (cp in 0x20000..0x2EBEF)

            internal fun cleanSentence(raw: String): String? {
                val normalized = WHITESPACE_RE.replace(raw, " ")
                    .trim()
                    .trimEnd('。', '！', '？', '!', '?', '；', ';', '，', ',', '、', ' ')
                    .trimStart(' ', '，', ',', '、')
                if (normalized.length < 2) return null
                if (LONG_DIGITS_RE.containsMatchIn(normalized)) return null
                var cjkCount = 0
                var i = 0
                while (i < normalized.length) {
                    val cp = normalized.codePointAt(i)
                    if (isCjkCodePoint(cp)) cjkCount++
                    i += Character.charCount(cp)
                }
                if (cjkCount < 2) return null
                return normalized
            }
        }
    }
}
