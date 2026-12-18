/*
 * Copyright (C) 2015-present, osfans
 * waxaca@163.com https://github.com/osfans
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program.  If not, see <http://www.gnu.org/licenses/>.
 */

package com.hazukieq.hkrime.core

import android.content.Context
import android.os.Looper
import com.hazukieq.hkrime.core.multikey.PreeditPresentation
import com.hazukieq.hkrime.core.nativeengine.HkCoreEngineAdapter
import com.hazukieq.hkrime.core.twelvekey.TwelveKeyPreedit
import com.hazukieq.hkrime.data.AppPrefs
import com.hazukieq.hkrime.data.opencc.OpenccModule
import com.hazukieq.hkrime.ime.hardware.HardwareKeyboardController
import com.hazukieq.hkrime.util.DiagLog
import com.hazukieq.hkrime.util.SchemaSpecValidator
import java.nio.charset.StandardCharsets
import timber.log.Timber

/**
 * librime JNI 門面與線程安全會話 API。
 *
 * 配置緩存/布局解析見 [HkrimeSchemaMeta]；啟動維護/事件路由見 [HkrimeLifecycle]。
 * 注意：6 個嵌套 JNI 結構體與 60 個 `@JvmStatic external fun` 及 `handleNotification`
 * 的類名、字段名、簽名均與 `rime-jni/glue/jni-utils.h` 嚴格綁定，修改須同步 C++。
 */
object Hkrime {

    /** Hkrime 編碼區（C++ JNI 反射目標：`Hkrime$HkrimeComposition`） */
    class HkrimeComposition {
        @JvmField var length: Int = 0
        @JvmField var cursor_pos: Int = 0
        @JvmField var sel_start: Int = 0
        @JvmField var sel_end: Int = 0
        @JvmField var preedit: String? = null
        internal var bytes: ByteArray? = null

        val text: String
            get() {
                val p = preedit
                if (length == 0 || p == null) return ""
                bytes = p.toByteArray(StandardCharsets.UTF_8)
                return p
            }

        val cursorPos: Int get() = cursor_pos
        val selStart: Int get() = sel_start
        val selEnd: Int get() = sel_end

        val start: Int
            get() {
                if (length == 0) return 0
                val b = preedit?.toByteArray(StandardCharsets.UTF_8) ?: bytes ?: return 0
                return String(b, 0, safeUtf8Length(b, sel_start), StandardCharsets.UTF_8).length
            }

        val end: Int
            get() {
                if (length == 0) return 0
                val b = preedit?.toByteArray(StandardCharsets.UTF_8) ?: bytes ?: return 0
                return String(b, 0, safeUtf8Length(b, sel_end), StandardCharsets.UTF_8).length
            }

        internal fun copy(): HkrimeComposition = HkrimeComposition().also { c ->
            c.length = length
            c.cursor_pos = cursor_pos
            c.sel_start = sel_start
            c.sel_end = sel_end
            c.preedit = preedit
            c.bytes = bytes
        }

        internal fun normalizeAfterRewrite() {
            val p = preedit ?: return
            val b = p.toByteArray()
            bytes = b
            length = b.size
            cursor_pos = cursor_pos.coerceIn(0, b.size)
            sel_start = sel_start.coerceIn(0, b.size)
            sel_end = sel_end.coerceIn(sel_start, b.size)
        }

        companion object {
            /** 把字節偏移夾到 [0, len] 且不回退到 UTF-8 多字節字符中間。 */
            private fun safeUtf8Length(b: ByteArray, offset: Int): Int {
                var n = offset.coerceIn(0, b.size)
                while (n > 0 && n < b.size && (b[n].toInt() and 0xC0) == 0x80) n--
                return n
            }
        }
    }

    /** Hkrime 候選項（C++ JNI 反射目標：`Hkrime$HkrimeCandidate`） */
    class HkrimeCandidate {
        @JvmField var text: String? = null
        @JvmField var comment: String? = null
        @JvmField var opencc_modified: Boolean = false
    }

    /** Hkrime 候選區（C++ JNI 反射目標：`Hkrime$HkrimeMenu`） */
    class HkrimeMenu {
        @JvmField var page_size: Int = 0
        @JvmField var page_no: Int = 0
        @JvmField var is_last_page: Boolean = false
        @JvmField var highlighted_candidate_index: Int = 0
        @JvmField var num_candidates: Int = 0
        @JvmField var candidates: Array<HkrimeCandidate>? = null
        @JvmField var select_keys: String? = null
    }

    /** Hkrime 上屏字符串（C++ JNI 反射目標：`Hkrime$HkrimeCommit`） */
    class HkrimeCommit {
        @JvmField var data_size: Int = 0
        @JvmField var text: String? = null
    }

