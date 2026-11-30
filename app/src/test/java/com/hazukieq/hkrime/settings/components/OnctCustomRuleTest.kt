package com.hazukieq.hkrime.settings.components

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class OnctCustomRuleTest {
    @Test
    fun parseSerializeAndDeduplicate() {
        val rules = OnctCustomRule.parseList("~f=h, @t=k ; ~ht>th\n@gn>ng, ~f=h, invalid, ~a=a")
        assertEquals(4, rules.size)
        assertEquals("~f=h,@t=k,~ht>th,@gn>ng", OnctCustomRule.serializeList(rules))
        assertEquals("声母模糊：f ↔ h", rules[0].displayLabel())
        assertEquals("韵尾模糊：-t ↔ -k", rules[1].displayLabel())
        assertEquals("声母纠错：ht → th", rules[2].displayLabel())
        assertEquals("韵尾纠错：gn → ng", rules[3].displayLabel())
    }

    @Test
    fun rejectInvalidTokens() {
        assertNull(OnctCustomRule.parseSingle("f=h"))
        assertNull(OnctCustomRule.parseSingle("~1=2"))
        assertNull(OnctCustomRule.parseSingle("~n=n"))
        assertNull(OnctCustomRule.parseSingle("@abcde=k"))
    }

    @Test
    fun enforceMaxRulesCap() {
        val spec = "@m=n,@p=t,@n=ng,@t=k,@p=k,@m=ng,~f=h,~n=l"
        val rules = OnctCustomRule.parseList(spec)
        assertEquals(OnctCustomRule.MAX_RULES, rules.size)
        assertEquals("@m=n,@p=t,@n=ng,@t=k,@p=k,@m=ng", OnctCustomRule.serializeList(rules))
    }
}
