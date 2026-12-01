package com.hazukieq.hkrime.core

import com.hazukieq.hkrime.core.twelvekey.TwelveKeyPreedit

import com.hazukieq.hkrime.core.twelvekey.TwelveKeySnapshotBuilder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.BeforeClass
import org.junit.Test
import java.io.File

/** 驗證全鍵位段組、後綴 r、聯想配額、空引擎兜底與組合模式。 */
class TwelveKeyCoverageTest {

    companion object {
        private lateinit var preedit: TwelveKeyPreedit

        /** 鍵帽 → 該鍵送出的碼位（與 hakka_theme.trime.yaml 的 preset_keys 對應）。 */
        val KEYS: List<Pair<String, Char>> = listOf(
            "nz" to 'y', "qt" to '9', "abc" to 'a', "def" to 'e', "ng" to '1', "ghi" to 'i',
            "kl" to '5', "mno" to '4', "th" to 'w', "ps" to '7', "vur" to '3', "zj" to '8',
        )

        /** 從詞典實際統計：每個碼位覆蓋的音節首字母（不硬編碼，避免字典沒有該首字母時誤報）。 */
        private var availableInitials: Map<Char, Set<Char>> = emptyMap()

        @BeforeClass
        @JvmStatic
        fun load() {
            preedit = TwelveKeyPreedit
            com.hazukieq.hkrime.core.twelvekey.OfflineDictionary.load()
            val byCode = HashMap<Char, MutableSet<Char>>()
            com.hazukieq.hkrime.core.twelvekey.OfflineDictionary.runtimeSyllables.forEach { syllable ->
                val code = preedit.codeOf(syllable)
                if (code.isEmpty()) return@forEach
                byCode.getOrPut(code[0]) { HashSet() }.add(syllable.first())
            }
            availableInitials = byCode
        }
    }

    @Test
    fun allTwelveKeysProduceSyllables() {
        for ((label, code) in KEYS) {
            val got = preedit.syllablesForSegment(code.toString(), 16)
            assertTrue("[$label/$code] 應有音節，實際 $got", got.isNotEmpty())
            // 每個音節的碼必須以該鍵的碼位開頭（精確或前綴）
            val bad = got.filterNot { preedit.codeOf(it).startsWith(code) }
            assertTrue("[$label/$code] 音節碼與鍵位不符：$bad", bad.isEmpty())
        }
    }

    @Test
    fun multiLetterKeysCoverEveryAvailableInitial() {
        // 後綴 r 不作前段首字母。
        val suffixInitials = TwelveKeyPreedit.SUFFIX_ONLY_SYLLABLES.map { it.first() }.toSet()
        val multiLetter = listOf('a', 'e', 'i', '5', '4', '7', '3', '8', '9')
        for (code in multiLetter) {
            val initials = availableInitials[code]?.toSet().orEmpty()
            assertTrue("[$code] 詞典裡應有以該鍵開頭的整首字母", initials.isNotEmpty())
            val plainInitials = initials - suffixInitials

            // ① 非結尾段（默認 allowSuffixOnly=false）：不得出現後綴音節
            val got = preedit.syllablesForSegment(code.toString(), 16)
            val gotInitials = got.map { it.first() }.toSet()
            assertTrue(
                "[$code] 非結尾段不得出現後綴音節（r），實際 $got",
                got.none { TwelveKeyPreedit.isSuffixOnlySyllable(it) },
            )
            for (initial in plainInitials) {
                assertTrue(
                    "[$code] 應覆蓋首字母 $initial，實際 $gotInitials（$got）",
                    initial in gotInitials,
                )
            }

            // ② 結尾段（allowSuffixOnly=true）：後綴音節要能選到
            val gotAsLast = preedit.syllablesForSegment(
                code.toString(), 16, allowSuffixOnly = true,
            )
            assertTrue(
                "[$code] 結尾段應覆蓋全部首字母 $initials，實際 ${gotAsLast.map { it.first() }.toSet()}",
                gotAsLast.map { it.first() }.toSet().containsAll(initials),
            )

            val viaPrefix = preedit.initialsForPrefix(code.toString(), 4).toSet()
            assertTrue(
                "[$code] initialsForPrefix 應含全部可用首字母 $plainInitials，實際 $viaPrefix",
                viaPrefix.containsAll(plainInitials),
            )
        }
    }

    @Test
    fun singleLetterKeysAreListed() {
        // nz/ng/th 這類「一個鍵就是一個完整碼位組合」的鍵也要能出音節（不能因為沒有前綴展開而為空）
        for (code in listOf('y', '1', 'w')) {
            val got = preedit.syllablesForSegment(code.toString(), 8)
            assertTrue("[$code] 單字母鍵也必須有音節，實際 $got", got.isNotEmpty())
        }
    }

    @Test
    fun hybridInitialCombosKeepFullTailSyllable() {
        // 簡拼+完整末音節要產生合法組合。
        val patterns = TwelveKeyPreedit.initialPatterns("aaa4")
        assertTrue(
            "應含 b·can：${patterns.map { it.key }}",
            patterns.any { it.initials == listOf("b") && it.tail == "can" },
        )
        assertTrue(
            "應含 b·cam：${patterns.map { it.key }}",
            patterns.any { it.initials == listOf("b") && it.tail == "cam" },
        )
        assertTrue(
            "簡拼前綴不得含元音：${patterns.filter { it.isHybrid }.map { it.initials }}",
            patterns.filter { it.isHybrid }.all { p -> p.initials.all { it !in "aeiou" } },
        )
    }
}
