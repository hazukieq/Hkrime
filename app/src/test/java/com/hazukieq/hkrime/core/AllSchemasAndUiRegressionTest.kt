package com.hazukieq.hkrime.core

import android.graphics.Color
import com.hazukieq.hkrime.core.multikey.CompositionSession
import com.hazukieq.hkrime.core.multikey.MultiKeyProfile
import com.hazukieq.hkrime.core.multikey.PhoneticSelection
import com.hazukieq.hkrime.core.twelvekey.TwelveKeyPreedit
import com.hazukieq.hkrime.data.KeyboardLayoutResolver
import com.hazukieq.hkrime.ui.keyboard.BuiltinKeyboardSpecs
import com.hazukieq.hkrime.ui.keyboard.KeyRole
import com.hazukieq.hkrime.ui.theme.ThemeMetrics
import com.hazukieq.hkrime.ui.theme.ThemeTokens
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 全方案适配、多键展开面板音节推进与 UI 视觉不变量的端到端回归测试。
 *
 * 覆盖核心防退化目标：
 * 1. 全部 7 套活跃方案与 8 套内置键盘布局的路由、能力与对称结构不变量；
 * 2. 9 键（雾凇拼音）与自定义多键在长句选词后，展开面板连续推进音节与退格撤回；
 * 3. 重叠/残留句柄场景下前向匹配不失效（防止预热或跨键盘切换污染导致含 m/n 音节卡死）；
 * 4. 6 套内置配色、自动深色派生与键帽/候选条美学度量不变量（零顶部白边、合理候选条高度与圆角）。
 */
class AllSchemasAndUiRegressionTest {

    @After
    fun tearDown() {
        TwelveKeyPreedit.updateTokenBindings(emptyMap())
        MultiKeyProfile.active = MultiKeyProfile.Hakka12Key
    }

    @Test
    fun allSevenActiveSchemasResolveExpectedTypesAndCapabilities() {
        data class SchemaCase(
            val id: String,
            val declaredType: String?,
            val expectedType: String,
            val useTwelveKey: Boolean,
            val materializePreedit: Boolean,
            val probeChar: Char,
        )

        val cases = listOf(
            SchemaCase("hakka", "12key", KeyboardLayoutResolver.TYPE_12KEY, true, true, 'a'),
            SchemaCase("rime_ice", "qwerty", KeyboardLayoutResolver.TYPE_QWERTY, false, false, 'a'),
            SchemaCase("double_pinyin_flypy", "qwerty", KeyboardLayoutResolver.TYPE_QWERTY, false, false, 'a'),
            SchemaCase("wubi86", "wubi", KeyboardLayoutResolver.TYPE_WUBI, false, false, 'a'),
            SchemaCase("stroke", "stroke", KeyboardLayoutResolver.TYPE_STROKE, false, true, 'h'),
            SchemaCase("radical_pinyin", "qwerty", KeyboardLayoutResolver.TYPE_QWERTY, false, false, 'a'),
            SchemaCase("ipa_yunlong", "qwerty", KeyboardLayoutResolver.TYPE_QWERTY, false, false, 'a'),
            SchemaCase("bopomofo", "bopomofo", KeyboardLayoutResolver.TYPE_BOPOMOFO, false, false, '1'),
            // 未显式声明 type 时的自动识别
            SchemaCase("rime_ice_t9", null, KeyboardLayoutResolver.TYPE_9KEY, true, true, '2'),
        )

        for (c in cases) {
            val type = KeyboardLayoutResolver.inferSchemaType(c.id, c.declaredType)
            assertEquals("schema=${c.id} type", c.expectedType, type)
            val caps = KeyboardLayoutResolver.capabilitiesOf(type)
            assertEquals("schema=${c.id} useTwelveKey", c.useTwelveKey, caps.useTwelveKeySession)
            assertEquals("schema=${c.id} materializePreedit", c.materializePreedit, caps.materializePreeditFromCandidate)
            assertEquals("schema=${c.id} probeChar", c.probeChar, caps.warmupProbeChar)
        }
    }

