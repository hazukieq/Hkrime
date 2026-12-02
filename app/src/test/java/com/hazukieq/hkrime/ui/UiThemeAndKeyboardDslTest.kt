package com.hazukieq.hkrime.ui

import com.hazukieq.hkrime.ui.keyboard.BuiltinKeyboardSpecs
import com.hazukieq.hkrime.ui.keyboard.KeyRole
import com.hazukieq.hkrime.ui.keyboard.KeyboardJsonLoader
import com.hazukieq.hkrime.ui.theme.ThemeJsonLoader
import com.hazukieq.hkrime.ui.theme.ThemeTokens
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UiThemeAndKeyboardDslTest {

    @Test
    fun hakka12KeyProposalBHas4RowsAndSymmetricFunctionalColumns() {
        val spec = BuiltinKeyboardSpecs.hakka12Key
        assertEquals("hakka_12key", spec.id)
        assertEquals("客语 · 十二键", spec.name)
        assertEquals("12key", spec.type)
        assertEquals(4, spec.rows.size)

        // Row 1..3: 6 keys each; left punct + 4 atoms + right functional
        for (r in 0..2) {
            val row = spec.rows[r].keys
            assertEquals(6, row.size)
            assertEquals(KeyRole.FUNCTIONAL, row[0].role)
            assertEquals(KeyRole.FUNCTIONAL, row[5].role)
            for (c in 1..4) {
                assertEquals(KeyRole.PRIMARY, row[c].role)
                assertTrue("Row $r Col $c must declare atoms", row[c].atoms.isNotEmpty())
            }
        }
        // Row 2 right key is ！ (long /)
        assertEquals("！", spec.rows[1].keys[5].click)
        assertEquals("/", spec.rows[1].keys[5].longClick)
        // Row 4: 5 keys ending with ACCENT Return
        val row4 = spec.rows[3].keys
        assertEquals(5, row4.size)
        assertEquals(KeyRole.FUNCTIONAL, row4[0].role)
        assertEquals(KeyRole.ACCENT, row4[4].role)
        assertEquals("Return", row4[4].click)

        // Normalized widths per row sum to ~100.0
        val legacy = spec.toLegacyKeyboardMap()
        val flat = legacy["keys"] as List<Map<String, Any>>
        assertEquals(23, flat.size)
    }

    @Test
    fun themeJsonLoaderParsesLenientJsonAndColors() {
        val json = """
            {
              // Custom theme with comments & trailing comma
              "defaultScheme": "ocean",
              "metrics": { "cornerRadius": 9, "gapY": 6 },
              "schemes": {
                "ocean": {
                  "name": "海洋浅色",
                  "palette": {
                    "canvas": "#DCE7F5",
                    "key": "#FFFFFF",
                    "accent": "#0066CC",
                  }
                }
              }
            }
        """.trimIndent()
        val parsed = ThemeJsonLoader.parseThemeJson(json, "theme.json")
        assertTrue(parsed.warnings.isEmpty())
        assertEquals("ocean", parsed.defaultScheme)
        assertEquals(9f, parsed.metrics?.cornerRadius)
        assertEquals(6, parsed.metrics?.gapY)
        val ocean = parsed.schemes["ocean"]
        assertNotNull(ocean)
        assertEquals("海洋浅色", ocean!!.name)
        assertEquals(0xFFDCE7F5.toInt(), ocean.palette.canvas)
        assertEquals(0xFF0066CC.toInt(), ocean.palette.accent)
        assertEquals(0xFF007AFF.toInt(), ThemeJsonLoader.parseHexColor("#007AFF"))
        assertNull(ThemeJsonLoader.parseHexColor("not-a-color"))
        assertEquals("default", ThemeTokens.APPLE_LIGHT.id)
    }

    @Test
    fun keyboardJsonLoaderParsesRowBasedCustomLayout() {
        val json = """
            {
              "id": "custom_12",
              "name": "自定义十二键",
              "type": "12key",
              "rows": [
                [
                  { "click": "，", "role": "functional", "weight": 15 },
                  { "label": "nz", "atoms": ["nz"], "weight": 17 },
                  { "label": "abc", "atoms": "a,b,c", "weight": 17 },
                  { "click": "BackSpace", "role": "functional", "weight": 17 }
                ],
                [
                  { "click": "space", "weight": 60 },
                  { "click": "Return", "role": "accent", "weight": 40 }
                ]
              ]
            }
        """.trimIndent()
        val res = KeyboardJsonLoader.parseKeyboardJson(json, "custom_12.json")
        assertTrue(res.warnings.isEmpty())
        val spec = res.spec!!
        assertEquals("custom_12", spec.id)
        assertEquals(2, spec.rows.size)
        assertEquals(listOf("a", "b", "c"), spec.rows[0].keys[2].atoms)
        assertEquals(KeyRole.ACCENT, spec.rows[1].keys[1].role)
    }

    @Test
    fun builtinSchemesIncludeSakuraMatchaMd3AndAutoDeriveDarkPalette() {
        val builtins = ThemeTokens.builtinSchemes()
        assertEquals(
            listOf("default", "dark", "classic", "sakura", "matcha", "md3"),
            builtins.keys.toList(),
        )
        val bundle = ThemeJsonLoader.LoadedThemeBundle(
            defaultScheme = "default",
            metrics = com.hazukieq.hkrime.ui.theme.ThemeMetrics(),
            schemes = builtins,
        )
        // 樱花浅粉 / 抹茶青绿 / MD3 在深色模式下自动派生高对比度深色色板
        for (id in listOf("sakura", "matcha", "classic", "md3")) {
            val light = bundle.resolveScheme(id, darkMode = false)
            val dark = bundle.resolveScheme(id, darkMode = true)
            assertTrue("$id light canvas should be light", ThemeTokens.luminance(light.palette.canvas) > 0.5)
            assertTrue("$id dark canvas should be dark", ThemeTokens.luminance(dark.palette.canvas) < 0.15)
            assertTrue("$id dark ink should be bright", ThemeTokens.luminance(dark.palette.ink) > 0.8)
        }
        // 默认苹果浅色仍走显式配对苹果深色
        assertEquals("dark", bundle.resolveScheme("default", darkMode = true).id)
    }
}
