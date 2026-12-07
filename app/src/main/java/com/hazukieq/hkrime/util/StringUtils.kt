package com.hazukieq.hkrime.util

import android.view.KeyEvent

object StringUtils {
    private const val SECTION_DIVIDER = ",.?!~:，。：～？！…\t\r\n\\/"

    fun findNextSection(str: CharSequence?, start: Int): Int {
        if (str != null) {
            var i = Math.max(0, start)
            if (i < str.length) {
                var c = str[i]
                var judge =
                    if (SECTION_DIVIDER.indexOf(c) < 0) true else false
                while (i < str.length) {
                    c = str[i]
                    if (SECTION_DIVIDER.indexOf(c) < 0) judge =
                        true else if (judge) {
                        return i
                    }
                    i++
                }
            }
        }
        return str!!.length
    }

    fun findPrevSection(str: CharSequence?, start: Int): Int {
        if (str != null) {
            var i = Math.min(start, str.length) - 1
            if (i >= 0) {
                var c = str[i]
                var judge =
                    if (SECTION_DIVIDER.indexOf(c) < 0) true else false
                while (i >= 0) {
                    c = str[i]
                    if (SECTION_DIVIDER.indexOf(c) < 0) judge =
                        true else if (judge) {
                        return i
                    }
                    i--
                }
            }
        }
        return 0
    }

    @JvmStatic
    fun String.replace(rules: Array<String>): String {
        var s = this
        for (r in rules) {
            s = s.replace(r.toRegex(), "")
            if (s.isEmpty()) return ""
        }
        return s
    }

    @JvmStatic
    fun String.mismatch(rules: Array<String>): Boolean {
        if (this.isEmpty()) return false
        for (r in rules) {
            if (this.matches(r.toRegex())) return false
        }
        return true
    }
}
