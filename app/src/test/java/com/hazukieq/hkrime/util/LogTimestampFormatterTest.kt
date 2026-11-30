package com.hazukieq.hkrime.util

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import org.junit.Assert.assertEquals
import org.junit.Test

class LogTimestampFormatterTest {
    @Test fun preservesMillisecondsAcrossSecondAndDayBoundaries() {
        val formatter = LogTimestampFormatter()
        val expected = SimpleDateFormat("MM-dd HH:mm:ss.SSS", Locale.US)
        // 同秒、換秒、跨日和時鐘回退都必須與原日誌格式一致。
        for (time in listOf(1795967999999L, 1795968000000L, 1795968000001L,
            1795968000009L, 1795968000010L, 1795968000099L, 1795968000100L,
            1795967999999L, -1L, 0L)) {
            assertEquals(expected.format(Date(time)), formatter.format(time))
        }
    }

    @Test fun concurrentWritersKeepTheirOwnTimestamps() {
        val formatter = LogTimestampFormatter()
        val executor = Executors.newFixedThreadPool(4)
        try {
            val tasks = (0 until 4).map { writer -> Callable {
                val expected = SimpleDateFormat("MM-dd HH:mm:ss.SSS", Locale.US)
                repeat(2000) { index ->
                    val time = 1795968000000L + writer * 1000 + index % 1000
                    assertEquals(expected.format(Date(time)), formatter.format(time))
                }
            } }
            executor.invokeAll(tasks).forEach { it.get() }
        } finally {
            executor.shutdownNow()
        }
    }
}
