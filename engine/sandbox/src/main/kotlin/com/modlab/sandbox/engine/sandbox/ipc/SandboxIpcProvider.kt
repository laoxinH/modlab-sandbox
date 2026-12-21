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
    private val payloadCodec = SandboxIpcPayloadCodec()
    private val handlers: Map<String, (SandboxHostIpcBridge, Bundle?) -> Bundle> = mapOf(
        SandboxIpcContract.METHOD_FETCH_LAUNCH_CONFIG to ::handleFetchConfig,
        SandboxIpcContract.METHOD_REPORT_SLOT_HEARTBEAT to ::handleHeartbeat,
        SandboxIpcContract.METHOD_REPORT_SLOT_EXITED to ::handleSlotExited,
        SandboxIpcContract.METHOD_REPORT_TELEMETRY to ::handleTelemetry,
        SandboxIpcContract.METHOD_REPORT_CRASH_LOOP to ::handleCrashLoop,
        SandboxIpcContract.METHOD_REPORT_XPOSED_LOGS to ::handleXposedLogs,
        SandboxIpcContract.METHOD_RESOLVE_COMPONENT_SLOT to ::handleResolveComponentSlot,
        SandboxIpcContract.METHOD_REPORT_LAUNCH_STAGE to ::handleLaunchStage,
        SandboxIpcContract.METHOD_GET_XPOSED_SERVICE_BINDER to ::handleGetXposedServiceBinder,
        SandboxIpcContract.METHOD_RESOLVE_PROVIDER_AUTHORITY to ::handleResolveProviderAuthority,
        SandboxIpcContract.METHOD_FETCH_VIRTUAL_PACKAGE to ::handleFetchVirtualPackage,
    )

    override fun onCreate(): Boolean = true

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle {
        val bridge = SandboxHostBridgeRegistry.activeBridge
            ?: return errorBundle(CODE_BRIDGE_UNAVAILABLE, "Host SandboxHostIpcBridge is not registered yet")
        val handler = handlers[method]
            ?: return errorBundle(CODE_UNKNOWN_METHOD, "Unsupported SandboxIpcProvider method: $method")
        return handler(bridge, extras)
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
            is AppResult.Success -> okPayloadBundle(result.data, SandboxIpcContract.METHOD_FETCH_LAUNCH_CONFIG)
            is AppResult.Failure -> errorBundle(result.error.code, result.error.message)
        }
    }

    private fun handleHeartbeat(bridge: SandboxHostIpcBridge, extras: Bundle?): Bundle {
        val payloadJson = decodeRequestPayload(extras, SandboxIpcContract.METHOD_REPORT_SLOT_HEARTBEAT)
            ?: return errorBundle(CODE_INVALID_ARGS, "Missing heartbeat payload_json")
        val processToken = extras?.getBinder(SandboxIpcContract.KEY_PROCESS_TOKEN)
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
        val payloadJson = decodeRequestPayload(extras, SandboxIpcContract.METHOD_REPORT_TELEMETRY)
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
        val payloadJson = decodeRequestPayload(extras, SandboxIpcContract.METHOD_REPORT_CRASH_LOOP)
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
        val payloadJson = decodeRequestPayload(extras, SandboxIpcContract.METHOD_REPORT_XPOSED_LOGS)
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
        val isolated = extras?.getBoolean(SandboxIpcContract.KEY_ISOLATED_PROCESS, false) ?: false
        if (pkg.isBlank()) {
            return errorBundle(CODE_INVALID_ARGS, "Missing package_name in resolve_component_slot IPC call")
        }
        val result = runBlocking { bridge.handleResolveComponentSlotJson(pkg, processName, userId, isolated) }
        return when (result) {
            is AppResult.Success -> okPayloadBundle(result.data, SandboxIpcContract.METHOD_RESOLVE_COMPONENT_SLOT)
            is AppResult.Failure -> errorBundle(result.error.code, result.error.message)
        }
    }

    private fun handleLaunchStage(bridge: SandboxHostIpcBridge, extras: Bundle?): Bundle {
        val pkg = extras?.getString(SandboxIpcContract.KEY_PACKAGE_NAME).orEmpty()
        val userId = extras?.getInt(SandboxIpcContract.KEY_USER_ID, VirtualApp.DEFAULT_USER_ID)
            ?: VirtualApp.DEFAULT_USER_ID
        val slotIndex = extras?.getInt(SandboxIpcContract.KEY_SLOT_INDEX, -1) ?: -1
        val stageName = extras?.getString(SandboxIpcContract.KEY_LAUNCH_STAGE).orEmpty()
        if (pkg.isBlank() || stageName.isBlank()) {
            return errorBundle(CODE_INVALID_ARGS, "Missing package_name or launch_stage in report_launch_stage")
        }
        return when (val result = bridge.handleLaunchStageReport(slotIndex, pkg, userId, stageName)) {
            is AppResult.Success -> okBundle()
            is AppResult.Failure -> errorBundle(result.error.code, result.error.message)
        }
    }

    private fun handleGetXposedServiceBinder(bridge: SandboxHostIpcBridge, extras: Bundle?): Bundle {
        val pkg = extras?.getString(SandboxIpcContract.KEY_PACKAGE_NAME).orEmpty()
        if (pkg.isBlank()) {
            return errorBundle(CODE_INVALID_ARGS, "Missing package_name in get_xposed_service_binder")
        }
        return when (val result = bridge.handleGetXposedServiceBinder(pkg)) {
            is AppResult.Success -> Bundle().apply {
                putBoolean(SandboxIpcContract.KEY_OK, true)
                putBinder(SandboxIpcContract.KEY_SERVICE_BINDER, result.data)
            }

            is AppResult.Failure -> errorBundle(result.error.code, result.error.message)
        }
    }

    private fun handleResolveProviderAuthority(bridge: SandboxHostIpcBridge, extras: Bundle?): Bundle {
        val authority = extras?.getString(SandboxIpcContract.KEY_AUTHORITY).orEmpty()
        val userId = extras?.getInt(SandboxIpcContract.KEY_USER_ID, VirtualApp.DEFAULT_USER_ID)
            ?: VirtualApp.DEFAULT_USER_ID
        if (authority.isBlank()) {
            return errorBundle(CODE_INVALID_ARGS, "Missing authority in resolve_provider_authority")
        }
        return when (val result = runBlocking { bridge.handleResolveProviderAuthorityJson(authority, userId) }) {
            is AppResult.Success -> okPayloadBundle(result.data, SandboxIpcContract.METHOD_RESOLVE_PROVIDER_AUTHORITY)
            is AppResult.Failure -> errorBundle(result.error.code, result.error.message)
        }
    }

    private fun handleFetchVirtualPackage(bridge: SandboxHostIpcBridge, extras: Bundle?): Bundle {
        val pkg = extras?.getString(SandboxIpcContract.KEY_PACKAGE_NAME).orEmpty()
        val userId = extras?.getInt(SandboxIpcContract.KEY_USER_ID, VirtualApp.DEFAULT_USER_ID)
            ?: VirtualApp.DEFAULT_USER_ID
        if (pkg.isBlank()) {
            return errorBundle(CODE_INVALID_ARGS, "Missing package_name in fetch_virtual_package")
        }
        return when (val result = runBlocking { bridge.handleFetchVirtualPackageJson(pkg, userId) }) {
            is AppResult.Success -> okPayloadBundle(result.data, SandboxIpcContract.METHOD_FETCH_VIRTUAL_PACKAGE)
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

    private fun okPayloadBundle(payloadJson: String, methodName: String): Bundle {
        val bundle = Bundle().apply { putBoolean(SandboxIpcContract.KEY_OK, true) }
        return when (val encoded = payloadCodec.encodeToBundle(bundle, payloadJson, methodName)) {
            is AppResult.Success -> bundle
            is AppResult.Failure -> errorBundle(encoded.error.code, encoded.error.message)
        }
    }

    private fun decodeRequestPayload(extras: Bundle?, methodName: String): String? =
        (payloadCodec.decodeFromBundle(extras, methodName) as? AppResult.Success)?.data?.json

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
