package com.modlab.sandbox.engine.sandbox.ipc

import android.os.IBinder
import com.modlab.sandbox.core.common.logging.ModLabLogger
import com.modlab.sandbox.core.common.logging.NoOpModLabLogger
import com.modlab.sandbox.core.error.AppResult
import com.modlab.sandbox.core.error.EngineError
import com.modlab.sandbox.core.model.IconBadgePolicy
import com.modlab.sandbox.core.model.ModuleScope
import com.modlab.sandbox.core.model.PackageSignatureSnapshot
import com.modlab.sandbox.core.model.SharedPublicDirectory
import com.modlab.sandbox.core.model.SharedPublicDirectory.Companion.toAllExemptPrefixes
import com.modlab.sandbox.core.model.StealthPolicy
import com.modlab.sandbox.core.model.VirtualApp
import com.modlab.sandbox.core.model.XposedModule
import com.modlab.sandbox.engine.sandbox.bootstrap.BootstrapTelemetrySink
import com.modlab.sandbox.engine.sandbox.controller.SandboxPackageInstaller
import com.modlab.sandbox.engine.sandbox.diagnostics.XposedLogRingBuffer
import com.modlab.sandbox.engine.sandbox.path.SandboxPathLayout
import com.modlab.sandbox.engine.sandbox.path.appIconFile
import com.modlab.sandbox.engine.sandbox.persistence.IconBadgePolicyProvider
import com.modlab.sandbox.engine.sandbox.persistence.SandboxPersistenceAdapter
import com.modlab.sandbox.engine.sandbox.persistence.StealthPolicyProvider
import com.modlab.sandbox.engine.sandbox.pkg.VirtualPackageRecord
import com.modlab.sandbox.engine.sandbox.pkg.VirtualPackageStore
import com.modlab.sandbox.engine.sandbox.process.ProcessSlotPool
import com.modlab.sandbox.engine.sandbox.process.SandboxCoreCoordinator
import com.modlab.sandbox.engine.stealth.signature.OriginalSignatureExtractor
import com.modlab.sandbox.engine.stealth.signature.PackageSignatureCache
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File

/**
 * Publishes launch snapshot configs before the host starts a `:p0`..`:p15` Stub Activity.
 */
fun interface SandboxLaunchSnapshotPublisher {
    suspend fun publishLaunchSnapshot(packageName: String, userId: Int, slotIndex: Int)
}

fun interface ApkSignatureExtractor {
    fun extract(apkPath: String, packageName: String, versionCode: Long): AppResult<PackageSignatureSnapshot>
}

/**
 * Real package install locations resolved in the host main process, before guest binder
 * virtualization rewrites `PackageManager` results to sandbox paths.
 */
data class RealInstallPaths(
    val sourceDir: String,
    val splitSourceDirs: List<String> = emptyList(),
    val nativeLibraryDir: String = "",
)

/**
 * Host-process IPC service handler backing [SandboxIpcProvider].
 *
 * Pure Kotlin + injected dependencies so all cross-process sync paths are 100% JVM unit-testable.
 */