    /** Hkrime 環境（C++ JNI 反射目標：`Hkrime$HkrimeContext`） */
    class HkrimeContext {
        @JvmField var data_size: Int = 0
        @JvmField var composition: HkrimeComposition? = null
        @JvmField var menu: HkrimeMenu? = null
        @JvmField var commit_text_preview: String? = null
        @JvmField var select_labels: Array<String>? = null

        fun size(): Int = menu?.num_candidates ?: 0

        fun getCandidates(): Array<HkrimeCandidate>? = if (size() == 0) null else menu?.candidates
    }

    /** Hkrime 狀態（C++ JNI 反射目標：`Hkrime$HkrimeStatus`） */
    class HkrimeStatus {
        @JvmField var data_size: Int = 0
        @JvmField var schema_id: String? = null
        @JvmField var schema_name: String? = null
        @JvmField var is_disabled: Boolean = false
        @JvmField var is_composing: Boolean = false
        @JvmField var is_ascii_mode: Boolean = false
        @JvmField var is_full_shape: Boolean = false
        @JvmField var is_simplified: Boolean = false
        @JvmField var is_traditional: Boolean = false
        @JvmField var is_ascii_punct: Boolean = false
    }

    /** Hkrime 方案開關表 */
    class HkrimeSchema(schemaId: String) {
        var schema: MutableMap<String, Any?> = HashMap()
        var switches: MutableList<MutableMap<String, Any?>> = ArrayList()

        init {
            Timber.d("HkrimeSchema() start")
            val schemaObj = getSchemaValueCached(schemaId, "schema")
            @Suppress("UNCHECKED_CAST")
            if (schemaObj is MutableMap<*, *>) {
                Timber.d("HkrimeSchema() switch")
                schema = schemaObj as MutableMap<String, Any?>
                val swObj = getSchemaValueCached(schemaId, "switches")
                if (swObj is List<*>) {
                    switches = ArrayList(swObj as List<MutableMap<String, Any?>>)
                    check()
                    Timber.d("HkrimeSchema() menu")
                    val menuObj = getSchemaValueCached(schemaId, "menu")
                    if (menuObj is Map<*, *>) {
                        Timber.d("HkrimeSchema() menu.page_size=%s", menuObj["page_size"])
                    }
                }
            }
        }

        fun check() {
            if (switches.isEmpty()) return
            switches.removeAll { !it.containsKey("states") }
        }

        fun getCandidates(): Array<HkrimeCandidate>? {
            if (switches.isEmpty()) return null
            return Array(switches.size) { i ->
                val o = switches[i]
                val states = o["states"] as? List<*>
                val value = (o["value"] as? Int) ?: 0
                HkrimeCandidate().apply {
                    text = states?.getOrNull(value)?.toString().orEmpty()
                    comment = if (o.containsKey("options")) {
                        ""
                    } else {
                        "→ ${states?.getOrNull(1 - value)?.toString().orEmpty()}"
                    }
                }
            }
        }

        fun getValue() {
            if (switches.isEmpty()) return
            for (j in switches.indices) {
                val o = switches[j]
                if (o.containsKey("options")) {
                    val options = o["options"] as? List<*> ?: continue
                    for (i in options.indices) {
                        val s = options[i] as? String ?: continue
                        if (get_option(s)) {
                            o["value"] = i
                            break
                        }
                    }
                } else {
                    val name = o["name"]?.toString() ?: continue
                    o["value"] = if (get_option(name)) 1 else 0
                }
                switches[j] = o
            }
        }

        fun toggleOption(i: Int) {
            if (i !in switches.indices) return
            val o = switches[i]
            var value = (o["value"] as? Int) ?: 0
            if (o.containsKey("options")) {
                @Suppress("UNCHECKED_CAST")
                val options = o["options"] as? List<String> ?: return
                if (options.isEmpty()) return
                setOption(options[value], false)
                value = (value + 1) % options.size
                setOption(options[value], true)
            } else {
                value = 1 - value
                setOption(o["name"]?.toString(), value == 1)
            }
            o["value"] = value
            switches[i] = o
        }
    }

    @JvmField val ENGINE_LOCK: Any = Any()

    @JvmField val META_SHIFT_ON: Int = HkCoreEngineAdapter.MOD_SHIFT
    @JvmField val META_CTRL_ON: Int = HkCoreEngineAdapter.MOD_CTRL
    @JvmField val META_ALT_ON: Int = HkCoreEngineAdapter.MOD_ALT
    @JvmField val META_SYM_ON: Int = HkCoreEngineAdapter.MOD_SUPER
    @JvmField val META_META_ON: Int = HkCoreEngineAdapter.MOD_ALT
    @JvmField val META_RELEASE_ON: Int = HkCoreEngineAdapter.MOD_RELEASE

    @Volatile private var sActive: Boolean = false
    @Volatile private var sInitialized: Boolean = false
    @Volatile private var maintenancePending: Boolean = false
    @Volatile internal var isDeploying: Boolean = false
    @Volatile private var keyboardRebindPending: Boolean = false

