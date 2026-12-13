package com.modlab.sandbox.core.model

/**
 * Lifecycle state of a guest sandbox process slot (`:p0`..`:p15`).
 */
enum class ProcessSlotStatus {
    IDLE,
    STARTING,
    RUNNING,
    STOPPING,
}

/**
 * UI- and API-safe snapshot of one of the 16 guest process slots (`:p0`..`:p15`).
 */
data class ManagedProcessSlot(
    val slotIndex: Int,
    val status: ProcessSlotStatus = ProcessSlotStatus.IDLE,
    val packageName: String? = null,
    val appLabel: String? = null,
    val displayAlias: String? = null,
    val userId: Int = VirtualApp.DEFAULT_USER_ID,
    val processName: String? = null,
    val pid: Int? = null,
    val startedAtMs: Long? = null,
) {
    val slotTag: String
        get() = ":p$slotIndex"

    val isActive: Boolean
        get() = status == ProcessSlotStatus.STARTING || status == ProcessSlotStatus.RUNNING

    val displayName: String
        get() = displayAlias?.takeIf { it.isNotBlank() }
            ?: appLabel?.takeIf { it.isNotBlank() }
            ?: packageName.orEmpty()
}
