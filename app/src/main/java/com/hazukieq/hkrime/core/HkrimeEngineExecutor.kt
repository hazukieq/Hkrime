package com.hazukieq.hkrime.core

import android.os.Process
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.asCoroutineDispatcher
import java.util.concurrent.Executors

/**
 * 專用於 Hkrime 引擎初始化與後台枚舉的單一串行高優先級工作線程（對齊 Fcitx5-Android / Gboard 解耦架構）：
 * - 將冷啟動引擎初始化（`Hkrime.get` / `mmap(.klm)` / 方案加載）從主線程剝離，讓鍵盤窗口先在 <50ms 內秒彈出；
 * - 將 `MultiKeyController` 的候選枚舉與快照構建固定在單一串行線程上，徹底消除多線程並發搶鎖與線程切換抖動。
 */
object HkrimeEngineExecutor {
    private val executor = Executors.newSingleThreadExecutor { runnable ->
        Thread({
            runCatching { Process.setThreadPriority(Process.THREAD_PRIORITY_DISPLAY) }
            runnable.run()
        }, "hkrime-engine").apply {
            isDaemon = true
        }
    }

    @JvmStatic
    val dispatcher: CoroutineDispatcher = executor.asCoroutineDispatcher()

    @JvmStatic
    fun post(task: Runnable) {
        executor.execute(task)
    }
}
