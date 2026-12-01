package com.hazukieq.hkrime.core

import com.hazukieq.hkrime.core.twelvekey.TwelveKeyPreedit


import com.hazukieq.hkrime.core.multikey.CandidateInputBoundary
import com.hazukieq.hkrime.core.panel.CandidateItem
import com.hazukieq.hkrime.core.panel.CandidateRanking
import com.hazukieq.hkrime.core.multikey.CandidateSelection
import com.hazukieq.hkrime.core.multikey.CompositionInput
import com.hazukieq.hkrime.core.multikey.CompositionSession
import com.hazukieq.hkrime.core.panel.EngineCandidateSpan
import com.hazukieq.hkrime.core.twelvekey.TwelveKeySnapshotBuilder
import com.hazukieq.hkrime.core.twelvekey.RealDataFixture
import com.google.gson.JsonParser
import org.junit.After
import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.BeforeClass
import org.junit.Test

/**
 * 以實際 librime 生成的詞典/用戶詞庫逐鍵語料驗證 preedit、尾碼與面板不變量。
 * 缺少任一資料檔時跳過；發佈驗收必須確認無跳過。
 */
class RealCorpusTest {

    private data class Cand(val text: String, val comment: String, val native: EngineCandidateSpan?)

    private data class Record(val code: String, val input: String, val bindings: Map<Char, List<String>>, val preedit: String, val cands: List<Cand>)

    companion object {
        private val preedit: TwelveKeyPreedit by lazy { TwelveKeyPreedit }

        private val realDataDir: File by lazy {
            RealDataFixture.data
        }

        private val corpusFile: File by lazy {
            RealDataFixture.corpus
        }

        /** 用戶詞庫導出生成的逐鍵語料。 */
        private val userDbCorpusFile: File by lazy {
            RealDataFixture.userCorpus
        }

        private fun parse(file: File): List<Record> = file.useLines { lines -> lines.filter { it.isNotBlank() }.map { line ->
            val frame = JsonParser.parseString(line).asJsonObject
            val bindings = frame.getAsJsonObject("bindings") ?: error("需重新生成含 token 綁定的語料")
            Record(frame.get("code").asString, frame.get("input").asString,
                bindings.entrySet().associate { (key, value) -> key.single() to value.asJsonArray.map { it.asString } },
                frame.get("preedit").asString, frame.getAsJsonArray("cands").map { element ->
                    val c = element.asJsonObject
                    Cand(c.get("t").asString, c.get("c").asString,
                        EngineCandidateSpan(c.get("s").asInt, c.get("e").asInt, c.get("r").asString))
                })
        }.toList() }

        private val records: List<Record> by lazy {
            parse(corpusFile) + parse(userDbCorpusFile)
        }

        @BeforeClass
        @JvmStatic
        fun loadRealDictionary() {
            assumeTrue("真實數據快照不存在：$realDataDir（跑 pull-real-data.sh）", realDataDir.isDirectory)
            assumeTrue("語料不存在：$corpusFile（跑 run-host-test.sh --corpus ...）", corpusFile.isFile)
            assumeTrue(
                "用戶詞庫語料不存在：$userDbCorpusFile（跑 run-host-test.sh --userdb … --corpus-userdb …）",
                userDbCorpusFile.isFile,
            )

            com.hazukieq.hkrime.core.twelvekey.OfflineDictionary.load(realDataDir)
        }
    }

    @After fun clearTokenBindings() { preedit.updateTokenBindings(emptyMap()) }

    @Test fun nativeCandidateRangesRemainReversibleAcrossRealDictionaryAndUserdb() {
        var checked = 0
        var partial = 0
        for (record in records) {
            preedit.updateTokenBindings(record.bindings)
            if (!CompositionInput.isCodeString(record.input)) continue
            val binder = CandidateSelection.InputBinder(record.input)
            for ((index, candidate) in record.cands.withIndex()) {
                val native = candidate.native ?: error("需重新生成含原生跨度的真實語料")
                val item = binder.bind(CandidateItem(candidate.text, candidate.comment, index, engineSpan = native))
                org.junit.Assert.assertNotNull("引擎候選必須有有效原碼跨度: ${record.code}/$native", item.inputSpan)
                val span = requireNotNull(item.inputSpan)
                org.junit.Assert.assertEquals(native.end, span.end)
                val session = CompositionSession()
                session.input(record.input)
                assertTrue(session.pick(item.text, span.reading, span.end, CompositionSession.Origin.PANEL))
                if (native.end < record.input.length) {
                    org.junit.Assert.assertNull(session.completed())
                    partial++
                }
                org.junit.Assert.assertEquals(record.input, session.undo())
                checked++
            }
        }
        println("REAL_NATIVE_RANGES=$checked PARTIAL_NATIVE_GUARDS=$partial")
        assertTrue(checked > 100000)
        assertTrue(partial > 10000)
    }

