package com.hazukieq.hkrime.util

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import com.hazukieq.hkrime.core.Hkrime
import timber.log.Timber
import java.io.File

/**
 * Native JNI `.so` 崩潰絕對兜底（零平時開銷，不時刻監測）：
 * - 僅在 [com.hazukieq.hkrime.ime.core.Trime.onCreate] 啟動時檢查一次 `<userDataDir>/logs/.native_crash`；
 * - 若上一進程因 SIGSEGV/SIGABRT/SIGBUS/SIGFPE 崩潰，Native 信號哨兵已寫入該標記文件；
 * - 本層立即清除標記、自動切回安全默認方案（防壞方案死循環假死），並 Toast 提示用戶已自動恢復或建議重啟 App；
 * - 若 30 秒內連續崩潰 >= 2 次，自動切至英文直出模式（ascii_mode）保底可打字。
 */
object NativeCrashGuard {
    private const val PREF_NAME = "native_crash_guard"
    private const val KEY_LAST_CRASH_MS = "last_crash_ms"
    private const val KEY_CRASH_STREAK = "crash_streak"
    private const val STREAK_WINDOW_MS = 30_000L
    private const val SAFE_FALLBACK_SCHEMA = "hakka"
    internal const val MARKER_REL_PATH = "logs/.native_crash"

    data class RecoveryAction(
        val detected: Boolean,
        val signalInfo: String = "",
        val streak: Int = 0,
        val switchToSafeSchema: Boolean = false,
        val enableSafeAsciiMode: Boolean = false,
    )

    /** 純邏輯判定：檢測標記文件並計算恢復策略（便於 JVM 單測）。 */
    internal fun evaluate(
        userDataDir: File,
        nowMs: Long,
        lastCrashMs: Long,
        lastStreak: Int,
    ): RecoveryAction {
        val marker = File(userDataDir, MARKER_REL_PATH)
        if (!marker.exists()) return RecoveryAction(detected = false)
        val info = runCatching { marker.readText().trim() }.getOrDefault("unknown")
        runCatching { marker.delete() }
        val streak = if (lastCrashMs > 0L && (nowMs - lastCrashMs) in 0..STREAK_WINDOW_MS) {
            lastStreak + 1
        } else {
            1
        }
        return RecoveryAction(
            detected = true,
            signalInfo = info,
            streak = streak,
            switchToSafeSchema = true,
            enableSafeAsciiMode = streak >= 2,
        )
    }

    /** 在 Trime.onCreate() 調用一次；平時無標記文件時僅一次 File.exists()，零持續監測開銷。 */
    @JvmStatic
    fun checkAndRecover(context: Context, userDataDirPath: String?) {
        if (userDataDirPath.isNullOrBlank()) return
        val prefs = context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        val now = System.currentTimeMillis()
        val action = evaluate(
            userDataDir = File(userDataDirPath),
            nowMs = now,
            lastCrashMs = prefs.getLong(KEY_LAST_CRASH_MS, 0L),
            lastStreak = prefs.getInt(KEY_CRASH_STREAK, 0),
        )
        if (!action.detected) return

        prefs.edit()
            .putLong(KEY_LAST_CRASH_MS, now)
            .putInt(KEY_CRASH_STREAK, action.streak)
            .apply()

        Timber.e(
            "native_crash_guard: recovered from previous JNI crash (%s, streak=%d)",
            action.signalInfo,
            action.streak,
        )

        val handler = Handler(Looper.getMainLooper())
        applyRecoveryWhenReady(context.applicationContext, handler, action, attemptsLeft = 15)
    }

    /**
     * 等待 Hkrime 引擎完成初始化與 schema 加載後再執行安全回退，
     * 避免在維護/啟動窗口（curSchema == ".default"）搶跑 selectSchema 導致 SchemaSpecValidator 誤報。
     */
    private fun applyRecoveryWhenReady(
        appContext: Context,
        handler: Handler,
        action: RecoveryAction,
        attemptsLeft: Int,
    ) {
        handler.post {
            val deferred = runCatching {
                if (Hkrime.isMaintenancePending()) {
                    true
                } else {
                    synchronized(Hkrime.ENGINE_LOCK) {
                        val curSchema = Hkrime.getSchemaId()
                        if (curSchema.isNullOrBlank() || curSchema == ".default") {
                            true
                        } else {
                            if (action.switchToSafeSchema && curSchema != SAFE_FALLBACK_SCHEMA) {
                                Timber.w(
                                    "native_crash_guard: fallback schema %s -> %s",
                                    curSchema,
                                    SAFE_FALLBACK_SCHEMA,
                                )
                                Hkrime.selectSchema(SAFE_FALLBACK_SCHEMA)
                            }
                            if (action.enableSafeAsciiMode) {
                                Hkrime.setOption("ascii_mode", true)
                            }
                            false
                        }
                    }
                }
            }.onFailure {
                Timber.e(it, "native_crash_guard: engine fallback failed")
            }.getOrDefault(false)

            if (deferred && attemptsLeft > 1) {
                handler.postDelayed(
                    { applyRecoveryWhenReady(appContext, handler, action, attemptsLeft - 1) },
                    150L,
                )
                return@post
            }
            if (deferred) {
                Timber.w("native_crash_guard: engine still initializing after wait, skipped schema fallback")
            }

            val msg = if (action.enableSafeAsciiMode) {
                "输入法引擎连续异常，已切至英文安全模式，请重启应用或检查方案"
            } else {
                "检测到输入法引擎异常，已自动恢复（如仍异常请重启应用）"
            }
            runCatching {
                Toast.makeText(appContext, msg, Toast.LENGTH_LONG).show()
            }
        }
    }
}
