package com.modlab.sandbox.engine.sandbox.ipc

import com.modlab.sandbox.core.common.logging.ModLabLogger
import com.modlab.sandbox.core.common.logging.NoOpModLabLogger
import com.modlab.sandbox.core.error.AppResult
import com.modlab.sandbox.core.error.EngineError
import com.modlab.sandbox.core.model.PackageSignatureSnapshot
import com.modlab.sandbox.core.model.XposedLogEntry
import com.modlab.sandbox.core.model.XposedLogLevel
import com.modlab.sandbox.engine.binder.BinderHealthSnapshot
import com.modlab.sandbox.engine.binder.BinderInstallReport
import com.modlab.sandbox.engine.nativeio.NativeIoStatus
import com.modlab.sandbox.engine.sandbox.bootstrap.BootstrapTelemetrySink
import com.modlab.sandbox.engine.sandbox.diagnostics.XposedLogRingBuffer
import com.modlab.sandbox.engine.sandbox.path.SandboxPathLayout
import com.modlab.sandbox.engine.sandbox.pkg.VirtualPackageRecord
import com.modlab.sandbox.engine.sandbox.process.ProcessSlotPool
import com.modlab.sandbox.engine.sandbox.process.SandboxCoreCoordinator
import com.modlab.sandbox.engine.sandbox.process.StubComponentNames
import com.modlab.sandbox.engine.stealth.signature.PackageSignatureCache
import com.modlab.sandbox.engine.xposed.ModuleLoadReport
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/**
 * Real package install locations resolved in the host main process, before guest binder
 * virtualization rewrites `PackageManager` results to sandbox paths.
 */
data class RealInstallPaths(
    val sourceDir: String,
    val splitSourceDirs: List<String> = emptyList(),
    val nativeLibraryDir: String = "",
    val versionCode: Long = -1L,
)

/**
 * Collaborator extracted from [SandboxHostIpcBridge] handling Phase 3A host-side IPC endpoints:
 * - [SandboxIpcContract.METHOD_REPORT_XPOSED_LOGS] -> appends guest Xposed log batches into [XposedLogRingBuffer]
 * - [SandboxIpcContract.METHOD_RESOLVE_COMPONENT_SLOT] -> allocates/reuses a `(pkg, processName, userId)` slot
 *   and publishes the launch snapshot with `targetProcessName` for cross-process component routing.
 * - Recents task removal cleanup -> stops all sibling slots belonging to the swiped slot's `(packageName, userId)`.
 */
