package com.modlab.sandbox.engine.sandbox.ipc

import com.modlab.sandbox.core.common.logging.ModLabLogger
import com.modlab.sandbox.core.common.logging.NoOpModLabLogger
import com.modlab.sandbox.core.error.AppResult
import com.modlab.sandbox.core.error.EngineError
import com.modlab.sandbox.core.model.ModuleScope
import com.modlab.sandbox.core.model.PackageSignatureSnapshot
import com.modlab.sandbox.core.model.SharedPublicDirectory
import com.modlab.sandbox.core.model.SharedPublicDirectory.Companion.toAllExemptPrefixes
import com.modlab.sandbox.core.model.StealthPolicy
import com.modlab.sandbox.core.model.XposedModule
import com.modlab.sandbox.engine.binder.BinderHealthSnapshot
import com.modlab.sandbox.engine.binder.BinderInstallReport
import com.modlab.sandbox.engine.nativeio.NativeIoStatus
import com.modlab.sandbox.engine.sandbox.bootstrap.BootstrapTelemetrySink
import com.modlab.sandbox.engine.sandbox.controller.SandboxPackageInstaller
import com.modlab.sandbox.engine.sandbox.path.SandboxPathLayout
import com.modlab.sandbox.engine.sandbox.persistence.SandboxPersistenceAdapter
import com.modlab.sandbox.engine.sandbox.persistence.StealthPolicyProvider
import com.modlab.sandbox.engine.sandbox.pkg.VirtualPackageRecord
import com.modlab.sandbox.engine.sandbox.pkg.VirtualPackageStore
import com.modlab.sandbox.engine.sandbox.process.SandboxCoreCoordinator
import com.modlab.sandbox.engine.stealth.signature.OriginalSignatureExtractor
import com.modlab.sandbox.engine.stealth.signature.PackageSignatureCache
import com.modlab.sandbox.engine.xposed.ModuleLoadReport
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
    private val signatureExtractor: ApkSignatureExtractor = ApkSignatureExtractor { apkPath, packageName, versionCode ->
        OriginalSignatureExtractor.extractFromApkJar(File(apkPath), packageName, versionCode)
    },
    private val signatureCache: PackageSignatureCache = PackageSignatureCache,
    private val onCrashLoopDetected: (EngineError.Process) -> Unit = {},
    private val logger: ModLabLogger = NoOpModLabLogger,
    private val json: Json = Json { ignoreUnknownKeys = true },
) : SandboxLaunchSnapshotPublisher {
    override suspend fun publishLaunchSnapshot(packageName: String, userId: Int, slotIndex: Int) {
        crashLoopBreaker.reset(slotIndex)
        prepareAndFetchLaunchBundle(packageName, userId, slotIndex)
    }

    suspend fun prepareAndFetchLaunchBundle(
        targetPackageName: String,
        userId: Int,
        slotIndex: Int,
        debugLogging: Boolean = false,
    ): AppResult<GuestLaunchBundle> {
        val pkgResult = resolveOrHydratePackage(targetPackageName, userId)
        if (pkgResult is AppResult.Failure) return pkgResult
        val pkgRecord = (pkgResult as AppResult.Success).data

        val allModules = loadAllKnownModules()
        val modules = filterEnabledModulesForTarget(allModules, targetPackageName, userId)
        val scopes = loadScopesForTarget(targetPackageName, userId)
        val exemptPrefixes = loadSharedPublicDirectories().toAllExemptPrefixes(userId).sorted()
        val stealthPolicy = loadStealthPolicy()
        val hiddenPackages = if (stealthPolicy.isPackageHidingActive) {
            allModules.map { it.packageName }.distinct().sorted()
        } else {
            emptyList()
        }
        val packageSignature = if (stealthPolicy.isSignatureSpoofingActive) {
            loadOrExtractPackageSignature(pkgRecord, userId)
        } else {
            null
        }
        val bundle = GuestLaunchBundle(
            slotIndex = slotIndex,
            sandboxRoot = pathLayout.sandboxRoot,
            hostPackageName = hostPackageName,
            hostUid = hostUid,
            packageRecord = pkgRecord.toDto(),
            moduleCandidates = modules.map { it.toDto() },
            explicitScopes = scopes.map { it.toDto() },
            exemptIoPrefixes = exemptPrefixes,
            debugLogging = debugLogging,
            stealthPolicy = stealthPolicy.toDto(),
            packageSignature = packageSignature?.toDto(),
            hiddenPackageNames = hiddenPackages,
        )
        snapshotStore.write(bundle)
        return AppResult.Success(bundle)
    }

    suspend fun handleFetchLaunchConfigJson(
        targetPackageName: String,
        userId: Int,
        slotIndex: Int,
    ): AppResult<String> = when (val res = prepareAndFetchLaunchBundle(targetPackageName, userId, slotIndex)) {
        is AppResult.Failure -> res
        is AppResult.Success -> AppResult.Success(json.encodeToString(res.data))
    }

    suspend fun handleSlotHeartbeat(payload: SlotHeartbeatPayload): AppResult<Unit> {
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
            is AppResult.Success -> AppResult.Success(Unit)
        }
    }

    fun handleGuestTelemetry(payload: GuestTelemetryPayload): AppResult<Unit> {
        telemetrySink.onHiddenApiExempted(payload.hiddenApiExempted)
        telemetrySink.onNativeIoUpdated(
            NativeIoStatus(
                libraryLoaded = payload.nativeIoReady,
                initialized = payload.nativeIoReady,
                interceptionEnabled = payload.nativeIoReady,
                backendName = payload.nativeIoBackend,
                activeHookCount = payload.activeHookCount,
                ruleCount = payload.ruleCount,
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
        telemetrySink.onXposedReady(
            ready = payload.xposedReady,
            report = ModuleLoadReport(
                loadedModulePackages = payload.loadedModulePackages,
                failures = emptyList(),
                lazySkipped = payload.xposedLazySkipped,
            ),
        )
        return AppResult.Success(Unit)
    }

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
        runCatching { sharedPublicDirsProvider() }.getOrElse { cause ->
            logger.w(TAG, "Failed to read shared public directories preference", emptyMap(), cause)
            emptySet()
        }

    private suspend fun loadStealthPolicy(): StealthPolicy =
        runCatching { stealthPolicyProvider.getStealthPolicy() }.getOrElse { cause ->
            logger.w(TAG, "Failed to read stealth policy preference", emptyMap(), cause)
            StealthPolicy()
        }

    private fun loadOrExtractPackageSignature(
        pkgRecord: VirtualPackageRecord,
        userId: Int,
    ): PackageSignatureSnapshot? {
        val cacheFile = File(
            pathLayout.appDir(userId, pkgRecord.packageName),
            PackageSignatureCache.DEFAULT_CACHE_FILE_NAME,
        )
        val cached = (signatureCache.read(cacheFile) as? AppResult.Success)?.data
        if (cached != null && isMatchingSignature(cached, pkgRecord)) {
            return cached
        }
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

    private fun isMatchingSignature(snapshot: PackageSignatureSnapshot, record: VirtualPackageRecord): Boolean =
        snapshot.packageName == record.packageName &&
            snapshot.versionCode == record.versionCode &&
            snapshot.signerCertsBase64.isNotEmpty()

    private suspend fun loadAllKnownModules(): List<XposedModule> =
        when (val result = persistence.observeModules().first()) {
            is AppResult.Success -> result.data

            is AppResult.Failure -> {
                logger.w(TAG, "Failed to read Xposed modules for guest IPC", mapOf("code" to result.error.code))
                emptyList()
            }
        }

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
        when (val result = persistence.getScopesForTarget(targetPackageName, userId)) {
            is AppResult.Success -> result.data

            is AppResult.Failure -> {
                logger.w(
                    TAG,
                    "Failed to read module scopes for guest IPC",
                    mapOf("packageName" to targetPackageName, "code" to result.error.code),
                )
                emptyList()
            }
        }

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
        val stopResult = coreCoordinator.stopPackage(payload.packageName, payload.userId)
        onCrashLoopDetected(error)
        return stopResult
    }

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
