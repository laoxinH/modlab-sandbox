package com.modlab.sandbox.engine.sandbox.process

import com.modlab.sandbox.core.error.AppResult
import com.modlab.sandbox.core.error.EngineError
import com.modlab.sandbox.core.model.VirtualApp
import com.modlab.sandbox.engine.sandbox.path.SandboxPathLayout
import javax.inject.Inject
import javax.inject.Singleton

data class IsolatedSlotSnapshot(
    val slotIndex: Int,
    val processSuffix: String,
    val isAllocated: Boolean,
    val packageName: String? = null,
    val processName: String? = null,
    val userId: Int? = null,
    val allocatedAtMs: Long? = null,
) {
    val effectiveProcessName: String?
        get() = processName?.takeIf { it.isNotBlank() } ?: packageName
}

data class IsolatedSlotAllocation(
    val slotIndex: Int,
    val packageName: String,
    val processName: String,
    val userId: Int,
    val reused: Boolean,
    val processSuffix: String,
)

/**
 * Thread-safe manager for the 4 genuine `android:isolatedProcess="true"` stub slots
 * (`StubIsolatedService$I0`..`I3`, processes `:iso0`..`:iso3`).
 *
 * Keyed by `(packageName, normalizedProcessName, userId)` so sibling guest processes share the
 * same isolated service slot cleanly across `startService` / `bindService` / `stopService`.
 */
@Singleton
class IsolatedSlotPool(
    private val slotCount: Int = StubComponentNames.ISOLATED_SLOT_COUNT,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    @Inject
    constructor() : this(
        slotCount = StubComponentNames.ISOLATED_SLOT_COUNT,
        clock = System::currentTimeMillis,
    )

    private val lock = Any()
    private val slots = Array(slotCount) { index -> emptySlot(index) }

    fun snapshot(): List<IsolatedSlotSnapshot> = synchronized(lock) { slots.toList() }

    fun activeSlotCount(): Int = synchronized(lock) { slots.count { it.isAllocated } }

    fun getSlot(slotIndex: Int): IsolatedSlotSnapshot? = synchronized(lock) { slots.getOrNull(slotIndex) }

    fun findSlot(
        packageName: String,
        processName: String,
        userId: Int = VirtualApp.DEFAULT_USER_ID,
    ): IsolatedSlotSnapshot? {
        val normalized = ProcessSlotPool.normalizeProcessName(packageName, processName)
        return synchronized(lock) {
            slots.firstOrNull { slot ->
                slot.isAllocated &&
                    slot.packageName == packageName &&
                    slot.userId == userId &&
                    slot.effectiveProcessName == normalized
            }
        }
    }

    fun acquireSlot(
        packageName: String,
        processName: String,
        userId: Int = VirtualApp.DEFAULT_USER_ID,
    ): AppResult<IsolatedSlotAllocation> {
        val validationError = SandboxPathLayout.validatePackageName(packageName)
            ?: SandboxPathLayout.validateUserId(userId)
        if (validationError != null) return AppResult.Failure(validationError)

        val normalized = ProcessSlotPool.normalizeProcessName(packageName, processName)
        return synchronized(lock) {
            val existing = slots.firstOrNull { slot ->
                slot.isAllocated &&
                    slot.packageName == packageName &&
                    slot.userId == userId &&
                    slot.effectiveProcessName == normalized
            }
            if (existing != null) {
                AppResult.Success(
                    IsolatedSlotAllocation(
                        slotIndex = existing.slotIndex,
                        packageName = packageName,
                        processName = normalized,
                        userId = userId,
                        reused = true,
                        processSuffix = existing.processSuffix,
                    ),
                )
            } else {
                allocateFreeLocked(packageName, normalized, userId)
            }
        }
    }

    fun releaseSlot(slotIndex: Int): AppResult<Unit> {
        if (slotIndex !in slots.indices) {
            return AppResult.Failure(invalidSlotError(slotIndex))
        }
        synchronized(lock) {
            slots[slotIndex] = emptySlot(slotIndex)
        }
        return AppResult.Success(Unit)
    }

    fun releaseAllByPackage(
        packageName: String,
        userId: Int = VirtualApp.DEFAULT_USER_ID,
    ): List<IsolatedSlotSnapshot> = synchronized(lock) {
        val released = mutableListOf<IsolatedSlotSnapshot>()
        for (index in slots.indices) {
            val slot = slots[index]
            if (slot.isAllocated && slot.packageName == packageName && slot.userId == userId) {
                released.add(slot)
                slots[index] = emptySlot(index)
            }
        }
        released
    }

    fun releaseAll(): List<IsolatedSlotSnapshot> = synchronized(lock) {
        val released = slots.filter { it.isAllocated }
        for (index in slots.indices) {
            slots[index] = emptySlot(index)
        }
        released
    }

    private fun allocateFreeLocked(
        packageName: String,
        normalizedProcess: String,
        userId: Int,
    ): AppResult<IsolatedSlotAllocation> {
        val freeIndex = slots.indexOfFirst { !it.isAllocated }
        if (freeIndex < 0) {
            return AppResult.Failure(
                EngineError.Process(
                    slotIndex = null,
                    packageName = packageName,
                    code = CODE_ISOLATED_SLOTS_EXHAUSTED,
                    message = "All $slotCount isolated process slots (I0..I${slotCount - 1}) are currently occupied",
                    context = mapOf(
                        "capacity" to slotCount.toString(),
                        "userId" to userId.toString(),
                        "processName" to normalizedProcess,
                    ),
                ),
            )
        }
        val suffix = StubComponentNames.isolatedProcessSuffix(freeIndex)
        slots[freeIndex] = IsolatedSlotSnapshot(
            slotIndex = freeIndex,
            processSuffix = suffix,
            isAllocated = true,
            packageName = packageName,
            processName = normalizedProcess,
            userId = userId,
            allocatedAtMs = clock(),
        )
        return AppResult.Success(
            IsolatedSlotAllocation(
                slotIndex = freeIndex,
                packageName = packageName,
                processName = normalizedProcess,
                userId = userId,
                reused = false,
                processSuffix = suffix,
            ),
        )
    }

    private fun emptySlot(index: Int): IsolatedSlotSnapshot = IsolatedSlotSnapshot(
        slotIndex = index,
        processSuffix = StubComponentNames.isolatedProcessSuffix(index),
        isAllocated = false,
    )

    private fun invalidSlotError(slotIndex: Int): EngineError.Process = EngineError.Process(
        slotIndex = slotIndex,
        packageName = "",
        code = StubComponentNames.CODE_INVALID_SLOT,
        message = "Isolated slot index $slotIndex out of bounds 0..${slotCount - 1}",
    )

    companion object {
        const val CODE_ISOLATED_SLOTS_EXHAUSTED = "ENG_PROC_ISO_SLOTS_EXHAUSTED"
    }
}
