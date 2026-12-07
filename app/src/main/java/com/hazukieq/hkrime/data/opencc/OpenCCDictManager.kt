package com.hazukieq.hkrime.data.opencc

import com.hazukieq.hkrime.data.DataManager
import com.hazukieq.hkrime.data.opencc.dict.Dictionary
import com.hazukieq.hkrime.data.opencc.dict.OpenCCDictionary
import com.hazukieq.hkrime.data.opencc.dict.TextDictionary
import timber.log.Timber
import java.io.File
import kotlin.system.measureTimeMillis

object OpenCCDictManager {
    init {
        System.loadLibrary("rime_jni")
    }

    private val openccDictDir = File(
        DataManager.getDataDir("opencc")
    ).also { it.mkdirs() }

    fun dictionaries(): List<Dictionary> = openccDictDir
        .listFiles()
        ?.mapNotNull { Dictionary.new(it) }
        ?.toList() ?: listOf()

    /**
     * Convert internal text dict to opencc format
     */
    @JvmStatic
    fun internalDeploy() {
        for (d in dictionaries()) {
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
