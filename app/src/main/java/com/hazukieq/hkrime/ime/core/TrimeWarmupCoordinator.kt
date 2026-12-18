package com.hazukieq.hkrime.ime.core

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.MessageQueue
import android.view.View
import com.hazukieq.hkrime.core.Hkrime
import com.hazukieq.hkrime.core.HkrimeEngineExecutor
import com.hazukieq.hkrime.core.multikey.PhonologySpec
import com.hazukieq.hkrime.core.panel.NeuralLmReranker
import com.hazukieq.hkrime.core.twelvekey.TwelveKeyPreedit
import timber.log.Timber

/**
 * UI 先行（First-Frame-First）引擎預熱與佈局對齊協調器：
 * - 等鍵盤首幀繪製提交到 Choreographer 後，再於主線程首個 Idle 觸發 Hkrime / NeuralLM / TwelveKeyPreedit 預熱；
 * - 統一檢測真實方案與快取佈局是否失配（消除 `onStartInputView` 與 `onAsyncEngineReady` 的重複邏輯）。
 */
internal class TrimeWarmupCoordinator(
    private val mainUiHandler: Handler,
) {
    private var postFirstFrameWarmupScheduled: Boolean = false
    private var pendingWarmupIdleHandler: MessageQueue.IdleHandler? = null
    private var pendingAsciiModeAfterWarmup: Boolean? = null

    fun setPendingAsciiModeAfterWarmup(asciiMode: Boolean) {
        pendingAsciiModeAfterWarmup = asciiMode
    }

    fun schedulePostFirstFrameWarmup(appContext: Context, anchor: View?, onReady: () -> Unit) {
        if (postFirstFrameWarmupScheduled) return
        postFirstFrameWarmupScheduled = true
        val startWarmup = Runnable {
            HkrimeEngineExecutor.post {
                Hkrime.get(appContext, false)
                NeuralLmReranker.ensureLoadedAsync(null)
                mainUiHandler.post(onReady)
            }
            TwelveKeyPreedit.initAsync(appContext)
        }
        if (anchor != null) {
            anchor.post {
                val handler = MessageQueue.IdleHandler {
                    pendingWarmupIdleHandler = null
                    startWarmup.run()
                    false
                }
                pendingWarmupIdleHandler = handler
                Looper.myQueue().addIdleHandler(handler)
            }
        } else {
            startWarmup.run()
        }
    }

    fun hasSchemaLayoutMismatch(trime: Trime, liveSchema: String?): Boolean {
        if (liveSchema.isNullOrEmpty() || liveSchema == ".default") return false
        if (liveSchema != trime.imeConfig.schemaId) return true
        val switcher = trime.keyboardSwitcher ?: return false
        return switcher.keyboardNames.isNotEmpty() &&
            switcher.keyboardNames[0] != trime.imeConfig.resolvedDefaultLayoutId
    }

    fun onAsyncEngineReady(
        trime: Trime,
        onHardwareReady: () -> Unit,
        onUpdateRimeOption: () -> Unit,
    ) {
        if (!Hkrime.isInitialized()) return
        if (!Hkrime.isEmpty()) {
            TwelveKeyPreedit.updatePhonology(PhonologySpec.fromJson(Hkrime.getPhonologySpecJson()))
        }
        if (trime.isHardwareKeyboardModeActive) {
            onHardwareReady()
            return
        }
        val liveSchema = Hkrime.getSchemaId()
        if (Hkrime.consumeKeyboardRebindPending() || hasSchemaLayoutMismatch(trime, liveSchema)) {
            Timber.i(
                "onAsyncEngineReady: rebind keyboard for schema=%s (configSchema=%s)",
                liveSchema,
                trime.imeConfig.schemaId,
            )
            trime.initKeyboard()
        }
        onUpdateRimeOption()
        val pendingAscii = pendingAsciiModeAfterWarmup
        if (pendingAscii != null) {
            pendingAsciiModeAfterWarmup = null
            Hkrime.setOption("ascii_mode", pendingAscii)
        }
    }

    fun destroy() {
        pendingWarmupIdleHandler?.let {
            Looper.myQueue().removeIdleHandler(it)
            pendingWarmupIdleHandler = null
        }
    }
}