    @Volatile private var mCommit: HkrimeCommit = HkrimeCommit()
    @Volatile private var mContext: HkrimeContext = HkrimeContext()
    @Volatile private var mStatus: HkrimeStatus = HkrimeStatus()
    @Volatile private var mSchema: HkrimeSchema? = null
    @Volatile private var mSchemaList: List<*>? = null

    private val mOnMessage: ThreadLocal<Boolean> = object : ThreadLocal<Boolean>() {
        override fun initialValue(): Boolean = false
    }

    internal fun isOnMessage(): Boolean = mOnMessage.get() == true
    internal fun isSelfActive(): Boolean = sActive
    internal fun setMaintenancePending(value: Boolean) { maintenancePending = value }
    internal fun setKeyboardRebindPending(value: Boolean) { keyboardRebindPending = value }
    internal fun setSchemaList(list: List<*>?) { mSchemaList = list }
    internal fun setActiveSchema(schema: HkrimeSchema?) { mSchema = schema }

    internal fun isEngineReady(): Boolean =
        !isDeploying && !maintenancePending && mSchema != null && mSchemaList != null

    @JvmStatic fun isMaintenancePending(): Boolean = maintenancePending

    @JvmStatic
    fun setDeploying(value: Boolean) {
        isDeploying = value
        // Schema metadata is unavailable during a synchronous deploy.
        if (!value && isEngineReady()) syncGlobalSwitches()
    }

    @JvmStatic fun isInitialized(): Boolean = sInitialized && sActive

    @JvmStatic
    @JvmOverloads
    fun get(context: Context?, full_check: Boolean = false): Hkrime {
        if (sInitialized && sActive) return this
        synchronized(ENGINE_LOCK) {
            if (!sActive) {
                sActive = true
                initEngine(full_check)
            }
            sInitialized = true
            return this
        }
    }

    private fun initEngine(fullCheck: Boolean) {
        HkrimeSchemaMeta.clearCache()
        Timber.d("\t<TrimeInit>\tRime.initEngine\t")
        mOnMessage.set(false)
        val appPrefs = AppPrefs.defaultInstance()
        val sharedDataDir = appPrefs.conf.sharedDataDir
        val userDataDir = appPrefs.conf.userDataDir

        setup(sharedDataDir, userDataDir)
        initialize(sharedDataDir, userDataDir)
        check(fullCheck)
        set_notification_handler()
        if (maintenancePending) {
            mSchemaList = emptyList<Any>()
            Timber.w("Hkrime.init: maintenance pending, deferred session creation")
            return
        }
        if (!find_session() && create_session() == 0) {
            Timber.wtf("Error creating rime session")
            return
        }
        HkrimeLifecycle.initSchema()
        Timber.d("\t<TrimeInit>\tRime.initEngine\tfinish")
    }

    @JvmStatic
    fun check(full_check: Boolean) {
        HkrimeLifecycle.checkMaintenance(full_check)
    }

    @JvmStatic
    fun consumeKeyboardRebindPending(): Boolean {
        if (!keyboardRebindPending) return false
        keyboardRebindPending = false
        return true
    }

    @JvmStatic
    fun destroy() {
        HkrimeLifecycle.clearMainCallbacks()
        if (Looper.myLooper() == Looper.getMainLooper() && maintenancePending) {
            Timber.w("Hkrime.destroy: maintenance still running, deferring destroy to HkrimeEngineExecutor")
            HkrimeEngineExecutor.post { destroy() }
            return
        }
        if (Looper.myLooper() != Looper.getMainLooper()) {
            join_maintenance_thread()
        }
        synchronized(ENGINE_LOCK) {
            sInitialized = false
            sActive = false
            maintenancePending = false
            destroy_session()
            finalize1()
            com.hazukieq.hkrime.core.panel.NeuralLmReranker.activateSchema(null, false)
            mSchema = null
            mSchemaList = null
            mContext = HkrimeContext()
            mStatus = HkrimeStatus()
            mCommit = HkrimeCommit()
            HkrimeSchemaMeta.clearCache()
        }
    }

    @JvmStatic
    fun syncGlobalSwitches() {
        synchronized(ENGINE_LOCK) {
            if (!isEngineReady()) return
            HkrimeLifecycle.syncGlobalSwitchesLocked(getSchemaId())
            refreshStatus()
        }
    }

    internal fun refreshStatus(): Boolean {
        synchronized(ENGINE_LOCK) {
            val schema = mSchema
            if (schema == null || mSchemaList == null) return false
            schema.getValue()
            val next = HkrimeStatus()
            val ok = get_status(next)
            if (ok) mStatus = next
            return ok
        }
    }

    // ---- 狀態與編碼區查詢 ----

