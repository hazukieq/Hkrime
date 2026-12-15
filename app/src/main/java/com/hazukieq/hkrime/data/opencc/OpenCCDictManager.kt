package com.hazukieq.hkrime.data.opencc

import com.hazukieq.hkrime.data.DataManager
import com.hazukieq.hkrime.data.opencc.dict.Dictionary
import com.hazukieq.hkrime.data.opencc.dict.OpenCCDictionary
import com.hazukieq.hkrime.data.opencc.dict.TextDictionary
import timber.log.Timber
import java.io.File
import kotlin.system.measureTimeMillis

object OpenCCDictManager {
    @Volatile
    private var nativeLoaded = false

    private fun ensureNativeLoaded() {
        if (!nativeLoaded) {
            synchronized(this) {
                if (!nativeLoaded) {
                    System.loadLibrary("rime_jni")
                    nativeLoaded = true
                }
            }
        }
    }

    private val openccDictDir: File by lazy {
        File(DataManager.getDataDir("opencc")).also { it.mkdirs() }
    }

    fun dictionaries(): List<Dictionary> {
        val dir = File(DataManager.getDataDir("opencc"))
        if (!dir.exists()) return emptyList()
        return dir.listFiles()
            ?.mapNotNull { Dictionary.new(it) }
            ?.toList() ?: emptyList()
    }

    /**
     * Convert internal text dict to opencc format (called on demand via [OpenccModule.deployIfEnabled]).
     */
    @JvmStatic
    fun internalDeploy() {
        val dicts = dictionaries()
        if (dicts.none { it is TextDictionary }) return
        ensureNativeLoaded()
        openccDictDir // ensure dir exists
        for (d in dicts) {
            if (d is TextDictionary) {
                val result: OpenCCDictionary
                measureTimeMillis {
                    result = d.toOpenCCDictionary()
                }.also { Timber.d("Took $it to convert to $result") }
            }
        }
    }

    @JvmStatic
    external fun openccDictConv(src: String, dest: String, mode: Boolean)

    const val MODE_BIN_TO_TXT = true // OCD2 to TXT
    const val MODE_TXT_TO_BIN = false // TXT to OCD2
}
