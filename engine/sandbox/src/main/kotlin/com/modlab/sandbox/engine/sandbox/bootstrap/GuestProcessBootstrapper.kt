package com.modlab.sandbox.engine.sandbox.bootstrap

import com.modlab.sandbox.core.common.logging.ModLabLogger
import com.modlab.sandbox.core.common.logging.NoOpModLabLogger
import com.modlab.sandbox.core.error.AppResult
import com.modlab.sandbox.engine.api.LaunchStage
import com.modlab.sandbox.engine.binder.BinderInstallReport
import com.modlab.sandbox.engine.nativeio.NativeIoStatus
import com.modlab.sandbox.engine.sandbox.runtime.VirtualJobDispatcher
import com.modlab.sandbox.engine.sandbox.stub.StubRuntimeHooks
import com.modlab.sandbox.engine.xposed.ModuleLoadReport

/**
 * Callback notified whenever a guest bootstrap stage updates runtime health indicators.
 */
interface BootstrapTelemetrySink {
    fun onHiddenApiExempted(exempted: Boolean) = Unit

    fun onNativeIoUpdated(status: NativeIoStatus) = Unit

    fun onBinderProxiesInstalled(report: BinderInstallReport) = Unit

    fun onXposedReady(ready: Boolean, report: ModuleLoadReport? = null) = Unit
}

/**
 * Strict 6-step cold-start orchestrator for guest processes (`:p0`..`:p15`) per `docs/ARCHITECTURE.md`:
 *
 * 1. `HiddenApiBridge.exemptAll()`
 * 2. `engine:native-io` rule snapshot + `PltHookBackend` activation
 * 3. `engine:binder` ~15 core SystemService proxies + `ActivityThread.mH` callback
 * 4. Guest `LoadedApk` / `PathClassLoader` / isolated `ContextImpl`
 * 5. `engine:xposed` LSPlant + `libxposed API 102` scoped module loading
 * 6. Guest `Application` & `ContentProvider` startup callbacks
 *
 * Any failure in stage N immediately short-circuits stages N+1..6 and returns [AppResult.Failure].
 */
