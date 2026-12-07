package com.hazukieq.hkrime.ime.core

import android.inputmethodservice.InputMethodService
import android.os.SystemClock
import android.view.InputDevice
import android.view.KeyCharacterMap
import android.view.KeyEvent
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import com.hazukieq.hkrime.core.Rime
import com.hazukieq.hkrime.data.AppPrefs
import com.hazukieq.hkrime.ime.enums.InlineModeType
import com.hazukieq.hkrime.ime.text.TextInputManager
import timber.log.Timber

class EditorInstance(private val ims: InputMethodService) {

    val prefs get() = AppPrefs.defaultInstance()
    val inputConnection: InputConnection?
        get() = ims.currentInputConnection
    val editorInfo: EditorInfo?
        get() = ims.currentInputEditorInfo
    val cursorCapsMode: Int
        get() {
            val ic = inputConnection ?: return 0
            val ei = editorInfo ?: return 0
            return if (ei.inputType != EditorInfo.TYPE_NULL) {
                ic.getCursorCapsMode(ei.inputType)
            } else 0
        }
    val textInputManager: TextInputManager
        get() = (ims as Trime).textInputManager

    var lastCommittedText: CharSequence = ""
    private var lastInlineComposingText: String = ""

    private sealed class EditUndoOp {
        data class Insert(val text: String) : EditUndoOp()
        data class Delete(val text: String) : EditUndoOp()
    }
    private val undoStack = ArrayDeque<EditUndoOp>()
    private var undoOwnerPackage: String? = null
    private var undoOwnerFieldId: Int = 0
    private val maxUndoOps = 24

    private fun syncUndoOwner() {
        val ei = editorInfo
        val pkg = ei?.packageName
        val fid = ei?.fieldId ?: 0
        if (pkg != undoOwnerPackage || fid != undoOwnerFieldId) {
            undoStack.clear()
            undoOwnerPackage = pkg
            undoOwnerFieldId = fid
        }
    }

    fun recordUndoInsert(text: String) {
        if (text.isEmpty()) return
        syncUndoOwner()
        if (undoStack.size >= maxUndoOps) undoStack.removeFirst()
        undoStack.addLast(EditUndoOp.Insert(text))
    }

    fun recordUndoDelete(text: String) {
        if (text.isEmpty()) return
        syncUndoOwner()
        if (undoStack.size >= maxUndoOps) undoStack.removeFirst()
        undoStack.addLast(EditUndoOp.Delete(text))
    }

    fun performImeUndo(): Boolean {
        val ic = inputConnection ?: return false
        syncUndoOwner()
        while (undoStack.isNotEmpty()) {
            when (val op = undoStack.removeLast()) {
                is EditUndoOp.Insert -> {
                    val n = op.text.length
                    val before = runCatching { ic.getTextBeforeCursor(n, 0)?.toString() }.getOrNull()
                    if (before == op.text) {
                        return ic.deleteSurroundingText(n, 0)
                    }
                }
                is EditUndoOp.Delete -> {
                    return ic.commitText(op.text, 1)
                }
            }
        }
        return false
    }

    fun resetInlineComposingCache() {
        lastInlineComposingText = ""
    }

    fun commitText(text: CharSequence, dispatchToRime: Boolean = true): Boolean = commitToEditor(text)

    fun commitText(text: CharSequence): Boolean = commitToEditor(text)

    private fun commitToEditor(text: CharSequence): Boolean {
        val ic = inputConnection ?: return false
        if (!textInputManager.commitEditorText(text.toString(),
                com.hazukieq.hkrime.core.multikey.CompositionSession.EditorIdentity(editorInfo, ic)) { ic.commitText(text, 1) }) return false
        lastCommittedText = text
        lastInlineComposingText = ""
        recordUndoInsert(text.toString())
        com.hazukieq.hkrime.util.SentenceCorpusRecorder.onCommitText(
            text, editorInfo, Rime.getSchemaId(),
        )
        com.hazukieq.hkrime.core.panel.NeuralLmReranker.onCommitText(text)
        runCatching { ic.clearMetaKeyStates(KeyEvent.getModifierMetaStateMask()) }
        return true
    }

    /**
     * Commits the text got from Rime.
     */
    @JvmOverloads
    fun commitRimeText(updateUi: Boolean = true): Boolean {
        if ((textInputManager.isMultiKeyMode() && !Rime.isAsciiMode()) || textInputManager.hasTwelveKeySession()) {
            return textInputManager.consumeTwelveKeyEngineCommit()
        }
        val ret = Rime.getCommit()
        if (ret) {
            commitText(Rime.getCommitText())
            lastInlineComposingText = ""
        }
        if (updateUi) {
            Timber.i("\t<TrimeInput>\tcommitRimeText()\tupdateComposing")
            (ims as Trime).updateComposing()
        }
        return ret
    }

