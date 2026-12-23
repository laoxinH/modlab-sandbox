package com.modlab.sandbox.engine.sandbox.bootstrap

import android.app.Application
import android.content.Context
import android.content.pm.ApplicationInfo
import com.modlab.sandbox.core.error.AppResult
import com.modlab.sandbox.core.error.EngineError
import com.modlab.sandbox.engine.binder.BinderHealthSnapshot
import com.modlab.sandbox.engine.binder.BinderInstallReport
import com.modlab.sandbox.engine.nativeio.IoRuleSnapshot
import com.modlab.sandbox.engine.nativeio.NativeIoStatus
import com.modlab.sandbox.engine.sandbox.pkg.VirtualPackageRecord
import com.modlab.sandbox.engine.xposed.ModuleLoadReport
import io.mockk.mockk
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class GuestProcessBootstrapperTest {
    private val sampleRequest = GuestBootstrapRequest(
        hostPackageName = "com.modlab.sandbox",
        packageRecord = VirtualPackageRecord(
            packageName = "com.example.target",
            label = "Target",
            versionName = "1.0.0",
            versionCode = 1L,
            baseApkPath = "/sandbox/users/0/app/com.example.target/base.apk",
            nativeLibDir = "/sandbox/users/0/lib/arm64-v8a/com.example.target",
        ),
        slotIndex = 2,
        sandboxRoot = "/sandbox",
        hostPid = 3333,
    )

    private val okIoStatus = NativeIoStatus(
        libraryLoaded = true,
        initialized = true,
        interceptionEnabled = true,
        backendName = "BYTEHOOK",
        activeHookCount = 24,
        ruleCount = 8,
    )

    private val okBinderReport = BinderInstallReport(
        results = emptyMap(),
        healthSnapshot = BinderHealthSnapshot(
            totalCount = 15,
            installedCount = 15,
            degradedCount = 0,
            failedCount = 0,
            totalInvocations = 0L,
            totalErrors = 0L,
            services = emptyList(),
        ),
    )

    private val okEnvironment = GuestEnvironment(
        packageRecord = sampleRequest.packageRecord,
        applicationInfo = mockk<ApplicationInfo>(relaxed = true),
        classLoader = javaClass.classLoader!!,
        loadedApk = Any(),
        guestContext = mockk<Context>(relaxed = true),
    )

    private val okXposedReport = ModuleLoadReport(
        loadedModulePackages = listOf("com.mod.sample"),
        failures = emptyList(),
    )

    @Test
    fun `executes all 6 bootstrap stages in strict architecture order and publishes telemetry`() {
        val order = mutableListOf<GuestBootstrapStep>()
        val telemetryEvents = mutableListOf<String>()

        val bootstrapper = GuestProcessBootstrapper(
            hiddenApiStep = {
                order.add(GuestBootstrapStep.HIDDEN_API_EXEMPTION)
                AppResult.Success(Unit)
            },
            nativeIoStep = {
                order.add(GuestBootstrapStep.NATIVE_IO_INIT)
                AppResult.Success(okIoStatus)
            },
            binderStep = {
                order.add(GuestBootstrapStep.BINDER_PROXIES)
                AppResult.Success(okBinderReport)
            },
            environmentBuilder = {
                order.add(GuestBootstrapStep.GUEST_CLASSLOADER_AND_CONTEXT)
                AppResult.Success(okEnvironment)
            },
            xposedStep = { _, _ ->
                order.add(GuestBootstrapStep.XPOSED_RUNTIME)
                AppResult.Success(okXposedReport)
            },
            applicationLauncher = { _, _ ->
                order.add(GuestBootstrapStep.GUEST_APPLICATION_STARTUP)
                AppResult.Success(
                    GuestApplicationSession(mockk<Application>(relaxed = true), installedProviderCount = 2),
                )
            },
            telemetrySink = object : BootstrapTelemetrySink {
                override fun onHiddenApiExempted(exempted: Boolean) {
                    telemetryEvents.add("hiddenApi:$exempted")
                }

                override fun onNativeIoUpdated(status: NativeIoStatus) {
                    telemetryEvents.add("io:${status.backendName}")
                }

                override fun onBinderProxiesInstalled(report: BinderInstallReport) {
                    telemetryEvents.add("binder:${report.healthSnapshot.installedCount}")
                }

                override fun onXposedReady(ready: Boolean, report: ModuleLoadReport?) {
                    telemetryEvents.add("xposed:$ready:${report?.loadedModulePackages?.size}")
                }
            },
        )

        val result = bootstrapper.bootstrap(sampleRequest)
        val report = assertInstanceOf(AppResult.Success::class.java, result).data as GuestBootstrapReport

        assertEquals(GuestBootstrapStep.entries, order)
        assertEquals(GuestBootstrapStep.entries, report.completedSteps)
        assertEquals(2, report.applicationSession.installedProviderCount)
        assertEquals(listOf("hiddenApi:true", "io:BYTEHOOK", "binder:15", "xposed:true:1"), telemetryEvents)
    }

    @Test
    fun `short-circuits pipeline immediately when an intermediate stage fails`() {
        val executed = mutableListOf<GuestBootstrapStep>()
        val binderError = EngineError.Binder(
            serviceName = "activity_thread_h",
            methodName = "install",
            code = "ENG_BINDER_HANDLER_FAIL",
            message = "Simulated ActivityThread.mH hook failure",
        )

        val bootstrapper = GuestProcessBootstrapper(
            hiddenApiStep = {
                executed.add(GuestBootstrapStep.HIDDEN_API_EXEMPTION)
                AppResult.Success(Unit)
            },
            nativeIoStep = {
                executed.add(GuestBootstrapStep.NATIVE_IO_INIT)
                AppResult.Success(okIoStatus)
            },
            binderStep = {
                executed.add(GuestBootstrapStep.BINDER_PROXIES)
                AppResult.Failure(binderError)
            },
            environmentBuilder = {
                executed.add(GuestBootstrapStep.GUEST_CLASSLOADER_AND_CONTEXT)
                AppResult.Success(okEnvironment)
            },
            xposedStep = { _, _ ->
                executed.add(GuestBootstrapStep.XPOSED_RUNTIME)
                AppResult.Success(okXposedReport)
            },
            applicationLauncher = { _, _ ->
                executed.add(GuestBootstrapStep.GUEST_APPLICATION_STARTUP)
                AppResult.Success(GuestApplicationSession(null, 0))
            },
        )

        val result = bootstrapper.bootstrap(sampleRequest)
        val failure = assertInstanceOf(AppResult.Failure::class.java, result)
        assertEquals(binderError, failure.error)
        assertEquals(
            listOf(
                GuestBootstrapStep.HIDDEN_API_EXEMPTION,
                GuestBootstrapStep.NATIVE_IO_INIT,
                GuestBootstrapStep.BINDER_PROXIES,
            ),
            executed,
        )
    }

    @Test
    fun `DefaultNativeIoBootstrapStep builds rules and activates PltHookBackend in order`() {
        val calls = mutableListOf<String>()
        var capturedSnapshot: IoRuleSnapshot? = null
        val fakeClient = object : NativeIoEngineClient {
            override fun initialize(debug: Boolean): AppResult<Unit> {
                calls.add("init:$debug")
                return AppResult.Success(Unit)
            }

            override fun syncRules(snapshot: IoRuleSnapshot): AppResult<Unit> {
                calls.add("sync:${snapshot.rules.size}")
                capturedSnapshot = snapshot
                return AppResult.Success(Unit)
            }

            override fun enableInterception(): AppResult<Unit> {
                calls.add("enable")
                return AppResult.Success(Unit)
            }

            override fun status(): NativeIoStatus = okIoStatus
        }

        val step = DefaultNativeIoBootstrapStep(fakeClient)
        val result = step.initializeAndActivate(sampleRequest.copy(debugNativeIo = true))

        assertInstanceOf(AppResult.Success::class.java, result)
        assertEquals("init:true", calls[0])
        assertTrue(calls[1].startsWith("sync:"))
        assertEquals("enable", calls[2])
        assertTrue(capturedSnapshot!!.rules.any { it.sourcePrefix == "/data/data/com.example.target" })
    }

    @Test
    fun `switches current thread contextClassLoader to guest ClassLoader before Xposed and Application startup`() {
        val guestClassLoader = object : ClassLoader(javaClass.classLoader) {}
        val guestEnv = okEnvironment.copy(classLoader = guestClassLoader)
        val previousLoader = Thread.currentThread().contextClassLoader
        var loaderDuringXposed: ClassLoader? = null
        var loaderDuringAppLaunch: ClassLoader? = null

        try {
            val bootstrapper = GuestProcessBootstrapper(
                hiddenApiStep = { AppResult.Success(Unit) },
                nativeIoStep = { AppResult.Success(okIoStatus) },
                binderStep = { AppResult.Success(okBinderReport) },
                environmentBuilder = { AppResult.Success(guestEnv) },
                xposedStep = { _, _ ->
                    loaderDuringXposed = Thread.currentThread().contextClassLoader
                    AppResult.Success(okXposedReport)
                },
                applicationLauncher = { _, _ ->
                    loaderDuringAppLaunch = Thread.currentThread().contextClassLoader
                    AppResult.Success(GuestApplicationSession(mockk<Application>(relaxed = true), 0))
                },
            )

            val result = bootstrapper.bootstrap(sampleRequest)
            assertInstanceOf(AppResult.Success::class.java, result)
            assertEquals(guestClassLoader, loaderDuringXposed)
            assertEquals(guestClassLoader, loaderDuringAppLaunch)
            assertEquals(guestClassLoader, Thread.currentThread().contextClassLoader)
        } finally {
            Thread.currentThread().contextClassLoader = previousLoader
        }
    }

    @Test
    fun `restores host mInitialApplication when Step 6 fails after Step 4 cleared it`() {
        val hostApp = mockk<Application>(relaxed = true)
        var currentInitialApp: Application? = hostApp
        val adapter = object : ActivityThreadBindingAdapter {
            override fun registerLoadedApkInPackages(packageName: String, loadedApk: Any) = AppResult.Success(Unit)

            override fun updateLoadedApkFields(
                loadedApk: Any,
                applicationInfo: ApplicationInfo,
                classLoader: ClassLoader,
            ) = AppResult.Success(Unit)

            override fun updateBoundApplication(
                loadedApk: Any,
                applicationInfo: ApplicationInfo,
                processName: String,
            ) = AppResult.Success(Unit)

            override fun bindLoadedApkApplication(loadedApk: Any, application: Application) = AppResult.Success(Unit)

            override fun bindActivityThreadApplication(application: Application): AppResult<Unit> {
                currentInitialApp = application
                return AppResult.Success(Unit)
            }

            override fun clearActivityThreadInitialApplication(): AppResult<Unit> {
                currentInitialApp = null
                return AppResult.Success(Unit)
            }

            override fun readActivityThreadInitialApplication(): Application? = currentInitialApp

            override fun bindOuterContext(guestContext: Context, application: Application) = AppResult.Success(Unit)
        }
        val stateBinder = ActivityThreadStateBinder(adapter)

        val bootstrapper = GuestProcessBootstrapper(
            hiddenApiStep = { AppResult.Success(Unit) },
            nativeIoStep = { AppResult.Success(okIoStatus) },
            binderStep = { AppResult.Success(okBinderReport) },
            environmentBuilder = {
                stateBinder.clearHostApplicationState()
                AppResult.Success(okEnvironment)
            },
            xposedStep = { _, _ -> AppResult.Success(okXposedReport) },
            applicationLauncher = { _, _ ->
                AppResult.Failure(
                    EngineError.Process(
                        slotIndex = 2,
                        packageName = "com.example.target",
                        code = DefaultGuestApplicationLauncher.CODE_APP_LAUNCH_FAILED,
                        message = "Simulated ClassNotFoundException during Application startup",
                    ),
                )
            },
            stateBinder = stateBinder,
        )

        val result = bootstrapper.bootstrap(sampleRequest)
        assertInstanceOf(AppResult.Failure::class.java, result)
        assertEquals(hostApp, currentInitialApp)
    }

    @Test
    fun `formatBootstrapDoneDetail appends moduleFailures summary only when failures exist`() {
        val clean = GuestProcessBootstrapper.formatBootstrapDoneDetail(okIoStatus, okBinderReport, okXposedReport)
        assertTrue(!clean.contains("moduleFailures="))

        val failedReport = ModuleLoadReport(
            loadedModulePackages = emptyList(),
            failures = listOf(
                EngineError.Xposed(
                    modulePackage = "com.mod.broken",
                    code = "ENG_XP_MODULE_LOAD_FAILED",
                    message = "ClassNotFoundException: com.mod.broken.Entry",
                ),
            ),
        )
        val withFailure = GuestProcessBootstrapper.formatBootstrapDoneDetail(okIoStatus, okBinderReport, failedReport)
        assertTrue(withFailure.contains("moduleFailures=1"))
        assertTrue(withFailure.contains("firstModuleFailure=com.mod.broken:ENG_XP_MODULE_LOAD_FAILED:"))
    }
}
