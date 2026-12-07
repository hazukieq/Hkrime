package com.hazukieq.hkrime.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ThemeDefaultsTest {

    @Test
    fun systemStyleDefaultsContainBaselineKeys() {
        val defaults = ThemeDefaults.systemStyleDefaults()
        assertEquals("zh_CN", defaults["locale"])
        assertEquals(true, defaults["reset_ascii_mode"])
        assertNotNull(defaults["enter_labels"])
    }

    @Test
    fun defaultFallbackColorsContainNoCycles() {
        val chain = ThemeDefaults.defaultFallbackColors()
        assertTrue(chain.isNotEmpty())
        for (start in chain.keys) {
            val visited = HashSet<String>()
            var cur: String? = start
            while (cur != null && chain.containsKey(cur)) {
                assertFalse("Cycle detected at $cur", cur in visited)
                visited.add(cur)
                cur = chain[cur]
            }
        }
    }
}
