package com.hazukieq.hkrime.core.panel

import com.hazukieq.hkrime.core.SentenceSchema
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

class NeuralSchemaIsolationTest {
    private val neural = NeuralLmReranker

    private fun schema(id: String, section: String, sentence: Any? = null): SentenceSchema? {
        val lexicon = if (sentence == null) emptyMap() else mapOf("sentence" to sentence)
        return SentenceSchema.from(id, mapOf(section to emptyMap<String, String>(), "lexicon" to lexicon))
    }

    @After
    fun reset() = neural.activateSchema(null, false)

    @Test
    fun capabilityComesFromSchemaNotNameOrSentenceAlone() {
        assertNull(schema("hakka", "table", true))
        assertNull(schema("shape", "table", "true"))
        assertNull(schema("other", "unknown", true))
        assertNull(schema("sound", "phonology", "false"))
        assertNull(schema("sound", "double_pinyin", false))
        assertNull(SentenceSchema.from("sound", mapOf("phonology" to emptyMap<String, String>())))
        assertEquals(0, schema("sound", "phonology")!!.languageSlot(true))
        assertEquals(0, schema("double", "double_pinyin", "true")!!.languageSlot(false))
        val dialect = schema("hakka", "phonology", true)!!
        assertEquals(1, dialect.languageSlot(false))
        assertEquals(512, dialect.languageSlot(true))
    }

    @Test
    fun tableCannotSeedPrefixOrUndoCorrection() {
        val sound = schema("sound", "phonology")
        neural.activateSchema(sound, false)
        neural.onCommitText("工")
        assertEquals("工", neural.currentPrefix())
        neural.onBackspace()
        neural.activateSchema(schema("shape", "table", true), false)
        neural.onCommitText("工期")
        neural.onBackspace()
        neural.onCandidatePicked("工", "工期", true)
        val entries = emptyList<CandidateItem>()
        assertSame(entries, neural.rerankBar(entries, "aaa"))
        assertEquals("", neural.currentPrefix())
        neural.activateSchema(sound, false)
        neural.onCommitText("工期")
        assertEquals("工期", neural.currentPrefix())
    }

    @Test
    fun onlyChangesOfSchemaOrModelResetContext() {
        val sound = schema("sound", "phonology")
        neural.activateSchema(sound, false)
        neural.onCommitText("工")
        neural.activateSchema(sound, false)
        assertEquals("工", neural.currentPrefix())
        neural.activateSchema(schema("double", "double_pinyin"), false)
        assertEquals("", neural.currentPrefix())
        val dialect = schema("hakka", "phonology")
        neural.activateSchema(dialect, false)
        neural.onCommitText("工")
        neural.activateSchema(dialect, true)
        assertEquals("", neural.currentPrefix())
    }
}
