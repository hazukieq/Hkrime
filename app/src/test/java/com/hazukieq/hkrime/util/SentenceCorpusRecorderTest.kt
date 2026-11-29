package com.hazukieq.hkrime.util

import org.junit.Assert.assertEquals
import org.junit.Test

class SentenceCorpusRecorderTest {

    @Test
    fun `combines multi-pick commits and flushes on punctuation or boundary`() {
        val emitted = mutableListOf<Pair<String, String>>()
        val buf = SentenceCorpusRecorder.SentenceBuffer(idleTimeoutMs = 20_000L) { schema, sentence, _ ->
            emitted += schema to sentence
        }

        buf.append("我感觉", "pkg#1#1", "hakka_jiugong", 1000L)
        buf.append("我要买点", "pkg#1#1", "hakka_jiugong", 2000L)
        buf.append("冬天的裤子才行。", "pkg#1#1", "hakka_jiugong", 3000L)
        assertEquals(listOf("hakka_jiugong" to "我感觉我要买点冬天的裤子才行"), emitted)

        buf.append("吾系客家人", "pkg#1#1", "hakka_jiugong", 4000L)
        buf.flush(5000L)
        assertEquals(2, emitted.size)
        assertEquals("吾系客家人", emitted[1].second)
    }

    @Test
    fun `backspace trims committed typo before flush`() {
        val emitted = mutableListOf<String>()
        val buf = SentenceCorpusRecorder.SentenceBuffer { _, sentence, _ -> emitted += sentence }

        buf.append("路上开车是真", "pkg#1#1", "hakka_jiugong", 1000L)
        buf.append("得", "pkg#1#1", "hakka_jiugong", 1500L)
        buf.backspace()
        buf.append("的冷呀", "pkg#1#1", "hakka_jiugong", 2000L)
        buf.flush(2500L)

        assertEquals(listOf("路上开车是真的冷呀"), emitted)
    }

    @Test
    fun `filters out long digit sequences, non-CJK text, single chars, and duplicates`() {
        val emitted = mutableListOf<String>()
        val buf = SentenceCorpusRecorder.SentenceBuffer { _, sentence, _ -> emitted += sentence }

        buf.append("验证码123456\n", "pkg#1#1", "hakka_jiugong", 1000L)
        buf.append("hello world\n", "pkg#1#1", "hakka_jiugong", 2000L)
        buf.append("好\n", "pkg#1#1", "hakka_jiugong", 3000L)
        buf.append("今天天气很好\n", "pkg#1#1", "hakka_jiugong", 4000L)
        buf.append("今天天气很好\n", "pkg#1#1", "hakka_jiugong", 5000L)

        assertEquals(listOf("今天天气很好"), emitted)
    }

    @Test
    fun `flushes when editor changes or idle timeout expires`() {
        val emitted = mutableListOf<String>()
        val buf = SentenceCorpusRecorder.SentenceBuffer(idleTimeoutMs = 20_000L) { _, sentence, _ ->
            emitted += sentence
        }

        buf.append("第一句测试", "pkg#1#1", "hakka_jiugong", 1000L)
        buf.append("第二句换框", "pkg#2#1", "hakka_qwerty", 2000L)
        buf.append("第三句超时", "pkg#2#1", "hakka_qwerty", 30_000L)
        buf.flush(31_000L)

        assertEquals(listOf("第一句测试", "第二句换框", "第三句超时"), emitted)
    }
}
