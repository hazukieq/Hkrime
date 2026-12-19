package com.hazukieq.hkrime.core.nativeengine

import com.hazukieq.hkrime.core.AppSchemaConfig
import com.hazukieq.hkrime.core.Hkrime
import com.hazukieq.hkrime.core.HkrimeSchemaMeta
import com.hazukieq.hkrime.data.AppPrefs
import timber.log.Timber

/**
 * Pure zero-librime engine adapter backed 1:1 by [HkCoreNative] (`libhkrime_jni.so`).
 *
 * Responsibilities:
 * - Lifecycle of native `HkEngine*` and `HkSession*` handles;
 * - Single atomic [HkSnapshotData] cache with hardware pagination (`pageNo` / `pageSize`);
 * - Data-driven 1-char-per-key multi-key `TokenHandleRegistry` + `confirmSpan` sync;
 * - Separation of native engine flags vs. Android UI-local options (`_hide_*`, `_horizontal`, etc.).
 *
 * Mobile-only schema/keyboard metadata lives in [AppSchemaConfig].
 */
internal object HkCoreEngineAdapter {

    // X11 / IBus modifier masks aligned with core_c_api.h (HkKeyModifiers)
    const val MOD_SHIFT = 1 shl 0
    const val MOD_CAPS = 1 shl 1
    const val MOD_CTRL = 1 shl 2
    const val MOD_ALT = 1 shl 3
    const val MOD_SUPER = 1 shl 4
    const val MOD_RELEASE = 1 shl 30

    private const val DEFAULT_SNAPSHOT_LIMIT = 64
    private const val DEFAULT_PAGE_SIZE = 9
    private const val HANDLE_POOL = "ABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789"

    @Volatile private var enginePtr: Long = 0L
    @Volatile private var sessionPtr: Long = 0L
    @Volatile private var dataDirPath: String = ""
    @Volatile private var userDirPath: String = ""
    @Volatile private var currentSchemaId: String = ""
    @Volatile private var lastSnapshot: HkSnapshotData? = null
    @Volatile private var pendingCommit: String = ""
    @Volatile private var pageNo: Int = 0
    @Volatile private var pageSize: Int = DEFAULT_PAGE_SIZE
    @Volatile private var activeFuzzyRules: String = ""

    private val properties = HashMap<String, String>()
    private val uiOptions = HashMap<String, Boolean>()
    private val selectedSchemaIds = ArrayList<String>()
    private var selectedSchemasLoaded = false

    // Data-driven multi-key token handle registry: 1 physical key press == 1 handle char
    private val atomsToHandle = LinkedHashMap<List<String>, Char>()
    private val handleToAtoms = LinkedHashMap<Char, List<String>>()
    private val tokenHandles = StringBuilder()

    fun isReady(): Boolean = enginePtr != 0L && sessionPtr != 0L

    fun sharedDataDir(): String = dataDirPath
    fun userDataDir(): String = userDirPath
    fun syncDir(): String = if (userDirPath.isNotEmpty()) "$userDirPath/sync" else ""

    fun setPageSize(size: Int) {
        pageSize = size.coerceIn(5, 10)
        pageNo = 0
    }

    fun initialize(sharedDataDir: String?, userDataDir: String?) {
        val d = sharedDataDir.orEmpty()
        val u = userDataDir.orEmpty()
        dataDirPath = d
        userDirPath = u
        if (enginePtr != 0L) {
            destroy()
        }
        if (d.isEmpty() || u.isEmpty()) return
        ensureSelectedSchemasLoaded()
        enginePtr = runCatching { HkCoreNative.engineCreate(d, u) }
            .onFailure { Timber.e(it, "HkCoreEngineAdapter: engineCreate failed") }
            .getOrDefault(0L)
        HkrimeSchemaMeta.clearCache()
    }

    fun deploy(forceRebuild: Boolean): Boolean {
        val eng = enginePtr
        if (eng == 0L) return false
        val activeSchema = currentSchemaId
        if (sessionPtr != 0L) {
            HkCoreNative.sessionDestroy(sessionPtr)
            sessionPtr = 0L
        }
        clearTokenState()
        lastSnapshot = null
        pageNo = 0
        val ok = runCatching { HkCoreNative.engineDeploy(eng, forceRebuild) }
            .onFailure { Timber.e(it, "HkCoreEngineAdapter: engineDeploy failed") }
            .getOrDefault(false)
        if (ok) {
            HkrimeSchemaMeta.clearCache()
            createSession(activeSchema.ifEmpty { null })
        }
        return ok
    }

