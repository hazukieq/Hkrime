package com.hazukieq.hkrime.util

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** 每秒只格式化一次日期；按鍵線程上的每條日誌只補三位毫秒。 */
internal class LogTimestampFormatter {
    private val format = SimpleDateFormat("MM-dd HH:mm:ss.", Locale.US)
    private var cachedSecond = Long.MIN_VALUE
    private var prefix = ""

    // LogFileTree 同時接收主線程與引擎後台日誌；DateFormat 本身非線程安全。
    @Synchronized
    fun format(epochMillis: Long): String {
        val millis = ((epochMillis % 1000 + 1000) % 1000).toInt()
        val second = (epochMillis - millis) / 1000
        if (second != cachedSecond) {
            prefix = format.format(Date(epochMillis))
            cachedSecond = second
        }
        return buildString(18) {
            append(prefix)
            append(('0'.code + millis / 100).toChar())
            append(('0'.code + millis / 10 % 10).toChar())
            append(('0'.code + millis % 10).toChar())
        }
    }
}
