package com.modlab.sandbox.engine.binder.proxies

import android.content.Context
import android.content.Intent
import android.content.IntentFilter

/**
 * Strips virtual-app custom broadcast permissions that the host UID cannot hold in AMS.
 *
 * Uses strict type-anchored matching (`after IntentFilter` for `registerReceiver*`,
 * `after Intent` for `broadcastIntent*`) with zero hardcoded Android parameter indices.
 */
internal object BroadcastPermissionSanitizer {
    private const val SYSTEM_PERMISSION_PREFIX = "android.permission."

    /**
     * Clears non-system `requiredPermission` string arguments following [IntentFilter] in
     * `IActivityManager.registerReceiver*` calls so AMS does not silently drop broadcasts sent
     * under the host UID.
     */
    fun stripCustomRegisterReceiverPermission(args: Array<Any?>): Boolean {
        val filterIndex = args.indexOfFirst { it is IntentFilter }
        if (filterIndex < 0) return false
        var modified = false
        for (index in (filterIndex + 1) until args.size) {
            val permission = args[index] as? String ?: continue
            if (isCustomNonSystemPermission(permission)) {
                args[index] = null
                modified = true
            }
        }
        return modified
    }

    /**
     * Ensures `IActivityManager.registerReceiver*` specifies [Context.RECEIVER_EXPORTED] or
     * [Context.RECEIVER_NOT_EXPORTED] when a guest app targeting SDK < 34 calls legacy
     * `registerReceiver(receiver, filter)` inside a `targetSdk >= 34` host process.
     */
    fun ensureReceiverExportFlag(args: Array<Any?>): Boolean {
        val filterIndex = args.indexOfFirst { it is IntentFilter }
        val intIndicesAfterFilter = if (filterIndex >= 0) {
            ((filterIndex + 1) until args.size).filter { args[it] is Int }
        } else {
            emptyList()
        }
        val flagsIndex = intIndicesAfterFilter.takeIf { it.size >= 2 }?.last()
        val currentFlags = flagsIndex?.let { args[it] as Int }
        val exportMask = Context.RECEIVER_EXPORTED or Context.RECEIVER_NOT_EXPORTED
        val needsExportFlag = flagsIndex != null && currentFlags != null && (currentFlags and exportMask) == 0
        if (needsExportFlag) {
            args[flagsIndex] = currentFlags or Context.RECEIVER_EXPORTED
        }
        return needsExportFlag
    }

    /**
     * Filters non-system custom permissions out of the `requiredPermissions` (`String[]`)
     * argument following [Intent] in `IActivityManager.broadcastIntent*` calls.
     */
    fun stripCustomBroadcastPermissions(args: Array<Any?>): Boolean {
        val intentIndex = args.indexOfFirst { it is Intent }
        val permArrayIndex = if (intentIndex >= 0) {
            ((intentIndex + 1) until args.size).firstOrNull { index ->
                val candidate = args[index] as? Array<*>
                candidate != null && candidate.javaClass.componentType == String::class.java
            }
        } else {
            null
        } ?: return false
        val permissions = (args[permArrayIndex] as Array<*>).filterIsInstance<String>()
        val retained = permissions.filterNot(::isCustomNonSystemPermission)
        val changed = retained.size != permissions.size
        if (changed) {
            args[permArrayIndex] = if (retained.isEmpty()) null else retained.toTypedArray()
        }
        return changed
    }

    internal fun isCustomNonSystemPermission(permission: String): Boolean {
        if (permission.isBlank()) return false
        return !permission.startsWith(SYSTEM_PERMISSION_PREFIX)
    }
}