    fun flush(): Boolean {
        val eng = enginePtr
        if (eng == 0L) return false
        return runCatching { HkCoreNative.engineFlush(eng) }.getOrDefault(false)
    }

    fun createSession(schemaId: String? = null): Boolean {
        val eng = enginePtr
        if (eng == 0L) return false
        if (sessionPtr != 0L) return true
        val availableIds = listSchemas().mapNotNull { it["schema_id"] }.toSet()
        val persisted = runCatching { AppPrefs.defaultInstance().general.lastActiveSchemaId }.getOrNull()
        val initialId = listOf(schemaId, currentSchemaId, persisted, "hakka")
            .firstOrNull { !it.isNullOrEmpty() && it != ".default" && it in availableIds }
        val ptr = runCatching { HkCoreNative.sessionCreate(eng, initialId) }
            .onFailure { Timber.e(it, "HkCoreEngineAdapter: sessionCreate failed") }
            .getOrDefault(0L)
        if (ptr == 0L) return false
        sessionPtr = ptr
        pageNo = 0
        if (!initialId.isNullOrEmpty()) currentSchemaId = initialId
        HkCoreNative.sessionSetFlags(
            ptr,
            HkCoreNative.FLAG_NEURAL_LEARNING,
            HkCoreNative.FLAG_NEURAL_LEARNING,
        )
        if (activeFuzzyRules.isNotEmpty()) {
            runCatching { HkCoreNative.sessionSetFuzzyRules(ptr, activeFuzzyRules) }
        }
        refreshSnapshot(DEFAULT_SNAPSHOT_LIMIT)
        return true
    }

    fun hasSession(): Boolean = sessionPtr != 0L

    fun destroySession(): Boolean {
        val sess = sessionPtr
        sessionPtr = 0L
        clearTokenState()
        lastSnapshot = null
        pendingCommit = ""
        pageNo = 0
        if (sess == 0L) return false
        runCatching { HkCoreNative.sessionDestroy(sess) }
        return true
    }

    fun destroy() {
        destroySession()
        val eng = enginePtr
        enginePtr = 0L
        if (eng != 0L) {
            runCatching {
                HkCoreNative.engineFlush(eng)
                HkCoreNative.engineDestroy(eng)
            }
        }
        properties.clear()
        atomsToHandle.clear()
        handleToAtoms.clear()
        currentSchemaId = ""
    }

    private fun clearTokenState() {
        tokenHandles.setLength(0)
        pageNo = 0
    }

    private fun handleForAtoms(atoms: List<String>): Char {
        atomsToHandle[atoms]?.let { return it }
        val h = HANDLE_POOL.firstOrNull { !handleToAtoms.containsKey(it) }
            ?: (0xE001 + handleToAtoms.size).toChar()
        atomsToHandle[atoms] = h
        handleToAtoms[h] = atoms
        return h
    }

    private fun ensureSelectedSchemasLoaded() {
        if (selectedSchemasLoaded) return
        selectedSchemasLoaded = true
        selectedSchemaIds.clear()
        selectedSchemaIds.addAll(AppSchemaConfig.loadSelectedSchemaIds())
    }

    fun listSchemas(): List<Map<String?, String?>> {
        val eng = enginePtr
        if (eng == 0L) return emptyList()
        val raw = runCatching { HkCoreNative.engineListSchemas(eng) }.getOrNull() ?: return emptyList()
        val out = ArrayList<Map<String?, String?>>(raw.size)
        for (line in raw) {
            val tab = line.indexOf('\t')
            val id = if (tab >= 0) line.substring(0, tab) else line
            val name = if (tab >= 0) line.substring(tab + 1) else id
            if (id.isNotEmpty()) {
                out.add(mapOf("schema_id" to id, "name" to name))
            }
        }
        return out
    }

    fun selectedSchemas(): List<Map<String?, String?>> {
        ensureSelectedSchemasLoaded()
        val all = listSchemas()
        if (selectedSchemaIds.isEmpty()) return all
        val byId = all.associateBy { it["schema_id"].orEmpty() }
        val filtered = selectedSchemaIds.mapNotNull { byId[it] }
        return filtered.ifEmpty { all }
    }