@Suppress("TooManyFunctions")
class SandboxHostIpcBridge(
    private val hostPackageName: String,
    private val hostUid: Int,
    private val pathLayout: SandboxPathLayout,
    private val packageStore: VirtualPackageStore,
    private val packageInstaller: SandboxPackageInstaller,
    private val persistence: SandboxPersistenceAdapter,
    private val coreCoordinator: SandboxCoreCoordinator,
    private val telemetrySink: BootstrapTelemetrySink,
    private val snapshotStore: SandboxLaunchSnapshotStore,
    private val crashLoopBreaker: CrashLoopCircuitBreaker = CrashLoopCircuitBreaker(pathLayout),
    private val sharedPublicDirsProvider: suspend () -> Set<SharedPublicDirectory> = { emptySet() },
    private val stealthPolicyProvider: StealthPolicyProvider = StealthPolicyProvider { StealthPolicy() },
    private val iconBadgePolicyProvider: IconBadgePolicyProvider = IconBadgePolicyProvider { IconBadgePolicy() },
    private val signatureExtractor: ApkSignatureExtractor = ApkSignatureExtractor { apkPath, packageName, versionCode ->
        OriginalSignatureExtractor.extractFromApkJar(File(apkPath), packageName, versionCode)
    },
    private val realInstallPathResolver: (String, Int) -> RealInstallPaths? = { _, _ -> null },
    private val hostInstallPathResolver: () -> RealInstallPaths? = { null },
    private val signatureCache: PackageSignatureCache = PackageSignatureCache,
    private val onCrashLoopDetected: (EngineError.Process) -> Unit = {},
    private val xposedLogRingBuffer: XposedLogRingBuffer = XposedLogRingBuffer(),
    private val launchProgressBus: GuestLaunchProgressBus = GuestLaunchProgressBus(),
    private val slotDeathMonitor: SlotDeathMonitor = SlotDeathMonitor(),
    private val deathCleanupScope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
    private val onSyncTaskWatcher: (Int) -> Unit = {},
    private val logger: ModLabLogger = NoOpModLabLogger,
    private val json: Json = Json { ignoreUnknownKeys = true },
) : SandboxLaunchSnapshotPublisher {
    internal val activeSlotCount: Int
        get() = coreCoordinator.activeSlotCount()

    private val extension = SandboxHostIpcExtension(
        hostPackageName = hostPackageName,
        coreCoordinator = coreCoordinator,
        xposedLogRingBuffer = xposedLogRingBuffer,
        publishLaunchForSlot = { pkg, uid, slot, proc ->
            prepareAndFetchLaunchBundle(pkg, uid, slot, targetProcessName = proc)
        },
        logger = logger,
        json = json,
    )

    private val xposedServiceRegistry = XposedServiceHostRegistry(
        pathLayout = pathLayout,
        persistence = persistence,
        coreCoordinator = coreCoordinator,
        hostUid = hostUid,
        moduleVersionCodeResolver = { modulePkg ->
            packageStore.get(modulePkg, VirtualApp.DEFAULT_USER_ID)?.versionCode ?: 0L
        },
        logger = logger,
    )

    private val virtualProviderHost = SandboxVirtualProviderResolverHost(
        packageStore = packageStore,
        componentResolver = com.modlab.sandbox.engine.sandbox.pkg.VirtualComponentResolver(packageStore),
        listPersistedPackagesForUser = { uid ->
            SandboxVirtualProviderResolverHost.loadPersistedPackageNames { persistence.observeApps(uid) }
        },
        resolveOrHydratePackage = ::resolveOrHydratePackage,
        resolveComponentSlot = { pkg, proc, uid -> extension.handleResolveComponentSlot(pkg, proc, uid) },
        logger = logger,
        json = json,
    )

    override suspend fun publishLaunchSnapshot(packageName: String, userId: Int, slotIndex: Int) {
        crashLoopBreaker.reset(slotIndex)
        extension.clearRecentExit(slotIndex)
        onSyncTaskWatcher(coreCoordinator.activeSlotCount())
        prepareAndFetchLaunchBundle(packageName, userId, slotIndex)
    }

    suspend fun prepareAndFetchLaunchBundle(
        targetPackageName: String,
        userId: Int,
        slotIndex: Int,
        debugLogging: Boolean = false,
        targetProcessName: String = "",
    ): AppResult<GuestLaunchBundle> {
        val slotSnap = coreCoordinator.getSlotSnapshot(slotIndex)
        val effectivePkg = targetPackageName.ifBlank { slotSnap?.packageName.orEmpty() }
        val effectiveUserId = if (targetPackageName.isBlank() && slotSnap?.userId != null) slotSnap.userId else userId
        if (effectivePkg.isBlank()) {
            return AppResult.Failure(
                EngineError.Process(
                    slotIndex = slotIndex,
                    packageName = "",
                    code = CODE_IPC_PAYLOAD_INVALID,
                    message = "Slot P$slotIndex has no assigned package for launch config fetch",
                ),
            )
        }
        val pkgResult = resolveOrHydratePackage(effectivePkg, effectiveUserId)
        if (pkgResult is AppResult.Failure) return pkgResult
        val pkgRecord = (pkgResult as AppResult.Success).data
        val resolvedProcess = ProcessSlotPool.normalizeProcessName(
            effectivePkg,
            targetProcessName.ifBlank { slotSnap?.effectiveProcessName },
        )
        val bundle = buildLaunchBundle(pkgRecord, effectiveUserId, slotIndex, debugLogging, resolvedProcess)
        snapshotStore.write(bundle)
        return AppResult.Success(bundle)
    }

    private suspend fun buildLaunchBundle(
        pkgRecord: VirtualPackageRecord,
        userId: Int,
        slotIndex: Int,
        debugLogging: Boolean,
        resolvedProcess: String,
    ): GuestLaunchBundle {
        val allModules = loadAllKnownModules()
        val modules = filterEnabledModulesForTarget(allModules, pkgRecord.packageName, userId)
        val scopes = loadScopesForTarget(pkgRecord.packageName, userId)
        val exemptPrefixes = loadSharedPublicDirectories().toAllExemptPrefixes(userId).sorted()
        val stealthPolicy = loadStealthPolicy(pkgRecord.packageName, userId)
        val badgePolicy = loadIconBadgePolicy()
        val persistedApp = loadPersistedApp(pkgRecord.packageName, userId)
        val hiddenPackages = if (stealthPolicy.isPackageHidingActive) {
            allModules.map { it.packageName }.distinct().sorted()
        } else {
            emptyList()
        }
        val packageSignature = resolveSignatureIfEnabled(stealthPolicy, pkgRecord, userId)
        val realInstallPaths = runCatching {
            realInstallPathResolver(pkgRecord.packageName, userId)
        }.getOrNull()
        val hostInstallPaths = runCatching { hostInstallPathResolver() }.getOrNull()
        return GuestLaunchBundle(
            slotIndex = slotIndex,
            sandboxRoot = pathLayout.sandboxRoot,
            hostPackageName = hostPackageName,
            hostUid = hostUid,
            packageRecord = pkgRecord.toDto(),
            moduleCandidates = modules.map { it.toDto() },
            explicitScopes = scopes.map { it.toDto() },
            exemptIoPrefixes = exemptPrefixes,
            debugLogging =
            debugLogging || runCatching { stealthPolicyProvider.isNativeIoDebugLogEnabled() }.getOrDefault(false),
            stealthPolicy = stealthPolicy.toDto(),
            packageSignature = packageSignature?.toDto(),
            hiddenPackageNames = hiddenPackages,
            activeModulePackages = modules.map { it.packageName }.distinct().sorted(),
            sandboxPackageNames = SandboxVirtualProviderResolverHost.loadPersistedPackageNames {
                persistence.observeApps(userId)
            },
            targetProcessName = resolvedProcess,
            appLabel = persistedApp?.label?.takeIf { it.isNotBlank() } ?: pkgRecord.label,
            displayAlias = persistedApp?.displayAlias,
            iconPath = resolveIconPath(persistedApp, pkgRecord, userId),
            iconBadgeEnabled = badgePolicy.enabled,
            iconBadgePosition = badgePolicy.position.name,
            realInstallSourceDir = realInstallPaths?.sourceDir.orEmpty(),
            realInstallSplitDirs = realInstallPaths?.splitSourceDirs.orEmpty(),
            realInstallNativeLibDir = realInstallPaths?.nativeLibraryDir.orEmpty(),
            hostInstallSourceDir = hostInstallPaths?.sourceDir.orEmpty(),
            hostInstallSplitDirs = hostInstallPaths?.splitSourceDirs.orEmpty(),
            hostInstallNativeLibDir = hostInstallPaths?.nativeLibraryDir.orEmpty(),
        )
    }

    suspend fun handleFetchLaunchConfigJson(
        targetPackageName: String,
        userId: Int,
        slotIndex: Int,
    ): AppResult<String> = when (val res = prepareAndFetchLaunchBundle(targetPackageName, userId, slotIndex)) {
        is AppResult.Failure -> res
        is AppResult.Success -> AppResult.Success(json.encodeToString(res.data))
    }

    suspend fun handleSlotHeartbeat(payload: SlotHeartbeatPayload, processToken: IBinder? = null): AppResult<Unit> {
        logger.i(
            TAG,
            "Received guest slot heartbeat",
            mapOf(
                "slot" to payload.slotIndex.toString(),
                "packageName" to payload.packageName,
                "pid" to payload.pid.toString(),
            ),
        )
        return when (val result = coreCoordinator.markSlotProcessRunning(payload.slotIndex, payload.pid)) {
            is AppResult.Failure -> result

            is AppResult.Success -> {
                if (processToken != null) {
                    watchSlotDeath(payload.slotIndex, payload.pid, processToken)
                }
                onSyncTaskWatcher(coreCoordinator.activeSlotCount())
                AppResult.Success(Unit)
            }
        }
    }

    suspend fun handleSlotExited(slotIndex: Int): AppResult<Unit> {
        extension.recordSlotExit(slotIndex)
        slotDeathMonitor.unwatchSlot(slotIndex)
        logger.i(TAG, "Guest slot reported clean exit; releasing slot", mapOf("slot" to slotIndex.toString()))
        val result = coreCoordinator.releaseSlot(slotIndex)
        onSyncTaskWatcher(coreCoordinator.activeSlotCount())
        return result
    }

    suspend fun handleRecentsTaskRemoved(slotIndex: Int): AppResult<Unit> {
        val result = extension.handleRecentsTaskRemoved(slotIndex, slotDeathMonitor::unwatchSlot)
        onSyncTaskWatcher(coreCoordinator.activeSlotCount())
        return result
    }

    private fun watchSlotDeath(slotIndex: Int, reportedPid: Int, processToken: IBinder) {
        slotDeathMonitor.watchSlotProcess(slotIndex, processToken) { deadSlot ->
            deathCleanupScope.launch {
                val snapshot = coreCoordinator.getSlotSnapshot(deadSlot)
                if (snapshot == null || snapshot.pid == null || snapshot.pid == reportedPid) {
                    coreCoordinator.releaseSlot(deadSlot)
                }
            }
        }
    }

    fun handleGuestTelemetry(payload: GuestTelemetryPayload): AppResult<Unit> =
        extension.dispatchGuestTelemetry(telemetrySink, payload)

    private suspend fun resolveOrHydratePackage(packageName: String, userId: Int): AppResult<VirtualPackageRecord> {
        packageStore.get(packageName, userId)?.let { return AppResult.Success(it) }
        return when (val hydrated = packageInstaller.hydrateInstalledPackage(packageName, userId)) {
            is AppResult.Failure -> hydrated

            is AppResult.Success -> when (val put = packageStore.put(hydrated.data)) {
                is AppResult.Failure -> put
                is AppResult.Success -> AppResult.Success(hydrated.data)
            }
        }
    }

    private suspend fun loadSharedPublicDirectories(): Set<SharedPublicDirectory> =
        runCatching { sharedPublicDirsProvider() }.getOrDefault(emptySet())

    private suspend fun loadStealthPolicy(packageName: String, userId: Int): StealthPolicy = runCatching {
        stealthPolicyProvider.getStealthPolicyForApp(packageName, userId)
    }.getOrDefault(StealthPolicy())

    private suspend fun loadIconBadgePolicy(): IconBadgePolicy =
        runCatching { iconBadgePolicyProvider.getIconBadgePolicy() }.getOrDefault(IconBadgePolicy())

    private suspend fun loadPersistedApp(packageName: String, userId: Int): VirtualApp? =
        (persistence.getApp(packageName, userId) as? AppResult.Success)?.data

    private fun resolveIconPath(persistedApp: VirtualApp?, pkgRecord: VirtualPackageRecord, userId: Int): String? {
        val persistedPath = persistedApp?.iconPath?.takeIf { it.isNotBlank() }
        val recordPath = pkgRecord.iconPath?.takeIf { it.isNotBlank() }
        val diskFallback = pathLayout.appIconFile(userId, pkgRecord.packageName).takeIf { it.isFile }?.absolutePath
        return persistedPath ?: recordPath ?: diskFallback
    }

    private fun resolveSignatureIfEnabled(
        stealthPolicy: StealthPolicy,
        pkgRecord: VirtualPackageRecord,
        userId: Int,
    ): PackageSignatureSnapshot? = if (stealthPolicy.isSignatureSpoofingActive) {
        extension.loadOrExtractPackageSignature(
            pathLayout = pathLayout,
            signatureExtractor = signatureExtractor,
            signatureCache = signatureCache,
            pkgRecord = pkgRecord,
            userId = userId,
        )
    } else {
        null
    }

    private suspend fun loadAllKnownModules(): List<XposedModule> =
        (persistence.observeModules().first() as? AppResult.Success)?.data.orEmpty()

    private suspend fun filterEnabledModulesForTarget(
        allModules: List<XposedModule>,
        targetPackageName: String,
        userId: Int,
    ): List<XposedModule> = allModules.filter { it.isEnabled }.filter { module ->
        val allScopes = (persistence.observeAllScopesForModule(module.packageName).first() as? AppResult.Success)
            ?.data
            .orEmpty()
        allScopes.isEmpty() || allScopes.any { it.targetPackageName == targetPackageName && it.userId == userId }
    }

    private suspend fun loadScopesForTarget(targetPackageName: String, userId: Int): List<ModuleScope> =
        (persistence.getScopesForTarget(targetPackageName, userId) as? AppResult.Success)?.data.orEmpty()

    suspend fun handleCrashLoop(payload: CrashLoopPayload): AppResult<Unit> {
        val error = EngineError.Process(
            slotIndex = payload.slotIndex,
            packageName = payload.packageName,
            code = CrashLoopCircuitBreaker.CODE_CRASH_LOOP_TRIPPED,
            message = payload.message,
            context = mapOf(
                "attemptCount" to payload.attemptCount.toString(),
                "windowMs" to payload.windowMs.toString(),
            ),
        )
        logger.e(
            TAG,
            "Guest crash-loop circuit breaker tripped; releasing slot",
            mapOf(
                "slot" to payload.slotIndex.toString(),
                "packageName" to payload.packageName,
                "attempts" to payload.attemptCount.toString(),
                "code" to error.code,
            ),
        )
        slotDeathMonitor.unwatchSlot(payload.slotIndex)
        val stopResult = coreCoordinator.stopPackage(payload.packageName, payload.userId, resetCrashLoop = false)
        onCrashLoopDetected(error)
        return stopResult
    }

    fun handleXposedLogs(payload: XposedLogBatchPayload): AppResult<Unit> = extension.handleXposedLogBatch(payload)

    fun handleLaunchStageReport(slotIndex: Int, packageName: String, userId: Int, stageName: String): AppResult<Unit> {
        val stage = com.modlab.sandbox.engine.api.LaunchStage.entries.firstOrNull { it.name == stageName }
            ?: return AppResult.Failure(
                EngineError.Binder(
                    serviceName = "SandboxIpcProvider",
                    methodName = SandboxIpcContract.METHOD_REPORT_LAUNCH_STAGE,
                    code = CODE_IPC_PAYLOAD_INVALID,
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

    suspend fun handleResolveComponentSlot(
        packageName: String,
        processName: String,
        userId: Int,
    ): AppResult<ComponentSlotResolutionPayload> = extension.handleResolveComponentSlot(
        packageName = packageName,
        processName = processName,
        userId = userId,
    )

    suspend fun handleResolveComponentSlotJson(
        packageName: String,
        processName: String,
        userId: Int,
    ): AppResult<String> = extension.handleResolveComponentSlotJson(packageName, processName, userId)

    fun handleGetXposedServiceBinder(modulePackage: String): AppResult<IBinder> =
        xposedServiceRegistry.getOrCreateServiceBinder(modulePackage)

    suspend fun handleResolveProviderAuthorityJson(authority: String, userId: Int): AppResult<String> =
        virtualProviderHost.resolveProviderAuthorityJson(authority, userId)

    suspend fun handleFetchVirtualPackageJson(packageName: String, userId: Int): AppResult<String> =
        virtualProviderHost.fetchVirtualPackageJson(packageName, userId)

    fun decodeXposedLogs(payloadJson: String): AppResult<XposedLogBatchPayload> =
        extension.decodeXposedLogBatch(payloadJson)

    fun decodeHeartbeat(payloadJson: String): AppResult<SlotHeartbeatPayload> =
        decodeJson(payloadJson, SandboxIpcContract.METHOD_REPORT_SLOT_HEARTBEAT)

    fun decodeTelemetry(payloadJson: String): AppResult<GuestTelemetryPayload> =
        decodeJson(payloadJson, SandboxIpcContract.METHOD_REPORT_TELEMETRY)

    fun decodeCrashLoop(payloadJson: String): AppResult<CrashLoopPayload> =
        decodeJson(payloadJson, SandboxIpcContract.METHOD_REPORT_CRASH_LOOP)

    private inline fun <reified T> decodeJson(raw: String, methodName: String): AppResult<T> =
        com.modlab.sandbox.core.error.runCatchingResult(
            errorMapper = { cause ->
                EngineError.Binder(
                    serviceName = "SandboxIpcProvider",
                    methodName = methodName,
                    code = CODE_IPC_PAYLOAD_INVALID,
                    message = "Invalid IPC JSON payload for $methodName: ${cause.message}",
                    cause = cause,
                )
            },
        ) {
            json.decodeFromString<T>(raw)
        }

    companion object {
        const val CODE_IPC_PAYLOAD_INVALID = "ENG_BINDER_IPC_JSON"
        private const val TAG = "SandboxHostIpc"
    }
}

object SandboxHostBridgeRegistry {
    @Volatile
    var activeBridge: SandboxHostIpcBridge? = null
}
