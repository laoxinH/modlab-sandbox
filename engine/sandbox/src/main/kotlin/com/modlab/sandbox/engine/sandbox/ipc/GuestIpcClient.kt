package com.modlab.sandbox.engine.sandbox.ipc

import android.content.ContentProviderClient
import android.content.Context
import android.net.Uri
import android.os.Binder
import android.os.Bundle
import android.os.IBinder
import com.modlab.sandbox.core.common.logging.ModLabLogger
import com.modlab.sandbox.core.common.logging.NoOpModLabLogger
import com.modlab.sandbox.core.error.AppResult
import com.modlab.sandbox.core.error.EngineError
import com.modlab.sandbox.core.error.runCatchingResult
import com.modlab.sandbox.engine.api.LaunchStage
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.util.concurrent.ConcurrentHashMap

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

    fun reportLaunchStage(slotIndex: Int, packageName: String, userId: Int, stage: LaunchStage): AppResult<Unit> =
        AppResult.Success(Unit)

    fun resolveComponentSlot(
        packageName: String,
        processName: String,
        userId: Int,
        isolated: Boolean = false,
    ): AppResult<ComponentSlotResolutionPayload> = AppResult.Failure(
        EngineError.Binder(
            serviceName = "SandboxIpcProvider",
            methodName = SandboxIpcContract.METHOD_RESOLVE_COMPONENT_SLOT,
            code = AndroidGuestIpcClient.CODE_IPC_CALL_FAILED,
            message = "resolveComponentSlot not supported by this GuestControlChannel",
        ),
    )

    fun requestXposedServiceBinder(packageName: String, userId: Int): AppResult<IBinder> = AppResult.Failure(
        EngineError.Binder(
            serviceName = "SandboxIpcProvider",
            methodName = SandboxIpcContract.METHOD_GET_XPOSED_SERVICE_BINDER,
            code = AndroidGuestIpcClient.CODE_IPC_CALL_FAILED,
            message = "requestXposedServiceBinder not supported by this GuestControlChannel",
        ),
    )

    fun resolveProviderAuthority(authority: String, userId: Int): AppResult<ComponentSlotResolutionPayload> =
        AppResult.Failure(
            EngineError.Binder(
                serviceName = "SandboxIpcProvider",
                methodName = SandboxIpcContract.METHOD_RESOLVE_PROVIDER_AUTHORITY,
                code = AndroidGuestIpcClient.CODE_IPC_CALL_FAILED,
                message = "resolveProviderAuthority not supported by this GuestControlChannel",
            ),
        )

    fun fetchVirtualPackage(packageName: String, userId: Int): AppResult<VirtualPackageDto> = AppResult.Failure(
        EngineError.Binder(
            serviceName = "SandboxIpcProvider",
            methodName = SandboxIpcContract.METHOD_FETCH_VIRTUAL_PACKAGE,
            code = AndroidGuestIpcClient.CODE_IPC_CALL_FAILED,
            message = "fetchVirtualPackage not supported by this GuestControlChannel",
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
    private val payloadCodec: SandboxIpcPayloadCodec = SandboxIpcPayloadCodec(),
    private val clockMs: () -> Long = System::currentTimeMillis,
) : GuestControlChannel {
    private data class CachedPackageEntry(val result: AppResult<VirtualPackageDto>, val cachedAtMs: Long)

    private val authorityUri: Uri = Uri.parse("content://${SandboxIpcContract.authority(context.packageName)}")
    private val processLifeToken: Binder = Binder()
    private val virtualPackageCache = ConcurrentHashMap<String, CachedPackageEntry>()

    @Volatile
    private var xposedServiceHostKeepAlive: ContentProviderClient? = null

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

    override fun reportLaunchStage(
        slotIndex: Int,
        packageName: String,
        userId: Int,
        stage: LaunchStage,
    ): AppResult<Unit> = sendCommand(
        method = SandboxIpcContract.METHOD_REPORT_LAUNCH_STAGE,
        extras = Bundle().apply {
            putInt(SandboxIpcContract.KEY_SLOT_INDEX, slotIndex)
            putString(SandboxIpcContract.KEY_PACKAGE_NAME, packageName)
            putInt(SandboxIpcContract.KEY_USER_ID, userId)
            putString(SandboxIpcContract.KEY_LAUNCH_STAGE, stage.name)
        },
    )

    override fun resolveComponentSlot(
        packageName: String,
        processName: String,
        userId: Int,
        isolated: Boolean,
    ): AppResult<ComponentSlotResolutionPayload> = callForDecodedJson(
        method = SandboxIpcContract.METHOD_RESOLVE_COMPONENT_SLOT,
        extras = Bundle().apply {
            putString(SandboxIpcContract.KEY_PACKAGE_NAME, packageName)
            putString(SandboxIpcContract.KEY_PROCESS_NAME, processName)
            putInt(SandboxIpcContract.KEY_USER_ID, userId)
            if (isolated) putBoolean(SandboxIpcContract.KEY_ISOLATED_PROCESS, true)
        },
        errorDescription = "Failed to resolve component slot for $packageName ($processName)",
        defaultRemoteError = "Remote slot resolution error",
    ) { raw -> json.decodeFromString<ComponentSlotResolutionPayload>(raw) }

    override fun requestXposedServiceBinder(packageName: String, userId: Int): AppResult<IBinder> = runCatchingResult(
        errorMapper = { cause ->
            EngineError.Binder(
                serviceName = "SandboxIpcProvider",
                methodName = SandboxIpcContract.METHOD_GET_XPOSED_SERVICE_BINDER,
                code = CODE_IPC_CALL_FAILED,
                message = "Failed to acquire IXposedService binder for $packageName: ${cause.message}",
                cause = cause,
            )
        },
    ) {
        val extras = Bundle().apply {
            putString(SandboxIpcContract.KEY_PACKAGE_NAME, packageName)
            putInt(SandboxIpcContract.KEY_USER_ID, userId)
        }
        // Keep an active ContentProviderClient to SandboxIpcProvider while a sandboxed module manager
        // holds the host IXposedService binder so Android 15-17 Cached Apps Freezer cannot freeze
        // the host process and trigger BR_FROZEN_REPLY / DeadObjectException on RemotePreferences commits.
        val client = ensureXposedServiceHostKeepAlive()
        val reply = (
            client?.call(SandboxIpcContract.METHOD_GET_XPOSED_SERVICE_BINDER, null, extras)
                ?: context.contentResolver.call(
                    authorityUri,
                    SandboxIpcContract.METHOD_GET_XPOSED_SERVICE_BINDER,
                    null,
                    extras,
                )
            ) ?: throw IllegalStateException("ContentResolver.call returned null reply")
        if (!reply.getBoolean(SandboxIpcContract.KEY_OK, false)) {
            val code = reply.getString(SandboxIpcContract.KEY_ERROR_CODE) ?: CODE_IPC_REMOTE_ERROR
            val msg = reply.getString(SandboxIpcContract.KEY_ERROR_MESSAGE) ?: "Failed to obtain IXposedService binder"
            throw IllegalStateException("[$code] $msg")
        }
        reply.getBinder(SandboxIpcContract.KEY_SERVICE_BINDER)
            ?: throw IllegalStateException("Missing service_binder in get_xposed_service_binder reply")
    }

    private fun ensureXposedServiceHostKeepAlive(): ContentProviderClient? {
        xposedServiceHostKeepAlive?.let { return it }
        return synchronized(this) {
            xposedServiceHostKeepAlive ?: runCatching {
                context.contentResolver.acquireContentProviderClient(authorityUri)
            }.getOrNull()?.also { xposedServiceHostKeepAlive = it }
        }
    }

    override fun resolveProviderAuthority(authority: String, userId: Int): AppResult<ComponentSlotResolutionPayload> =
        callForDecodedJson(
            method = SandboxIpcContract.METHOD_RESOLVE_PROVIDER_AUTHORITY,
            extras = Bundle().apply {
                putString(SandboxIpcContract.KEY_AUTHORITY, authority)
                putInt(SandboxIpcContract.KEY_USER_ID, userId)
            },
            errorDescription = "Failed to resolve virtual provider authority '$authority'",
            defaultRemoteError = "Authority not virtual",
        ) { raw -> json.decodeFromString<ComponentSlotResolutionPayload>(raw) }

    override fun fetchVirtualPackage(packageName: String, userId: Int): AppResult<VirtualPackageDto> {
        val cacheKey = "$userId:$packageName"
        val now = clockMs()
        val cached = virtualPackageCache[cacheKey]
        if (cached != null) {
            val isFreshSuccess = cached.result is AppResult.Success
            val isFreshFailure = cached.result is AppResult.Failure &&
                (now - cached.cachedAtMs) < NEGATIVE_PACKAGE_CACHE_TTL_MS
            if (isFreshSuccess || isFreshFailure) {
                return cached.result
            }
        }
        val fetched = callForDecodedJson(
            method = SandboxIpcContract.METHOD_FETCH_VIRTUAL_PACKAGE,
            extras = Bundle().apply {
                putString(SandboxIpcContract.KEY_PACKAGE_NAME, packageName)
                putInt(SandboxIpcContract.KEY_USER_ID, userId)
            },
            errorDescription = "Failed to fetch virtual package '$packageName'",
            defaultRemoteError = "Virtual package not found",
        ) { raw -> json.decodeFromString<VirtualPackageDto>(raw) }
        virtualPackageCache[cacheKey] = CachedPackageEntry(result = fetched, cachedAtMs = clockMs())
        return fetched
    }

    private fun fetchViaContentProvider(
        targetPackageName: String,
        userId: Int,
        slotIndex: Int,
    ): AppResult<GuestLaunchBundle> = callForDecodedJson(
        method = SandboxIpcContract.METHOD_FETCH_LAUNCH_CONFIG,
        extras = Bundle().apply {
            putString(SandboxIpcContract.KEY_PACKAGE_NAME, targetPackageName)
            putInt(SandboxIpcContract.KEY_USER_ID, userId)
            putInt(SandboxIpcContract.KEY_SLOT_INDEX, slotIndex)
        },
        errorDescription = "IPC call failed for $targetPackageName (slot $slotIndex)",
        defaultRemoteError = "Remote IPC error",
    ) { raw -> json.decodeFromString<GuestLaunchBundle>(raw) }

    private fun <T> callForDecodedJson(
        method: String,
        extras: Bundle,
        errorDescription: String,
        defaultRemoteError: String,
        decoder: (String) -> T,
    ): AppResult<T> = runCatchingResult(
        errorMapper = { cause ->
            EngineError.Binder(
                serviceName = "SandboxIpcProvider",
                methodName = method,
                code = CODE_IPC_CALL_FAILED,
                message = "$errorDescription: ${cause.message}",
                cause = cause,
            )
        },
    ) {
        val startedAtMs = clockMs()
        val reply = context.contentResolver.call(authorityUri, method, null, extras)
            ?: throw IllegalStateException("ContentResolver.call returned null reply")
        if (!reply.getBoolean(SandboxIpcContract.KEY_OK, false)) {
            val code = reply.getString(SandboxIpcContract.KEY_ERROR_CODE) ?: CODE_IPC_REMOTE_ERROR
            val msg = reply.getString(SandboxIpcContract.KEY_ERROR_MESSAGE) ?: defaultRemoteError
            throw IllegalStateException("[$code] $msg")
        }
        val decoded = when (val decodeResult = payloadCodec.decodeFromBundle(reply, method)) {
            is AppResult.Success -> decodeResult.data

            is AppResult.Failure -> throw IllegalStateException(
                "[${decodeResult.error.code}] ${decodeResult.error.message}",
                decodeResult.error.cause,
            )
        }
        val elapsedMs = (clockMs() - startedAtMs).coerceAtLeast(0L)
        if (decoded.usedSharedMemory) {
            logger.i(
                TAG,
                "Decoded large IPC payload via SharedMemory",
                mapOf(
                    "method" to method,
                    "bytes" to decoded.byteSize.toString(),
                    "elapsedMs" to elapsedMs.toString(),
                ),
            )
        }
        decoder(decoded.json)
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
    ): AppResult<Unit> {
        val extras = Bundle().apply(configureExtras)
        val encoded = payloadCodec.encodeToBundle(extras, payloadJson, method)
        if (encoded is AppResult.Failure) {
            return encoded
        }
        return sendCommand(method = method, extras = extras)
    }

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
        private const val NEGATIVE_PACKAGE_CACHE_TTL_MS = 10_000L
        private const val TAG = "GuestIpcClient"
    }
}