    fun setSelectedSchemas(ids: Array<String>?): Boolean {
        selectedSchemasLoaded = true
        selectedSchemaIds.clear()
        if (ids != null) {
            for (id in ids) {
                if (id.isNotBlank()) selectedSchemaIds.add(id)
            }
        }
        AppSchemaConfig.saveSelectedSchemaIds(selectedSchemaIds)
        return true
    }

    fun currentSchema(): String {
        val sid = lastSnapshot?.schemaId
        if (!sid.isNullOrEmpty()) {
            currentSchemaId = sid
            return sid
        }
        return currentSchemaId.ifEmpty { ".default" }
    }

    fun selectSchema(schemaId: String?): Boolean {
        val sess = sessionPtr
        if (sess == 0L || schemaId.isNullOrEmpty()) return false
        val ok = runCatching { HkCoreNative.sessionSelectSchema(sess, schemaId) }.getOrDefault(false)
        if (ok) {
            clearTokenState()
            currentSchemaId = schemaId
            val snap = refreshSnapshot(DEFAULT_SNAPSHOT_LIMIT)
            val name = snap?.schemaName?.takeIf { it.isNotEmpty() } ?: schemaId
            Hkrime.handleNotification("schema", "$schemaId/$name")
        }
        return ok
    }

    fun supportsSentences(): Boolean {
        val sess = sessionPtr
        if (sess == 0L) return false
        return runCatching { HkCoreNative.sessionSupportsSentences(sess) }.getOrDefault(false)
    }

    private fun isNativeFlagOption(option: String): Boolean = when (option) {
        "ascii_mode", "simplification", "traditionalization", "global_script_convert",
        "emoji_suggestion", "emoji", "global_emoji",
        "kaomoji", "global_ywz",
        "custom_phrase", "global_custom_phrase",
        "hkrime_grammar_off", "neural_lm", "neural_learning", "hkrime_neural_mandarin", "private_mode",
        -> true
        else -> false
    }

    fun setOption(option: String?, value: Boolean) {
        if (option.isNullOrEmpty()) return
        val prev = getOption(option)
        if (!isNativeFlagOption(option)) {
            uiOptions[option] = value
            if (prev != value && !Hkrime.isOnMessage()) {
                Hkrime.handleNotification("option", if (value) option else "!$option")
            }
            return
        }
        val sess = sessionPtr
        if (sess == 0L) return
        when (option) {
            "ascii_mode" -> setFlag(sess, HkCoreNative.FLAG_ASCII_MODE, value)
            "simplification" -> setFlag(sess, HkCoreNative.FLAG_TRADITIONAL, !value)
            "traditionalization", "global_script_convert" ->
                setFlag(sess, HkCoreNative.FLAG_TRADITIONAL, value)
            "emoji_suggestion", "emoji", "global_emoji" ->
                setFlag(sess, HkCoreNative.FLAG_EMOJI, value)
            "kaomoji", "global_ywz" -> setFlag(sess, HkCoreNative.FLAG_KAOMOJI, value)
            "custom_phrase", "global_custom_phrase" ->
                setFlag(sess, HkCoreNative.FLAG_CUSTOM_PHRASE, value)
            "hkrime_grammar_off" -> setFlag(sess, HkCoreNative.FLAG_GRAMMAR, !value)
            "neural_lm" -> setFlag(sess, HkCoreNative.FLAG_NEURAL_LM, value)
            "neural_learning" -> setFlag(sess, HkCoreNative.FLAG_NEURAL_LEARNING, value)
            "hkrime_neural_mandarin" -> setFlag(sess, HkCoreNative.FLAG_NEURAL_MANDARIN, value)
            "private_mode" -> setFlag(sess, HkCoreNative.FLAG_PRIVATE_MODE, value)
        }
        refreshSnapshot(DEFAULT_SNAPSHOT_LIMIT)
        if (prev != value && !Hkrime.isOnMessage()) {
            Hkrime.handleNotification("option", if (value) option else "!$option")
        }
    }

