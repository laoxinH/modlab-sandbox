package com.modlab.sandbox.engine.sandbox.ipc

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.net.Uri
import android.os.Bundle
import com.modlab.sandbox.core.error.AppResult
import com.modlab.sandbox.core.model.VirtualApp
import kotlinx.coroutines.runBlocking

/**
 * Host-process IPC [ContentProvider] allowing `:p0`..`:p15` guest slot processes to fetch
 * [GuestLaunchBundle] configs and report slot PID heartbeats & bootstrap telemetry back to the host.
 */
class SandboxIpcProvider : ContentProvider() {
    override fun onCreate(): Boolean = true

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle {
        val bridge = SandboxHostBridgeRegistry.activeBridge
            ?: return errorBundle(CODE_BRIDGE_UNAVAILABLE, "Host SandboxHostIpcBridge is not registered yet")

        return when (method) {
            SandboxIpcContract.METHOD_FETCH_LAUNCH_CONFIG -> handleFetchConfig(bridge, extras)
            SandboxIpcContract.METHOD_REPORT_SLOT_HEARTBEAT -> handleHeartbeat(bridge, extras)
            SandboxIpcContract.METHOD_REPORT_SLOT_EXITED -> handleSlotExited(bridge, extras)
            SandboxIpcContract.METHOD_REPORT_TELEMETRY -> handleTelemetry(bridge, extras)
            SandboxIpcContract.METHOD_REPORT_CRASH_LOOP -> handleCrashLoop(bridge, extras)
            SandboxIpcContract.METHOD_REPORT_XPOSED_LOGS -> handleXposedLogs(bridge, extras)
            SandboxIpcContract.METHOD_RESOLVE_COMPONENT_SLOT -> handleResolveComponentSlot(bridge, extras)
            else -> errorBundle(CODE_UNKNOWN_METHOD, "Unsupported SandboxIpcProvider method: $method")
        }
    }

    private fun handleFetchConfig(bridge: SandboxHostIpcBridge, extras: Bundle?): Bundle {
        val pkg = extras?.getString(SandboxIpcContract.KEY_PACKAGE_NAME).orEmpty()
        val userId = extras?.getInt(SandboxIpcContract.KEY_USER_ID, VirtualApp.DEFAULT_USER_ID)
            ?: VirtualApp.DEFAULT_USER_ID
        val slotIndex = extras?.getInt(SandboxIpcContract.KEY_SLOT_INDEX, -1) ?: -1
        if (slotIndex < 0) {
            return errorBundle(CODE_INVALID_ARGS, "Missing valid slot_index in IPC call")
        }
        val result = runBlocking { bridge.handleFetchLaunchConfigJson(pkg, userId, slotIndex) }
        return when (result) {
            is AppResult.Success -> Bundle().apply {
                putBoolean(SandboxIpcContract.KEY_OK, true)
                putString(SandboxIpcContract.KEY_PAYLOAD_JSON, result.data)
            }

            is AppResult.Failure -> errorBundle(result.error.code, result.error.message)
        }
    }

    private fun handleHeartbeat(bridge: SandboxHostIpcBridge, extras: Bundle?): Bundle {
        val payloadJson = extras?.getString(SandboxIpcContract.KEY_PAYLOAD_JSON)
            ?: return errorBundle(CODE_INVALID_ARGS, "Missing heartbeat payload_json")
        val processToken = extras.getBinder(SandboxIpcContract.KEY_PROCESS_TOKEN)
        return when (val decoded = bridge.decodeHeartbeat(payloadJson)) {
            is AppResult.Failure -> errorBundle(decoded.error.code, decoded.error.message)

            is AppResult.Success -> when (
                val result = runBlocking { bridge.handleSlotHeartbeat(decoded.data, processToken) }
            ) {
                is AppResult.Success -> okBundle()
                is AppResult.Failure -> errorBundle(result.error.code, result.error.message)
            }
        }
    }

    private fun handleSlotExited(bridge: SandboxHostIpcBridge, extras: Bundle?): Bundle {
        val slotIndex = extras?.getInt(SandboxIpcContract.KEY_SLOT_INDEX, -1) ?: -1
        if (slotIndex < 0) {
            return errorBundle(CODE_INVALID_ARGS, "Missing valid slot_index in report_slot_exited")
        }
        return when (val result = runBlocking { bridge.handleSlotExited(slotIndex) }) {
            is AppResult.Success -> okBundle()
            is AppResult.Failure -> errorBundle(result.error.code, result.error.message)
        }
    }

