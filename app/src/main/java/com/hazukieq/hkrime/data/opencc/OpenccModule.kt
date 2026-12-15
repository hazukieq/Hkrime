package com.hazukieq.hkrime.data.opencc

import com.hazukieq.hkrime.core.Rime
import com.hazukieq.hkrime.data.AppPrefs
import com.hazukieq.hkrime.data.DataManager
import timber.log.Timber
import java.io.File

/**
 * Android 側 OpenCC 按需模組門面（與 [Rime] 核心解耦）：
 * - 默認關閉（[AppPrefs.Other.openccEnabled] = false），啟動與部署期零磁盤 I/O、零詞典掃描；
 * - 僅在用戶/調用方按需啟用時才加載 [OpenCCDictManager] 並執行詞典編譯或文本轉換。
 * （注：librime 方案 YAML 內顯式聲明的原生 `simplifier` 濾鏡仍由引擎按需加載，不受影響。）
 */
object OpenccModule {

    @JvmStatic
    fun isEnabled(): Boolean =
        runCatching { AppPrefs.defaultInstance().other.openccEnabled }.getOrDefault(false)

    @JvmStatic
    fun setEnabled(enabled: Boolean) {
        runCatching { AppPrefs.defaultInstance().other.openccEnabled = enabled }
    }

    @JvmStatic
    fun version(): String =
        runCatching { Rime.get_opencc_version() }.getOrDefault("")

    @JvmStatic
    fun convert(line: String?, configName: String?): String? {
        if (!isEnabled() || line.isNullOrEmpty() || configName.isNullOrEmpty()) {
            return line
        }
        val f = File(DataManager.getDataDir("opencc"), configName)
        if (!f.exists()) return line
        return runCatching { Rime.opencc_convert(line, f.absolutePath) }
            .onFailure { Timber.w(it, "OpenccModule.convert failed: %s", configName) }
            .getOrDefault(line)
    }

    /** 僅在 OpenCC 模組啟用時按需執行文本詞典到 `.ocd2` 的部署轉換。 */
    @JvmStatic
    fun deployIfEnabled() {
        if (!isEnabled()) return
        runCatching { OpenCCDictManager.internalDeploy() }
            .onFailure { Timber.w(it, "OpenccModule.deployIfEnabled failed") }
    }
}