    fun getOption(option: String?): Boolean {
        if (option.isNullOrEmpty()) return false
        if (!isNativeFlagOption(option)) {
            return uiOptions[option] ?: false
        }
        val sess = sessionPtr
        if (sess == 0L) return false
        val flags = runCatching { HkCoreNative.sessionGetFlags(sess) }.getOrDefault(0)
        return when (option) {
            "ascii_mode" -> (flags and HkCoreNative.FLAG_ASCII_MODE) != 0
            "simplification" -> (flags and HkCoreNative.FLAG_TRADITIONAL) == 0
            "traditionalization", "global_script_convert" ->
                (flags and HkCoreNative.FLAG_TRADITIONAL) != 0
            "emoji_suggestion", "emoji", "global_emoji" ->
                (flags and HkCoreNative.FLAG_EMOJI) != 0
            "kaomoji", "global_ywz" -> (flags and HkCoreNative.FLAG_KAOMOJI) != 0
            "custom_phrase", "global_custom_phrase" ->
                (flags and HkCoreNative.FLAG_CUSTOM_PHRASE) != 0
            "hkrime_grammar_off" -> (flags and HkCoreNative.FLAG_GRAMMAR) == 0
            "neural_lm" -> (flags and HkCoreNative.FLAG_NEURAL_LM) != 0
            "neural_learning" -> (flags and HkCoreNative.FLAG_NEURAL_LEARNING) != 0
            "hkrime_neural_mandarin" -> (flags and HkCoreNative.FLAG_NEURAL_MANDARIN) != 0
            "private_mode" -> (flags and HkCoreNative.FLAG_PRIVATE_MODE) != 0
            else -> false
        }
    }

    private fun setFlag(sess: Long, bit: Int, enabled: Boolean) {
        HkCoreNative.sessionSetFlags(sess, bit, if (enabled) bit else 0)
    }

    fun setProperty(prop: String?, value: String?) {
        if (prop.isNullOrEmpty()) return
        val prev = properties[prop].orEmpty()
        val next = value.orEmpty()
        if (next.isEmpty()) properties.remove(prop) else properties[prop] = next
        if (prop == "hkrime_initial" && prev != next && sessionPtr != 0L && tokenHandles.isNotEmpty()) {
            setTokenInput(tokenHandles.toString())
        }
    }

    fun getProperty(prop: String?): String? = if (prop == null) null else properties[prop]

    fun processKey(keycode: Int, mask: Int): Boolean {
        val sess = sessionPtr
        if (sess == 0L) return false
        // Handle hardware keyboard candidate pagination locally over the atomic snapshot
        if ((mask and MOD_RELEASE) == 0) {
            val snap = lastSnapshot
            if (snap != null && snap.isComposing && snap.size > 0) {
                if (keycode == HkCoreNative.KEY_PAGE_DOWN || keycode == '='.code) {
                    val nextStart = (pageNo + 1) * pageSize
                    if (nextStart < snap.size || snap.hasMore) {
                        val wantLimit = ((pageNo + 2) * pageSize).coerceAtLeast(DEFAULT_SNAPSHOT_LIMIT)
                        val refreshed = if (nextStart >= snap.size) refreshSnapshot(wantLimit) else snap
                        if (refreshed != null && nextStart < refreshed.size) {
                            pageNo++
                        }
                        return true
                    }
                } else if (keycode == HkCoreNative.KEY_PAGE_UP || keycode == '-'.code) {
                    if (pageNo > 0) {
                        pageNo--
                        return true
                    }
                }
            }
        }

        val prevConfirmedEnd = lastSnapshot?.confirmedEnd ?: 0
        val consumed = runCatching { HkCoreNative.sessionKeyEvent(sess, keycode, mask) }
            .getOrDefault(false)
        if (consumed) {
            pageNo = 0
            val snap = refreshSnapshot(DEFAULT_SNAPSHOT_LIMIT)
            if (snap == null || !snap.isComposing) {
                clearTokenState()
            } else if (keycode == '\''.code && tokenHandles.isNotEmpty() && tokenHandles.last() != '\'') {
                tokenHandles.append('\'')
            } else if (keycode == HkCoreNative.KEY_BACKSPACE &&
                tokenHandles.isNotEmpty() &&
                prevConfirmedEnd == 0
            ) {
                tokenHandles.deleteCharAt(tokenHandles.length - 1)
            }
        }
        return consumed
    }

