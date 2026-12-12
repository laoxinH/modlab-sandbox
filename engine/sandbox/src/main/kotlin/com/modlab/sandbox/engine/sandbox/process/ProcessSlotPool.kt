package com.modlab.sandbox.engine.sandbox.process

import com.modlab.sandbox.core.error.AppResult
import com.modlab.sandbox.core.error.EngineError
import com.modlab.sandbox.core.model.VirtualApp
import com.modlab.sandbox.engine.sandbox.path.SandboxPathLayout
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.CopyOnWriteArrayList
import javax.inject.Inject
import javax.inject.Singleton

enum class ProcessSlotState {
    IDLE,
    STARTING,
    RUNNING,
    STOPPING,
}

data class ProcessSlotSnapshot(
    val slotIndex: Int,
    val processSuffix: String,
    val state: ProcessSlotState,
    val packageName: String? = null,
    val userId: Int? = null,
    val pid: Int? = null,
    val allocatedAtMs: Long? = null,
) {
    val isActive: Boolean
        get() = state == ProcessSlotState.STARTING || state == ProcessSlotState.RUNNING
}

data class SlotAllocation(
    val slotIndex: Int,
    val packageName: String,
    val userId: Int,
    val reused: Boolean,
    val processSuffix: String,
)

/**
 * Coroutine-safe manager for the 16 guest process slots (`P0`..`P15`).
 *
 * Supports atomic allocation, reuse for already-bound `(userId, packageName)`, lifecycle state
 * transitions, release, and deterministic [EngineError.Process] failure when all 16 slots are full.
 */
