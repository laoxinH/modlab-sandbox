package com.modlab.sandbox.engine.sandbox.ipc

import com.modlab.sandbox.core.error.AppResult
import com.modlab.sandbox.core.error.EngineError
import com.modlab.sandbox.core.model.XposedLogLevel
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class GuestXposedLogForwarderTest {
    @Test
    fun `batches module-aware logs and preserves guest context on flush`() {
        val sent = mutableListOf<XposedLogBatchPayload>()
        val forwarder = GuestXposedLogForwarder(
            sendBatch = { payload ->
                sent.add(payload)
                AppResult.Success(Unit)
            },
            clock = { 123456L },
            autoStart = false,
        )
        forwarder.updateContext(slotIndex = 2, targetPackage = "com.modlab.sample.guest", userId = 10)
        forwarder.log(
            modulePackage = "com.modlab.sample.xposedmodule",
            priority = XposedLogLevel.INFO.androidPriority,
            tag = "ModLabXposedDemo",
            message = "Hooked GuestProbe.getStatusBanner",
            throwable = null,
        )
        forwarder.log(
            modulePackage = "com.modlab.sample.xposedmodule",
            priority = XposedLogLevel.WARN.androidPriority,
            tag = "ModLabXposedDemo",
            message = "Second line",
            throwable = IllegalStateException("boom"),
        )

        assertEquals(2, forwarder.pendingCount())
        val batchCount = forwarder.flushNow()
        assertEquals(1, batchCount)
        assertEquals(0, forwarder.pendingCount())

        val batch = sent.single()
        assertEquals(2, batch.slotIndex)
        assertEquals("com.modlab.sample.guest", batch.targetPackage)
        assertEquals(10, batch.userId)
        assertEquals(0, batch.droppedCount)
        assertEquals(2, batch.items.size)
        assertEquals("com.modlab.sample.xposedmodule", batch.items[0].modulePackage)
        assertEquals("Hooked GuestProbe.getStatusBanner", batch.items[0].message)
        assertNotNull(batch.items[1].stackTrace)
        assertTrue(batch.items[1].stackTrace!!.contains("IllegalStateException"))
    }

    @Test
    fun `drops oldest items on queue overflow and tracks droppedCount without blocking`() {
        val sent = mutableListOf<XposedLogBatchPayload>()
        val forwarder = GuestXposedLogForwarder(
            sendBatch = { payload ->
                sent.add(payload)
                AppResult.Success(Unit)
            },
            queueCapacity = 3,
            autoStart = false,
        )
        forwarder.updateContext(slotIndex = 0, targetPackage = "com.example.guest", userId = 0)

        for (i in 1..5) {
            forwarder.enqueue(
                modulePackage = "com.example.mod",
                priority = XposedLogLevel.DEBUG.androidPriority,
                tag = "Spam",
                message = "entry-$i",
            )
        }

        assertEquals(3, forwarder.pendingCount())
        assertEquals(2, forwarder.pendingDroppedCount())

        forwarder.flushNow()
        val batch = sent.single()
        assertEquals(2, batch.droppedCount)
        assertEquals(listOf("entry-3", "entry-4", "entry-5"), batch.items.map { it.message })
        assertEquals(0, forwarder.pendingDroppedCount())
    }

    @Test
    fun `forwards XposedFaultListener errors as ERROR log entries and enforces batch byte cap`() {
        val sent = mutableListOf<XposedLogBatchPayload>()
        val forwarder = GuestXposedLogForwarder(
            sendBatch = { payload ->
                sent.add(payload)
                AppResult.Success(Unit)
            },
            maxBatchBytes = 1024,
            autoStart = false,
        )
        forwarder.updateContext(slotIndex = 1, targetPackage = "com.example.target", userId = 0)

        forwarder.onFault(
            EngineError.Xposed(
                modulePackage = "com.example.faulty",
                code = "ENG_XP_HOOK_ERR",
                message = "Hook callback crashed",
                cause = RuntimeException("fault-cause"),
            ),
        )
        repeat(4) { idx ->
            forwarder.enqueue(
                modulePackage = "com.example.mod",
                priority = XposedLogLevel.INFO.androidPriority,
                tag = "Bulk",
                message = "X".repeat(350) + "-$idx",
            )
        }

        val batchCount = forwarder.flushNow()
        assertTrue(batchCount >= 2, "Expected oversized batch to split across multiple IPC payloads, got $batchCount")
        val allItems = sent.flatMap { it.items }
        assertEquals(5, allItems.size)
        val faultItem = allItems.first()
        assertEquals(XposedLogLevel.ERROR.androidPriority, faultItem.priority)
        assertEquals("com.example.faulty", faultItem.modulePackage)
        assertEquals("ENG_XP_HOOK_ERR", faultItem.tag)
        assertTrue(faultItem.stackTrace.orEmpty().contains("fault-cause"))
    }
}