    @JvmStatic
    fun hasMenu(): Boolean {
        val ctx = mContext
        return isComposing() && ctx.menu != null && ctx.menu!!.num_candidates != 0
    }

    @JvmStatic
    fun getMenuPageNo(): Int {
        val ctx = mContext
        val menu = ctx.menu
        return if (isComposing() && menu != null && menu.num_candidates != 0) menu.page_no else 0
    }

    @JvmStatic
    fun isMenuLastPage(): Boolean {
        val ctx = mContext
        val menu = ctx.menu
        return !isComposing() || menu == null || menu.num_candidates == 0 || menu.is_last_page
    }

    @JvmStatic
    fun hasLeft(): Boolean {
        val ctx = mContext
        val menu = ctx.menu
        return isComposing() && menu != null && menu.num_candidates != 0 && menu.page_no != 0
    }

    @JvmStatic fun isPaging(): Boolean = hasLeft()
    @JvmStatic fun isComposing(): Boolean = mStatus.is_composing
    @JvmStatic fun isAsciiMode(): Boolean = mStatus.is_ascii_mode

    @JvmStatic
    fun getRawPreedit(): String = mContext.composition?.preedit.orEmpty()

    @JvmStatic
    fun getComposition(): HkrimeComposition? {
        val ctx = mContext
        val composition = ctx.composition ?: return null
        val preedit = composition.preedit ?: return composition
        if (isTwelveKeySchema()) {
            val cs = ctx.getCandidates()
            val engineText = cs?.firstOrNull()?.text
            val engineComment = cs?.firstOrNull()?.comment
            val decoded = PreeditPresentation.render(preedit, getInput(), engineText, engineComment)
            if (DiagLog.verbose) {
                DiagLog.d("preedit", "raw=[$preedit] engine=[$engineText/$engineComment] decoded=[$decoded]")
            }
            if (decoded != preedit) {
                return composition.copy().apply {
                    this.preedit = decoded
                    normalizeAfterRewrite()
                }
            }
        } else {
            val rawInput = getInput()
            if (rawInput.indexOf('\'') >= 0) {
                val restored = TwelveKeyPreedit.restoreDelimiters(preedit, rawInput)
                if (restored != preedit) {
                    return composition.copy().apply {
                        this.preedit = restored
                        normalizeAfterRewrite()
                    }
                }
            }
        }
        return composition
    }

    @JvmStatic
    fun getCompositionPrefix(): String {
        val preedit = mContext.composition?.preedit ?: return ""
        return TwelveKeyPreedit.compositionPrefix(preedit)
    }

    @JvmStatic
    fun getCompositionText(): String = getComposition()?.preedit.orEmpty()

    @JvmStatic
    fun getComposingText(): String = mContext.commit_text_preview.orEmpty()

    @JvmStatic
    fun getCommitText(): String = mCommit.text.orEmpty()

    @JvmStatic
    fun recordCommit(rawText: String, reading: String) {
        synchronized(ENGINE_LOCK) {
            if (!isEngineReady() || rawText.isEmpty()) return
            HkCoreEngineAdapter.recordCommit(rawText, reading)
        }
    }

    @JvmStatic
    fun learnPhrase(rawText: String, reading: String) {
        synchronized(ENGINE_LOCK) {
            if (!isEngineReady() || rawText.isEmpty() || reading.isBlank()) return
            HkCoreEngineAdapter.learnPhrase(rawText, reading)
        }
    }

    @JvmStatic
    fun recordCorrection(winnerText: String, loserText: String) {
        synchronized(ENGINE_LOCK) {
            if (!isEngineReady() || winnerText.isEmpty() || loserText.isEmpty() || winnerText == loserText) return
            HkCoreEngineAdapter.recordCorrection(winnerText, loserText)
        }
    }

    @JvmStatic
    fun setFuzzyRules(spec: String) {
        synchronized(ENGINE_LOCK) {
            HkCoreEngineAdapter.setFuzzyRules(spec)
            if (isEngineReady()) getContexts()
        }
    }

    @JvmStatic
    fun setTableOptions(maxLength: Int, autoSelect: Int, completion: Int): Boolean {
        synchronized(ENGINE_LOCK) {
            if (!isEngineReady()) return false
            val ok = HkCoreEngineAdapter.setTableOptions(maxLength, autoSelect, completion)
            if (ok) getContexts()
            return ok
        }
    }

    private val flushLock = Any()
    private val flushScheduler = java.util.concurrent.Executors.newSingleThreadScheduledExecutor { r ->
        Thread(r, "hkrime-flush-timer").apply { isDaemon = true }
    }
    private var pendingFlush: java.util.concurrent.ScheduledFuture<*>? = null