class GuestProcessBootstrapper(
    private val hiddenApiStep: HiddenApiExemptionStep,
    private val nativeIoStep: NativeIoBootstrapStep,
    private val binderStep: BinderProxyBootstrapStep,
    private val environmentBuilder: GuestEnvironmentBuilder,
    private val xposedStep: XposedBootstrapStep,
    private val applicationLauncher: GuestApplicationLauncher,
    private val telemetrySink: BootstrapTelemetrySink = object : BootstrapTelemetrySink {},
    private val contextClassLoaderSetter: (ClassLoader) -> Unit = { loader ->
        Thread.currentThread().contextClassLoader = loader
    },
    private val logger: ModLabLogger = NoOpModLabLogger,
) {
    fun bootstrap(
        request: GuestBootstrapRequest,
        onStageChanged: (LaunchStage) -> Unit = {},
    ): AppResult<GuestBootstrapReport> {
        val completed = mutableListOf<GuestBootstrapStep>()
        return when (val step1 = runStep1HiddenApi(request, completed)) {
            is AppResult.Failure -> step1
            is AppResult.Success -> runFromStep2(request, completed, onStageChanged)
        }
    }

    private fun runStep1HiddenApi(
        request: GuestBootstrapRequest,
        completed: MutableList<GuestBootstrapStep>,
    ): AppResult<Unit> {
        val result = hiddenApiStep.exemptAll()
        return when (result) {
            is AppResult.Failure -> {
                telemetrySink.onHiddenApiExempted(false)
                logFailure(GuestBootstrapStep.HIDDEN_API_EXEMPTION, request, result)
                result
            }

            is AppResult.Success -> {
                telemetrySink.onHiddenApiExempted(true)
                completed.add(GuestBootstrapStep.HIDDEN_API_EXEMPTION)
                result
            }
        }
    }

    private fun runFromStep2(
        request: GuestBootstrapRequest,
        completed: MutableList<GuestBootstrapStep>,
        onStageChanged: (LaunchStage) -> Unit,
    ): AppResult<GuestBootstrapReport> {
        onStageChanged(LaunchStage.MOUNTING_SANDBOX_IO)
        return when (val ioResult = nativeIoStep.initializeAndActivate(request)) {
            is AppResult.Failure -> {
                logFailure(GuestBootstrapStep.NATIVE_IO_INIT, request, ioResult)
                ioResult
            }

            is AppResult.Success -> {
                telemetrySink.onNativeIoUpdated(ioResult.data)
                completed.add(GuestBootstrapStep.NATIVE_IO_INIT)
                runFromStep3(request, completed, ioResult.data, onStageChanged)
            }
        }
    }

    private fun runFromStep3(
        request: GuestBootstrapRequest,
        completed: MutableList<GuestBootstrapStep>,
        ioStatus: NativeIoStatus,
        onStageChanged: (LaunchStage) -> Unit,
    ): AppResult<GuestBootstrapReport> = when (val binderResult = binderStep.installProxies(request)) {
        is AppResult.Failure -> {
            logFailure(GuestBootstrapStep.BINDER_PROXIES, request, binderResult)
            binderResult
        }

        is AppResult.Success -> {
            telemetrySink.onBinderProxiesInstalled(binderResult.data)
            completed.add(GuestBootstrapStep.BINDER_PROXIES)
            runFromStep4(request, completed, ioStatus, binderResult.data, onStageChanged)
        }
    }

    private fun runFromStep4(
        request: GuestBootstrapRequest,
        completed: MutableList<GuestBootstrapStep>,
        ioStatus: NativeIoStatus,
        binderReport: BinderInstallReport,
        onStageChanged: (LaunchStage) -> Unit,
    ): AppResult<GuestBootstrapReport> = when (val envResult = environmentBuilder.buildEnvironment(request)) {
        is AppResult.Failure -> {
            logFailure(GuestBootstrapStep.GUEST_CLASSLOADER_AND_CONTEXT, request, envResult)
            envResult
        }

        is AppResult.Success -> {
            contextClassLoaderSetter(envResult.data.classLoader)
            binderStep.onGuestClassLoaderReady(envResult.data.classLoader)
            completed.add(GuestBootstrapStep.GUEST_CLASSLOADER_AND_CONTEXT)
            runFromStep5(request, completed, ioStatus, binderReport, envResult.data, onStageChanged)
        }
    }

    private fun runFromStep5(
        request: GuestBootstrapRequest,
        completed: MutableList<GuestBootstrapStep>,
        ioStatus: NativeIoStatus,
        binderReport: BinderInstallReport,
        environment: GuestEnvironment,
        onStageChanged: (LaunchStage) -> Unit,
    ): AppResult<GuestBootstrapReport> {
        onStageChanged(LaunchStage.LOADING_XPOSED_MODULES)
        return when (val xposedResult = xposedStep.initializeAndLoadModules(request, environment)) {
            is AppResult.Failure -> {
                telemetrySink.onXposedReady(false)
                logFailure(GuestBootstrapStep.XPOSED_RUNTIME, request, xposedResult)
                xposedResult
            }

            is AppResult.Success -> {
                telemetrySink.onXposedReady(!xposedResult.data.lazySkipped, xposedResult.data)
                completed.add(GuestBootstrapStep.XPOSED_RUNTIME)
                runStep6(request, completed, ioStatus, binderReport, environment, xposedResult.data, onStageChanged)
            }
        }
    }

    private fun runStep6(
        request: GuestBootstrapRequest,
        completed: MutableList<GuestBootstrapStep>,
        ioStatus: NativeIoStatus,
        binderReport: BinderInstallReport,
        environment: GuestEnvironment,
        xposedReport: ModuleLoadReport,
        onStageChanged: (LaunchStage) -> Unit,
    ): AppResult<GuestBootstrapReport> {
        onStageChanged(LaunchStage.INITIALIZING_APPLICATION)
        return when (val appResult = applicationLauncher.launchApplication(request, environment)) {
            is AppResult.Failure -> {
                logFailure(GuestBootstrapStep.GUEST_APPLICATION_STARTUP, request, appResult)
                appResult
            }

            is AppResult.Success -> {
                completed.add(GuestBootstrapStep.GUEST_APPLICATION_STARTUP)
                logger.i(
                    TAG,
                    "Guest process bootstrap completed",
                    mapOf(
                        "packageName" to request.packageRecord.packageName,
                        "slot" to request.slotIndex.toString(),
                        "loadedModules" to xposedReport.loadedModulePackages.size.toString(),
                    ),
                )
                val report = GuestBootstrapReport(
                    packageName = request.packageRecord.packageName,
                    userId = request.packageRecord.userId,
                    slotIndex = request.slotIndex,
                    sandboxRoot = request.sandboxRoot,
                    completedSteps = completed.toList(),
                    nativeIoStatus = ioStatus,
                    binderReport = binderReport,
                    xposedReport = xposedReport,
                    environment = environment,
                    applicationSession = appResult.data,
                )
                StubRuntimeHooks.jobDispatcher = VirtualJobDispatcher(report = report, logger = logger)
                AppResult.Success(report)
            }
        }
    }

    private fun logFailure(step: GuestBootstrapStep, request: GuestBootstrapRequest, failure: AppResult.Failure) {
        logger.e(
            TAG,
            "Guest bootstrap short-circuited",
            mapOf(
                "step" to step.name,
                "packageName" to request.packageRecord.packageName,
                "slot" to request.slotIndex.toString(),
                "errorCode" to failure.error.code,
            ),
            failure.error.cause,
        )
    }

    companion object {
        private const val TAG = "GuestBootstrapper"
    }
}