    fun simulateKeySequence(seq: String?): Boolean {
        val sess = sessionPtr
        if (sess == 0L || seq.isNullOrEmpty()) return false
        if (seq == "'" && tokenHandles.isNotEmpty()) {
            val ok = runCatching { HkCoreNative.sessionKeyEvent(sess, '\''.code, 0) }
                .getOrDefault(false)
            if (ok) {
                pageNo = 0
                if (tokenHandles.last() != '\'') {
                    tokenHandles.append('\'')
                }
                refreshSnapshot(DEFAULT_SNAPSHOT_LIMIT)
            }
            return ok
        }
        clearTokenState()
        var any = false
        for (ch in seq) {
            if (HkCoreNative.sessionKeyEvent(sess, ch.code, 0)) any = true
        }
        refreshSnapshot(DEFAULT_SNAPSHOT_LIMIT)
        return any
    }

    fun pushTokenKey(tokens: Array<String>?): Boolean {
        val sess = sessionPtr
        if (sess == 0L || tokens.isNullOrEmpty()) return false
        val clean = tokens.map { it.trim() }.filter { it.isNotEmpty() }
        if (clean.isEmpty()) return false
        val ok = runCatching { HkCoreNative.sessionPushTokens(sess, clean.toTypedArray()) }
            .getOrDefault(false)
        if (ok) {
            pageNo = 0
            tokenHandles.append(handleForAtoms(clean))
            refreshSnapshot(DEFAULT_SNAPSHOT_LIMIT)
        }
        return ok
    }

    fun setTokenInput(handles: String?): Boolean {
        val sess = sessionPtr
        if (sess == 0L) return false
        HkCoreNative.sessionReset(sess)
        clearTokenState()
        if (handles.isNullOrEmpty()) {
            refreshSnapshot(DEFAULT_SNAPSHOT_LIMIT)
            return true
        }
        var ok = false
        val pushed = ArrayList<Char>(handles.length)
        for (h in handles) {
            if (h.isWhitespace()) continue
            if (h == '\'') {
                if (pushed.isNotEmpty()) {
                    if (pushed.last() != '\'' &&
                        HkCoreNative.sessionPushTokens(sess, arrayOf("'"))
                    ) {
                        tokenHandles.append('\'')
                        pushed.add('\'')
                        ok = true
                    }
                } else if (HkCoreNative.sessionKeyEvent(sess, h.code, 0)) {
                    ok = true
                }
                continue
            }
            val atoms = handleToAtoms[h]
            if (atoms != null) {
                if (HkCoreNative.sessionPushTokens(sess, atoms.toTypedArray())) {
                    tokenHandles.append(h)
                    pushed.add(h)
                    ok = true
                }
            } else {
                if (HkCoreNative.sessionKeyEvent(sess, h.code, 0)) {
                    ok = true
                }
            }
        }
        if (pushed.isNotEmpty()) {
            applyConfirmedConstraint(sess, pushed)
        }
        refreshSnapshot(DEFAULT_SNAPSHOT_LIMIT)
        return ok
    }

    private fun applyConfirmedConstraint(sess: Long, pushed: List<Char>) {
        val raw = properties["hkrime_initial"]?.trim().orEmpty()
        if (raw.isEmpty()) return
        var offset = 0
        for (part in raw.split(' ')) {
            while (offset < pushed.size && pushed[offset] == '\'') offset++
            if (part.length < 2 || offset >= pushed.size) continue
            val kind = part[0]
            val reading = part.substring(1)
            if (reading.isEmpty()) continue
            val spanLen = if (kind == '~') 1 else matchTokenSpan(pushed, offset, reading)
            if (spanLen > 0 && offset + spanLen <= pushed.size) {
                if (HkCoreNative.sessionConfirmSpan(sess, reading, spanLen)) {
                    offset += spanLen
                    while (offset < pushed.size && pushed[offset] == '\'') offset++
                } else {
                    break
                }
            } else {
                break
            }
        }
    }

    private fun matchTokenSpan(pushed: List<Char>, start: Int, reading: String): Int {
        var rPos = 0
        var idx = start
        while (rPos < reading.length && idx < pushed.size) {
            if (pushed[idx] == '\'') return 0
            val atoms = handleToAtoms[pushed[idx]] ?: return 0
            var bestLen = 0
            for (atom in atoms) {
                if (atom.length > bestLen && reading.startsWith(atom, startIndex = rPos)) {
                    bestLen = atom.length
                }
            }
            if (bestLen == 0) return 0
            rPos += bestLen
            idx++
        }
        return if (rPos == reading.length) idx - start else 0
    }