    @JvmStatic
    fun scheduleFlushDebounced(delayMs: Long = 3_000L) {
        synchronized(flushLock) {
            pendingFlush?.cancel(false)
            pendingFlush = flushScheduler.schedule(
                { flushAsync() },
                delayMs,
                java.util.concurrent.TimeUnit.MILLISECONDS,
            )
        }
    }

    @JvmStatic
    fun flushAsync() {
        synchronized(flushLock) {
            pendingFlush?.cancel(false)
            pendingFlush = null
        }
        HkrimeEngineExecutor.post {
            synchronized(ENGINE_LOCK) {
                if (!isEngineReady()) return@post
                HkCoreEngineAdapter.flush()
            }
        }
    }

    @JvmStatic
    fun getCommit(): Boolean {
        synchronized(ENGINE_LOCK) {
            if (!isEngineReady()) return false
            val next = HkrimeCommit()
            val ok = get_commit(next)
            if (ok) mCommit = next
            return ok
        }
    }

    @JvmStatic
    fun getContexts() {
        synchronized(ENGINE_LOCK) {
            val next = HkrimeContext()
            if (get_context(next)) mContext = next
            refreshStatus()
        }
    }

    // ---- 按鍵、輸入與多鍵 TokenSet ----

    @JvmStatic
    fun isVoidKeycode(keycode: Int): Boolean = keycode <= 0 || keycode == 0xffffff

    private fun onKey(keycode: Int, mask: Int): Boolean {
        if (!isEngineReady()) return false
        synchronized(ENGINE_LOCK) {
            if (!isEngineReady() || isVoidKeycode(keycode)) return false
            val consumed = process_key(keycode, mask)
            val isModifierKey = keycode in 0xffe1..0xffee
            if (!consumed && (mask and META_RELEASE_ON) != 0 && !isModifierKey) {
                return false
            }
            getContexts()
            return consumed
        }
    }

    @JvmStatic
    fun onKey(event: IntArray?): Boolean =
        if (event != null && event.size == 2) onKey(event[0], event[1]) else false

    @JvmStatic
    fun isValidText(text: CharSequence?): Boolean {
        if (text.isNullOrEmpty()) return false
        val ch = text.toString().codePointAt(0)
        return ch in 0x20 until 0x80
    }

    @JvmStatic
    fun onText(text: CharSequence?): Boolean {
        if (!isEngineReady() || !isValidText(text)) return false
        synchronized(ENGINE_LOCK) {
            if (!isEngineReady()) return false
            val ok = simulate_key_sequence(text.toString().replace("{}", "{braceleft}{braceright}"))
            Timber.i("simulate key sequence = %s, input = %s", ok, text)
            getContexts()
            return ok
        }
    }

    @JvmStatic
    fun pushTokenKey(tokens: Array<String>): Boolean {
        synchronized(ENGINE_LOCK) {
            if (!isEngineReady() || tokens.isEmpty()) return false
            val ok = push_token_key(tokens)
            getContexts()
            return ok
        }
    }

    @JvmStatic
    fun confirmSpan(token: String, spanLen: Int): Boolean {
        synchronized(ENGINE_LOCK) {
            if (!isEngineReady() || token.isEmpty() || spanLen <= 0) return false
            val ok = HkCoreEngineAdapter.confirmSpan(token, spanLen)
            getContexts()
            return ok
        }
    }

    @JvmStatic
    fun setTokenInput(handles: String): Boolean {
        synchronized(ENGINE_LOCK) {
            if (!isEngineReady()) return false
            val ok = set_token_input(handles)
            getContexts()
            return ok
        }
    }

    @JvmStatic
    fun getPhonologySpecJson(): String {
        synchronized(ENGINE_LOCK) {
            if (!isEngineReady()) return ""
            return get_phonology_spec().orEmpty()
        }
    }

    @JvmStatic
    fun getTokenBindings(): Map<Char, List<String>> {
        synchronized(ENGINE_LOCK) {
            if (!isEngineReady()) return emptyMap()
            val packed = get_token_bindings()
            if (packed.isNullOrEmpty()) return emptyMap()
            val out = LinkedHashMap<Char, List<String>>()
            for (entry in packed.split("\u0002")) {
                if (entry.isEmpty()) continue
                val parts = entry.split("\u0001")
                if (parts.size < 2 || parts[0].isEmpty()) continue
                val handle = parts[0][0]
                val atoms = ArrayList<String>(parts.size - 1)
                for (i in 1 until parts.size) {
                    if (parts[i].isNotEmpty()) atoms.add(parts[i])
                }
                if (atoms.isNotEmpty()) out[handle] = atoms
            }
            return out
        }
    }

    // ---- 候選操作 ----

    @JvmStatic fun getCandidates(): Array<HkrimeCandidate>? = mContext.getCandidates()

    @JvmStatic
    fun getCandidatesWithoutSwitch(): Array<HkrimeCandidate>? =
        if (isComposing()) mContext.getCandidates() else null

