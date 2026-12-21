package com.modlab.sandbox.engine.sandbox.ipc

import com.modlab.sandbox.core.model.VirtualApp
import kotlinx.serialization.Serializable

/**
 * Single buffered Xposed module log entry sent from a `:p0`..`:p15` guest process to the host.
 */
@Serializable
data class XposedLogBatchItem(
    val timestampMs: Long,
    val priority: Int,
    val modulePackage: String,
    val tag: String,
    val message: String,
    val stackTrace: String? = null,
)

/**
 * Batched Xposed runtime logs forwarded from a guest slot process over [SandboxIpcContract.METHOD_REPORT_XPOSED_LOGS].
 */
@Serializable
data class XposedLogBatchPayload(
    val slotIndex: Int,
    val targetPackage: String,
    val userId: Int = VirtualApp.DEFAULT_USER_ID,
    val droppedCount: Int = 0,
    val items: List<XposedLogBatchItem> = emptyList(),
)

/**
 * Response payload from [SandboxIpcContract.METHOD_RESOLVE_COMPONENT_SLOT] assigning a target
 * process slot (`:pM`) and its corresponding `StubContentProvider$PM` authority.
 */
@Serializable
data class ComponentSlotResolutionPayload(
    val slotIndex: Int,
    val processName: String,
    val stubProviderAuthority: String,
    val reused: Boolean = false,
    val isIsolatedSlot: Boolean = false,
)