internal class SandboxHostIpcExtension(
    private val hostPackageName: String,
    private val coreCoordinator: SandboxCoreCoordinator,
    private val xposedLogRingBuffer: XposedLogRingBuffer,
    private val publishLaunchForSlot: suspend (
        packageName: String,
        userId: Int,
        slotIndex: Int,
        targetProcessName: String,
    ) -> AppResult<GuestLaunchBundle>,
    private val logger: ModLabLogger = NoOpModLabLogger,
    private val json: Json = Json { ignoreUnknownKeys = true },
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private data class RecentSlotExit(val packageName: String, val userId: Int, val exitedAtMs: Long)

    private val recentExits = ConcurrentHashMap<Int, RecentSlotExit>()

    fun recordSlotExit(slotIndex: Int) {
        val snapshot = coreCoordinator.getSlotSnapshot(slotIndex)
        val pkg = snapshot?.packageName
        val uid = snapshot?.userId
        if (pkg != null && uid != null) {
            recentExits[slotIndex] = RecentSlotExit(pkg, uid, clock())
        }
    }

    fun clearRecentExit(slotIndex: Int) {
        recentExits.remove(slotIndex)
    }

    suspend fun handleRecentsTaskRemoved(slotIndex: Int, unwatchSlot: (Int) -> Unit = {}): AppResult<Unit> {
        val owner = resolveRemovedSlotOwner(slotIndex)
        if (owner == null) {
            logger.d(
                TAG,
                "Ignoring Recents task removal for unassigned slot",
                mapOf("slot" to slotIndex.toString()),
            )
            return AppResult.Success(Unit)
        }
        val (packageName, userId) = owner
        coreCoordinator.observeSlots().value
            .filter { it.isActive && it.packageName == packageName && it.userId == userId }
            .forEach { slot -> unwatchSlot(slot.slotIndex) }
        unwatchSlot(slotIndex)
        logger.i(
            TAG,
            "Recents task removed for guest slot; stopping all sibling slots",
            mapOf(
                "slot" to slotIndex.toString(),
                "packageName" to packageName,
                "userId" to userId.toString(),
            ),
        )
        return coreCoordinator.stopPackage(packageName, userId)
    }

    private fun resolveRemovedSlotOwner(slotIndex: Int): Pair<String, Int>? {
        val snapshot = coreCoordinator.getSlotSnapshot(slotIndex)
        val activePkg = snapshot?.takeIf { it.isActive }?.packageName
        val activeUser = snapshot?.takeIf { it.isActive }?.userId
        if (activePkg != null && activeUser != null) {
            recentExits.remove(slotIndex)
            return activePkg to activeUser
        }
        val recent = recentExits.remove(slotIndex)
        return if (recent != null && clock() - recent.exitedAtMs <= RECENT_EXIT_GRACE_MS) {
            recent.packageName to recent.userId
        } else {
            null
        }
    }
    fun dispatchGuestTelemetry(telemetrySink: BootstrapTelemetrySink, payload: GuestTelemetryPayload): AppResult<Unit> {
        telemetrySink.onHiddenApiExempted(payload.hiddenApiExempted)
        telemetrySink.onNativeIoUpdated(
            NativeIoStatus(
                libraryLoaded = payload.nativeIoReady,
                initialized = payload.nativeIoReady,
                interceptionEnabled = payload.nativeIoReady,
                backendName = payload.nativeIoBackend,
                activeHookCount = payload.activeHookCount,
                ruleCount = payload.ruleCount,
                seccompInstalled = payload.seccompInstalled,
                seccompTrapCount = payload.seccompTrapCount,
                seccompRedirectCount = payload.seccompRedirectCount,
                seccompProcVirtualizedCount = payload.seccompProcVirtualizedCount,
            ),
        )
        telemetrySink.onBinderProxiesInstalled(
            BinderInstallReport(
                results = emptyMap(),
                healthSnapshot = BinderHealthSnapshot(
                    totalCount = payload.activeBinderProxyCount,
                    installedCount = payload.activeBinderProxyCount,
                    degradedCount = 0,
                    failedCount = 0,
                    totalInvocations = 0L,
                    totalErrors = 0L,
                    services = emptyList(),
                ),
            ),
        )
        val reconstructedFailures = payload.moduleLoadFailures.map { item ->
            EngineError.Xposed(
                modulePackage = item.modulePackage,
                code = item.code,
                message = item.message,
            )
        }
        telemetrySink.onXposedReady(
            ready = payload.xposedReady,
            report = ModuleLoadReport(
                loadedModulePackages = payload.loadedModulePackages,
                failures = reconstructedFailures,
                lazySkipped = payload.xposedLazySkipped,
            ),
        )
        return AppResult.Success(Unit)
    }

    fun handleXposedLogBatch(payload: XposedLogBatchPayload): AppResult<Unit> {
        val entries = buildList {
            if (payload.droppedCount > 0) {
                add(
                    XposedLogEntry(
                        id = 0L,
                        timestampMs = payload.items.firstOrNull()?.timestampMs ?: System.currentTimeMillis(),
                        level = XposedLogLevel.WARN,
                        modulePackage = SYSTEM_MODULE_PACKAGE,
                        targetPackage = payload.targetPackage,
                        userId = payload.userId,
                        slotIndex = payload.slotIndex,
                        tag = TAG_OVERFLOW,
                        message = "Dropped ${payload.droppedCount} Xposed log entries due to guest buffer overflow",
                    ),
                )
            }
            for (item in payload.items) {
                add(
                    XposedLogEntry(
                        id = 0L,
                        timestampMs = item.timestampMs,
                        level = XposedLogLevel.fromAndroidPriority(item.priority),
                        modulePackage = item.modulePackage,
                        targetPackage = payload.targetPackage,
                        userId = payload.userId,
                        slotIndex = payload.slotIndex,
                        tag = item.tag,
                        message = item.message,
                        stackTrace = item.stackTrace,
                    ),
                )
            }
        }
        xposedLogRingBuffer.appendBatch(entries)
        return AppResult.Success(Unit)
    }

    suspend fun handleResolveComponentSlot(
        packageName: String,
        processName: String,
        userId: Int,
        isolated: Boolean = false,
    ): AppResult<ComponentSlotResolutionPayload> {
        val normalizedProcess = ProcessSlotPool.normalizeProcessName(packageName, processName)
        return if (isolated) {
            resolveRealIsolatedSlot(packageName, normalizedProcess, userId)
        } else {
            resolveStandardComponentSlot(packageName, normalizedProcess, userId)
        }
    }

    private suspend fun resolveStandardComponentSlot(
        packageName: String,
        normalizedProcess: String,
        userId: Int,
    ): AppResult<ComponentSlotResolutionPayload> {
        val allocationResult = coreCoordinator.acquireComponentSlot(
            packageName = packageName,
            processName = normalizedProcess,
            userId = userId,
        )
        if (allocationResult is AppResult.Failure) return allocationResult
        val allocation = (allocationResult as AppResult.Success).data

        val publishResult = publishLaunchForSlot(
            packageName,
            userId,
            allocation.slotIndex,
            allocation.processName,
        )
        if (publishResult is AppResult.Failure) {
            logger.w(
                TAG,
                "Failed to publish launch snapshot for resolved component slot",
                mapOf(
                    "packageName" to packageName,
                    "processName" to allocation.processName,
                    "slot" to allocation.slotIndex.toString(),
                    "code" to publishResult.error.code,
                ),
            )
            return publishResult
        }

        val stubAuthority = StubComponentNames.stubProviderAuthority(hostPackageName, allocation.slotIndex)
        logger.i(
            TAG,
            "Resolved component process slot",
            mapOf(
                "packageName" to packageName,
                "processName" to allocation.processName,
                "slot" to allocation.slotIndex.toString(),
                "reused" to allocation.reused.toString(),
            ),
        )
        return AppResult.Success(
            ComponentSlotResolutionPayload(
                slotIndex = allocation.slotIndex,
                processName = allocation.processName,
                stubProviderAuthority = stubAuthority,
                reused = allocation.reused,
            ),
        )
    }

    private fun resolveRealIsolatedSlot(
        packageName: String,
        normalizedProcess: String,
        userId: Int,
    ): AppResult<ComponentSlotResolutionPayload> {
        val result = coreCoordinator.acquireIsolatedComponentSlot(packageName, normalizedProcess, userId)
        if (result is AppResult.Failure) return result
        val allocation = (result as AppResult.Success).data
        logger.i(
            TAG,
            "Resolved genuine isolated process slot",
            mapOf(
                "packageName" to packageName,
                "processName" to allocation.processName,
                "isoSlot" to allocation.slotIndex.toString(),
                "reused" to allocation.reused.toString(),
            ),
        )
        return AppResult.Success(
            ComponentSlotResolutionPayload(
                slotIndex = allocation.slotIndex,
                processName = allocation.processName,
                stubProviderAuthority = "",
                reused = allocation.reused,
                isIsolatedSlot = true,
            ),
        )
    }

    suspend fun handleResolveComponentSlotJson(
        packageName: String,
        processName: String,
        userId: Int,
        isolated: Boolean = false,
    ): AppResult<String> = when (val res = handleResolveComponentSlot(packageName, processName, userId, isolated)) {
        is AppResult.Failure -> res
        is AppResult.Success -> AppResult.Success(json.encodeToString(res.data))
    }

    fun decodeXposedLogBatch(payloadJson: String): AppResult<XposedLogBatchPayload> =
        com.modlab.sandbox.core.error.runCatchingResult(
            errorMapper = { cause ->
                EngineError.Binder(
                    serviceName = "SandboxIpcProvider",
                    methodName = SandboxIpcContract.METHOD_REPORT_XPOSED_LOGS,
                    code = SandboxHostIpcBridge.CODE_IPC_PAYLOAD_INVALID,
                    message = "Invalid Xposed log batch JSON payload: ${cause.message}",
                    cause = cause,
                )
            },
        ) {
            json.decodeFromString<XposedLogBatchPayload>(payloadJson)
        }

    fun loadOrExtractPackageSignature(
        pathLayout: SandboxPathLayout,
        signatureExtractor: ApkSignatureExtractor,
        signatureCache: PackageSignatureCache,
        pkgRecord: VirtualPackageRecord,
        userId: Int,
    ): PackageSignatureSnapshot? {
        val cacheFile = File(
            pathLayout.appDir(userId, pkgRecord.packageName),
            PackageSignatureCache.DEFAULT_CACHE_FILE_NAME,
        )
        val cached = (signatureCache.read(cacheFile) as? AppResult.Success)?.data
        val isMatch = cached != null &&
            cached.packageName == pkgRecord.packageName &&
            cached.versionCode == pkgRecord.versionCode &&
            cached.signerCertsBase64.isNotEmpty()
        if (isMatch) return cached
        val extracted = signatureExtractor.extract(pkgRecord.baseApkPath, pkgRecord.packageName, pkgRecord.versionCode)
        return when (extracted) {
            is AppResult.Success -> {
                val writeResult = signatureCache.write(cacheFile, extracted.data)
                if (writeResult is AppResult.Failure) {
                    logger.w(
                        TAG,
                        "Failed to cache extracted APK signature",
                        mapOf("packageName" to pkgRecord.packageName, "code" to writeResult.error.code),
                    )
                }
                extracted.data
            }

            is AppResult.Failure -> {
                logger.w(
                    TAG,
                    "Failed to extract original APK signature for stealth spoofing",
                    mapOf("packageName" to pkgRecord.packageName, "code" to extracted.error.code),
                )
                null
            }
        }
    }

    fun handleLaunchStageReport(
        launchProgressBus: GuestLaunchProgressBus,
        slotIndex: Int,
        packageName: String,
        userId: Int,
        stageName: String,
    ): AppResult<Unit> {
        val stage = com.modlab.sandbox.engine.api.LaunchStage.entries.firstOrNull { it.name == stageName }
            ?: return AppResult.Failure(
                EngineError.Binder(
                    serviceName = "SandboxIpcProvider",
                    methodName = SandboxIpcContract.METHOD_REPORT_LAUNCH_STAGE,
                    code = SandboxHostIpcBridge.CODE_IPC_PAYLOAD_INVALID,
                    message = "Unknown launch stage '$stageName'",
                ),
            )
        launchProgressBus.publish(
            GuestLaunchProgressEvent(
                packageName = packageName,
                userId = userId,
                slotIndex = slotIndex,
                stage = stage,
            ),
        )
        return AppResult.Success(Unit)
    }

    fun matchesRealInstall(paths: RealInstallPaths, pkgRecord: VirtualPackageRecord): Boolean {
        val hostBase = File(paths.sourceDir)
        val sandboxBase = File(pkgRecord.baseApkPath)
        val versionMatches = paths.versionCode == pkgRecord.versionCode
        val sizeMatches = hostBase.isFile && sandboxBase.isFile && hostBase.length() == sandboxBase.length()
        val splitsMatch = paths.splitSourceDirs.size == pkgRecord.splitApkPaths.size
        val matched = versionMatches && sizeMatches && splitsMatch
        if (!matched) {
            logger.i(
                TAG,
                "Host install differs from sandbox package; using sandbox APK",
                mapOf(
                    "packageName" to pkgRecord.packageName,
                    "hostVersionCode" to paths.versionCode.toString(),
                    "sandboxVersionCode" to pkgRecord.versionCode.toString(),
                    "hostBaseBytes" to hostBase.length().toString(),
                    "sandboxBaseBytes" to sandboxBase.length().toString(),
                    "hostSplits" to paths.splitSourceDirs.size.toString(),
                    "sandboxSplits" to pkgRecord.splitApkPaths.size.toString(),
                ),
            )
        }
        return matched
    }

    companion object {
        private const val TAG = "SandboxHostIpcExt"
        private const val TAG_OVERFLOW = "LogBufferOverflow"
        private const val SYSTEM_MODULE_PACKAGE = "modlab.sandbox"
        private const val RECENT_EXIT_GRACE_MS = 5_000L
    }
}