    @JvmStatic
    fun getSelectLabels(): Array<String>? {
        val ctx = mContext
        val n = ctx.size()
        if (n <= 0) return null
        ctx.select_labels?.let { return it }
        ctx.menu?.select_keys?.let { return it.split(Regex("\\B")).toTypedArray() }
        return Array(n) { i -> ((i + 1) % 10).toString() }
    }

    @JvmStatic
    fun getCandHighlightIndex(): Int {
        if (!isComposing()) return -1
        return mContext.menu?.highlighted_candidate_index ?: -1
    }

    @JvmStatic
    fun commitComposition(): Boolean {
        if (!isEngineReady()) return false
        synchronized(ENGINE_LOCK) {
            if (!isEngineReady()) return false
            val ok = commit_composition()
            getContexts()
            return ok
        }
    }

    @JvmStatic
    fun clearComposition() {
        if (!isEngineReady()) return
        synchronized(ENGINE_LOCK) {
            if (!isEngineReady()) return
            clear_composition()
            getContexts()
        }
    }

    @JvmStatic
    fun selectCandidate(index: Int): Boolean {
        if (!isEngineReady()) return false
        synchronized(ENGINE_LOCK) {
            if (!isEngineReady()) return false
            val ok = select_candidate_on_current_page(index)
            getContexts()
            return ok
        }
    }

    @JvmStatic
    fun deleteCandidate(index: Int): Boolean {
        if (!isEngineReady()) return false
        synchronized(ENGINE_LOCK) {
            if (!isEngineReady()) return false
            val ok = delete_candidate_on_current_page(index)
            getContexts()
            return ok
        }
    }

    @JvmStatic
    fun candidatesSnapshot(maxCount: Int): List<Array<String>> {
        synchronized(ENGINE_LOCK) {
            if (!isEngineReady()) return emptyList()
            return HkCoreEngineAdapter.enumerateCandidatesRows(maxCount)
        }
    }

    // ---- 選項、屬性與編碼游標 ----

    @JvmStatic
    fun setOption(option: String?, value: Boolean) {
        if (isOnMessage() || option == null) return
        synchronized(ENGINE_LOCK) {
            if (!isEngineReady() || get_option(option) == value) return
            set_option(option, value)
        }
    }

    @JvmStatic
    fun getOption(option: String?): Boolean {
        if (option == null) return false
        synchronized(ENGINE_LOCK) {
            if (!isEngineReady()) return false
            return get_option(option)
        }
    }

    @JvmStatic
    fun toggleOption(option: String?) {
        synchronized(ENGINE_LOCK) {
            setOption(option, !getOption(option))
        }
    }

    @JvmStatic
    fun toggleOption(i: Int) {
        synchronized(ENGINE_LOCK) {
            mSchema?.toggleOption(i)
        }
    }

    @JvmStatic
    fun setProperty(prop: String?, value: String?) {
        if (isOnMessage() || prop == null) return
        synchronized(ENGINE_LOCK) {
            if (!isEngineReady()) return
            val want = value.orEmpty()
            val current = get_property(prop).orEmpty()
            if (want == current) return
            set_property(prop, want)
            if (prop == com.hazukieq.hkrime.core.multikey.InitialDisambiguation.PROPERTY) {
                getContexts()
            }
        }
    }

    @JvmStatic
    fun getProperty(prop: String?): String? {
        if (prop == null) return null
        synchronized(ENGINE_LOCK) {
            if (!isEngineReady()) return null
            return get_property(prop)
        }
    }

    @JvmStatic
    fun getInput(): String {
        synchronized(ENGINE_LOCK) {
            return get_input().orEmpty()
        }
    }

    @JvmStatic
    fun getCompositionSegmentsList(): IntArray {
        synchronized(ENGINE_LOCK) {
            return getCompositionSegments() ?: IntArray(0)
        }
    }

    @JvmStatic
    fun getCaretPos(): Int {
        synchronized(ENGINE_LOCK) {
            if (!isEngineReady()) return 0
            return get_caret_pos()
        }
    }

    @JvmStatic
    fun setCaretPos(caret_pos: Int) {
        synchronized(ENGINE_LOCK) {
            if (!isEngineReady()) return
            set_caret_pos(caret_pos)
            getContexts()
        }
    }

    // ---- 方案與元數據（委託 HkrimeSchemaMeta） ----

    @JvmStatic
    fun getSchemaId(): String {
        if (maintenancePending) return ".default"
        synchronized(ENGINE_LOCK) {
            return get_current_schema() ?: ".default"
        }
    }

