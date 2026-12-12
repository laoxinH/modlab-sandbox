package com.modlab.sandbox.core.model

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class XposedLogModelsTest {
    @Test
    fun `XposedLogLevel defines expected Android priorities and short labels`() {
        assertEquals(2, XposedLogLevel.VERBOSE.androidPriority)
        assertEquals("V", XposedLogLevel.VERBOSE.shortLabel)

        assertEquals(3, XposedLogLevel.DEBUG.androidPriority)
        assertEquals("D", XposedLogLevel.DEBUG.shortLabel)

        assertEquals(4, XposedLogLevel.INFO.androidPriority)
        assertEquals("I", XposedLogLevel.INFO.shortLabel)

        assertEquals(5, XposedLogLevel.WARN.androidPriority)
        assertEquals("W", XposedLogLevel.WARN.shortLabel)

        assertEquals(6, XposedLogLevel.ERROR.androidPriority)
        assertEquals("E", XposedLogLevel.ERROR.shortLabel)
    }

    @Test
    fun `fromAndroidPriority maps boundary and nominal priorities accurately`() {
        assertEquals(XposedLogLevel.VERBOSE, XposedLogLevel.fromAndroidPriority(Int.MIN_VALUE))
        assertEquals(XposedLogLevel.VERBOSE, XposedLogLevel.fromAndroidPriority(0))
        assertEquals(XposedLogLevel.VERBOSE, XposedLogLevel.fromAndroidPriority(1))
        assertEquals(XposedLogLevel.VERBOSE, XposedLogLevel.fromAndroidPriority(2))
        assertEquals(XposedLogLevel.DEBUG, XposedLogLevel.fromAndroidPriority(3))
        assertEquals(XposedLogLevel.INFO, XposedLogLevel.fromAndroidPriority(4))
        assertEquals(XposedLogLevel.WARN, XposedLogLevel.fromAndroidPriority(5))
        assertEquals(XposedLogLevel.ERROR, XposedLogLevel.fromAndroidPriority(6))
        assertEquals(XposedLogLevel.ERROR, XposedLogLevel.fromAndroidPriority(7))
        assertEquals(XposedLogLevel.ERROR, XposedLogLevel.fromAndroidPriority(Int.MAX_VALUE))
    }

    @Test
    fun `XposedLogEntry preserves defaults and populated fields`() {
        val minimal = XposedLogEntry(
            id = 10L,
            timestampMs = 1_700_000_000_123L,
            level = XposedLogLevel.INFO,
            modulePackage = "com.example.xposed.demo",
            targetPackage = "com.example.guest",
            tag = "DemoHook",
            message = "hook attached",
        )
        assertEquals(10L, minimal.id)
        assertEquals(1_700_000_000_123L, minimal.timestampMs)
        assertEquals(XposedLogLevel.INFO, minimal.level)
        assertEquals("com.example.xposed.demo", minimal.modulePackage)
        assertEquals("com.example.guest", minimal.targetPackage)
        assertEquals(VirtualApp.DEFAULT_USER_ID, minimal.userId)
        assertEquals(-1, minimal.slotIndex)
        assertEquals("DemoHook", minimal.tag)
        assertEquals("hook attached", minimal.message)
        assertNull(minimal.stackTrace)

        val withFault = XposedLogEntry(
            id = 11L,
            timestampMs = 1_700_000_000_456L,
            level = XposedLogLevel.ERROR,
            modulePackage = "com.example.xposed.demo",
            targetPackage = "com.example.guest",
            userId = 2,
            slotIndex = 3,
            tag = "DemoHook",
            message = "intercept threw",
            stackTrace = "java.lang.IllegalStateException: boom",
        )
        assertEquals(2, withFault.userId)
        assertEquals(3, withFault.slotIndex)
        assertEquals("java.lang.IllegalStateException: boom", withFault.stackTrace)
    }
}
