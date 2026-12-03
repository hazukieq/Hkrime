package com.hazukieq.hkrime.core.multikey

import java.util.concurrent.ConcurrentHashMap

/**
 * 原生多鍵 token 句柄映射表（供 9 鍵拼音、客語 12 鍵與動態多鍵方案共用，徹底脫離 `core/twelvekey`）。
 *
 * 例：9 鍵 `A -> [a,b,c]`、`B -> [d,e,f]`；12 鍵 `a -> [nz]`、`b -> [q,t]`。
 */
object MultiKeyTokenBindings {
    private val VOWELS = setOf('a', 'e', 'i', 'o', 'u', 'v')

    @Volatile
    private var activeBindings: Map<Char, List<String>> = emptyMap()

    @Volatile
    private var sortedAtoms: List<Pair<String, Char>> = emptyList()

    @Volatile
    private var lettersByHandle: Map<Char, String> = emptyMap()

    @Volatile
    private var rawCodeCache: ConcurrentHashMap<String, String> = ConcurrentHashMap()

    fun update(bindings: Map<Char, List<String>>) {
        if (bindings.isEmpty()) {
            if (activeBindings.isEmpty()) return
            activeBindings = emptyMap()
            sortedAtoms = emptyList()
            lettersByHandle = emptyMap()
            rawCodeCache = ConcurrentHashMap()
            return
        }
        val copy = LinkedHashMap<Char, List<String>>(bindings.size)
        val atomsList = ArrayList<Pair<String, Char>>(bindings.size * 3)
        val lettersMap = HashMap<Char, String>(bindings.size * 2)
        bindings.forEach { (handle, rawTokens) ->
            val clean = rawTokens.filter { it.isNotEmpty() }.distinct()
            if (clean.isNotEmpty()) {
                copy[handle] = clean
                lettersMap[handle] = clean.joinToString("")
                clean.forEach { tok -> atomsList.add(tok to handle) }
            }
        }
        if (copy == activeBindings) return
        atomsList.sortWith(compareByDescending<Pair<String, Char>> { it.first.length }.thenBy { it.first })
        activeBindings = copy
        sortedAtoms = atomsList
        lettersByHandle = lettersMap
        rawCodeCache = ConcurrentHashMap()
    }

    fun isActive(): Boolean = activeBindings.isNotEmpty()

    fun snapshot(): Map<Char, List<String>> = activeBindings

    fun sortedAtomsSnapshot(): List<Pair<String, Char>> = sortedAtoms

    fun isBoundHandle(c: Char): Boolean = c in activeBindings

    fun lettersFor(c: Char): String? = lettersByHandle[c]

    fun fallbackLetter(codeChar: Char): String {
        val tokens = activeBindings[codeChar] ?: return codeChar.toString()
        return tokens.firstOrNull { it.length == 1 && it[0] in VOWELS } ?: tokens.first()
    }

    /** 通用（無特定方言拼寫別名）的音素句柄編碼，供 9 鍵與動態多鍵復用快取。 */
    fun encodeRaw(lower: String, isInitialOnly: (String) -> Boolean = { false }): String {
        if (lower.isEmpty()) return ""
        rawCodeCache[lower]?.let { return it }
        val atoms = sortedAtoms
        val sb = StringBuilder(lower.length)
        var pos = 0
        while (pos < lower.length) {
            var matchedHandle: Char? = null
            var matchedLen = 1
            for ((tok, handle) in atoms) {
                if (pos > 0 && isInitialOnly(tok)) continue
                if (lower.startsWith(tok, pos)) {
                    matchedHandle = handle
                    matchedLen = tok.length
                    break
                }
            }
            val handle = matchedHandle ?: run {
                rawCodeCache[lower] = ""
                return ""
            }
            sb.append(handle)
            pos += matchedLen
        }
        val encoded = sb.toString()
        rawCodeCache[lower] = encoded
        return encoded
    }
}
