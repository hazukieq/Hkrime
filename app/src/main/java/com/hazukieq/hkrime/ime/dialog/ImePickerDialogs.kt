package com.hazukieq.hkrime.ime.dialog

import com.hazukieq.hkrime.core.Rime
import com.hazukieq.hkrime.data.AppPrefs
import com.hazukieq.hkrime.ime.core.Trime

/**
 * 全局候選增強/轉換開關（供鍵盤內快捷面板與物理鍵盤快捷鍵複用）。
 */
object ImePickerDialogs {

    @JvmStatic
    fun getGlobalEnhancementLabels(): List<String> {
        val kb = AppPrefs.defaultInstance().keyboard
        return listOf(
            if (kb.globalTraditionalOutput) "✓ 繁体输出（当前繁体）" else "○ 繁体输出（当前简体）",
            if (kb.globalEmojiEnabled) "✓ Emoji 联想" else "○ Emoji 联想",
            if (kb.globalYwzEnabled) "✓ 颜文字联想" else "○ 颜文字联想",
            if (kb.globalCustomPhraseEnabled) "✓ 自定义短语" else "○ 自定义短语",
        )
    }

    @JvmStatic
    fun toggleGlobalEnhancement(index: Int) {
        val kb = AppPrefs.defaultInstance().keyboard
        when (index) {
            0 -> kb.globalTraditionalOutput = !kb.globalTraditionalOutput
            1 -> kb.globalEmojiEnabled = !kb.globalEmojiEnabled
            2 -> kb.globalYwzEnabled = !kb.globalYwzEnabled
            3 -> kb.globalCustomPhraseEnabled = !kb.globalCustomPhraseEnabled
            else -> return
        }
        Rime.syncGlobalSwitches()
        Trime.getServiceOrNull()?.let {
            it.resetCandidate()
            it.updateComposing()
        }
    }
}