    @Test
    fun allEightBuiltinKeyboardsAreStructurallyValidAndHakka12KeyPreservesCore12() {
        val ids = listOf(
            "hakka_12key",
            "letter",
            "pinyin_9key",
            "wubi_qwerty",
            "stroke_9key",
            "bopomofo_kbd",
            "english",
            "number",
        )
        for (id in ids) {
            val spec = BuiltinKeyboardSpecs.byId(id)
            assertEquals(id, spec.id)
            assertTrue("$id must have rows", spec.rows.isNotEmpty())
            spec.rows.forEachIndexed { rIdx, row ->
                assertTrue("$id row $rIdx must not be empty", row.keys.isNotEmpty())
                val sumWeight = row.keys.sumOf { it.weight.toDouble() }
                assertTrue("$id row $rIdx weight sum > 0", sumWeight > 0.0)
            }
            val legacy = spec.toLegacyKeyboardMap()
            assertNotNull("$id legacy map keys", legacy["keys"])
        }

        // 工具键盘必须自动开启 asciiMode = 1
        assertEquals(1, BuiltinKeyboardSpecs.english.asciiMode)
        assertEquals(1, BuiltinKeyboardSpecs.number.asciiMode)

        // 客语 12 键核心 4×3 音素键与黄金对称外框（14 - 18×4 - 14，底行 14/16/36/16/18）
        val hakka = BuiltinKeyboardSpecs.hakka12Key
        assertEquals(4, hakka.rows.size)
        val expectedCore = listOf(
            listOf("nz", "qt", "abc", "def"),
            listOf("ng", "ghi", "kl", "mno"),
            listOf("th", "ps", "vur", "zj"),
        )
        for (r in 0..2) {
            val row = hakka.rows[r].keys
            assertEquals(6, row.size)
            assertEquals(14f, row[0].weight, 0.01f)
            assertEquals(14f, row[5].weight, 0.01f)
            assertEquals(KeyRole.FUNCTIONAL, row[0].role)
            assertEquals(KeyRole.FUNCTIONAL, row[5].role)
            for (c in 0..3) {
                val key = row[c + 1]
                assertEquals(expectedCore[r][c], key.label)
                assertEquals(18f, key.weight, 0.01f)
                assertEquals(KeyRole.PRIMARY, key.role)
                assertTrue("core key ${key.label} must declare atoms", key.atoms.isNotEmpty())
            }
        }
        val bottom = hakka.rows[3].keys
        assertEquals(5, bottom.size)
        assertEquals(listOf(14f, 16f, 36f, 16f, 18f), bottom.map { it.weight })
        assertEquals("Menu", bottom[0].longClick)
        assertEquals(KeyRole.ACCENT, bottom[4].role)
    }