@Singleton
class ProcessSlotPool(
    private val slotCount: Int = StubComponentNames.SLOT_COUNT,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    @Inject
    constructor() : this(slotCount = StubComponentNames.SLOT_COUNT, clock = System::currentTimeMillis)

    private val mutex = Mutex()
    private val slots = Array(slotCount) { index -> emptySlot(index) }
    private val slotsFlow = MutableStateFlow(slots.toList())
    private val changeListeners = CopyOnWriteArrayList<(List<ProcessSlotSnapshot>) -> Unit>()

    fun observeSlots(): StateFlow<List<ProcessSlotSnapshot>> = slotsFlow.asStateFlow()

    fun addSlotChangeListener(listener: (List<ProcessSlotSnapshot>) -> Unit) {
        changeListeners.add(listener)
    }

    fun activeSlotCount(): Int = slotsFlow.value.count { it.isActive }

    fun getSlot(slotIndex: Int): ProcessSlotSnapshot? = slotsFlow.value.getOrNull(slotIndex)

    fun findSlot(packageName: String, userId: Int = VirtualApp.DEFAULT_USER_ID): ProcessSlotSnapshot? =
        slotsFlow.value.firstOrNull { slot ->
            slot.isActive && slot.packageName == packageName && slot.userId == userId
        }

    suspend fun acquireSlot(packageName: String, userId: Int = VirtualApp.DEFAULT_USER_ID): AppResult<SlotAllocation> {
        val validationError = SandboxPathLayout.validatePackageName(packageName)
            ?: SandboxPathLayout.validateUserId(userId)
        if (validationError != null) return AppResult.Failure(validationError)

        return mutex.withLock {
            val existing = slots.firstOrNull { slot ->
                slot.isActive && slot.packageName == packageName && slot.userId == userId
            }
            if (existing != null) {
                return@withLock AppResult.Success(
                    SlotAllocation(
                        slotIndex = existing.slotIndex,
                        packageName = packageName,
                        userId = userId,
                        reused = true,
                        processSuffix = existing.processSuffix,
                    ),
                )
            }
            allocateFreeSlotLocked(packageName, userId)
        }
    }

    suspend fun markRunning(slotIndex: Int, pid: Int): AppResult<ProcessSlotSnapshot> {
        if (slotIndex !in slots.indices) {
            return AppResult.Failure(invalidSlotError(slotIndex))
        }
        return mutex.withLock {
            val current = slots[slotIndex]
            val pkg = current.packageName
            if (!current.isActive || pkg == null) {
                AppResult.Failure(
                    EngineError.Process(
                        slotIndex = slotIndex,
                        packageName = pkg.orEmpty(),
                        code = CODE_SLOT_NOT_ALLOCATED,
                        message = "Slot P$slotIndex is not allocated and cannot transition to RUNNING",
                    ),
                )
            } else {
                val updated = current.copy(state = ProcessSlotState.RUNNING, pid = pid)
                slots[slotIndex] = updated
                publishLocked()
                AppResult.Success(updated)
            }
        }
    }

    suspend fun releaseSlot(slotIndex: Int): AppResult<Unit> {
        if (slotIndex !in slots.indices) {
            return AppResult.Failure(invalidSlotError(slotIndex))
        }
        return mutex.withLock {
            slots[slotIndex] = emptySlot(slotIndex)
            publishLocked()
            AppResult.Success(Unit)
        }
    }

    suspend fun releaseByPackage(
        packageName: String,
        userId: Int = VirtualApp.DEFAULT_USER_ID,
    ): AppResult<ProcessSlotSnapshot?> = mutex.withLock {
        val idx = slots.indexOfFirst { slot ->
            slot.packageName == packageName && slot.userId == userId && slot.state != ProcessSlotState.IDLE
        }
        if (idx < 0) {
            AppResult.Success(null)
        } else {
            val previous = slots[idx]
            slots[idx] = emptySlot(idx)
            publishLocked()
            AppResult.Success(previous)
        }
    }

    suspend fun releaseAll() {
        mutex.withLock {
            for (index in slots.indices) {
                slots[index] = emptySlot(index)
            }
            publishLocked()
        }
    }

    private fun allocateFreeSlotLocked(packageName: String, userId: Int): AppResult<SlotAllocation> {
        val freeIndex = slots.indexOfFirst { it.state == ProcessSlotState.IDLE }
        if (freeIndex < 0) {
            return AppResult.Failure(
                EngineError.Process(
                    slotIndex = null,
                    packageName = packageName,
                    code = CODE_SLOTS_EXHAUSTED,
                    message = "All $slotCount process slots (P0..P${slotCount - 1}) are currently occupied",
                    context = mapOf(
                        "capacity" to slotCount.toString(),
                        "userId" to userId.toString(),
                    ),
                ),
            )
        }
        val allocated = ProcessSlotSnapshot(
            slotIndex = freeIndex,
            processSuffix = StubComponentNames.processSuffix(freeIndex),
            state = ProcessSlotState.STARTING,
            packageName = packageName,
            userId = userId,
            pid = null,
            allocatedAtMs = clock(),
        )
        slots[freeIndex] = allocated
        publishLocked()
        return AppResult.Success(
            SlotAllocation(
                slotIndex = freeIndex,
                packageName = packageName,
                userId = userId,
                reused = false,
                processSuffix = allocated.processSuffix,
            ),
        )
    }

    private fun publishLocked() {
        val snapshot = slots.toList()
        slotsFlow.value = snapshot
        changeListeners.forEach { listener -> listener(snapshot) }
    }

    private fun emptySlot(index: Int): ProcessSlotSnapshot = ProcessSlotSnapshot(
        slotIndex = index,
        processSuffix = StubComponentNames.processSuffix(index),
        state = ProcessSlotState.IDLE,
    )

    private fun invalidSlotError(slotIndex: Int): EngineError.Process = EngineError.Process(
        slotIndex = slotIndex,
        packageName = "",
        code = StubComponentNames.CODE_INVALID_SLOT,
        message = "Slot index $slotIndex out of bounds 0..${slotCount - 1}",
    )

    companion object {
        const val CODE_SLOTS_EXHAUSTED = "ENG_PROC_SLOTS_EXHAUSTED"
        const val CODE_SLOT_NOT_ALLOCATED = "ENG_PROC_SLOT_IDLE"
    }
}
