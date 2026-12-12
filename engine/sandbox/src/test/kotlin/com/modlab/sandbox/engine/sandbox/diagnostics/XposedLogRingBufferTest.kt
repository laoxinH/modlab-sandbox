package com.modlab.sandbox.engine.sandbox.diagnostics

import app.cash.turbine.test
import com.modlab.sandbox.core.model.XposedLogEntry
import com.modlab.sandbox.core.model.XposedLogLevel
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class XposedLogRingBufferTest {
    @Test
    fun `evicts oldest entries beyond capacity and assigns monotonic IDs`() {
        val buffer = XposedLogRingBuffer(capacity = 3)
        buffer.appendBatch((1..5).map { idx -> sampleEntry(message = "msg-$idx") })

        val snapshot = buffer.snapshot()
        assertEquals(3, snapshot.size)
        assertEquals(listOf("msg-3", "msg-4", "msg-5"), snapshot.map { it.message })
        assertEquals(listOf(3L, 4L, 5L), snapshot.map { it.id })

        buffer.append(sampleEntry(message = "msg-6"))
        val afterAppend = buffer.snapshot()
        assertEquals(listOf("msg-4", "msg-5", "msg-6"), afterAppend.map { it.message })
        assertEquals(listOf(4L, 5L, 6L), afterAppend.map { it.id })
    }

    @Test
    fun `truncates oversized messages and stack traces within configured bounds`() {
        val buffer = XposedLogRingBuffer(
            capacity = 10,
            maxMessageChars = 64,
            maxStackTraceChars = 96,
        )
        val longMessage = "M".repeat(200)
        val longStack = "S".repeat(300)

        buffer.append(sampleEntry(message = longMessage, stackTrace = longStack))
        val entry = buffer.snapshot().single()

        assertEquals(64, entry.message.length)
        assertTrue(entry.message.endsWith("...[truncated]"))
        assertNotNull(entry.stackTrace)
        assertEquals(96, entry.stackTrace!!.length)
        assertTrue(entry.stackTrace!!.endsWith("...[truncated]"))
    }

    @Test
    fun `clear resets entries and emits reactive updates via StateFlow`() = runTest {
        val buffer = XposedLogRingBuffer(capacity = 5)
        buffer.logs.test {
            assertTrue(awaitItem().isEmpty())

            buffer.append(sampleEntry(message = "hello"))
            val populated = awaitItem()
            assertEquals(1, populated.size)
            assertEquals("hello", populated.single().message)

            buffer.clear()
            assertTrue(awaitItem().isEmpty())
            cancelAndIgnoreRemainingEvents()
        }
    }

    private fun sampleEntry(message: String, stackTrace: String? = null): XposedLogEntry = XposedLogEntry(
        id = 0L,
        timestampMs = 1_700_000_000_000L,
        level = XposedLogLevel.INFO,
        modulePackage = "com.modlab.sample.xposedmodule",
        targetPackage = "com.modlab.sample.guest",
        userId = 0,
        slotIndex = 0,
        tag = "ModLabXposedDemo",
        message = message,
        stackTrace = stackTrace,
    )
}
