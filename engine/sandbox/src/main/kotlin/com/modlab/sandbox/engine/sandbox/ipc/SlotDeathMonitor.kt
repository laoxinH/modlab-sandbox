package com.modlab.sandbox.engine.sandbox.ipc

import android.os.IBinder
import android.os.RemoteException
import com.modlab.sandbox.core.common.logging.ModLabLogger
import com.modlab.sandbox.core.common.logging.NoOpModLabLogger

/**
 * Tracks per-slot guest process liveness via [IBinder.linkToDeath] so swiping a guest task from
 * Android Recents or unexpected guest process crashes immediately release the occupied process slot.
 */
class SlotDeathMonitor(private val logger: ModLabLogger = NoOpModLabLogger) {
    private data class Registration(val slotIndex: Int, val token: IBinder, val recipient: IBinder.DeathRecipient)

    private val lock = Any()
    private val registrations = mutableMapOf<Int, Registration>()

    fun watchSlotProcess(slotIndex: Int, token: IBinder, onDied: (Int) -> Unit) {
        lateinit var registration: Registration
        val recipient = IBinder.DeathRecipient {
            if (removeIfCurrent(slotIndex, registration)) {
                logger.i(TAG, "Guest slot process binder died", mapOf("slot" to slotIndex.toString()))
                onDied(slotIndex)
            }
        }
        registration = Registration(slotIndex = slotIndex, token = token, recipient = recipient)

        val previous = synchronized(lock) { registrations.put(slotIndex, registration) }
        if (previous != null) {
            unlinkQuietly(previous)
        }

        try {
            token.linkToDeath(recipient, 0)
        } catch (cause: RemoteException) {
            val shouldNotify = removeIfCurrent(slotIndex, registration)
            logger.w(
                TAG,
                "Guest slot token already dead during linkToDeath",
                mapOf("slot" to slotIndex.toString()),
                cause,
            )
            if (shouldNotify) {
                onDied(slotIndex)
            }
        }
    }

    fun unwatchSlot(slotIndex: Int) {
        val previous = synchronized(lock) { registrations.remove(slotIndex) }
        if (previous != null) {
            unlinkQuietly(previous)
        }
    }

    fun unwatchAll() {
        val snapshot = synchronized(lock) {
            val copy = registrations.values.toList()
            registrations.clear()
            copy
        }
        snapshot.forEach(::unlinkQuietly)
    }

    fun isWatching(slotIndex: Int): Boolean = synchronized(lock) { slotIndex in registrations }

    private fun removeIfCurrent(slotIndex: Int, registration: Registration): Boolean = synchronized(lock) {
        if (registrations[slotIndex] === registration) {
            registrations.remove(slotIndex)
            true
        } else {
            false
        }
    }

    private fun unlinkQuietly(registration: Registration) {
        runCatching {
            registration.token.unlinkToDeath(registration.recipient, 0)
        }
    }

    companion object {
        private const val TAG = "SlotDeathMonitor"
    }
}