    fun tokenBindingsPacked(): String {
        if (handleToAtoms.isEmpty()) return ""
        val sb = StringBuilder()
        for ((h, atoms) in handleToAtoms) {
            sb.append(h)
            for (a in atoms) {
                sb.append('\u0001').append(a)
            }
            sb.append('\u0002')
        }
        return sb.toString()
    }

    fun confirmSpan(token: String?, spanLen: Int): Boolean {
        val sess = sessionPtr
        if (sess == 0L || token.isNullOrEmpty() || spanLen <= 0) return false
        val ok = runCatching { HkCoreNative.sessionConfirmSpan(sess, token, spanLen) }
            .getOrDefault(false)
        if (ok) {
            pageNo = 0
            refreshSnapshot(DEFAULT_SNAPSHOT_LIMIT)
        }
        return ok
    }

    fun selectCandidate(globalIndex: Int): Boolean {
        val sess = sessionPtr
        if (sess == 0L || globalIndex < 0) return false
        val prev = lastSnapshot
        val consumed = if (prev != null && globalIndex < prev.size) prev.consumedEnds[globalIndex] else 0
        val ok = runCatching { HkCoreNative.sessionSelectCandidate(sess, globalIndex) }
            .getOrDefault(false)
        if (ok) {
            pageNo = 0
            if (tokenHandles.isNotEmpty() && consumed > 0) {
                if (consumed >= tokenHandles.length) {
                    clearTokenState()
                } else {
                    tokenHandles.delete(0, consumed)
                }
            }
            val snap = refreshSnapshot(DEFAULT_SNAPSHOT_LIMIT)
            if (snap != null && !snap.isComposing) {
                clearTokenState()
            }
        }
        return ok
    }

    fun selectCandidateOnCurrentPage(pageIndex: Int): Boolean =
        if (pageIndex < 0) false else selectCandidate(pageNo * pageSize + pageIndex)

    fun commitComposition(): Boolean {
        val sess = sessionPtr
        if (sess == 0L) return false
        val snap = lastSnapshot ?: refreshSnapshot(DEFAULT_SNAPSHOT_LIMIT)
        if (snap == null || !snap.isComposing) return false
        val ok = if (snap.size > 0) {
            HkCoreNative.sessionSelectCandidate(sess, 0)
        } else {
            HkCoreNative.sessionKeyEvent(sess, HkCoreNative.KEY_RETURN, 0)
        }
        clearTokenState()
        refreshSnapshot(DEFAULT_SNAPSHOT_LIMIT)
        return ok
    }

    fun clearComposition() {
        val sess = sessionPtr
        if (sess == 0L) return
        clearTokenState()
        HkCoreNative.sessionReset(sess)
        refreshSnapshot(DEFAULT_SNAPSHOT_LIMIT)
    }

    fun onEditorBoundary() {
        val sess = sessionPtr
        if (sess == 0L) return
        clearTokenState()
        HkCoreNative.sessionEditorBoundary(sess)
        refreshSnapshot(DEFAULT_SNAPSHOT_LIMIT)
    }

    fun querySyllableChars(syllable: String?, limit: Int): Array<String> {
        val sess = sessionPtr
        if (sess == 0L || syllable.isNullOrEmpty() || limit <= 0) return emptyArray()
        return runCatching { HkCoreNative.sessionQuerySyllableChars(sess, syllable, limit) }
            .getOrDefault(emptyArray())
    }

    fun refreshSnapshot(maxCandidates: Int = DEFAULT_SNAPSHOT_LIMIT): HkSnapshotData? {
        val sess = sessionPtr
        if (sess == 0L) return null
        val snap = runCatching { HkCoreNative.sessionSnapshot(sess, maxCandidates) }
            .onFailure { Timber.e(it, "HkCoreEngineAdapter: sessionSnapshot failed") }
            .getOrNull()
        if (snap != null) {
            lastSnapshot = snap
            if (snap.schemaId.isNotEmpty()) currentSchemaId = snap.schemaId
            if (snap.commitText.isNotEmpty()) {
                pendingCommit += snap.commitText
            }
            if (!snap.isComposing) {
                clearTokenState()
            }
        }
        return snap
    }

    fun consumeCommit(out: Hkrime.HkrimeCommit?): Boolean {
        if (pendingCommit.isEmpty()) return false
        if (out != null) {
            out.text = pendingCommit
            out.data_size = pendingCommit.length
        }
        pendingCommit = ""
        return true
    }