    @JvmStatic fun clearSchemaConfigCache() = HkrimeSchemaMeta.clearCache()
    @JvmStatic fun getSchemaValueCached(schemaId: String?, key: String?): Any? =
        HkrimeSchemaMeta.getSchemaValueCached(schemaId, key)
    @JvmStatic fun getSchemaKeyboardType(schemaId: String?): String =
        HkrimeSchemaMeta.getSchemaKeyboardType(schemaId)
    @JvmStatic fun setActiveMultiKeyKeyboard(multiKey: Boolean?) {
        HkrimeSchemaMeta.activeMultiKeyKeyboardOverride = multiKey
    }
    @JvmStatic fun getSchemaCompatibleKeyboardTypes(schemaId: String?): List<String> =
        HkrimeSchemaMeta.getSchemaCompatibleKeyboardTypes(schemaId)
    @JvmStatic fun isHardwareModeActive(): Boolean =
        HardwareKeyboardController.isHardwareModeEnabled()
    @JvmStatic fun isMultiKeySpeller(): Boolean = HkrimeSchemaMeta.isMultiKeySpeller()
    @JvmStatic fun isTwelveKeySchema(): Boolean = HkrimeSchemaMeta.isTwelveKeySchema()
    @JvmStatic fun applyHardwarePageSize(pageSize: Int) =
        HkrimeSchemaMeta.applyHardwarePageSize(pageSize)

    @JvmStatic fun isEmpty(): Boolean = getSchemaId() == ".default"

    @JvmStatic
    fun getSchemaNames(): Array<String> {
        val list = mSchemaList ?: return emptyArray()
        return Array(list.size) { i ->
            val m = list[i] as? Map<*, *>
            m?.get("name")?.toString().orEmpty()
        }
    }

    @JvmStatic
    fun getSchemaIndex(): Int {
        val list = mSchemaList ?: return 0
        val schemaId = getSchemaId()
        for (i in list.indices) {
            val m = list[i] as? Map<*, *>
            val idObj = m?.get("schema_id")
            if (idObj != null && idObj.toString() == schemaId) return i
        }
        return 0
    }

    @JvmStatic fun getSchemaName(): String? = mStatus.schema_name

    @JvmStatic
    fun selectSchema(schema_id: String?): Boolean {
        if (schema_id == null) return false
        Timber.d("selectSchema() schema_id=%s", schema_id)
        val validation = SchemaSpecValidator.logAndCheckLoaded(schema_id)
        if (!validation.valid) {
            HkrimeLifecycle.notifyRejectedSchema(validation.formatMessage())
            return false
        }
        synchronized(ENGINE_LOCK) {
            if (!isEngineReady()) return false
            val ok = select_schema(schema_id)
            getContexts()
            return ok
        }
    }

    @JvmStatic
    fun selectSchema(id: Int): Boolean {
        val list = mSchemaList ?: return false
        if (id !in list.indices) return false
        val currentId = getSchemaId()
        val target = (list[id] as? Map<*, *>)?.get("schema_id")?.toString()
        if (target.isNullOrEmpty() || target == currentId) return false
        return selectSchema(target)
    }

    @JvmStatic
    fun selectSchemas(schemaIds: Array<String>): Boolean {
        synchronized(ENGINE_LOCK) {
            return select_schemas(schemaIds)
        }
    }

    @JvmStatic
    fun openccConvert(line: String?, name: String?): String? = OpenccModule.convert(line, name)

    /** C++ JNI 回調入口（嚴禁改名或改參數簽名）：`(Ljava/lang/String;Ljava/lang/String;)V` */
    @JvmStatic
    fun handleNotification(message_type: String?, message_value: String?) {
        mOnMessage.set(true)
        try {
            HkrimeLifecycle.dispatchNotification(message_type, message_value)
        } finally {
            mOnMessage.set(false)
        }
    }

    // ---- 由 HkCoreEngineAdapter (libhkrime_jni.so) 驅動的底層接口（零 librime 依賴） ----

    // init & lifecycle
    @JvmStatic fun setup(@Suppress("UNUSED_PARAMETER") shared_data_dir: String?, @Suppress("UNUSED_PARAMETER") user_data_dir: String?) {}
    @JvmStatic fun set_notification_handler() {}
    @JvmStatic fun initialize(shared_data_dir: String?, user_data_dir: String?) {
        HkCoreEngineAdapter.initialize(shared_data_dir, user_data_dir)
    }
    @JvmStatic fun finalize1() = HkCoreEngineAdapter.destroy()
    @JvmStatic fun start_maintenance(full_check: Boolean): Boolean = HkCoreEngineAdapter.deploy(full_check)
    @JvmStatic fun is_maintenance_mode(): Boolean = false
    @JvmStatic fun join_maintenance_thread() {}
    @JvmStatic fun sync_user_data(): Boolean = HkCoreEngineAdapter.flush()

    // session management
    @JvmStatic fun create_session(): Int = if (HkCoreEngineAdapter.createSession()) 1 else 0
    @JvmStatic fun find_session(): Boolean = HkCoreEngineAdapter.hasSession()
    @JvmStatic fun destroy_session(): Boolean = HkCoreEngineAdapter.destroySession()

