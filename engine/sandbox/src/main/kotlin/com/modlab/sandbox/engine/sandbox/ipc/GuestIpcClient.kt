package com.modlab.sandbox.engine.sandbox.ipc

import android.content.Context
import android.net.Uri
import android.os.Binder
import android.os.Bundle
import com.modlab.sandbox.core.common.logging.ModLabLogger
import com.modlab.sandbox.core.common.logging.NoOpModLabLogger
import com.modlab.sandbox.core.error.AppResult
import com.modlab.sandbox.core.error.EngineError
import com.modlab.sandbox.core.error.runCatchingResult
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/**
 * Abstraction for `:p0`..`:p15` guest processes to query host launch configs and push heartbeats/telemetry.
 */
interface GuestControlChannel {
    fun fetchLaunchBundle(targetPackageName: String, userId: Int, slotIndex: Int): AppResult<GuestLaunchBundle>

    fun reportSlotHeartbeat(payload: SlotHeartbeatPayload): AppResult<Unit>

    fun reportSlotExited(slotIndex: Int): AppResult<Unit> = AppResult.Success(Unit)

    fun reportTelemetry(payload: GuestTelemetryPayload): AppResult<Unit>

    fun reportCrashLoop(payload: CrashLoopPayload): AppResult<Unit> = AppResult.Success(Unit)

    fun reportXposedLogs(payload: XposedLogBatchPayload): AppResult<Unit> = AppResult.Success(Unit)

    fun resolveComponentSlot(
        packageName: String,
        processName: String,
        userId: Int,
    ): AppResult<ComponentSlotResolutionPayload> = AppResult.Failure(
        EngineError.Binder(
            serviceName = "SandboxIpcProvider",
            methodName = SandboxIpcContract.METHOD_RESOLVE_COMPONENT_SLOT,
            code = AndroidGuestIpcClient.CODE_IPC_CALL_FAILED,
            message = "resolveComponentSlot not supported by this GuestControlChannel",
        ),
    )
}

/**
 * Production guest-side IPC client that calls host [SandboxIpcProvider] first and seamlessly falls back
 * to the shared app-private [SandboxLaunchSnapshotStore] when IPC is temporarily unreachable.
 */