    fun fillContext(out: Hkrime.HkrimeContext?): Boolean {
        val snap = lastSnapshot ?: refreshSnapshot(DEFAULT_SNAPSHOT_LIMIT) ?: return false
        if (out == null) return true
        val preedit = snap.preedit
        val preBytes = preedit.toByteArray(Charsets.UTF_8)
        out.composition = Hkrime.HkrimeComposition().apply {
            this.preedit = preedit
            this.bytes = preBytes
            this.length = preBytes.size
            this.cursor_pos = snap.caretPos.coerceIn(0, preBytes.size)
            this.sel_start = 0
            this.sel_end = preBytes.size
        }
        out.commit_text_preview = if (snap.size > 0) snap.displayTexts[0] else ""
        val start = (pageNo * pageSize).coerceAtMost(snap.size)
        val end = (start + pageSize).coerceAtMost(snap.size)
        val pageCount = (end - start).coerceAtLeast(0)
        val cands = Array(pageCount) { offset ->
            val i = start + offset
            Hkrime.HkrimeCandidate().apply {
                text = snap.displayTexts[i]
                comment = snap.readings[i].ifEmpty { snap.comments[i] }
                opencc_modified = snap.rawTexts[i] != snap.displayTexts[i]
            }
        }
        out.menu = Hkrime.HkrimeMenu().apply {
            page_size = pageSize
            page_no = pageNo
            is_last_page = (end >= snap.size) && !snap.hasMore
            highlighted_candidate_index = 0
            num_candidates = pageCount
            candidates = cands
            select_keys = "1234567890"
        }
        return true
    }

    fun fillStatus(out: Hkrime.HkrimeStatus?): Boolean {
        val snap = lastSnapshot ?: refreshSnapshot(DEFAULT_SNAPSHOT_LIMIT) ?: return false
        if (out == null) return true
        val flags = if (sessionPtr != 0L) HkCoreNative.sessionGetFlags(sessionPtr) else 0
        val trad = (flags and HkCoreNative.FLAG_TRADITIONAL) != 0
        out.schema_id = snap.schemaId
        out.schema_name = snap.schemaName
        out.is_disabled = false
        out.is_composing = snap.isComposing
        out.is_ascii_mode = snap.isAsciiMode
        out.is_full_shape = false
        out.is_simplified = !trad
        out.is_traditional = trad
        out.is_ascii_punct = snap.isAsciiMode
        return true
    }

    fun enumerateCandidatesRows(maxCount: Int): List<Array<String>> {
        val snap = refreshSnapshot(maxCount.coerceAtLeast(1)) ?: return emptyList()
        val n = snap.size
        val rows = ArrayList<Array<String>>(n)
        for (i in 0 until n) {
            val kindName = when (snap.kinds[i]) {
                HkCoreNative.CAND_SENTENCE -> "sentence"
                HkCoreNative.CAND_PHRASE -> "phrase"
                HkCoreNative.CAND_CHAR -> "char"
                HkCoreNative.CAND_CUSTOM_PHRASE -> "user_phrase"
                HkCoreNative.CAND_EMOJI -> "emoji"
                HkCoreNative.CAND_KAOMOJI -> "kaomoji"
                else -> "phrase"
            }
            val comment = snap.readings[i].ifEmpty { snap.comments[i] }
            val modified = if (snap.rawTexts[i] != snap.displayTexts[i]) "1" else "0"
            val isUser = if (snap.kinds[i] == HkCoreNative.CAND_CUSTOM_PHRASE) "1" else "0"
            rows.add(
                arrayOf(
                    snap.displayTexts[i],            // 0: text
                    comment,                         // 1: comment
                    "0",                             // 2: start
                    snap.consumedEnds[i].toString(), // 3: end
                    comment,                         // 4: sourceComment (reading)
                    i.toString(),                    // 5: engine index
                    modified,                        // 6: script converted flag
                    "",                              // 7: vertices (optional)
                    isUser,                          // 8: isUserPhrase
                    kindName,                        // 9: sourceType
                ),
            )
        }
        return rows
    }

    fun rawInput(): String =
        if (tokenHandles.isNotEmpty()) tokenHandles.toString() else lastSnapshot?.rawInput.orEmpty()

    fun caretPos(): Int =
        if (tokenHandles.isNotEmpty()) tokenHandles.length else (lastSnapshot?.caretPos ?: 0)

