package com.hazukieq.hkrime.core.multikey

/**
 * 當前方案由 librime 引擎編譯並經 JNI（`Hkrime.getPhonologySpecJson()`）導出的語音學規格。
 *
 * 術語邊界（單一事實源）：
 * - Schema 層（`phonology:`）只聲明語言學事實：`multigraphs`、`singles`、`zeroVowels`、
 *   `syllabicConsonants`、`suffixOnly`、`initialOnlyTokens` 與聲調 `id / mark / input`；
 * - Theme 層（`*.trime.yaml`）只管按鈕外觀與發送給引擎的符號：`label` 與 `atoms`；
 * - App 側不再自行解析 `speller/algebra`，也不再以 `tok.length > 1` 猜測聲母專用鍵。
 */
data class PhonologySpec(
    val present: Boolean = false,
    val multigraphs: Set<String> = emptySet(),
    val singles: Set<String> = emptySet(),
    val zeroVowels: Set<String> = emptySet(),
    val syllabicConsonants: Set<String> = emptySet(),
    val suffixOnly: Set<String> = emptySet(),
    val initialOnlyTokens: Set<String> = emptySet(),
    val abbrevEnabled: Boolean = false,
    val abbrevIncludeZeroVowels: Boolean = false,
    val toneMode: String = "none",
    val toneRepresentation: String = "suffix",
) {
    /** 該輸入 token 是否聲明為「僅作聲母、嚴禁作韻尾/韻母」（如客語 `nz`/`ng`/`th`）。 */
    fun isInitialOnlyToken(token: String): Boolean =
        if (present) token in initialOnlyTokens else token.length > 1

    /** 該音節是否僅允許出現在詞末（如兒化後綴 `r`）。 */
    fun isSuffixOnly(syllable: String): Boolean =
        if (present) syllable in suffixOnly else syllable == "r"

    companion object {
        val EMPTY = PhonologySpec(present = false)

        /** 離線 JVM 單測或引擎尚未就緒時的客語默認規格。 */
        val DEFAULT_HAKKA = PhonologySpec(
            present = true,
            multigraphs = setOf("th", "nz", "ng"),
            singles = "bcdfghjklmnpqstvz".map { it.toString() }.toSet(),
            zeroVowels = setOf("a", "e", "i", "o", "u"),
            syllabicConsonants = setOf("m", "ng"),
            suffixOnly = setOf("r"),
            initialOnlyTokens = setOf("th", "nz", "ng"),
            abbrevEnabled = true,
            abbrevIncludeZeroVowels = false,
            toneMode = "none",
            toneRepresentation = "suffix",
        )

        private val BOOL_FIELD_RE = Regex(""""(\w+)"\s*:\s*(true|false)""")
        private val STR_FIELD_RE = Regex(""""(\w+)"\s*:\s*"((?:[^"\\]|\\.)*)"""")
        private val LIST_FIELD_RE = Regex(""""(\w+)"\s*:\s*\[([^\]]*)\]""")
        private val QUOTED_ITEM_RE = Regex(""""((?:[^"\\]|\\.)*)"""")

        private fun unescape(s: String): String =
            s.replace("\\\"", "\"").replace("\\\\", "\\")

        /** 純 JVM 解析引擎吐出的扁平 JSON，不依賴 Android `org.json`。 */
        @JvmStatic
        fun fromJson(json: String?): PhonologySpec {
            if (json.isNullOrBlank()) return EMPTY
            val bools = HashMap<String, Boolean>()
            BOOL_FIELD_RE.findAll(json).forEach { m ->
                bools[m.groupValues[1]] = m.groupValues[2] == "true"
            }
            val strs = HashMap<String, String>()
            STR_FIELD_RE.findAll(json).forEach { m ->
                strs[m.groupValues[1]] = unescape(m.groupValues[2])
            }
            val lists = HashMap<String, Set<String>>()
            LIST_FIELD_RE.findAll(json).forEach { m ->
                val items = LinkedHashSet<String>()
                QUOTED_ITEM_RE.findAll(m.groupValues[2]).forEach { im ->
                    val v = unescape(im.groupValues[1])
                    if (v.isNotEmpty()) items.add(v)
                }
                lists[m.groupValues[1]] = items
            }
            val multigraphs = lists["multigraphs"].orEmpty()
            val initialOnly = if ("initialOnlyTokens" in lists) {
                lists["initialOnlyTokens"].orEmpty()
            } else {
                multigraphs
            }
            return PhonologySpec(
                present = bools["present"] == true,
                multigraphs = multigraphs,
                singles = lists["singles"].orEmpty(),
                zeroVowels = lists["zeroVowels"].orEmpty(),
                syllabicConsonants = lists["syllabicConsonants"].orEmpty(),
                suffixOnly = lists["suffixOnly"].orEmpty(),
                initialOnlyTokens = initialOnly,
                abbrevEnabled = bools["abbrevEnabled"] == true,
                abbrevIncludeZeroVowels = bools["abbrevIncludeZeroVowels"] == true,
                toneMode = strs["toneMode"] ?: "none",
                toneRepresentation = strs["toneRepresentation"] ?: "suffix",
            )
        }
    }
}
