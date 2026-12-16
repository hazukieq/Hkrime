package com.hazukieq.hkrime.core

/** Packed JNI records keep their engine order and all optional metadata fields. */
object PackedCandidates {
    @JvmStatic
    fun parse(packed: String?): List<Array<String>> {
        val rows = ArrayList<Array<String>>()
        if (packed == null) return rows
        var start = 0
        while (start < packed.length) {
            val end = packed.indexOf('\u0002', start)
            if (end < 0) break
            val fields = packed.substring(start, end).split("\u0001").toTypedArray()
            if (fields.size < 2) break
            rows.add(fields)
            start = end + 1
        }
        return rows
    }
}
