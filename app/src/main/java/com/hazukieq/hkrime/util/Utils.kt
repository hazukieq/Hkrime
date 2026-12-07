package com.hazukieq.hkrime.util

import android.content.Context
import com.hazukieq.hkrime.TrimeApplication

val appContext: Context get() = TrimeApplication.getInstance().applicationContext

@Suppress("NOTHING_TO_INLINE")
inline fun CharSequence.startsWithAsciiChar(): Boolean {
    val firstCodePoint = this.toString().codePointAt(0)
    return firstCodePoint in 0x20 until 0x80
}
