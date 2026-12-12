package com.modlab.sandbox.core.common.logging

import com.modlab.sandbox.core.common.DefaultDispatcherProvider
import com.modlab.sandbox.core.common.di.CommonModule
import kotlinx.coroutines.Dispatchers
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ModLabLoggerTest {
    @Test
    fun `formatStructuredMessage sorts keys deterministically and handles empty fields`() {
        assertEquals("plain message", formatStructuredMessage("plain message", emptyMap()))
        assertEquals(
            "hook applied | method=startActivity service=activity",
            formatStructuredMessage(
                message = "hook applied",
                fields = mapOf("service" to "activity", "method" to "startActivity"),
            ),
        )
    }

    @Test
    fun `AndroidModLabLogger filters below minLevel and formats tags and fields`() {
        val captured = mutableListOf<LogRecord>()
        val logger = AndroidModLabLogger(
            minLevel = LogLevel.INFO,
            tagPrefix = "ModLab",
            clock = { 12345L },
            sink = { captured += it },
        )

        logger.d("Binder", "ignored debug")
        logger.i("Binder", "proxy attached", mapOf("service" to "activity"))
        val cause = IllegalArgumentException("bad arg")
        logger.e("ModLab:Xposed", "module failed", mapOf("pkg" to "com.mod"), cause)

        assertEquals(2, captured.size)
        assertEquals("ModLab:Binder", captured[0].tag)
        assertEquals("proxy attached | service=activity", captured[0].message)
        assertEquals(12345L, captured[0].timestampMs)
        assertEquals("ModLab:Xposed", captured[1].tag)
        assertSame(cause, captured[1].throwable)
    }

    @Test
    fun `NoOpModLabLogger and CommonModule defaults work cleanly`() {
        NoOpModLabLogger.w("Tag", "noop warning")
        assertSame(DefaultDispatcherProvider, CommonModule.provideDispatcherProvider())
        assertEquals(Dispatchers.IO, DefaultDispatcherProvider.io)
        assertEquals(Dispatchers.Default, DefaultDispatcherProvider.default)
        assertEquals(Dispatchers.Main, DefaultDispatcherProvider.main)
        assertTrue(CommonModule.provideModLabLogger() is AndroidModLabLogger)
    }
}