    @Test
    fun nineKeyLongSentencePartialPickAndContinuousPhoneticAdvancement() {
        MultiKeyProfile.active = MultiKeyProfile.Mandarin9Key
        // 真实 9 键句柄映射（模拟雾凇拼音 9 键输入 "wo men zhen de kai xin ya"）
        // A=wxyz, B=mno, C=def, D=ghi, E=jkl, F=abc
        val bindings = mapOf(
            'A' to listOf("w", "x", "y", "z"),
            'B' to listOf("m", "n", "o"),
            'C' to listOf("d", "e", "f"),
            'D' to listOf("g", "h", "i"),
            'E' to listOf("j", "k", "l"),
            'F' to listOf("a", "b", "c"),
            // 故意混入历史/跨键盘重叠句柄 'Z' 含 n/m，验证前向匹配不受污染
            'Z' to listOf("ng", "n", "m"),
        )
        TwelveKeyPreedit.updateTokenBindings(bindings)

        // wo(AB) men(BCB) zhen(ADCB) de(CC) kai(EFD) xin(ADB) ya(AF)
        val fullCode = "ABBCBADCBCCEFDADBAF"
        val session = CompositionSession()
        session.input(fullCode)

        // 1. 先选「我们」（wo men，消费前 5 码 ABBCB）
        assertTrue(session.pick("我们", "wo men", 5, CompositionSession.Origin.PANEL))
        assertEquals("ADCBCCEFDADBAF", session.remaining)
        assertEquals("我们", session.selectedText)

        // 2. 在展开面板连续推进音节：zhen -> de -> kai -> xin -> ya
        assertTrue("confirm zhen", session.confirmPhonetic("zhen", initialOnly = false))
        assertEquals("CCEFDADBAF", session.pending)
        assertEquals(listOf(PhoneticSelection("zhen", "ADCB", false)), session.phonetics)

        assertTrue("confirm de", session.confirmPhonetic("de", initialOnly = false))
        assertEquals("EFDADBAF", session.pending)

        assertTrue("confirm kai", session.confirmPhonetic("kai", initialOnly = false))
        assertEquals("ADBAF", session.pending)

        assertTrue("confirm xin", session.confirmPhonetic("xin", initialOnly = false))
        assertEquals("AF", session.pending)

        assertTrue("confirm ya", session.confirmPhonetic("ya", initialOnly = false))
        assertEquals("", session.pending)
        assertEquals(listOf("zhen", "de", "kai", "xin", "ya"), session.phonetics.map { it.reading })

        // 3. 退格逐层撤回音节确认，最后撤回「我们」还原全码
        assertEquals("ADCBCCEFDADBAF", session.undo()) // 撤回 ya
        assertEquals(4, session.phonetics.size)
        assertEquals("ADCBCCEFDADBAF", session.undo()) // 撤回 xin
        assertEquals("ADCBCCEFDADBAF", session.undo()) // 撤回 kai
        assertEquals("ADCBCCEFDADBAF", session.undo()) // 撤回 de
        assertEquals("ADCBCCEFDADBAF", session.undo()) // 撤回 zhen
        assertTrue(session.phonetics.isEmpty())
        assertEquals(fullCode, session.undo()) // 撤回「我们」
        assertEquals("", session.selectedText)
        assertFalse(session.canUndo)
    }

    @Test
    fun dynamicMultiKeyProfileResolvesAndAdvancesSyllables() {
        val dynamic = MultiKeyProfile.forDynamicKeyboard(
            keyboardId = "custom_14key_test",
            atomSets = listOf(
                listOf("z", "h"),
                listOf("e", "n"),
                listOf("d"),
            ),
        )
        MultiKeyProfile.active = dynamic
        TwelveKeyPreedit.updateTokenBindings(
            mapOf(
                'A' to listOf("z", "h"),
                'B' to listOf("e", "n"),
                'C' to listOf("d"),
            ),
        )
        // zhen = A(z) A(h) B(e) B(n), de = C(d) B(e)
        val session = CompositionSession()
        session.input("AABBCB")
        assertTrue(session.confirmPhonetic("zhen", initialOnly = false))
        assertEquals("CB", session.pending)
        assertTrue(session.confirmPhonetic("de", initialOnly = false))
        assertEquals("", session.pending)
    }

    @Test
    fun builtinThemesAndAestheticMetricsMeetDesignContract() {
        val metrics = ThemeMetrics()
        assertTrue("candidate bar height should be >= 36dp", metrics.candidateHeight >= 36)
        assertTrue("comment text size must be smaller than candidate text size", metrics.commentTextSize < metrics.candidateTextSize)
        assertTrue("corner radius should be >= 8dp", metrics.cornerRadius >= 8f)

        val expectedIds = setOf("default", "dark", "classic", "sakura", "matcha", "md3")
        val builtinMap = ThemeTokens.builtinSchemes()
        assertEquals(expectedIds, builtinMap.keys)

        for (scheme in builtinMap.values) {
            val tokens = ThemeTokens.compile(scheme, metrics)
            // 严禁键帽顶部白边回归
            assertEquals("scheme=${scheme.id} must have zero top white stroke", Color.TRANSPARENT, tokens.keyTopHighlight)
            // 浅色主题自动深色派生必须输出暗底浅字
            if (!tokens.isDark) {
                val derivedDark = ThemeTokens.deriveDarkPalette(scheme.palette)
                val darkTokens = ThemeTokens.compile(scheme.copy(palette = derivedDark), metrics)
                assertTrue("derived dark for ${scheme.id} must be dark", darkTokens.isDark)
                assertEquals(Color.TRANSPARENT, darkTokens.keyTopHighlight)
            }
        }
    }
}