    private fun handleTelemetry(bridge: SandboxHostIpcBridge, extras: Bundle?): Bundle {
        val payloadJson = extras?.getString(SandboxIpcContract.KEY_PAYLOAD_JSON)
            ?: return errorBundle(CODE_INVALID_ARGS, "Missing telemetry payload_json")
        return when (val decoded = bridge.decodeTelemetry(payloadJson)) {
            is AppResult.Failure -> errorBundle(decoded.error.code, decoded.error.message)

            is AppResult.Success -> when (val result = bridge.handleGuestTelemetry(decoded.data)) {
                is AppResult.Success -> okBundle()
                is AppResult.Failure -> errorBundle(result.error.code, result.error.message)
            }
        }
    }

    private fun handleCrashLoop(bridge: SandboxHostIpcBridge, extras: Bundle?): Bundle {
        val payloadJson = extras?.getString(SandboxIpcContract.KEY_PAYLOAD_JSON)
            ?: return errorBundle(CODE_INVALID_ARGS, "Missing crash_loop payload_json")
        return when (val decoded = bridge.decodeCrashLoop(payloadJson)) {
            is AppResult.Failure -> errorBundle(decoded.error.code, decoded.error.message)

            is AppResult.Success -> when (val result = runBlocking { bridge.handleCrashLoop(decoded.data) }) {
                is AppResult.Success -> okBundle()
                is AppResult.Failure -> errorBundle(result.error.code, result.error.message)
            }
        }
    }

    private fun handleXposedLogs(bridge: SandboxHostIpcBridge, extras: Bundle?): Bundle {
        val payloadJson = extras?.getString(SandboxIpcContract.KEY_PAYLOAD_JSON)
            ?: return errorBundle(CODE_INVALID_ARGS, "Missing xposed_logs payload_json")
        return when (val decoded = bridge.decodeXposedLogs(payloadJson)) {
            is AppResult.Failure -> errorBundle(decoded.error.code, decoded.error.message)

            is AppResult.Success -> when (val result = bridge.handleXposedLogs(decoded.data)) {
                is AppResult.Success -> okBundle()
                is AppResult.Failure -> errorBundle(result.error.code, result.error.message)
            }
        }
    }

    private fun handleResolveComponentSlot(bridge: SandboxHostIpcBridge, extras: Bundle?): Bundle {
        val pkg = extras?.getString(SandboxIpcContract.KEY_PACKAGE_NAME).orEmpty()
        val processName = extras?.getString(SandboxIpcContract.KEY_PROCESS_NAME).orEmpty()
        val userId = extras?.getInt(SandboxIpcContract.KEY_USER_ID, VirtualApp.DEFAULT_USER_ID)
            ?: VirtualApp.DEFAULT_USER_ID
        if (pkg.isBlank()) {
            return errorBundle(CODE_INVALID_ARGS, "Missing package_name in resolve_component_slot IPC call")
        }
        val result = runBlocking { bridge.handleResolveComponentSlotJson(pkg, processName, userId) }
        return when (result) {
            is AppResult.Success -> Bundle().apply {
                putBoolean(SandboxIpcContract.KEY_OK, true)
                putString(SandboxIpcContract.KEY_PAYLOAD_JSON, result.data)
            }

            is AppResult.Failure -> errorBundle(result.error.code, result.error.message)
        }
    }

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?,
    ): Cursor? = null

    override fun getType(uri: Uri): String? = null

    override fun insert(uri: Uri, values: ContentValues?): Uri? = null

    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0

    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int =
        0

    private fun okBundle(): Bundle = Bundle().apply { putBoolean(SandboxIpcContract.KEY_OK, true) }

    private fun errorBundle(code: String, message: String): Bundle = Bundle().apply {
        putBoolean(SandboxIpcContract.KEY_OK, false)
        putString(SandboxIpcContract.KEY_ERROR_CODE, code)
        putString(SandboxIpcContract.KEY_ERROR_MESSAGE, message)
    }

    companion object {
        private const val CODE_BRIDGE_UNAVAILABLE = "ENG_BINDER_IPC_UNAVAILABLE"
        private const val CODE_UNKNOWN_METHOD = "ENG_BINDER_IPC_METHOD"
        private const val CODE_INVALID_ARGS = "ENG_BINDER_IPC_ARGS"
    }
}
