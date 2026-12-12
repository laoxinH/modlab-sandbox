package com.modlab.sandbox.engine.sandbox.process

import app.cash.turbine.test
import com.modlab.sandbox.core.error.AppResult
import com.modlab.sandbox.core.error.EngineError
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ProcessSlotPoolTest {
    @Test
    fun `allocates P0 through P15 and returns EngineError Process when 16 slots are exhausted`() = runTest {
        val pool = ProcessSlotPool(clock = { 1000L })

        for (index in 0 until StubComponentNames.SLOT_COUNT) {
            val result = pool.acquireSlot("com.example.app$index")
            val allocation = assertInstanceOf(AppResult.Success::class.java, result).data as SlotAllocation
            assertEquals(index, allocation.slotIndex)
            assertEquals(":p$index", allocation.processSuffix)
            assertFalse(allocation.reused)
        }
        assertEquals(16, pool.activeSlotCount())

        val overflow = pool.acquireSlot("com.example.overflow")
        val failure = assertInstanceOf(AppResult.Failure::class.java, overflow)
        val error = assertInstanceOf(EngineError.Process::class.java, failure.error)
        assertEquals(ProcessSlotPool.CODE_SLOTS_EXHAUSTED, error.code)
        assertNull(error.slotIndex)
        assertEquals("com.example.overflow", error.packageName)

        // Release slot 5 and verify next allocation reclaims slot 5
        assertInstanceOf(AppResult.Success::class.java, pool.releaseSlot(5))
        assertEquals(15, pool.activeSlotCount())

        val reclaimed = pool.acquireSlot("com.example.reclaimed")
        val allocation = assertInstanceOf(AppResult.Success::class.java, reclaimed).data as SlotAllocation
        assertEquals(5, allocation.slotIndex)
        assertFalse(allocation.reused)
    }

    @Test
    fun `reuses active slot for same package and user while isolating different users`() = runTest {
        val pool = ProcessSlotPool()
        val first = (pool.acquireSlot("com.example.chat", userId = 0) as AppResult.Success).data
        val reused = (pool.acquireSlot("com.example.chat", userId = 0) as AppResult.Success).data
        val otherUser = (pool.acquireSlot("com.example.chat", userId = 10) as AppResult.Success).data

        assertEquals(first.slotIndex, reused.slotIndex)
        assertTrue(reused.reused)
        assertEquals(1, otherUser.slotIndex)
        assertFalse(otherUser.reused)
    }

    @Test
    fun `emits lifecycle transitions via observeSlots StateFlow`() = runTest {
        val pool = ProcessSlotPool(clock = { 2000L })

        pool.observeSlots().test {
            val initial = awaitItem()
            assertEquals(16, initial.size)
            assertTrue(initial.all { it.state == ProcessSlotState.IDLE })

            pool.acquireSlot("com.example.media")
            val starting = awaitItem()
            assertEquals(ProcessSlotState.STARTING, starting[0].state)
            assertEquals("com.example.media", starting[0].packageName)

            val runningResult = pool.markRunning(slotIndex = 0, pid = 9999)
            assertInstanceOf(AppResult.Success::class.java, runningResult)
            val running = awaitItem()
            assertEquals(ProcessSlotState.RUNNING, running[0].state)
            assertEquals(9999, running[0].pid)

            pool.releaseByPackage("com.example.media")
            val released = awaitItem()
            assertEquals(ProcessSlotState.IDLE, released[0].state)
            assertNull(released[0].packageName)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `concurrent acquisitions never exceed 16 slots or double-assign a slot`() = runTest {
        val pool = ProcessSlotPool()
        val results = (0 until 20).map { index ->
            async { pool.acquireSlot("com.example.concurrent$index") }
        }.awaitAll()

        val successes = results.filterIsInstance<AppResult.Success<SlotAllocation>>()
        val failures = results.filterIsInstance<AppResult.Failure>()

        assertEquals(16, successes.size)
        assertEquals(4, failures.size)
        assertEquals((0 until 16).toSet(), successes.map { it.data.slotIndex }.toSet())
        assertTrue(failures.all { (it.error as? EngineError.Process)?.code == ProcessSlotPool.CODE_SLOTS_EXHAUSTED })
    }
}