class AndroidGuestIpcClient(
    private val context: Context,
    private val snapshotStore: SandboxLaunchSnapshotStore,
    private val logger: ModLabLogger = NoOpModLabLogger,
    private val json: Json = Json { ignoreUnknownKeys = true },
) : GuestControlChannel {
    private val authorityUri: Uri = Uri.parse("content://${SandboxIpcContract.authority(context.packageName)}")
    private val processLifeToken: Binder = Binder()

    override fun fetchLaunchBundle(
        targetPackageName: String,
        userId: Int,
        slotIndex: Int,
    ): AppResult<GuestLaunchBundle> {
        val ipcResult = fetchViaContentProvider(targetPackageName, userId, slotIndex)
        if (ipcResult is AppResult.Success) {
            return ipcResult
        }
        val ipcFailure = ipcResult as AppResult.Failure
        logger.w(
            TAG,
            "Host IPC fetch failed; falling back to shared launch snapshot",
            mapOf("slot" to slotIndex.toString(), "code" to ipcFailure.error.code),
        )
        return readFromSnapshotFallback(targetPackageName, slotIndex, ipcFailure)
    }

    override fun reportSlotHeartbeat(payload: SlotHeartbeatPayload): AppResult<Unit> = sendJsonCommand(
        method = SandboxIpcContract.METHOD_REPORT_SLOT_HEARTBEAT,
        payloadJson = json.encodeToString(payload),
        configureExtras = { putBinder(SandboxIpcContract.KEY_PROCESS_TOKEN, processLifeToken) },
    )

    override fun reportSlotExited(slotIndex: Int): AppResult<Unit> = sendCommand(
        method = SandboxIpcContract.METHOD_REPORT_SLOT_EXITED,
        extras = Bundle().apply { putInt(SandboxIpcContract.KEY_SLOT_INDEX, slotIndex) },
    )

    override fun reportTelemetry(payload: GuestTelemetryPayload): AppResult<Unit> =
        sendJsonCommand(SandboxIpcContract.METHOD_REPORT_TELEMETRY, json.encodeToString(payload))

    override fun reportCrashLoop(payload: CrashLoopPayload): AppResult<Unit> =
        sendJsonCommand(SandboxIpcContract.METHOD_REPORT_CRASH_LOOP, json.encodeToString(payload))

    override fun reportXposedLogs(payload: XposedLogBatchPayload): AppResult<Unit> =
        sendJsonCommand(SandboxIpcContract.METHOD_REPORT_XPOSED_LOGS, json.encodeToString(payload))

    override fun resolveComponentSlot(
        packageName: String,
        processName: String,
        userId: Int,
    ): AppResult<ComponentSlotResolutionPayload> = runCatchingResult(
        errorMapper = { cause ->
            EngineError.Binder(
                serviceName = "SandboxIpcProvider",
                methodName = SandboxIpcContract.METHOD_RESOLVE_COMPONENT_SLOT,
                code = CODE_IPC_CALL_FAILED,
                message = "Failed to resolve component slot for $packageName ($processName): ${cause.message}",
                cause = cause,
            )
        },
    ) {
        val extras = Bundle().apply {
            putString(SandboxIpcContract.KEY_PACKAGE_NAME, packageName)
            putString(SandboxIpcContract.KEY_PROCESS_NAME, processName)
            putInt(SandboxIpcContract.KEY_USER_ID, userId)
        }
        val reply = context.contentResolver.call(
            authorityUri,
            SandboxIpcContract.METHOD_RESOLVE_COMPONENT_SLOT,
            null,
            extras,
        ) ?: throw IllegalStateException("ContentResolver.call returned null reply")
        if (!reply.getBoolean(SandboxIpcContract.KEY_OK, false)) {
            val code = reply.getString(SandboxIpcContract.KEY_ERROR_CODE) ?: CODE_IPC_REMOTE_ERROR
            val msg = reply.getString(SandboxIpcContract.KEY_ERROR_MESSAGE) ?: "Remote slot resolution error"
            throw IllegalStateException("[$code] $msg")
        }
        val raw = reply.getString(SandboxIpcContract.KEY_PAYLOAD_JSON)
            ?: throw IllegalStateException("Missing payload_json in resolve_component_slot reply")
        json.decodeFromString<ComponentSlotResolutionPayload>(raw)
    }

    private fun fetchViaContentProvider(
        targetPackageName: String,
        userId: Int,
        slotIndex: Int,
    ): AppResult<GuestLaunchBundle> = runCatchingResult(
        errorMapper = { cause ->
            EngineError.Binder(
                serviceName = "SandboxIpcProvider",
                methodName = SandboxIpcContract.METHOD_FETCH_LAUNCH_CONFIG,
                code = CODE_IPC_CALL_FAILED,
                message = "IPC call failed for $targetPackageName (slot $slotIndex): ${cause.message}",
                cause = cause,
            )
        },
    ) {
        val extras = Bundle().apply {
            putString(SandboxIpcContract.KEY_PACKAGE_NAME, targetPackageName)
            putInt(SandboxIpcContract.KEY_USER_ID, userId)
            putInt(SandboxIpcContract.KEY_SLOT_INDEX, slotIndex)
        }
        val reply = context.contentResolver.call(
            authorityUri,
            SandboxIpcContract.METHOD_FETCH_LAUNCH_CONFIG,
            null,
            extras,
        ) ?: throw IllegalStateException("ContentResolver.call returned null reply")
        if (!reply.getBoolean(SandboxIpcContract.KEY_OK, false)) {
            val code = reply.getString(SandboxIpcContract.KEY_ERROR_CODE) ?: CODE_IPC_REMOTE_ERROR
            val msg = reply.getString(SandboxIpcContract.KEY_ERROR_MESSAGE) ?: "Remote IPC error"
            throw IllegalStateException("[$code] $msg")
        }
        val raw = reply.getString(SandboxIpcContract.KEY_PAYLOAD_JSON)
            ?: throw IllegalStateException("Missing payload_json in IPC reply")
        json.decodeFromString<GuestLaunchBundle>(raw)
    }

    private fun readFromSnapshotFallback(
        targetPackageName: String,
        slotIndex: Int,
        originalFailure: AppResult.Failure,
    ): AppResult<GuestLaunchBundle> {
        val snapResult = snapshotStore.read(slotIndex)
        val snapshot = (snapResult as? AppResult.Success)?.data
        val matchesTarget = snapshot != null &&
            (targetPackageName.isBlank() || snapshot.packageRecord.packageName == targetPackageName)
        return if (matchesTarget) {
            AppResult.Success(snapshot!!)
        } else {
            originalFailure
        }
    }

    private fun sendJsonCommand(
        method: String,
        payloadJson: String,
        configureExtras: Bundle.() -> Unit = {},
    ): AppResult<Unit> = sendCommand(
        method = method,
        extras = Bundle().apply {
            putString(SandboxIpcContract.KEY_PAYLOAD_JSON, payloadJson)
            configureExtras()
        },
    )

    private fun sendCommand(method: String, extras: Bundle): AppResult<Unit> = runCatchingResult(
        errorMapper = { cause ->
            EngineError.Binder(
                serviceName = "SandboxIpcProvider",
                methodName = method,
                code = CODE_IPC_CALL_FAILED,
                message = "Failed to report $method to host: ${cause.message}",
                cause = cause,
            )
        },
    ) {
        val reply = context.contentResolver.call(authorityUri, method, null, extras)
            ?: throw IllegalStateException("Null IPC reply for $method")
        if (!reply.getBoolean(SandboxIpcContract.KEY_OK, false)) {
            val msg = reply.getString(SandboxIpcContract.KEY_ERROR_MESSAGE) ?: "Host rejected $method"
            throw IllegalStateException(msg)
        }
    }

    companion object {
        const val CODE_IPC_CALL_FAILED = "ENG_BINDER_IPC_CALL"
        const val CODE_IPC_REMOTE_ERROR = "ENG_BINDER_IPC_REMOTE"
        private const val TAG = "GuestIpcClient"
    }
}
