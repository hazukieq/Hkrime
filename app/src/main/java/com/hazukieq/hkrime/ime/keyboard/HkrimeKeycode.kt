package com.hazukieq.hkrime.ime.keyboard

import com.hazukieq.hkrime.core.Hkrime
import com.hazukieq.hkrime.ime.enums.Keycode
import timber.log.Timber

object HkrimeKeycode {
    private val rimeKeycode = HashMap<Int, Int>()

    @JvmStatic
    fun get(): HkrimeKeycode = this

    fun getRimeCode(code: Int): Int =
        rimeKeycode.getOrPut(code) { rimeCode(code) }

    // KeyEvent keycode -> Keycode 枚举名 -> librime keycode 映射
    // https://github.com/rime/librime/blob/99e269c8eb251deddbad9b0d2c4d965b228f8006/src/rime/key_table.cc
    @JvmStatic
    fun rimeCode(code: Int): Int {
        return if (code in 0 until Keycode.values().size) {
            val s = Keycode.keyNameOf(code)
            Hkrime.get_keycode_by_name(s)
        } else {
            Timber.w("code=%s", code)
            0
        }
    }
}
