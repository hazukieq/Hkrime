package com.hazukieq.hkrime.settings.components

import android.content.Context
import com.blankj.utilcode.util.ToastUtils
import com.hazukieq.hkrime.R
import com.hazukieq.hkrime.data.Config
import com.hazukieq.hkrime.ime.core.Trime
import com.hazukieq.hkrime.util.HkrimeUtils
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** 顯示輸入法內置數據列表，並回廠選中的數據 */
class ResetAssetsDialog(private val context: Context) {
    private val config = Config.get(context)
    /** 內置數據列表 */
    private var assetItems: Array<String> = context.assets.list("rime") ?: emptyArray()

    /** 列表勾選狀態 */
    private var checkedStatus: BooleanArray = BooleanArray(assetItems.size)

    init { /* 現代對話框在 show() 時才組裝 */ }

    private fun selectAssets() {
        var selectedCount = 0
        var allOk = true
        for (i in assetItems.indices) {
            if (checkedStatus[i]) {
                selectedCount++
                if (!config.copyFileOrDir(assetItems[i], true)) {
                    allOk = false
                }
            }
        }
        if (selectedCount == 0) return
        ToastUtils.showShort(
            if (allOk) R.string.reset_success else R.string.reset_failure,
        )
        if (allOk) {
            val appCtx = context.applicationContext
            CoroutineScope(Dispatchers.IO).launch {
                runCatching { HkrimeUtils.deploy(appCtx, full = true) }
                withContext(Dispatchers.Main) {
                    Trime.getServiceOrNull()?.initKeyboard()
                }
            }
        }
    }

    /** 彈出對話框 */
    fun show() {
        val items = assetItems.toList()
        val d = com.hazukieq.hkrime.ime.dialog.ModernListDialog.multiChoice(
            context,
            context.getString(R.string.conf__reset_title),
            items,
            checkedStatus,
        ) { flags ->
            flags.copyInto(checkedStatus)
            selectAssets()
        }
        d.show()
    }
}
