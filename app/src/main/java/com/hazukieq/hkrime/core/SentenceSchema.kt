package com.hazukieq.hkrime.core

/** v2 sentence capability, shared by settings, the engine lifecycle and candidate learning. */
internal data class SentenceSchema private constructor(val id: String) {
    // Match the existing bilingual model's dialect convention in neural_sentence_rescorer.cc.
    val supportsMandarin: Boolean get() = id.contains("hakka")

    /** Low byte selects model weights, high byte selects the independent memory bucket. */
    fun languageSlot(mandarin: Boolean): Int = when {
        !supportsMandarin -> 0
        mandarin -> 2 shl 8
        else -> 1
    }

    companion object {
        fun from(id: String, root: Map<*, *>): SentenceSchema? {
            if (root["phonology"] !is Map<*, *> && root["double_pinyin"] !is Map<*, *>) return null
            val lexicon = root["lexicon"] as? Map<*, *> ?: return null
            // JNI returns scalar values as strings. v2 defaults sentence to true for phonetic schemas.
            val sentence = lexicon["sentence"]?.toString()?.trim()?.lowercase()
            if (sentence != null && sentence !in setOf("true", "yes", "1")) return null
            return SentenceSchema(id)
        }
    }
}