    fun phonologySpecJson(): String =
        AppSchemaConfig.phonologySpecJson(currentSchema(), userDirPath, dataDirPath)

    fun recordCommit(rawText: String, reading: String) {
        val sess = sessionPtr
        if (sess == 0L || rawText.isEmpty()) return
        runCatching { HkCoreNative.sessionRecordCommit(sess, rawText, reading) }
    }

    fun learnPhrase(rawText: String, reading: String) {
        val sess = sessionPtr
        if (sess == 0L || rawText.isEmpty() || reading.isBlank()) return
        runCatching { HkCoreNative.sessionLearnPhrase(sess, rawText, reading) }
    }

    fun recordCorrection(winnerText: String, loserText: String) {
        val sess = sessionPtr
        if (sess == 0L || winnerText.isEmpty() || loserText.isEmpty() || winnerText == loserText) return
        runCatching { HkCoreNative.sessionRecordCorrection(sess, winnerText, loserText) }
    }

    fun setFuzzyRules(spec: String) {
        val clean = spec.trim()
        val prev = activeFuzzyRules
        activeFuzzyRules = clean
        val sess = sessionPtr
        if (sess == 0L) return
        runCatching { HkCoreNative.sessionSetFuzzyRules(sess, clean) }
        if (prev != clean) {
            refreshSnapshot(DEFAULT_SNAPSHOT_LIMIT)
            if (!Hkrime.isOnMessage()) {
                Hkrime.handleNotification("option", "fuzzy_rules")
            }
        }
    }

    fun setTableOptions(maxLength: Int, autoSelect: Int, completion: Int): Boolean {
        val sess = sessionPtr
        if (sess == 0L) return false
        val ok = runCatching { HkCoreNative.sessionSetTableOptions(sess, maxLength, autoSelect, completion) }
            .getOrDefault(false)
        if (ok) refreshSnapshot(DEFAULT_SNAPSHOT_LIMIT)
        return ok
    }

    fun schemaGetValue(schemaId: String?, key: String?): Any? =
        AppSchemaConfig.getSchemaValue(schemaId, key, userDirPath, dataDirPath)

    fun modifierByName(name: String?): Int = when (name) {
        "Shift", "Shift_L", "Shift_R" -> MOD_SHIFT
        "Lock", "Caps_Lock" -> MOD_CAPS
        "Control", "Control_L", "Control_R" -> MOD_CTRL
        "Alt", "Alt_L", "Alt_R", "Mod1" -> MOD_ALT
        "Super", "Super_L", "Super_R", "Mod4" -> MOD_SUPER
        "Meta", "Meta_L", "Meta_R" -> MOD_ALT
        "Release" -> MOD_RELEASE
        else -> 0
    }

    fun keycodeByName(name: String?): Int {
        if (name.isNullOrEmpty()) return 0
        if (name.length == 1) return name[0].code
        return when (name) {
            "BackSpace" -> HkCoreNative.KEY_BACKSPACE
            "Tab" -> HkCoreNative.KEY_TAB
            "Return", "KP_Enter" -> HkCoreNative.KEY_RETURN
            "Escape" -> HkCoreNative.KEY_ESCAPE
            "space" -> 0x20
            "Left" -> HkCoreNative.KEY_LEFT
            "Up" -> HkCoreNative.KEY_UP
            "Right" -> HkCoreNative.KEY_RIGHT
            "Down" -> HkCoreNative.KEY_DOWN
            "Page_Up", "Prior" -> HkCoreNative.KEY_PAGE_UP
            "Page_Down", "Next" -> HkCoreNative.KEY_PAGE_DOWN
            "Shift_L" -> 0xffe1
            "Shift_R" -> 0xffe2
            "Control_L" -> 0xffe3
            "Control_R" -> 0xffe4
            "Caps_Lock" -> 0xffe5
            "Alt_L" -> 0xffe9
            "Alt_R" -> 0xffea
            "apostrophe" -> '\''.code
            "minus" -> '-'.code
            "equal" -> '='.code
            "comma" -> ','.code
            "period" -> '.'.code
            "slash" -> '/'.code
            "semicolon" -> ';'.code
            "bracketleft" -> '['.code
            "bracketright" -> ']'.code
            "braceleft" -> '{'.code
            "braceright" -> '}'.code
            "VoidSymbol" -> 0xffffff
            else -> 0
        }
    }
}
