package com.modlab.sandbox.engine.sandbox.bootstrap

import android.content.pm.ActivityInfo
import android.os.Process
import com.modlab.sandbox.core.common.logging.ModLabLogger
import com.modlab.sandbox.core.common.logging.NoOpModLabLogger
import com.modlab.sandbox.core.error.AppResult
import com.modlab.sandbox.core.model.VirtualApp
import com.modlab.sandbox.engine.binder.ActivityLaunchCallback
import com.modlab.sandbox.engine.binder.BinderContext
import com.modlab.sandbox.engine.binder.BinderHookResult
import com.modlab.sandbox.engine.binder.LaunchActivityEvent
import com.modlab.sandbox.engine.binder.LaunchActivityResolution
import com.modlab.sandbox.engine.binder.proxies.ActivityThreadHandlerProxy
import com.modlab.sandbox.engine.sandbox.ipc.CrashLoopCircuitBreaker
import com.modlab.sandbox.engine.sandbox.ipc.CrashLoopDecision
import com.modlab.sandbox.engine.sandbox.ipc.CrashLoopPayload
import com.modlab.sandbox.engine.sandbox.ipc.GuestControlChannel
import com.modlab.sandbox.engine.sandbox.ipc.GuestLaunchBundle
import com.modlab.sandbox.engine.sandbox.ipc.GuestTelemetryPayload
import com.modlab.sandbox.engine.sandbox.ipc.SlotHeartbeatPayload
import com.modlab.sandbox.engine.sandbox.ipc.toDomain
import com.modlab.sandbox.engine.sandbox.path.SandboxPathLayout
import com.modlab.sandbox.engine.sandbox.pkg.SandboxVirtualPackageDelegate
import com.modlab.sandbox.engine.sandbox.pkg.VirtualComponentKind
import com.modlab.sandbox.engine.sandbox.pkg.VirtualComponentResolver
import com.modlab.sandbox.engine.sandbox.pkg.VirtualPackageStore
import com.modlab.sandbox.engine.sandbox.process.StubIntentRewriter
import com.modlab.sandbox.engine.sandbox.runtime.VirtualActiveServices
import com.modlab.sandbox.engine.sandbox.stub.StubRuntimeHooks
import com.modlab.sandbox.engine.xposed.DiscoveredXposedModule
import com.modlab.sandbox.engine.xposed.XposedModuleMetadata
import com.modlab.sandbox.engine.xposed.XposedModuleMetadataParser
import kotlinx.coroutines.runBlocking
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Coordinates cold-start wiring inside a `:p0`..`:p15` guest slot process:
 *
 * 1. Installs early HiddenAPI exemption, `ActivityThread.mH` (`EXECUTE_TRANSACTION`) hook,
 *    and [StubRuntimeHooks.lifecycleHook] before Android instantiates the first Stub component.
 * 2. On first intercepted `LaunchActivityItem` (or Stub fallback), fetches [GuestLaunchBundle] via IPC
 *    (with shared file snapshot fallback), executes the 6-step [GuestProcessBootstrapper], reports
 *    PID heartbeat & telemetry back to the host, and rewrites the item to launch the real guest Activity.
 */
