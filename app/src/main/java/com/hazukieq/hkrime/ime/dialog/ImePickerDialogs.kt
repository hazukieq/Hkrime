package com.hazukieq.hkrime.ime.dialog

import android.content.Context
import android.content.Intent
import android.view.inputmethod.InputMethodManager
import com.hazukieq.hkrime.R
import com.hazukieq.hkrime.core.Rime
import com.hazukieq.hkrime.data.AppPrefs
import com.hazukieq.hkrime.ime.core.Trime
import com.hazukieq.hkrime.settings.PrefMainActivity
import com.hazukieq.hkrime.settings.components.SchemaPickerDialog

/**
 * 輸入法內（候選條按鈕 / 長按 meta）呼起的對話框內容。
 *
 * 只接受 Activity 上下文（由 [com.hazukieq.hkrime.settings.PickerHostActivity] 承載）：
 * 對話框走普通 Activity Window，不需要 SYSTEM_ALERT_WINDOW，
 * 也不再改寫 Window.attributes 的 token / type。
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

    /** 候選條左側 ☰：全局「候選增強/轉換」開關（與設置頁實時同步），點一行即切換。 */
    @JvmStatic
    fun showSchemaSwitch(context: Context, onDone: () -> Unit) {
        val items = ArrayList<String>(5).apply {
            addAll(getGlobalEnhancementLabels())
            add(context.getString(R.string.set_ime))
        }
        val dialog = ModernListDialog.actionList(
            context,
            "候选增强/转换",
            items,
            "✓ 已开启　○ 已关闭，与设置页实时同步",
        ) { index ->
            when (index) {
                in 0..3 -> toggleGlobalEnhancement(index)
                4 -> context.startActivity(Intent(context, PrefMainActivity::class.java))
            }
        }
        dialog.setOnDismissListener { onDone() }
        dialog.show()
    }

    /** 長按 meta/Menu：切換當前方案，或進入「啟用 / 停用方案」。 */
    @JvmStatic
    fun showSchemaMenu(context: Context, onDone: () -> Unit) {
        val names = Rime.getSchemaNames()
        if (names.isEmpty()) {
            val picker = SchemaPickerDialog(context).apply { onDismiss = onDone }
            picker.show()
            return
        }
        val current = Rime.getSchemaIndex()
        val items = ArrayList<String>(names.size + 1)
        names.forEachIndexed { index, name ->
            items.add(if (index == current) "$name（当前）" else name)
        }
        items.add("启用 / 停用方案…")
        // 選擇「啟用 / 停用」時會接續彈出 SchemaPickerDialog，
        // 由它負責收尾，本對話框 dismiss 時不能再呼叫 onDone（否則宿主提前結束）。
        var chained = false
        val dialog = ModernListDialog.actionList(context, "输入方案", items) { index ->
            when {
                index == names.size -> {
                    chained = true
                    val picker = SchemaPickerDialog(context).apply { onDismiss = onDone }
                    picker.show()
                }
                index == current -> Unit
                // 方案切換會觸發 librime 的 schema 通知 → initSchema() + initKeyboard()。
                else -> synchronized(Rime.ENGINE_LOCK) { Rime.selectSchema(index) }
            }
        }
        dialog.setOnDismissListener { if (!chained) onDone() }
        dialog.show()
    }

    /** 無方案開關/無方案時：切換輸入法或進入設定。 */
    @JvmStatic
    fun showOptions(context: Context, onDone: () -> Unit) {
        val message =
            if (Rime.getSchemaId().contentEquals(".default")) {
                context.getString(R.string.no_schemas)
            } else {
                null
            }
        val dialog = ModernListDialog.actionList(
            context,
            context.getString(R.string.trime_app_name),
            listOf(context.getString(R.string.set_ime), context.getString(R.string.other_ime)),
            message,
        ) { index ->
            when (index) {
                0 -> context.startActivity(Intent(context, PrefMainActivity::class.java))
                1 -> {
                    val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
                    imm?.showInputMethodPicker()
                }
            }
        }
        dialog.setOnDismissListener { onDone() }
        dialog.show()
    }
}
