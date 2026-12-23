package com.modlab.sandbox.engine.sandbox.ipc

import android.os.IBinder
import com.modlab.sandbox.core.common.logging.ModLabLogger
import com.modlab.sandbox.core.common.logging.NoOpModLabLogger
import com.modlab.sandbox.core.error.AppResult
import com.modlab.sandbox.core.error.EngineError
import com.modlab.sandbox.core.model.IconBadgePolicy
import com.modlab.sandbox.core.model.ModuleScope
import com.modlab.sandbox.core.model.ModuleScopeMatcher
import com.modlab.sandbox.core.model.ModuleSource
import com.modlab.sandbox.core.model.PackageSignatureSnapshot
import com.modlab.sandbox.core.model.SharedPublicDirectory
import com.modlab.sandbox.core.model.SharedPublicDirectory.Companion.toAllExemptPrefixes
import com.modlab.sandbox.core.model.StealthPolicy
import com.modlab.sandbox.core.model.VirtualApp
import com.modlab.sandbox.core.model.XposedModule
import com.modlab.sandbox.engine.sandbox.bootstrap.BootstrapTelemetrySink
import com.modlab.sandbox.engine.sandbox.controller.SandboxPackageInstaller
import com.modlab.sandbox.engine.sandbox.diagnostics.GuestAbnormalExitRecorder
import com.modlab.sandbox.engine.sandbox.diagnostics.WatchedSlotContext
import com.modlab.sandbox.engine.sandbox.diagnostics.XposedLogRingBuffer
import com.modlab.sandbox.engine.sandbox.path.SandboxPathLayout
import com.modlab.sandbox.engine.sandbox.path.appIconFile
import com.modlab.sandbox.engine.sandbox.path.logsDir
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
    private val abnormalExitRecorder: GuestAbnormalExitRecorder =
        GuestAbnormalExitRecorder(logsDir = File(pathLayout.logsDir()), logger = logger),
    private val hostModuleReconciler: HostModulePathReconciler? = null,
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
        isHostInstalledXposedModule = { pkg ->
            loadAllKnownModules().any { module ->
                module.packageName == pkg &&
                    module.source == ModuleSource.HOST_INSTALLED &&
                    !module.isSandboxSameUidHosted
            }
        },
        logger = logger,
        json = json,
    )

    override suspend fun publishLaunchSnapshot(packageName: String, userId: Int, slotIndex: Int) {
        slotDeathMonitor.unwatchSlot(slotIndex)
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
        val launchCtx = SandboxHostIpcPayloadCodec.resolveLaunchModuleContext(
            targetPackageName = pkgRecord.packageName,
            allModules = allModules,
            filterEnabledModules = { filterEnabledModulesForTarget(allModules, pkgRecord.packageName, userId) },
            loadStealthPolicy = { loadStealthPolicy(pkgRecord.packageName, userId) },
            loadExplicitScopes = { loadScopesForTarget(pkgRecord.packageName, userId) },
        )
        val persistedApp = loadPersistedApp(pkgRecord.packageName, userId)
        val sandboxPackages = SandboxVirtualProviderResolverHost.loadPersistedPackageNames {
            persistence.observeApps(userId)
        }.filterNot { it in launchCtx.hostModulePackages }
        val effectiveDebug = debugLogging ||
            runCatching { stealthPolicyProvider.isNativeIoDebugLogEnabled() }.getOrDefault(false)
        return SandboxHostIpcPayloadCodec.assembleLaunchBundle(
            slotIndex = slotIndex,
            sandboxRoot = pathLayout.sandboxRoot,
            hostPackageName = hostPackageName,
            hostUid = hostUid,
            pkgRecord = pkgRecord,
            launchCtx = launchCtx,
            exemptIoPrefixes = loadSharedPublicDirectories().toAllExemptPrefixes(userId).sorted(),
            effectiveDebug = effectiveDebug,
            packageSignature = resolveSignatureIfEnabled(launchCtx.stealthPolicy, pkgRecord, userId),
            sandboxPackages = sandboxPackages,
            resolvedProcess = resolvedProcess,
            persistedApp = persistedApp,
            iconPath = resolveIconPath(persistedApp, pkgRecord, userId),
            badgePolicy = loadIconBadgePolicy(),
            realPaths = resolveMatchingRealInstall(pkgRecord, userId),
            hostPaths = runCatching { hostInstallPathResolver() }.getOrNull(),
        )
    }

    private fun resolveMatchingRealInstall(pkgRecord: VirtualPackageRecord, userId: Int): RealInstallPaths? =
        runCatching { realInstallPathResolver(pkgRecord.packageName, userId) }
            .getOrNull()
            ?.takeIf { extension.matchesRealInstall(it, pkgRecord) }

    suspend fun handleFetchLaunchConfigJson(
        targetPackageName: String,
        userId: Int,
        slotIndex: Int,
    ): AppResult<String> = when (val res = prepareAndFetchLaunchBundle(targetPackageName, userId, slotIndex)) {
        is AppResult.Failure -> res
        is AppResult.Success -> AppResult.Success(json.encodeToString(res.data))
    }

    suspend fun handleSlotHeartbeat(payload: SlotHeartbeatPayload, processToken: IBinder? = null): AppResult<Unit> {
        val logFields = mapOf(
            "slot" to payload.slotIndex.toString(),
            "packageName" to payload.packageName,
            "pid" to payload.pid.toString(),
        )
        logger.i(TAG, "Received guest slot heartbeat", logFields)
        val result = coreCoordinator.adoptOrMarkSlotRunning(
            payload.slotIndex,
            payload.packageName,
            payload.userId,
            payload.pid,
        )
        if (result is AppResult.Failure) return result
        processToken?.let { token ->
            val proc = coreCoordinator.getSlotProcessName(payload.slotIndex) ?: payload.packageName
            val watched = WatchedSlotContext(payload.slotIndex, payload.packageName, payload.userId, proc, payload.pid)
            abnormalExitRecorder.watchSlotDeath(slotDeathMonitor, deathCleanupScope, watched, token, coreCoordinator) {
                onSyncTaskWatcher(coreCoordinator.activeSlotCount())
            }
        }
        onSyncTaskWatcher(coreCoordinator.activeSlotCount())
        return AppResult.Success(Unit)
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
    ): List<XposedModule> {
        val matched = allModules.filter { it.isEnabled }.filter { module ->
            val allScopes = (persistence.observeAllScopesForModule(module.packageName).first() as? AppResult.Success)
                ?.data
                .orEmpty()
            ModuleScopeMatcher.matchesTarget(module, allScopes, targetPackageName, userId)
        }
        return hostModuleReconciler?.reconcileForLaunch(matched, targetPackageName) ?: matched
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

    fun handleLaunchStageReport(slotIndex: Int, packageName: String, userId: Int, stageName: String): AppResult<Unit> =
        extension.handleLaunchStageReport(launchProgressBus, slotIndex, packageName, userId, stageName)

    suspend fun handleResolveComponentSlot(
        packageName: String,
        processName: String,
        userId: Int,
        isolated: Boolean = false,
    ): AppResult<ComponentSlotResolutionPayload> =
        extension.handleResolveComponentSlot(packageName, processName, userId, isolated)

    suspend fun handleResolveComponentSlotJson(
        packageName: String,
        processName: String,
        userId: Int,
        isolated: Boolean = false,
    ): AppResult<String> = extension.handleResolveComponentSlotJson(packageName, processName, userId, isolated)

    fun handleGetXposedServiceBinder(modulePackage: String): AppResult<IBinder> =
        xposedServiceRegistry.getOrCreateServiceBinder(modulePackage)

    suspend fun handleResolveProviderAuthorityJson(authority: String, userId: Int): AppResult<String> =
        virtualProviderHost.resolveProviderAuthorityJson(authority, userId)

    suspend fun handleFetchVirtualPackageJson(packageName: String, userId: Int): AppResult<String> =
        virtualProviderHost.fetchVirtualPackageJson(packageName, userId)

    fun decodeXposedLogs(payloadJson: String): AppResult<XposedLogBatchPayload> =
        extension.decodeXposedLogBatch(payloadJson)

    fun decodeHeartbeat(payloadJson: String): AppResult<SlotHeartbeatPayload> =
        SandboxHostIpcPayloadCodec.decode(json, payloadJson, SandboxIpcContract.METHOD_REPORT_SLOT_HEARTBEAT)

    fun decodeTelemetry(payloadJson: String): AppResult<GuestTelemetryPayload> =
        SandboxHostIpcPayloadCodec.decode(json, payloadJson, SandboxIpcContract.METHOD_REPORT_TELEMETRY)

    fun decodeCrashLoop(payloadJson: String): AppResult<CrashLoopPayload> =
        SandboxHostIpcPayloadCodec.decode(json, payloadJson, SandboxIpcContract.METHOD_REPORT_CRASH_LOOP)

    companion object {
        const val CODE_IPC_PAYLOAD_INVALID = "ENG_BINDER_IPC_JSON"
        private const val TAG = "SandboxHostIpc"
    }
}

object SandboxHostBridgeRegistry {
    @Volatile
    var activeBridge: SandboxHostIpcBridge? = null
}