class GuestSlotRuntimeCoordinator(
    private val hostPackageName: String,
    private val hiddenApiStep: HiddenApiExemptionStep,
    private val intentRewriter: StubIntentRewriter,
    private val packageStore: VirtualPackageStore,
    private val componentResolver: VirtualComponentResolver,
    private val bootstrapper: GuestProcessBootstrapper,
    private val controlChannel: GuestControlChannel,
    private val handlerHolder: SharedActivityThreadHandlerHolder = SharedActivityThreadHandlerHolder(),
    private val earlyHandlerFactory: (BinderContext, ActivityLaunchCallback) -> ActivityThreadHandlerProxy =
        { ctx, cb -> ActivityThreadHandlerProxy(binderContext = ctx, initialCallback = cb) },
    private val crashLoopBreaker: CrashLoopCircuitBreaker? = null,
    private val pidProvider: () -> Int = { Process.myPid() },
    private val logger: ModLabLogger = NoOpModLabLogger,
) {
    private val earlyHooksInstalled = AtomicBoolean(false)
    private val bootstrapLock = Any()

    @Volatile
    private var activeSlotIndex: Int = UNASSIGNED_SLOT

    @Volatile
    private var bootstrappedReport: GuestBootstrapReport? = null

    fun currentBootstrapReport(): GuestBootstrapReport? = bootstrappedReport

    fun installEarlyHooks(slotIndex: Int): AppResult<Unit> {
        activeSlotIndex = slotIndex
        if (!earlyHooksInstalled.compareAndSet(false, true)) {
            return AppResult.Success(Unit)
        }
        val installResult = runEarlyHookSequence(slotIndex)
        if (installResult is AppResult.Failure) {
            earlyHooksInstalled.set(false)
        }
        return installResult
    }

    private fun runEarlyHookSequence(slotIndex: Int): AppResult<Unit> {
        val hiddenApiRes = hiddenApiStep.exemptAll()
        if (hiddenApiRes is AppResult.Failure) return hiddenApiRes

        val earlyContext = BinderContext(
            hostPackageName = hostPackageName,
            guestPackageName = hostPackageName,
            userId = VirtualApp.DEFAULT_USER_ID,
            onDiagnostic = { err ->
                logger.w(TAG, "Early ActivityThread.mH diagnostic", mapOf("code" to err.code), err.cause)
            },
        )
        val callback = ActivityLaunchCallback { event -> onLaunchActivityIntercepted(slotIndex, event) }
        val hookResult = handlerHolder.getOrCreate(earlyContext, callback, earlyHandlerFactory).install()
        if (hookResult is BinderHookResult.Failed) {
            return AppResult.Failure(hookResult.error)
        }

        StubRuntimeHooks.lifecycleHook = { kind, stubSlot, _ ->
            onStubComponentCreated(kind, if (stubSlot >= 0) stubSlot else slotIndex)
        }
        StubRuntimeHooks.serviceDispatcher = VirtualActiveServices(
            intentRewriter = intentRewriter,
            ensureBootstrapped = ::ensureBootstrapped,
            logger = logger,
        )
        logger.i(TAG, "Early guest slot hooks installed", mapOf("slot" to slotIndex.toString()))
        return AppResult.Success(Unit)
    }

    internal fun onLaunchActivityIntercepted(slotIndex: Int, event: LaunchActivityEvent): LaunchActivityResolution {
        val unwrapped = event.intent
            ?.let { intentRewriter.unwrapStubIntent(it) as? AppResult.Success }
            ?.data ?: return LaunchActivityResolution.PassThrough

        val envelope = unwrapped.envelope
        val resolvedSlot = if (envelope.slotIndex >= 0) envelope.slotIndex else slotIndex
        val tripDecision = evaluateCrashLoopGuard(resolvedSlot, envelope.targetPackageName)
        if (tripDecision != null) {
            handleCrashLoopTripped(resolvedSlot, envelope.targetPackageName, envelope.userId, tripDecision)
            return LaunchActivityResolution.PassThrough
        }
        val bootstrapResult = ensureBootstrapped(
            slotIndex = resolvedSlot,
            targetPackageName = envelope.targetPackageName,
            userId = envelope.userId,
        )
        return when (bootstrapResult) {
            is AppResult.Failure -> {
                logger.e(
                    TAG,
                    "Guest cold-start bootstrap failed before LaunchActivityItem",
                    mapOf(
                        "slot" to resolvedSlot.toString(),
                        "packageName" to envelope.targetPackageName,
                        "code" to bootstrapResult.error.code,
                    ),
                    bootstrapResult.error.cause,
                )
                LaunchActivityResolution.PassThrough
            }

            is AppResult.Success -> {
                val activityInfo = resolveTargetActivityInfo(
                    report = bootstrapResult.data,
                    targetPackageName = envelope.targetPackageName,
                    targetClassName = envelope.targetClassName,
                    userId = envelope.userId,
                )
                LaunchActivityResolution.Rewrite(
                    targetIntent = unwrapped.targetIntent,
                    targetActivityInfo = activityInfo,
                )
            }
        }
    }

    internal fun onStubComponentCreated(componentKind: String, slotIndex: Int) {
        logger.d(TAG, "Stub component created", mapOf("kind" to componentKind, "slot" to slotIndex.toString()))
        val existing = bootstrappedReport
        if (existing != null) {
            reportHeartbeatSafe(slotIndex, existing.packageName, existing.userId)
            return
        }
        val bundleResult = controlChannel.fetchLaunchBundle("", VirtualApp.DEFAULT_USER_ID, slotIndex)
        if (bundleResult is AppResult.Success) {
            val pkg = bundleResult.data.packageRecord
            ensureBootstrappedWithBundle(bundleResult.data, pkg.packageName, pkg.userId)
        }
    }

    fun ensureBootstrapped(slotIndex: Int, targetPackageName: String, userId: Int): AppResult<GuestBootstrapReport> {
        bootstrappedReport?.takeIf { it.packageName == targetPackageName && it.userId == userId }?.let {
            return AppResult.Success(it)
        }
        val bundleResult = controlChannel.fetchLaunchBundle(targetPackageName, userId, slotIndex)
        if (bundleResult is AppResult.Failure) return bundleResult
        return ensureBootstrappedWithBundle((bundleResult as AppResult.Success).data, targetPackageName, userId)
    }

    private fun ensureBootstrappedWithBundle(
        bundle: GuestLaunchBundle,
        targetPackageName: String,
        userId: Int,
    ): AppResult<GuestBootstrapReport> = synchronized(bootstrapLock) {
        bootstrappedReport?.takeIf { it.packageName == targetPackageName && it.userId == userId }?.let {
            return@synchronized AppResult.Success(it)
        }
        val pkgRecord = bundle.packageRecord.toDomain()
        val putRes = runBlocking { packageStore.put(pkgRecord) }
        if (putRes is AppResult.Failure) return@synchronized putRes

        val metadataParser = XposedModuleMetadataParser()
        val discoveredModules = bundle.moduleCandidates.mapNotNull { dto ->
            val module = dto.toDomain()
            val apkFile = File(module.apkPath)
            val metadata = (metadataParser.parseApk(apkFile, module.packageName) as? AppResult.Success)?.data
                ?: XposedModuleMetadata(
                    minApiVersion = module.apiVersion,
                    targetApiVersion = module.apiVersion,
                    staticScope = false,
                    entryClasses = emptyList(),
                    defaultScopes = emptyList(),
                )
            DiscoveredXposedModule(module = module, metadata = metadata)
        }
        val request = GuestBootstrapRequest(
            slotIndex = bundle.slotIndex,
            sandboxRoot = bundle.sandboxRoot,
            hostPackageName = bundle.hostPackageName,
            hostUid = bundle.hostUid,
            packageRecord = pkgRecord,
            moduleCandidates = discoveredModules,
            explicitScopes = bundle.explicitScopes.map { it.toDomain() },
            debugNativeIo = bundle.debugLogging,
            exemptIoPrefixes = bundle.exemptIoPrefixes.toSet(),
            stealthPolicy = bundle.stealthPolicy.toDomain(),
            packageSignature = bundle.packageSignature?.toDomain(),
            hiddenPackageNames = bundle.hiddenPackageNames.toSet(),
        )
        when (val reportResult = bootstrapper.bootstrap(request)) {
            is AppResult.Failure -> reportResult

            is AppResult.Success -> {
                val report = reportResult.data
                bootstrappedReport = report
                reportHeartbeatSafe(report.slotIndex, report.packageName, report.userId)
                reportTelemetrySafe(report)
                AppResult.Success(report)
            }
        }
    }

    private fun resolveTargetActivityInfo(
        report: GuestBootstrapReport,
        targetPackageName: String,
        targetClassName: String,
        userId: Int,
    ): ActivityInfo? {
        val component = componentResolver.resolveComponent(
            packageName = targetPackageName,
            className = targetClassName,
            kind = VirtualComponentKind.ACTIVITY,
            userId = userId,
        ) ?: return null
        val resolvedRoot = report.sandboxRoot.ifBlank {
            File(report.environment.packageRecord.baseApkPath).parent.orEmpty()
        }
        val delegate = SandboxVirtualPackageDelegate(
            packageStore = packageStore,
            resolver = componentResolver,
            pathLayout = SandboxPathLayout(resolvedRoot),
            userId = userId,
        )
        val resolvedAppInfo = if (report.environment.applicationInfo.dataDir.isNullOrBlank()) {
            delegate.toApplicationInfo(report.environment.packageRecord)
        } else {
            report.environment.applicationInfo
        }
        return delegate.toActivityInfo(component, resolvedAppInfo)
    }

    private fun reportHeartbeatSafe(slotIndex: Int, packageName: String, userId: Int) {
        val result = controlChannel.reportSlotHeartbeat(
            SlotHeartbeatPayload(
                slotIndex = slotIndex,
                packageName = packageName,
                userId = userId,
                pid = pidProvider(),
            ),
        )
        if (result is AppResult.Failure) {
            logger.w(TAG, "Failed to report slot PID heartbeat", mapOf("code" to result.error.code))
        }
    }

    private fun reportTelemetrySafe(report: GuestBootstrapReport) {
        val binderHealth = report.binderReport.healthSnapshot
        val payload = GuestTelemetryPayload(
            slotIndex = report.slotIndex,
            packageName = report.packageName,
            hiddenApiExempted = GuestBootstrapStep.HIDDEN_API_EXEMPTION in report.completedSteps,
            nativeIoReady = report.nativeIoStatus.initialized && report.nativeIoStatus.interceptionEnabled,
            nativeIoBackend = report.nativeIoStatus.backendName,
            activeHookCount = report.nativeIoStatus.activeHookCount,
            ruleCount = report.nativeIoStatus.ruleCount,
            activeBinderProxyCount = binderHealth.installedCount + binderHealth.degradedCount,
            xposedReady = GuestBootstrapStep.XPOSED_RUNTIME in report.completedSteps &&
                !report.xposedReport.lazySkipped,
            loadedModulePackages = report.xposedReport.loadedModulePackages,
            xposedLazySkipped = report.xposedReport.lazySkipped,
        )
        val result = controlChannel.reportTelemetry(payload)
        if (result is AppResult.Failure) {
            logger.w(TAG, "Failed to report guest bootstrap telemetry", mapOf("code" to result.error.code))
        }
    }

    private fun evaluateCrashLoopGuard(slotIndex: Int, packageName: String): CrashLoopDecision.Trip? {
        if (bootstrappedReport != null) return null
        return crashLoopBreaker?.recordAndEvaluate(slotIndex, packageName) as? CrashLoopDecision.Trip
    }

    private fun handleCrashLoopTripped(
        slotIndex: Int,
        packageName: String,
        userId: Int,
        trip: CrashLoopDecision.Trip,
    ) {
        val message = "客体进程连续异常退出（${trip.windowMs / MS_PER_SECOND}s 内重启 ${trip.attemptCount} 次），" +
            "可能触发应用加固/反虚拟化保护"
        logger.e(
            TAG,
            message,
            mapOf(
                "slot" to slotIndex.toString(),
                "packageName" to packageName,
                "code" to CrashLoopCircuitBreaker.CODE_CRASH_LOOP_TRIPPED,
            ),
        )
        val payload = CrashLoopPayload(
            slotIndex = slotIndex,
            packageName = packageName,
            userId = userId,
            attemptCount = trip.attemptCount,
            windowMs = trip.windowMs,
            message = message,
        )
        StubRuntimeHooks.markCircuitBreakerTripped(slotIndex) {
            controlChannel.reportCrashLoop(payload)
        }
    }

    companion object {
        private const val TAG = "GuestSlotRuntime"
        private const val UNASSIGNED_SLOT = -1
        private const val MS_PER_SECOND = 1000L
    }
}
