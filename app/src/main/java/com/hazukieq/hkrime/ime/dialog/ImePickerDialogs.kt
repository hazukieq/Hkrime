package com.hazukieq.hkrime.ime.dialog

import com.hazukieq.hkrime.core.Hkrime
import com.hazukieq.hkrime.core.HkrimeSchemaMeta
import com.hazukieq.hkrime.data.AppPrefs
import com.hazukieq.hkrime.ime.core.Trime

/**
 * 全局候選增強/轉換開關（供鍵盤內快捷面板與物理鍵盤快捷鍵複用）。
 */
object ImePickerDialogs {

    @JvmStatic
    fun supportsNeuralModelSwitch(schemaId: String? = runCatching { Hkrime.getSchemaId() }.getOrNull()): Boolean =
        HkrimeSchemaMeta.sentenceSchema(schemaId)?.supportsMandarin == true

    @JvmStatic
    fun getGlobalEnhancementLabels(): List<String> {
        val kb = AppPrefs.defaultInstance().keyboard
        val out = mutableListOf(
            if (kb.globalTraditionalOutput) "✓ 繁体输出（当前繁体）" else "○ 繁体输出（当前简体）",
            if (kb.globalEmojiEnabled) "✓ Emoji 联想" else "○ Emoji 联想",
            if (kb.globalYwzEnabled) "✓ 颜文字联想" else "○ 颜文字联想",
        )
        val schemaId = runCatching { Hkrime.getSchemaId() }.getOrNull()
        if (supportsNeuralModelSwitch(schemaId)) {
            val useZh = kb.isSchemaNeuralMandarinEnabled(schemaId)
            out.add(if (useZh) "✓ 普通话神经底座（当前普通话）" else "○ 普通话神经底座（当前方言）")
        }
        return out
    }

    @JvmStatic
    fun toggleGlobalEnhancement(index: Int) {
        val kb = AppPrefs.defaultInstance().keyboard
        when (index) {
            0 -> kb.globalTraditionalOutput = !kb.globalTraditionalOutput
            1 -> kb.globalEmojiEnabled = !kb.globalEmojiEnabled
            2 -> kb.globalYwzEnabled = !kb.globalYwzEnabled
            3 -> {
                val schemaId = runCatching { Hkrime.getSchemaId() }.getOrNull()
                if (!supportsNeuralModelSwitch(schemaId) || schemaId.isNullOrBlank()) return
                val next = !kb.isSchemaNeuralMandarinEnabled(schemaId)
                kb.setSchemaNeuralMandarinEnabled(schemaId, next)
                com.hazukieq.hkrime.core.panel.NeuralLmReranker.invalidateScoreCache()
            }
            else -> return
        }
        Hkrime.syncGlobalSwitches()
        Trime.getServiceOrNull()?.let {
            it.resetCandidate()
            it.updateComposing()
        }
    }
}
