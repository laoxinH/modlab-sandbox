package com.modlab.sandbox.engine.sandbox.ipc

import android.os.IBinder
import android.os.RemoteException
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class SlotDeathMonitorTest {
    @Test
    fun `watchSlotProcess links to death and invokes onDied when binderDied fires`() {
        val monitor = SlotDeathMonitor()
        val recipientSlot = slot<IBinder.DeathRecipient>()
        val token = mockk<IBinder>(relaxed = true)
        every { token.linkToDeath(capture(recipientSlot), 0) } returns Unit

        val diedSlots = mutableListOf<Int>()
        monitor.watchSlotProcess(slotIndex = 2, token = token) { diedSlots.add(it) }

        assertTrue(monitor.isWatching(2))
        verify(exactly = 1) { token.linkToDeath(any(), 0) }

        recipientSlot.captured.binderDied()

        assertEquals(listOf(2), diedSlots)
        assertFalse(monitor.isWatching(2))
    }

    @Test
    fun `watchSlotProcess triggers immediate cleanup when linkToDeath throws RemoteException`() {
        val monitor = SlotDeathMonitor()
        val deadToken = mockk<IBinder>(relaxed = true)
        every { deadToken.linkToDeath(any(), 0) } throws RemoteException("already dead")

        val diedSlots = mutableListOf<Int>()
        monitor.watchSlotProcess(slotIndex = 5, token = deadToken) { diedSlots.add(it) }

        assertEquals(listOf(5), diedSlots)
        assertFalse(monitor.isWatching(5))
    }

    @Test
    fun `replacing a watched slot unlinks previous token and ignores stale binderDied`() {
        val monitor = SlotDeathMonitor()
        val firstRecipient = slot<IBinder.DeathRecipient>()
        val secondRecipient = slot<IBinder.DeathRecipient>()
        val firstToken = mockk<IBinder>(relaxed = true)
        val secondToken = mockk<IBinder>(relaxed = true)
        every { firstToken.linkToDeath(capture(firstRecipient), 0) } returns Unit
        every { secondToken.linkToDeath(capture(secondRecipient), 0) } returns Unit

        val diedSlots = mutableListOf<String>()
        monitor.watchSlotProcess(slotIndex = 1, token = firstToken) { diedSlots.add("first:$it") }
        monitor.watchSlotProcess(slotIndex = 1, token = secondToken) { diedSlots.add("second:$it") }

        verify(exactly = 1) { firstToken.unlinkToDeath(firstRecipient.captured, 0) }
        assertTrue(monitor.isWatching(1))

        firstRecipient.captured.binderDied()
        assertTrue(diedSlots.isEmpty(), "Stale binderDied from replaced token must be ignored")
        assertTrue(monitor.isWatching(1))

        secondRecipient.captured.binderDied()
        assertEquals(listOf("second:1"), diedSlots)
        assertFalse(monitor.isWatching(1))
    }

    @Test
    fun `unwatchSlot unlinks active recipient and suppresses subsequent binderDied`() {
        val monitor = SlotDeathMonitor()
        val recipientSlot = slot<IBinder.DeathRecipient>()
        val token = mockk<IBinder>(relaxed = true)
        every { token.linkToDeath(capture(recipientSlot), 0) } returns Unit

        val diedSlots = mutableListOf<Int>()
        monitor.watchSlotProcess(slotIndex = 0, token = token) { diedSlots.add(it) }
        monitor.unwatchSlot(0)

        verify(exactly = 1) { token.unlinkToDeath(recipientSlot.captured, 0) }
        assertFalse(monitor.isWatching(0))

        recipientSlot.captured.binderDied()
        assertTrue(diedSlots.isEmpty())
    }
}
