package com.modlab.sandbox.engine.sandbox.bootstrap

import android.app.Activity
import android.content.pm.ActivityInfo
import android.os.Process
import com.modlab.sandbox.core.common.logging.ModLabLogger
import com.modlab.sandbox.core.common.logging.NoOpModLabLogger
import com.modlab.sandbox.core.error.AppResult
import com.modlab.sandbox.core.error.EngineError
import com.modlab.sandbox.core.model.VirtualApp
import com.modlab.sandbox.engine.api.LaunchStage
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
import com.modlab.sandbox.engine.sandbox.ipc.GuestXposedLogForwarder
import com.modlab.sandbox.engine.sandbox.ipc.SlotHeartbeatPayload
import com.modlab.sandbox.engine.sandbox.ipc.toDomain
import com.modlab.sandbox.engine.sandbox.path.SandboxPathLayout
import com.modlab.sandbox.engine.sandbox.pkg.SandboxVirtualPackageDelegate
import com.modlab.sandbox.engine.sandbox.pkg.VirtualComponentKind
import com.modlab.sandbox.engine.sandbox.pkg.VirtualComponentResolver
import com.modlab.sandbox.engine.sandbox.pkg.VirtualPackageStore
import com.modlab.sandbox.engine.sandbox.process.GuestPrewarmContract
import com.modlab.sandbox.engine.sandbox.process.PrewarmOutcome
import com.modlab.sandbox.engine.sandbox.process.PrewarmOutcomeStatus
import com.modlab.sandbox.engine.sandbox.process.StubIntentRewriter
import com.modlab.sandbox.engine.sandbox.runtime.VirtualActiveServices
import com.modlab.sandbox.engine.sandbox.runtime.VirtualContentProviderDispatcher
import com.modlab.sandbox.engine.sandbox.stub.StubLifecycleHook
import com.modlab.sandbox.engine.sandbox.stub.StubRuntimeHooks
import kotlinx.coroutines.runBlocking
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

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
    private val xposedLogForwarder: GuestXposedLogForwarder? = null,
    private val pidProvider: () -> Int = { Process.myPid() },
    private val logger: ModLabLogger = NoOpModLabLogger,
) {
    private val earlyHooksInstalled = AtomicBoolean(false)
    private val bootstrapLock = Any()
    private val bootstrapOwnerThread = AtomicReference<Thread?>(null)
    private val prewarmRunner = GuestPrewarmRunner(hostPackageName = hostPackageName, logger = logger)
    private val stageReportExecutor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "modlab-stage-report").apply { isDaemon = true }
    }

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
            slotIndex = slotIndex,
            onDiagnostic = { err ->
                logger.w(TAG, "Early ActivityThread.mH diagnostic", mapOf("code" to err.code), err.cause)
            },
        )
        val callback = ActivityLaunchCallback { event -> onLaunchActivityIntercepted(slotIndex, event) }
        val hookResult = handlerHolder.getOrCreate(earlyContext, callback, earlyHandlerFactory).install()
        if (hookResult is BinderHookResult.Failed) {
            return AppResult.Failure(hookResult.error)
        }

        StubRuntimeHooks.lifecycleHook = object : StubLifecycleHook {
            override fun onStubComponentCreated(componentKind: String, slotIndex: Int, component: Any) =
                this@GuestSlotRuntimeCoordinator.onStubComponentCreated(componentKind, resolveSlot(slotIndex))

            override fun onStubActivityUnexpectedlyCreated(slotIndex: Int, activity: Activity): Boolean =
                StubActivityRecoveryHelper.recoverIfStubBypassed(
                    resolveSlot(slotIndex),
                    activity,
                    intentRewriter,
                    handlerHolder,
                    logger,
                )

            override fun onStubTaskRemoved(slotIndex: Int) =
                this@GuestSlotRuntimeCoordinator.onStubTaskRemoved(resolveSlot(slotIndex))

            override fun onStubActivityFinished(slotIndex: Int) =
                this@GuestSlotRuntimeCoordinator.onStubActivityFinished(resolveSlot(slotIndex))

            override fun onGuestFirstFrameRendered(slotIndex: Int, packageName: String, userId: Int) =
                reportLaunchStageAsync(resolveSlot(slotIndex), packageName, userId, LaunchStage.FIRST_FRAME_RENDERED)
        }
        StubRuntimeHooks.serviceDispatcher = VirtualActiveServices(
            intentRewriter = intentRewriter,
            ensureBootstrapped = ::ensureBootstrapped,
            logger = logger,
        )
        StubRuntimeHooks.providerDispatcher = VirtualContentProviderDispatcher(
            componentResolver = componentResolver,
            ensureBootstrappedForProvider = ::ensureBootstrappedForProvider,
            prewarmGuestSlot = ::prewarmSlot,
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
                runCatching {
                    unwrapped.targetIntent.setExtrasClassLoader(bootstrapResult.data.environment.classLoader)
                }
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
        // Avoid synchronous re-entrant IPC/bootstrap inside StubContentProvider.onCreate();
        // VirtualContentProviderDispatcher lazily runs ensureBootstrappedForProvider on first call.
        if (componentKind == KIND_PROVIDER) return
        val bundleResult = controlChannel.fetchLaunchBundle("", VirtualApp.DEFAULT_USER_ID, slotIndex)
        if (bundleResult is AppResult.Success) {
            val pkg = bundleResult.data.packageRecord
            ensureBootstrappedWithBundle(bundleResult.data, pkg.packageName, pkg.userId)
        }
    }

    fun prewarmSlot(slotIndex: Int, targetPackageName: String, userId: Int): PrewarmOutcome {
        val resolvedSlot = if (slotIndex >= 0) slotIndex else activeSlotIndex
        val existing = bootstrappedReport
        if (existing != null && targetPackageName.isNotBlank() &&
            (existing.packageName != targetPackageName || existing.userId != userId)
        ) {
            return PrewarmOutcome(
                status = PrewarmOutcomeStatus.DEAD_SLOT,
                error = EngineError.Process(
                    slotIndex = resolvedSlot,
                    packageName = targetPackageName,
                    code = GuestPrewarmContract.CODE_PREWARM_DEAD_SLOT,
                    message = "目标槽位 :p$resolvedSlot 仍驻留 ${existing.packageName}，正在切换干净槽位",
                ),
            )
        }
        return prewarmRunner.prewarm(
            slotIndex = resolvedSlot,
            targetPackageName = targetPackageName,
            userId = userId,
            currentReport = bootstrappedReport,
            onAlreadyReady = { existing -> reportHeartbeatSafe(resolvedSlot, existing.packageName, existing.userId) },
            bootstrapAction = {
                if (targetPackageName.isBlank()) {
                    ensureBootstrappedForProvider(resolvedSlot)
                } else {
                    ensureBootstrapped(resolvedSlot, targetPackageName, userId)
                }
            },
        )
    }

    fun ensureBootstrappedForProvider(slotIndex: Int): AppResult<GuestBootstrapReport> {
        bootstrappedReport?.let { return AppResult.Success(it) }
        val resolvedSlot = if (slotIndex >= 0) slotIndex else activeSlotIndex
        // A guest ContentProvider query can fire during Application.attachBaseContext (for example
        // NetEase TreasurePreferences from MMKV/startup-task threads). Bootstrapping recursively on
        // the main thread instantiates the Application twice; posting a prewarm to the main looper
        // from a background thread deadlocks because the main thread is waiting for those tasks.
        // While any bootstrap is in progress, answer provider queries with a fast failure instead
        // of blocking either thread.
        if (bootstrapOwnerThread.get() != null) return reentrantBootstrapFailure(resolvedSlot, "")
        return prewarmRunner.runOnMainLooper(resolvedSlot) {
            bootstrappedReport?.let { return@runOnMainLooper AppResult.Success(it) }
            val bundleResult = controlChannel.fetchLaunchBundle("", VirtualApp.DEFAULT_USER_ID, resolvedSlot)
            if (bundleResult is AppResult.Failure) return@runOnMainLooper bundleResult
            val bundle = (bundleResult as AppResult.Success).data
            val pkg = bundle.packageRecord
            ensureBootstrappedWithBundle(bundle, pkg.packageName, pkg.userId)
        }
    }

    fun ensureBootstrapped(slotIndex: Int, targetPackageName: String, userId: Int): AppResult<GuestBootstrapReport> {
        val existing = bootstrappedReport
        return when {
            existing != null && existing.packageName == targetPackageName && existing.userId == userId ->
                AppResult.Success(existing)

            existing != null -> AppResult.Failure(
                EngineError.Process(
                    slotIndex = slotIndex,
                    packageName = targetPackageName,
                    code = GuestPrewarmContract.CODE_PREWARM_DEAD_SLOT,
                    message = "Slot :p$slotIndex is already bound to ${existing.packageName} (u${existing.userId})",
                ),
            )

            else -> when (val bundleResult = controlChannel.fetchLaunchBundle(targetPackageName, userId, slotIndex)) {
                is AppResult.Failure -> bundleResult
                is AppResult.Success -> ensureBootstrappedWithBundle(bundleResult.data, targetPackageName, userId)
            }
        }
    }

    private fun ensureBootstrappedWithBundle(
        bundle: GuestLaunchBundle,
        targetPackageName: String,
        userId: Int,
    ): AppResult<GuestBootstrapReport> {
        if (isReentrantBootstrap()) return reentrantBootstrapFailure(bundle.slotIndex, targetPackageName)
        return synchronized(bootstrapLock) {
            bootstrappedReport?.takeIf { it.packageName == targetPackageName && it.userId == userId }?.let {
                return@synchronized AppResult.Success(it)
            }
            if (isReentrantBootstrap()) {
                return@synchronized reentrantBootstrapFailure(bundle.slotIndex, targetPackageName)
            }
            val pkgRecord = bundle.packageRecord.toDomain()
            val putRes = runBlocking { packageStore.put(pkgRecord) }
            if (putRes is AppResult.Failure) return@synchronized putRes

            xposedLogForwarder?.updateContext(
                slotIndex = bundle.slotIndex,
                targetPackage = pkgRecord.packageName,
                userId = pkgRecord.userId,
            )
            val request = GuestBootstrapBundleConverter.toBootstrapRequest(bundle, pkgRecord)
            val stageReporter: (LaunchStage) -> Unit = { stage ->
                reportLaunchStageAsync(bundle.slotIndex, pkgRecord.packageName, pkgRecord.userId, stage)
            }
            bootstrapOwnerThread.set(Thread.currentThread())
            try {
                when (val reportResult = bootstrapper.bootstrap(request, onStageChanged = stageReporter)) {
                    is AppResult.Failure -> reportResult

                    is AppResult.Success -> {
                        val report = reportResult.data
                        bootstrappedReport = report
                        if (handlerHolder.current()?.ensureFrontmostCallback() == true) {
                            logger.i(
                                TAG,
                                "Re-seated displaced ActivityThread.mH.mCallback after guest Application.onCreate",
                            )
                        }
                        reportHeartbeatSafe(report.slotIndex, report.packageName, report.userId)
                        reportTelemetrySafe(report)
                        AppResult.Success(report)
                    }
                }
            } finally {
                bootstrapOwnerThread.set(null)
            }
        }
    }

    private fun isReentrantBootstrap(): Boolean = bootstrapOwnerThread.get() === Thread.currentThread()

    private fun reentrantBootstrapFailure(slotIndex: Int, packageName: String): AppResult.Failure = AppResult.Failure(
        EngineError.Process(
            slotIndex = slotIndex,
            packageName = packageName,
            code = GuestPrewarmContract.CODE_PREWARM_REENTRANT,
            message = "Re-entrant guest bootstrap blocked during Application attach",
        ),
    )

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

    internal fun onStubTaskRemoved(slotIndex: Int) {
        if (slotIndex < 0) return
        crashLoopBreaker?.reset(slotIndex)
        logger.i(TAG, "Stub task removed from Recents; reporting slot exit", mapOf("slot" to slotIndex.toString()))
        reportSlotExitedSafe(slotIndex)
    }

    internal fun onStubActivityFinished(slotIndex: Int) {
        if (slotIndex < 0) return
        crashLoopBreaker?.reset(slotIndex)
        logger.i(TAG, "Last guest activity finished; reporting slot exit", mapOf("slot" to slotIndex.toString()))
        reportSlotExitedSafe(slotIndex)
    }

    private fun resolveSlot(slotIndex: Int): Int = if (slotIndex >= 0) slotIndex else activeSlotIndex

    private fun reportSlotExitedSafe(slotIndex: Int) {
        val result = controlChannel.reportSlotExited(slotIndex)
        if (result is AppResult.Failure) {
            logger.w(
                TAG,
                "Failed to report slot exit",
                mapOf(
                    "slot" to slotIndex.toString(),
                    "code" to result.error.code,
                ),
            )
        }
    }

    private fun reportLaunchStageAsync(slotIndex: Int, packageName: String, userId: Int, stage: LaunchStage) {
        if (packageName.isBlank()) return
        runCatching {
            stageReportExecutor.execute {
                controlChannel.reportLaunchStage(slotIndex, packageName, userId, stage)
            }
        }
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
        GuestBootstrapTelemetryReporter.reportTelemetrySafe(report, controlChannel, logger)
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
        private const val KIND_PROVIDER = "provider"
        private const val UNASSIGNED_SLOT = -1
        private const val MS_PER_SECOND = 1000L
    }
}
