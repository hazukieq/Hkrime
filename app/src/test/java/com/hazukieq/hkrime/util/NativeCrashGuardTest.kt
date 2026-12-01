package com.hazukieq.hkrime.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class NativeCrashGuardTest {
    @get:Rule
    val tempDir = TemporaryFolder()

    @Test
    fun noMarkerMeansNoRecoveryAction() {
        val action = NativeCrashGuard.evaluate(
            userDataDir = tempDir.root,
            nowMs = 100_000L,
            lastCrashMs = 0L,
            lastStreak = 0,
        )
        assertFalse(action.detected)
    }

    @Test
    fun firstCrashDeletesMarkerAndRequestsSafeSchemaFallback() {
        val marker = File(tempDir.root, NativeCrashGuard.MARKER_REL_PATH)
        marker.parentFile?.mkdirs()
        marker.writeText("sig=11\n")

        val action = NativeCrashGuard.evaluate(
            userDataDir = tempDir.root,
            nowMs = 100_000L,
            lastCrashMs = 0L,
            lastStreak = 0,
        )
        assertTrue(action.detected)
        assertEquals("sig=11", action.signalInfo)
        assertEquals(1, action.streak)
        assertTrue(action.switchToSafeSchema)
        assertFalse(action.enableSafeAsciiMode)
        assertFalse("檢測後應立即刪除標記文件", marker.exists())
    }

    @Test
    fun consecutiveCrashWithinWindowEscalatesToSafeAsciiMode() {
        val marker = File(tempDir.root, NativeCrashGuard.MARKER_REL_PATH)
        marker.parentFile?.mkdirs()
        marker.writeText("sig=6\n")

        val action = NativeCrashGuard.evaluate(
            userDataDir = tempDir.root,
            nowMs = 110_000L,
            lastCrashMs = 100_000L,
            lastStreak = 1,
        )
        assertTrue(action.detected)
        assertEquals("sig=6", action.signalInfo)
        assertEquals(2, action.streak)
        assertTrue(action.switchToSafeSchema)
        assertTrue(action.enableSafeAsciiMode)
    }
}