    // input & output
    @JvmStatic fun process_key(keycode: Int, mask: Int): Boolean = HkCoreEngineAdapter.processKey(keycode, mask)
    @JvmStatic fun commit_composition(): Boolean = HkCoreEngineAdapter.commitComposition()
    @JvmStatic fun clear_composition() = HkCoreEngineAdapter.clearComposition()
    @JvmStatic fun get_commit(commit: HkrimeCommit?): Boolean = HkCoreEngineAdapter.consumeCommit(commit)
    @JvmStatic fun get_context(context: HkrimeContext?): Boolean = HkCoreEngineAdapter.fillContext(context)
    @JvmStatic fun get_status(status: HkrimeStatus?): Boolean = HkCoreEngineAdapter.fillStatus(status)

    // runtime options & schemas
    @JvmStatic fun set_option(option: String?, value: Boolean) = HkCoreEngineAdapter.setOption(option, value)
    @JvmStatic fun get_option(option: String?): Boolean = HkCoreEngineAdapter.getOption(option)
    @JvmStatic fun set_property(prop: String?, value: String?) = HkCoreEngineAdapter.setProperty(prop, value)
    @JvmStatic fun get_property(prop: String?): String? = HkCoreEngineAdapter.getProperty(prop)
    @JvmStatic fun get_schema_list(): List<*>? = HkCoreEngineAdapter.selectedSchemas()
    @JvmStatic fun get_current_schema(): String? = HkCoreEngineAdapter.currentSchema()
    @JvmStatic fun select_schema(schema_id: String?): Boolean = HkCoreEngineAdapter.selectSchema(schema_id)
    @JvmStatic fun schema_get_value(name: String?, key: String?): Any? = HkCoreEngineAdapter.schemaGetValue(name, key)

    // input inspection & multikey primitives
    @JvmStatic fun simulate_key_sequence(key_sequence: String?): Boolean = HkCoreEngineAdapter.simulateKeySequence(key_sequence)
    @JvmStatic fun get_input(): String? = HkCoreEngineAdapter.rawInput()
    @JvmStatic fun get_caret_pos(): Int = HkCoreEngineAdapter.caretPos()
    @JvmStatic fun set_caret_pos(@Suppress("UNUSED_PARAMETER") caret_pos: Int) {}
    @JvmStatic fun getCompositionSegments(): IntArray? = IntArray(0)
    @JvmStatic fun query_syllable_chars(syllable: String?, limit: Int): Array<String>? = HkCoreEngineAdapter.querySyllableChars(syllable, limit)
    @JvmStatic fun push_token_key(tokens: Array<String>?): Boolean = HkCoreEngineAdapter.pushTokenKey(tokens)
    @JvmStatic fun set_token_input(handles: String?): Boolean = HkCoreEngineAdapter.setTokenInput(handles)
    @JvmStatic fun get_token_bindings(): String? = HkCoreEngineAdapter.tokenBindingsPacked()
    @JvmStatic fun get_phonology_spec(): String? = HkCoreEngineAdapter.phonologySpecJson()

    // candidate selection
    @JvmStatic fun select_candidate(index: Int): Boolean = HkCoreEngineAdapter.selectCandidate(index)
    @JvmStatic fun select_candidate_on_current_page(index: Int): Boolean = HkCoreEngineAdapter.selectCandidateOnCurrentPage(index)
    @JvmStatic fun delete_candidate_on_current_page(@Suppress("UNUSED_PARAMETER") index: Int): Boolean = false
    @JvmStatic fun get_librime_version(): String = "hkrime-core 2.0"

    // module dirs & key_table
    @JvmStatic fun get_shared_data_dir(): String? = HkCoreEngineAdapter.sharedDataDir()
    @JvmStatic fun get_user_data_dir(): String? = HkCoreEngineAdapter.userDataDir()
    @JvmStatic fun get_sync_dir(): String? = HkCoreEngineAdapter.syncDir()
    @JvmStatic fun debug_enumerate_info(): String? = "hkrime-core"
    @JvmStatic fun get_modifier_by_name(name: String?): Int = HkCoreEngineAdapter.modifierByName(name)
    @JvmStatic fun get_keycode_by_name(name: String?): Int = HkCoreEngineAdapter.keycodeByName(name)

    // schema selection
    @JvmStatic fun get_available_schema_list(): List<Map<String?, String?>> = HkCoreEngineAdapter.listSchemas()
    @JvmStatic fun get_selected_schema_list(): List<Map<String?, String?>> = HkCoreEngineAdapter.selectedSchemas()
    @JvmStatic fun select_schemas(schema_id_list: Array<String>?): Boolean = HkCoreEngineAdapter.setSelectedSchemas(schema_id_list)
}