    fun updateComposingText() {
        val isHwMode = (ims as? Trime)?.isHardwareKeyboardModeActive == true
        val ic = inputConnection ?: return
        val inlineMode = if (isHwMode) prefs.keyboard.hwInlinePreedit else prefs.keyboard.inlinePreedit
        val isMultiKey = !isHwMode && (textInputManager.isMultiKeyMode() || textInputManager.hasTwelveKeySession())
        val composingText = when (inlineMode) {
            InlineModeType.INLINE_PREVIEW ->
                if (isMultiKey) {
                    val inp = Rime.RimeGetInput().orEmpty()
                    val preview = com.hazukieq.hkrime.core.multikey.PreeditPresentation.currentPreviewOrNull(inp)
                    if (preview == null) {
                        val fallback = Rime.getComposingText().orEmpty()
                        if (fallback.isEmpty()) return
                        fallback
                    } else {
                        preview
                    }
                } else {
                    Rime.getComposingText()
                }
            InlineModeType.INLINE_COMPOSITION, InlineModeType.INLINE_INPUT ->
                com.hazukieq.hkrime.core.panel.TableDisplayXlit.apply(
                    Rime.getSchemaId(),
                    Rime.getCompositionText().orEmpty(),
                )
            else -> ""
        }.orEmpty()
        // 快速路徑：INLINE_NONE 或空串且上次已清空，跳過昂貴的同步 Binder IPC（getSelectedText）
        if (composingText.isEmpty() && lastInlineComposingText.isEmpty()) return
        if (composingText == lastInlineComposingText) return
        // 短路求值：composingText 非空時絕不呼叫阻塞式 ic.getSelectedText(0)
        if (composingText.isNotEmpty() || ic.getSelectedText(0).isNullOrEmpty()) {
            ic.setComposingText(composingText, 1)
            lastInlineComposingText = composingText
        }
    }

    /**
     * Gets [n] characters after the cursor's current position. The resulting string may be any
     * length ranging from 0 to n.
     *
     * @param n The number of characters to get after the cursor. Must be greater than 0 or this
     *  method will fail.
     * @return [n] or less characters after the cursor.
     */
    fun getTextAfterCursor(n: Int): String {
        val ic = inputConnection
        if (ic == null || n < 1) {
            return ""
        }
        return ic.getTextAfterCursor(n, 0)?.toString() ?: ""
    }

    /**
     * Gets [n] characters before the cursor's current position. The resulting string may be any
     * length ranging from 0 to n.
     *
     * @param n The number of characters to get before the cursor. Must be greater than 0 or this
     *  method will fail.
     * @return [n] or less characters before the cursor.
     */
    fun getTextBeforeCursor(n: Int): String {
        val ic = inputConnection
        if (ic == null || n < 1) {
            return ""
        }
        return ic.getTextBeforeCursor(n.coerceAtMost(1024), 0)?.toString() ?: ""
    }

    /**
     * Constructs a meta state integer flag which can be used for setting the `metaState` field when sending a KeyEvent
     * to the input connection. If this method is called without a meta modifier set to true, the default value `0` is
     * returned.
     *
     * @param ctrl Set to true to enable the CTRL meta modifier. Defaults to false.
     * @param alt Set to true to enable the ALT meta modifier. Defaults to false.
     * @param shift Set to true to enable the SHIFT meta modifier. Defaults to false.
     *
     * @return An integer containing all meta flags passed and formatted for use in a [KeyEvent].
     */
    fun meta(
        ctrl: Boolean = false,
        alt: Boolean = false,
        shift: Boolean = false,
        meta: Boolean = false,
        sym: Boolean = false,
    ): Int {
        var metaState = 0
        if (ctrl) {
            metaState = metaState or KeyEvent.META_CTRL_ON or KeyEvent.META_CTRL_LEFT_ON
        }
        if (alt) {
            metaState = metaState or KeyEvent.META_ALT_ON or KeyEvent.META_ALT_LEFT_ON
        }
        if (shift) {
            metaState = metaState or KeyEvent.META_SHIFT_ON or KeyEvent.META_SHIFT_LEFT_ON
        }
        if (meta) {
            metaState = metaState or KeyEvent.META_META_ON or KeyEvent.META_META_LEFT_ON
        }
        if (sym) {
            metaState = metaState or KeyEvent.META_SYM_ON
        }

        return metaState
    }

    private fun sendDownKeyEvent(eventTime: Long, keyEventCode: Int, metaState: Int): Boolean {
        val ic = inputConnection ?: return false
        return ic.sendKeyEvent(
            KeyEvent(
                eventTime,
                eventTime,
                KeyEvent.ACTION_DOWN,
                keyEventCode,
                0,
                metaState,
                KeyCharacterMap.VIRTUAL_KEYBOARD,
                0,
                KeyEvent.FLAG_SOFT_KEYBOARD or KeyEvent.FLAG_KEEP_TOUCH_MODE,
                InputDevice.SOURCE_KEYBOARD
            )
        )
    }