    /** 真實候選可精確對應的前綴逐一走生產狀態機：部分不得提交，撤回必須還原原碼。 */
    @Test
    fun realCandidateSelectionBoundariesAreReversibleAndNeverCommitTails() {
        preedit.updateTokenBindings(emptyMap())
        var checked = 0
        var partial = 0
        var invalidSuffix = 0
        var nonCodeFrames = 0
        val origins = CompositionSession.Origin.values()
        for (record in records) {
            val code = cleanCode(record.code)
            val binder = CandidateSelection.InputBinder(code)
            if (!CompositionInput.isCodeString(code)) {
                // 與生產標點/混合字母路由一致：仍由其它真實語料測試覆蓋，不授予 12 鍵消費跨度。
                nonCodeFrames++
                record.cands.forEach { candidate ->
                    org.junit.Assert.assertNull(binder.bind(
                        CandidateItem(candidate.text, candidate.comment, 0)).inputSpan)
                }
                continue
            }
            for (candidate in record.cands) {
                val tokens = preedit.parseComment(candidate.comment) ?: continue
                if (tokens.any { token -> token.any { it !in 'a'..'z' } } || "r" in tokens.dropLast(1)) continue
                val full = preedit.codeOfReading(candidate.comment)
                if (full.isEmpty() || !code.startsWith(full)) continue
                if (tokens.lastOrNull() == "r" && full.length < code.length) {
                    invalidSuffix++
                    org.junit.Assert.assertNull(CandidateInputBoundary.selectedInputEnd(candidate.comment, code))
                    continue
                }
                val item = binder.bind(CandidateItem(candidate.text, candidate.comment, 0))
                val end = CandidateSelection.consumedEnd(
                    item, code, CompositionSession.Origin.BAR)
                org.junit.Assert.assertEquals("真實候選完整前綴消費範圍", full.length, end)
                val state = CompositionSession()
                state.input(code)
                assertTrue(state.pick(item.text, item.inputSpan!!.reading, end!!, origins[checked % origins.size]))
                if (full.length < code.length) {
                    partial++
                    org.junit.Assert.assertNull("未選尾碼必須阻止提交", state.completed())
                    org.junit.Assert.assertFalse(state.allowsCommit(candidate.text))
                }
                org.junit.Assert.assertEquals("撤回必須還原逐鍵原碼", code, state.undo())
                org.junit.Assert.assertEquals("撤回不能殘留選中文字", "", state.selectedText)
                checked++
            }
        }
        println("REAL_SELECTION_BOUNDARIES=$checked PARTIAL_GUARDS=$partial INVALID_SUFFIX_REJECTED=$invalidSuffix NON_CODE_FRAMES=$nonCodeFrames")
        assertTrue("必須實際覆蓋真實候選，不能空跑", checked > 1000)
        assertTrue("必須實際覆蓋部分選擇", partial > 100)
    }

    private fun cleanCode(code: String) = code.replace(Regex("[\\s']"), "")

    /** 獨立按原生 token 集逐鍵消費顯示文字；不把多字母聲母重新壓成首選碼。 */
    private fun matchesTypedTokens(input: String, bindings: Map<Char, List<String>>, shown: String): Boolean {
        val text = shown.filterNot { it.isWhitespace() || it == '\'' }
        var positions = setOf(0)
        for (key in cleanCode(input)) {
            positions = positions.flatMap { start ->
                (bindings[key] ?: listOf(key.toString())).mapNotNull { token ->
                    (start + token.length).takeIf { text.startsWith(token, start) }
                }
            }.toSet()
            if (positions.isEmpty()) return false
        }
        return text.length in positions
    }

    @Test fun preeditConservesEveryTypedCodePosition() {
        val failures = ArrayList<String>()
        var checked = 0
        for (rec in records) {
            if (rec.input.isEmpty()) continue
            val first = rec.cands.firstOrNull() ?: continue
            if (preedit.parseComment(first.comment) == null) continue
            preedit.updateTokenBindings(rec.bindings)
            val rendered = preedit.rewrite(rec.preedit, first.text, first.comment, rawInput = rec.input) ?: rec.preedit
            checked++
            if (!matchesTypedTokens(rec.input, rec.bindings, rendered) && failures.size < 25) {
                failures.add("code=${rec.code} input=${rec.input} reading=${first.comment} shown=$rendered")
            }
        }
        println("REAL_PREEDIT_TYPED_POSITIONS=$checked")
        assertTrue("必須使用實際語料", checked > 1000)
        assertTrue(failures.joinToString("\n"), failures.isEmpty())
    }

    /** 首候選只覆蓋前段時，完整顯示仍須消費全部尾鍵，不得只顯示候選讀音。 */
    @Test fun uncoveredTokenTailsKeepEveryTypedPosition() {
        var checked = 0
        for (rec in records) {
            val first = rec.cands.firstOrNull() ?: continue
            val end = first.native?.end ?: continue
            if (end !in 1 until rec.input.length || first.comment.isBlank()) continue
            preedit.updateTokenBindings(rec.bindings)
            val rendered = preedit.rewrite(rec.preedit, first.text, first.comment, rawInput = rec.input) ?: rec.preedit
            assertTrue("尾鍵遺失: ${rec.code}/$end -> $rendered", matchesTypedTokens(rec.input, rec.bindings, rendered))
            checked++
        }
        println("REAL_PREEDIT_PARTIAL_TAILS=$checked")
        assertTrue("必須實際檢查未選尾碼", checked > 100)
    }
}
