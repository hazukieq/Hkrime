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
 * 配置緩存/布局解析見 [RimeSchemaMeta]；啟動維護/事件路由見 [RimeLifecycle]。
 * 注意：6 個嵌套 JNI 結構體與 60 個 `@JvmStatic external fun` 及 `handleRimeNotification`
 * 的類名、字段名、簽名均與 `rime-jni/glue/jni-utils.h` 嚴格綁定，修改須同步 C++。
 */
object Rime {

    /** Rime 編碼區（C++ JNI 反射目標：`Rime$RimeComposition`） */
    class RimeComposition {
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

        internal fun copy(): RimeComposition = RimeComposition().also { c ->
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

    /** Rime 候選項（C++ JNI 反射目標：`Rime$RimeCandidate`） */
    class RimeCandidate {
        @JvmField var text: String? = null
        @JvmField var comment: String? = null
        @JvmField var opencc_modified: Boolean = false
    }

    /** Rime 候選區（C++ JNI 反射目標：`Rime$RimeMenu`） */
    class RimeMenu {
        @JvmField var page_size: Int = 0
        @JvmField var page_no: Int = 0
        @JvmField var is_last_page: Boolean = false
        @JvmField var highlighted_candidate_index: Int = 0
        @JvmField var num_candidates: Int = 0
        @JvmField var candidates: Array<RimeCandidate>? = null
        @JvmField var select_keys: String? = null
    }

    /** Rime 上屏字符串（C++ JNI 反射目標：`Rime$RimeCommit`） */
    class RimeCommit {
        @JvmField var data_size: Int = 0
        @JvmField var text: String? = null
    }

    /** Rime 環境（C++ JNI 反射目標：`Rime$RimeContext`） */
    class RimeContext {
        @JvmField var data_size: Int = 0
        @JvmField var composition: RimeComposition? = null
        @JvmField var menu: RimeMenu? = null
        @JvmField var commit_text_preview: String? = null
        @JvmField var select_labels: Array<String>? = null

        fun size(): Int = menu?.num_candidates ?: 0

        fun getCandidates(): Array<RimeCandidate>? = if (size() == 0) null else menu?.candidates
    }

    /** Rime 狀態（C++ JNI 反射目標：`Rime$RimeStatus`） */
    class RimeStatus {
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

    /** Rime 方案開關表 */
    class RimeSchema(schemaId: String) {
        var schema: MutableMap<String, Any?> = HashMap()
        var switches: MutableList<MutableMap<String, Any?>> = ArrayList()

        init {
            Timber.d("RimeSchema() start")
            val schemaObj = getSchemaValueCached(schemaId, "schema")
            @Suppress("UNCHECKED_CAST")
            if (schemaObj is MutableMap<*, *>) {
                Timber.d("RimeSchema() switch")
                schema = schemaObj as MutableMap<String, Any?>
                val swObj = getSchemaValueCached(schemaId, "switches")
                if (swObj is List<*>) {
                    switches = ArrayList(swObj as List<MutableMap<String, Any?>>)
                    check()
                    Timber.d("RimeSchema() menu")
                    val menuObj = getSchemaValueCached(schemaId, "menu")
                    if (menuObj is Map<*, *>) {
                        Timber.d("RimeSchema() menu.page_size=%s", menuObj["page_size"])
                    }
                }
            }
        }

        fun check() {
            if (switches.isEmpty()) return
            switches.removeAll { !it.containsKey("states") }
        }

        fun getCandidates(): Array<RimeCandidate>? {
            if (switches.isEmpty()) return null
            return Array(switches.size) { i ->
                val o = switches[i]
                val states = o["states"] as? List<*>
                val value = (o["value"] as? Int) ?: 0
                RimeCandidate().apply {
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

    // 必須在任何 native 靜態欄位（如 META_SHIFT_ON）初始化之前載入動態庫。
    init {
        System.loadLibrary("rime_jni")
    }

    @JvmField val ENGINE_LOCK: Any = Any()

    @JvmField val META_SHIFT_ON: Int = get_modifier_by_name("Shift")
    @JvmField val META_CTRL_ON: Int = get_modifier_by_name("Control")
    @JvmField val META_ALT_ON: Int = get_modifier_by_name("Alt")
    @JvmField val META_SYM_ON: Int = get_modifier_by_name("Super")
    @JvmField val META_META_ON: Int = get_modifier_by_name("Meta")
    @JvmField val META_RELEASE_ON: Int = get_modifier_by_name("Release")

    @Volatile private var sActive: Boolean = false
    @Volatile private var sInitialized: Boolean = false
    @Volatile private var maintenancePending: Boolean = false
    @Volatile internal var isDeploying: Boolean = false
    @Volatile private var keyboardRebindPending: Boolean = false

    @Volatile private var mCommit: RimeCommit = RimeCommit()
    @Volatile private var mContext: RimeContext = RimeContext()
    @Volatile private var mStatus: RimeStatus = RimeStatus()
    @Volatile private var mSchema: RimeSchema? = null
    @Volatile private var mSchemaList: List<*>? = null

    private val mOnMessage: ThreadLocal<Boolean> = object : ThreadLocal<Boolean>() {
        override fun initialValue(): Boolean = false
    }

    internal fun isOnMessage(): Boolean = mOnMessage.get() == true
    internal fun isSelfActive(): Boolean = sActive
    internal fun setMaintenancePending(value: Boolean) { maintenancePending = value }
    internal fun setKeyboardRebindPending(value: Boolean) { keyboardRebindPending = value }
    internal fun setSchemaList(list: List<*>?) { mSchemaList = list }
    internal fun setActiveSchema(schema: RimeSchema?) { mSchema = schema }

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
    fun get(context: Context?, full_check: Boolean = false): Rime {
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
        RimeSchemaMeta.clearCache()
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
            Timber.w("Rime.init: maintenance pending, deferred session creation")
            return
        }
        if (!find_session() && create_session() == 0) {
            Timber.wtf("Error creating rime session")
            return
        }
        RimeLifecycle.initSchema()
        Timber.d("\t<TrimeInit>\tRime.initEngine\tfinish")
    }

    @JvmStatic
    fun check(full_check: Boolean) {
        RimeLifecycle.checkMaintenance(full_check)
    }

    @JvmStatic
    fun consumeKeyboardRebindPending(): Boolean {
        if (!keyboardRebindPending) return false
        keyboardRebindPending = false
        return true
    }

    @JvmStatic
    fun destroy() {
        RimeLifecycle.clearMainCallbacks()
        if (Looper.myLooper() == Looper.getMainLooper() && maintenancePending) {
            Timber.w("Rime.destroy: maintenance still running, deferring destroy to RimeEngineExecutor")
            RimeEngineExecutor.post { destroy() }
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
            mContext = RimeContext()
            mStatus = RimeStatus()
            mCommit = RimeCommit()
            RimeSchemaMeta.clearCache()
        }
    }

    @JvmStatic
    fun syncGlobalSwitches() {
        synchronized(ENGINE_LOCK) {
            if (!isEngineReady()) return
            RimeLifecycle.syncGlobalSwitchesLocked(getSchemaId())
            refreshStatus()
        }
    }

    internal fun refreshStatus(): Boolean {
        synchronized(ENGINE_LOCK) {
            val schema = mSchema
            if (schema == null || mSchemaList == null) return false
            schema.getValue()
            val next = RimeStatus()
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
    fun getComposition(): RimeComposition? {
        val ctx = mContext
        val composition = ctx.composition ?: return null
        val preedit = composition.preedit ?: return composition
        if (isTwelveKeySchema()) {
            val cs = ctx.getCandidates()
            val engineText = cs?.firstOrNull()?.text
            val engineComment = cs?.firstOrNull()?.comment
            val decoded = PreeditPresentation.render(preedit, RimeGetInput(), engineText, engineComment)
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
            val rawInput = RimeGetInput()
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

    @JvmStatic fun getCommitText(): String = mCommit.text.orEmpty()

    @JvmStatic
    fun getCommit(): Boolean {
        synchronized(ENGINE_LOCK) {
            if (!isEngineReady()) return false
            val next = RimeCommit()
            val ok = get_commit(next)
            if (ok) mCommit = next
            return ok
        }
    }

    @JvmStatic
    fun getContexts() {
        synchronized(ENGINE_LOCK) {
            val next = RimeContext()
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

    @JvmStatic fun getCandidates(): Array<RimeCandidate>? = mContext.getCandidates()

    @JvmStatic
    fun getCandidatesWithoutSwitch(): Array<RimeCandidate>? =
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
        val packed = synchronized(ENGINE_LOCK) {
            if (!isEngineReady()) return emptyList()
            enumerate_candidates_packed(maxCount)
        }
        return PackedCandidates.parse(packed)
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
    fun RimeGetInput(): String {
        synchronized(ENGINE_LOCK) {
            return get_input().orEmpty()
        }
    }

    @JvmStatic
    fun getRimeCompositionSegments(): IntArray {
        synchronized(ENGINE_LOCK) {
            return getCompositionSegments() ?: IntArray(0)
        }
    }

    @JvmStatic
    fun RimeGetCaretPos(): Int {
        synchronized(ENGINE_LOCK) {
            if (!isEngineReady()) return 0
            return get_caret_pos()
        }
    }

    @JvmStatic
    fun RimeSetCaretPos(caret_pos: Int) {
        synchronized(ENGINE_LOCK) {
            if (!isEngineReady()) return
            set_caret_pos(caret_pos)
            getContexts()
        }
    }

    // ---- 方案與元數據（委託 RimeSchemaMeta） ----

    @JvmStatic
    fun getSchemaId(): String {
        if (maintenancePending) return ".default"
        synchronized(ENGINE_LOCK) {
            return get_current_schema() ?: ".default"
        }
    }

    @JvmStatic fun clearSchemaConfigCache() = RimeSchemaMeta.clearCache()
    @JvmStatic fun getSchemaValueCached(schemaId: String?, key: String?): Any? =
        RimeSchemaMeta.getSchemaValueCached(schemaId, key)
    @JvmStatic fun getSchemaKeyboardType(schemaId: String?): String =
        RimeSchemaMeta.getSchemaKeyboardType(schemaId)
    @JvmStatic fun setActiveMultiKeyKeyboard(multiKey: Boolean?) {
        RimeSchemaMeta.activeMultiKeyKeyboardOverride = multiKey
    }
    @JvmStatic fun getSchemaCompatibleKeyboardTypes(schemaId: String?): List<String> =
        RimeSchemaMeta.getSchemaCompatibleKeyboardTypes(schemaId)
    @JvmStatic fun isHardwareModeActive(): Boolean =
        HardwareKeyboardController.isHardwareModeEnabled()
    @JvmStatic fun isMultiKeySpeller(): Boolean = RimeSchemaMeta.isMultiKeySpeller()
    @JvmStatic fun isTwelveKeySchema(): Boolean = RimeSchemaMeta.isTwelveKeySchema()
    @JvmStatic fun applyHardwarePageSize(pageSize: Int) =
        RimeSchemaMeta.applyHardwarePageSize(pageSize)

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
            RimeLifecycle.notifyRejectedSchema(validation.formatMessage())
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
    fun handleRimeNotification(message_type: String?, message_value: String?) {
        mOnMessage.set(true)
        try {
            RimeLifecycle.dispatchNotification(message_type, message_value)
        } finally {
            mOnMessage.set(false)
        }
    }

    // ---- 60 個 C++ JNI 原生方法聲明（與 librime_jni.so 導出符號嚴格 1:1 對應） ----

    // init
    @JvmStatic external fun setup(shared_data_dir: String?, user_data_dir: String?)
    @JvmStatic external fun set_notification_handler()

    // entry and exit
    @JvmStatic external fun initialize(shared_data_dir: String?, user_data_dir: String?)
    @JvmStatic external fun finalize1()
    @JvmStatic external fun start_maintenance(full_check: Boolean): Boolean
    @JvmStatic external fun is_maintenance_mode(): Boolean
    @JvmStatic external fun join_maintenance_thread()

    // deployment
    @JvmStatic external fun deploy_config_file(file_name: String?, version_key: String?): Boolean
    @JvmStatic external fun sync_user_data(): Boolean

    // session management
    @JvmStatic external fun create_session(): Int
    @JvmStatic external fun find_session(): Boolean
    @JvmStatic external fun destroy_session(): Boolean

    // input
    @JvmStatic external fun process_key(keycode: Int, mask: Int): Boolean
    @JvmStatic external fun commit_composition(): Boolean
    @JvmStatic external fun clear_composition()

    // output
    @JvmStatic external fun get_commit(commit: RimeCommit?): Boolean
    @JvmStatic external fun get_context(context: RimeContext?): Boolean
    @JvmStatic external fun get_status(status: RimeStatus?): Boolean

    // runtime options
    @JvmStatic external fun set_option(option: String?, value: Boolean)
    @JvmStatic external fun get_option(option: String?): Boolean
    @JvmStatic external fun set_property(prop: String?, value: String?)
    @JvmStatic external fun get_property(prop: String?): String?
    @JvmStatic external fun get_schema_list(): List<*>?
    @JvmStatic external fun get_current_schema(): String?
    @JvmStatic external fun select_schema(schema_id: String?): Boolean

    // configuration
    @JvmStatic external fun schema_get_value(name: String?, key: String?): Any?

    // testing & input inspection
    @JvmStatic external fun simulate_key_sequence(key_sequence: String?): Boolean
    @JvmStatic external fun get_input(): String?
    @JvmStatic external fun get_caret_pos(): Int
    @JvmStatic external fun getCompositionSegments(): IntArray?
    @JvmStatic external fun enumerate_candidates_packed(maxCount: Int): String?

    // learning & multikey primitives
    @JvmStatic external fun learn_phrase(text: String?, readings: String?): Boolean
    @JvmStatic external fun record_bigram_sequence(words: Array<String>?): Boolean
    @JvmStatic external fun query_bigram_count(prev: String?, next: String?): Int
    @JvmStatic external fun query_syllable_chars(syllable: String?, limit: Int): Array<String>?
    @JvmStatic external fun push_token_key(tokens: Array<String>?): Boolean
    @JvmStatic external fun set_token_input(handles: String?): Boolean
    @JvmStatic external fun get_token_bindings(): String?
    @JvmStatic external fun get_phonology_spec(): String?

    // neural LM reranker
    @JvmStatic external fun neural_lm_load(modelPath: String?): Boolean
    @JvmStatic external fun neural_lm_record_commit(langId: Int, prefix: String?, committedWord: String?)
    @JvmStatic external fun neural_lm_record_correction(
        langId: Int,
        prefix: String?,
        winner: String?,
        loser: String?,
        strength: Float,
    )
    @JvmStatic external fun neural_lm_score_candidates(
        langId: Int,
        prefix: String?,
        candidates: Array<String>?,
        matchTypes: IntArray?,
        isUserFlags: IntArray?,
        keyAmbiguity: Float,
    ): FloatArray?

    @JvmStatic external fun set_caret_pos(caret_pos: Int)
    @JvmStatic external fun select_candidate(index: Int): Boolean
    @JvmStatic external fun select_candidate_on_current_page(index: Int): Boolean
    @JvmStatic external fun delete_candidate_on_current_page(index: Int): Boolean
    @JvmStatic external fun get_librime_version(): String

    // module dirs
    @JvmStatic external fun get_shared_data_dir(): String?
    @JvmStatic external fun get_user_data_dir(): String?
    @JvmStatic external fun get_sync_dir(): String?
    @JvmStatic external fun debug_enumerate_info(): String?

    // key_table
    @JvmStatic external fun get_modifier_by_name(name: String?): Int
    @JvmStatic external fun get_keycode_by_name(name: String?): Int

    // customize setting
    @JvmStatic external fun get_available_schema_list(): List<Map<String?, String?>>
    @JvmStatic external fun get_selected_schema_list(): List<Map<String?, String?>>
    @JvmStatic external fun select_schemas(schema_id_list: Array<String>?): Boolean

    // opencc
    @JvmStatic external fun get_opencc_version(): String
    @JvmStatic external fun opencc_convert(line: String?, name: String?): String?
}