    private fun sendUpKeyEvent(eventTime: Long, keyEventCode: Int, metaState: Int): Boolean {
        val ic = inputConnection ?: return false
        return ic.sendKeyEvent(
            KeyEvent(
                eventTime,
                SystemClock.uptimeMillis(),
                KeyEvent.ACTION_UP,
                keyEventCode,
                0,
                metaState,
                KeyCharacterMap.VIRTUAL_KEYBOARD,
                0,
                KeyEvent.FLAG_SOFT_KEYBOARD or KeyEvent.FLAG_KEEP_TOUCH_MODE,
                InputDevice.SOURCE_KEYBOARD
            )
        )
    }

    /**
     * Same as [InputMethodService.sendDownUpKeyEvents] but also allows to set meta state.
     *
     * @param keyEventCode The key code to send, use a key code defined in Android's [KeyEvent].
     * @param metaState Flags indicating which meta keys are currently pressed.
     * @param count How often the key is pressed while the meta keys passed are down. Must be greater than or equal to
     *  `1`, else this method will immediately return false.
     *
     * @return True on success, false if an error occurred or the input connection is invalid.
     */
    fun sendDownUpKeyEvent(keyEventCode: Int, metaState: Int = meta(), count: Int = 1): Boolean {
        if (count < 1) return false
        val ic = inputConnection ?: return false
        ic.clearMetaKeyStates(
            KeyEvent.META_FUNCTION_ON
                or KeyEvent.META_SHIFT_MASK
                or KeyEvent.META_ALT_MASK
                or KeyEvent.META_CTRL_MASK
                or KeyEvent.META_META_MASK
                or KeyEvent.META_SYM_ON
        )
        ic.beginBatchEdit()
        val eventTime = SystemClock.uptimeMillis()
        if (metaState and KeyEvent.META_CTRL_ON != 0) {
            sendDownKeyEvent(eventTime, KeyEvent.KEYCODE_CTRL_LEFT, 0)
        }
        if (metaState and KeyEvent.META_ALT_ON != 0) {
            sendDownKeyEvent(eventTime, KeyEvent.KEYCODE_ALT_LEFT, 0)
        }
        if (metaState and KeyEvent.META_SHIFT_ON != 0) {
            sendDownKeyEvent(eventTime, KeyEvent.KEYCODE_SHIFT_LEFT, 0)
        }
        if (metaState and KeyEvent.META_META_ON != 0) {
            sendDownKeyEvent(eventTime, KeyEvent.KEYCODE_META_LEFT, 0)
        }

        if (metaState and KeyEvent.META_SYM_ON != 0) {
            sendDownKeyEvent(eventTime, KeyEvent.KEYCODE_SYM, 0)
        }

        for (n in 0 until count) {
            sendDownKeyEvent(eventTime, keyEventCode, metaState)
            sendUpKeyEvent(eventTime, keyEventCode, metaState)
        }
        if (metaState and KeyEvent.META_SHIFT_ON != 0) {
            sendUpKeyEvent(eventTime, KeyEvent.KEYCODE_SHIFT_LEFT, 0)
        }
        if (metaState and KeyEvent.META_ALT_ON != 0) {
            sendUpKeyEvent(eventTime, KeyEvent.KEYCODE_ALT_LEFT, 0)
        }
        if (metaState and KeyEvent.META_CTRL_ON != 0) {
            sendUpKeyEvent(eventTime, KeyEvent.KEYCODE_CTRL_LEFT, 0)
        }

        if (metaState and KeyEvent.META_META_ON != 0) {
            sendUpKeyEvent(eventTime, KeyEvent.KEYCODE_META_LEFT, 0)
        }

        if (metaState and KeyEvent.META_SYM_ON != 0) {
            sendUpKeyEvent(eventTime, KeyEvent.KEYCODE_SYM, 0)
        }

        ic.endBatchEdit()
        if (metaState == 0) {
            if (keyEventCode == KeyEvent.KEYCODE_DEL) {
                repeat(count) {
                    com.hazukieq.hkrime.util.SentenceCorpusRecorder.onBackspace()
                    com.hazukieq.hkrime.core.panel.NeuralLmReranker.onBackspace()
                }
            } else if (keyEventCode == KeyEvent.KEYCODE_ENTER) {
                com.hazukieq.hkrime.util.SentenceCorpusRecorder.onEditorBoundary()
                com.hazukieq.hkrime.core.panel.NeuralLmReranker.onEditorBoundary()
            }
        }
        return true
    }
}
