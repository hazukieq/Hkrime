package com.hazukieq.hkrime.util

import android.graphics.Typeface
import android.graphics.fonts.Font
import android.graphics.fonts.FontFamily
import android.os.Build
import com.hazukieq.hkrime.data.DataManager
import timber.log.Timber
import java.io.File

/**
 * 外部大字集回退字體鏈（按需加載 `/sdcard/hkrime/fonts/`，不內置進 APK）。
 *
 * Android 10+ (API 29+) 通過 [Typeface.CustomFallbackBuilder] 構建多字體回退鏈：
 * 1. 若主題指定了主字體檔案，優先作為主字體；否則優先掛載系統無襯線/系統 CJK 字體保持日常常用字觀感；
 * 2. 依序追加外部目錄中的大字集擴展字體（優先 `PlangothicP1` → `PlangothicP2` → 其它 `.ttf`/`.otf`）；
 * 3. 最後兜底系統 `sans-serif`（Emoji / 符號 / 拉丁 / IPA）。
 *
 * 若外部 `fonts/` 目錄為空，直接回退 `Typeface.DEFAULT`，零額外開銷。
 */
object FontFallback {

    private val SYSTEM_PRIMARY_CANDIDATES = listOf(
        "/system/fonts/Roboto-Regular.ttf",
        "/system/fonts/NotoSansCJK-Regular.ttc",
    )

    @Volatile
    private var cachedSig: String? = null

    @Volatile
    private var cachedTypeface: Typeface? = null

    @JvmStatic
    fun resolve(explicitFontName: String?): Typeface {
        val fontsDir = File(DataManager.getDataDir("fonts"))
        val explicitFile = explicitFontName
            ?.takeIf { it.isNotBlank() }
            ?.let { File(fontsDir, it) }
            ?.takeIf { it.isFile && it.canRead() }

        val extras = listExternalFonts(fontsDir, exclude = explicitFile)
        if (explicitFile == null && extras.isEmpty()) {
            return Typeface.DEFAULT
        }
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            val target = explicitFile ?: extras.firstOrNull() ?: return Typeface.DEFAULT
            return runCatching { Typeface.createFromFile(target) }.getOrDefault(Typeface.DEFAULT)
        }

        val sig = buildSignature(explicitFile, extras)
        if (sig == cachedSig) {
            cachedTypeface?.let { return it }
        }

        val built = buildFallbackTypeface(explicitFile, extras)
        cachedSig = sig
        cachedTypeface = built
        return built
    }

    @JvmStatic
    fun invalidate() {
        cachedSig = null
        cachedTypeface = null
    }

    private fun listExternalFonts(dir: File, exclude: File?): List<File> {
        if (!dir.isDirectory) return emptyList()
        val files = dir.listFiles { f ->
            if (!f.isFile || !f.canRead()) return@listFiles false
            if (exclude != null && f.absolutePath == exclude.absolutePath) return@listFiles false
            val lower = f.name.lowercase()
            lower.endsWith(".ttf") || lower.endsWith(".otf") || lower.endsWith(".ttc")
        } ?: return emptyList()
        // PlangothicP1 優先於 PlangothicP2，其餘按檔名排序
        return files.sortedWith(
            compareBy<File> { fontPriority(it.name) }.thenBy { it.name.lowercase() },
        )
    }

    private fun fontPriority(name: String): Int {
        val lower = name.lowercase()
        return when {
            "plangothicp1" in lower -> 0
            "plangothicp2" in lower -> 1
            "plangothic" in lower -> 2
            else -> 10
        }
    }

    private fun buildSignature(explicit: File?, extras: List<File>): String = buildString {
        if (explicit != null) {
            append(explicit.name).append(':').append(explicit.length()).append(':').append(explicit.lastModified()).append('|')
        }
        extras.forEach { f ->
            append(f.name).append(':').append(f.length()).append(':').append(f.lastModified()).append(';')
        }
    }

    private fun buildFallbackTypeface(explicit: File?, extras: List<File>): Typeface {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return Typeface.DEFAULT
        val families = ArrayList<FontFamily>(extras.size + 3)

        fun tryAddFont(file: File) {
            runCatching {
                val font = Font.Builder(file).build()
                families.add(FontFamily.Builder(font).build())
            }.onFailure {
                Timber.w(it, "FontFallback: skip unreadable font %s", file.name)
            }
        }

        if (explicit != null) {
            tryAddFont(explicit)
        } else {
            // 保留系統日常無襯線與基本 CJK，缺字再自動落到 PlangothicP1 / P2
            for (sysPath in SYSTEM_PRIMARY_CANDIDATES) {
                val sysFile = File(sysPath)
                if (sysFile.isFile && sysFile.canRead()) {
                    tryAddFont(sysFile)
                }
            }
        }
        extras.forEach(::tryAddFont)

        if (families.isEmpty()) return Typeface.DEFAULT
        return runCatching {
            val builder = Typeface.CustomFallbackBuilder(families.first())
            for (i in 1 until families.size) {
                builder.addCustomFallback(families[i])
            }
            builder.setSystemFallback("sans-serif")
            builder.build()
        }.getOrElse {
            Timber.w(it, "FontFallback: CustomFallbackBuilder failed")
            Typeface.DEFAULT
        }
    }
}
