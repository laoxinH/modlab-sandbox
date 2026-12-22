package com.modlab.sandbox.engine.sandbox.bootstrap

import android.app.Application
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.ApplicationInfo
import android.os.Handler
import android.os.Message
import com.modlab.sandbox.core.error.AppResult
import com.modlab.sandbox.core.error.EngineError
import com.modlab.sandbox.core.model.VirtualApp
import com.modlab.sandbox.engine.binder.BinderHealthSnapshot
import com.modlab.sandbox.engine.binder.BinderHookResult
import com.modlab.sandbox.engine.binder.BinderInstallReport
import com.modlab.sandbox.engine.binder.LaunchActivityEvent
import com.modlab.sandbox.engine.binder.LaunchActivityResolution
import com.modlab.sandbox.engine.binder.ServiceManagerHook
import com.modlab.sandbox.engine.binder.proxies.ActivityThreadHandlerAdapter
import com.modlab.sandbox.engine.binder.proxies.ActivityThreadHandlerProxy
import com.modlab.sandbox.engine.nativeio.NativeIoStatus
import com.modlab.sandbox.engine.sandbox.ipc.GuestControlChannel
import com.modlab.sandbox.engine.sandbox.ipc.GuestLaunchBundle
import com.modlab.sandbox.engine.sandbox.ipc.GuestTelemetryPayload
import com.modlab.sandbox.engine.sandbox.ipc.SlotHeartbeatPayload
import com.modlab.sandbox.engine.sandbox.ipc.toDto
import com.modlab.sandbox.engine.sandbox.pkg.VirtualComponentKind
import com.modlab.sandbox.engine.sandbox.pkg.VirtualComponentRecord
import com.modlab.sandbox.engine.sandbox.pkg.VirtualComponentResolver
import com.modlab.sandbox.engine.sandbox.pkg.VirtualPackageRecord
import com.modlab.sandbox.engine.sandbox.pkg.VirtualPackageStore
import com.modlab.sandbox.engine.sandbox.process.IntentCarrierBridge
import com.modlab.sandbox.engine.sandbox.process.StubComponentType
import com.modlab.sandbox.engine.sandbox.process.StubIntentEnvelope
import com.modlab.sandbox.engine.sandbox.process.StubIntentRewriter
import com.modlab.sandbox.engine.sandbox.process.UnwrappedStubIntent
import com.modlab.sandbox.engine.sandbox.stub.StubRuntimeHooks
import com.modlab.sandbox.engine.xposed.ModuleLoadReport
import io.mockk.every
import io.mockk.mockk
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class GuestSlotRuntimeCoordinatorTest {
    @AfterEach
    fun tearDown() {
        StubRuntimeHooks.lifecycleHook = null
    }

    @Test
    fun `installEarlyHooks wires handler and StubRuntimeHooks and cold-starts guest once`() {
        val stubIntent = mockk<Intent>(relaxed = true)
        val targetIntent = mockk<Intent>(relaxed = true)
        val record = sampleRecord()
        val heartbeats = mutableListOf<SlotHeartbeatPayload>()
        val telemetries = mutableListOf<GuestTelemetryPayload>()
        val bootstrapCount = intArrayOf(0)
        val coordinator = buildTestCoordinator(
            record = record,
            stubIntent = stubIntent,
            targetIntent = targetIntent,
            heartbeats = heartbeats,
            telemetries = telemetries,
            onBoot = { bootstrapCount[0]++ },
        )

        assertInstanceOf(AppResult.Success::class.java, coordinator.installEarlyHooks(3))
        assertNotNull(StubRuntimeHooks.lifecycleHook)

        val resolution = coordinator.onLaunchActivityIntercepted(
            3,
            LaunchActivityEvent(intent = stubIntent, activityInfo = null, activityToken = null),
        )
        val rewrite = assertInstanceOf(LaunchActivityResolution.Rewrite::class.java, resolution)
        assertEquals(targetIntent, rewrite.targetIntent)
        assertEquals("com.example.guest.MainActivity", rewrite.targetActivityInfo?.name)
        val dataDir = rewrite.targetActivityInfo?.applicationInfo?.dataDir
        assertEquals("/tmp/modlab/users/0/data/com.example.guest", dataDir)
        assertFalse(dataDir.orEmpty().contains("base.apk"))
        assertEquals(1, bootstrapCount[0])
        assertEquals(8888, heartbeats.single().pid)
        assertTrue(telemetries.single().xposedReady)

        coordinator.onLaunchActivityIntercepted(
            3,
            LaunchActivityEvent(intent = stubIntent, activityInfo = null, activityToken = null),
        )
        assertEquals(1, bootstrapCount[0])

        StubRuntimeHooks.lifecycleHook?.onStubComponentCreated("service", 3, Any())
        assertEquals(1, bootstrapCount[0])
        assertEquals(2, heartbeats.size)
    }

    @Test
    fun `onStubTaskRemoved and onStubActivityFinished forward reportSlotExited to controlChannel`() {
        val exitedSlots = mutableListOf<Int>()
        val record = sampleRecord()
        val store = VirtualPackageStore()
        val handlerProxy = mockk<ActivityThreadHandlerProxy>()
        every { handlerProxy.install() } returns BinderHookResult.Installed("activity_thread_h")
        every { handlerProxy.ensureFrontmostCallback() } returns false
        val coordinator = GuestSlotRuntimeCoordinator(
            hostPackageName = "com.modlab.sandbox",
            hiddenApiStep = HiddenApiExemptionStep { AppResult.Success(Unit) },
            intentRewriter = StubIntentRewriter(
                "com.modlab.sandbox",
                fakeCarrier(record, mockk(relaxed = true), mockk(relaxed = true)),
            ),
            packageStore = store,
            componentResolver = VirtualComponentResolver(store),
            bootstrapper = createFakeBootstrapper(record, onBoot = {}),
            controlChannel = object : GuestControlChannel {
                override fun fetchLaunchBundle(targetPackageName: String, userId: Int, slotIndex: Int) =
                    fakeChannel(record, mutableListOf(), mutableListOf()).fetchLaunchBundle(
                        targetPackageName,
                        userId,
                        slotIndex,
                    )

                override fun reportSlotHeartbeat(payload: SlotHeartbeatPayload) = AppResult.Success(Unit)

                override fun reportTelemetry(payload: GuestTelemetryPayload) = AppResult.Success(Unit)

                override fun reportSlotExited(slotIndex: Int): AppResult<Unit> {
                    exitedSlots.add(slotIndex)
                    return AppResult.Success(Unit)
                }
            },
            earlyHandlerFactory = { _, _ -> handlerProxy },
        )

        assertInstanceOf(AppResult.Success::class.java, coordinator.installEarlyHooks(4))
        StubRuntimeHooks.lifecycleHook?.onStubTaskRemoved(4)
        StubRuntimeHooks.lifecycleHook?.onStubActivityFinished(4)
        assertEquals(listOf(4, 4), exitedSlots)
    }

    @Test
    fun `early hook and Step 3 binder bootstrap share single ActivityThreadHandlerProxy`() {
        val stubIntent = mockk<Intent>(relaxed = true)
        val targetIntent = mockk<Intent>(relaxed = true)
        val record = sampleRecord()
        val store = VirtualPackageStore()
        val resolver = VirtualComponentResolver(store)
        val rewriter = StubIntentRewriter("com.modlab.sandbox", fakeCarrier(record, stubIntent, targetIntent))
        val holder = SharedActivityThreadHandlerHolder()
        val adapter = CountingHandlerAdapter(mockk<Handler>())
        val binderStep = DefaultBinderProxyBootstrapStep(
            packageStore = store,
            componentResolver = resolver,
            intentRewriter = rewriter,
            handlerHolder = holder,
            serviceManagerHook = noOpServiceManagerHook(),
        )
        val coordinator = GuestSlotRuntimeCoordinator(
            hostPackageName = "com.modlab.sandbox",
            hiddenApiStep = HiddenApiExemptionStep { AppResult.Success(Unit) },
            intentRewriter = rewriter,
            packageStore = store,
            componentResolver = resolver,
            bootstrapper = createFakeBootstrapper(record, binderStep = binderStep, onBoot = {}),
            controlChannel = fakeChannel(record, mutableListOf(), mutableListOf()),
            handlerHolder = holder,
            earlyHandlerFactory = { ctx, cb ->
                ActivityThreadHandlerProxy(binderContext = ctx, handlerAdapter = adapter, initialCallback = cb)
            },
            pidProvider = { 9999 },
        )

        assertInstanceOf(AppResult.Success::class.java, coordinator.installEarlyHooks(3))
        assertEquals(1, adapter.setCallbackCount)

        val resolution = coordinator.onLaunchActivityIntercepted(
            3,
            LaunchActivityEvent(intent = stubIntent, activityInfo = null, activityToken = null),
        )
        assertInstanceOf(LaunchActivityResolution.Rewrite::class.java, resolution)
        assertEquals(1, adapter.setCallbackCount)
        assertSame(holder.current(), adapter.installedCallback)
        assertSame(
            holder.current(),
            binderStep.currentRegistry()?.getProxy(ActivityThreadHandlerProxy.SERVICE_NAME),
        )
    }

    private fun buildTestCoordinator(
        record: VirtualPackageRecord,
        stubIntent: Intent,
        targetIntent: Intent,
        heartbeats: MutableList<SlotHeartbeatPayload>,
        telemetries: MutableList<GuestTelemetryPayload>,
        onBoot: () -> Unit,
    ): GuestSlotRuntimeCoordinator {
        val store = VirtualPackageStore()
        val handlerProxy = mockk<ActivityThreadHandlerProxy>()
        every { handlerProxy.install() } returns BinderHookResult.Installed("activity_thread_h")
        every { handlerProxy.ensureFrontmostCallback() } returns false
        return GuestSlotRuntimeCoordinator(
            hostPackageName = "com.modlab.sandbox",
            hiddenApiStep = HiddenApiExemptionStep { AppResult.Success(Unit) },
            intentRewriter = StubIntentRewriter("com.modlab.sandbox", fakeCarrier(record, stubIntent, targetIntent)),
            packageStore = store,
            componentResolver = VirtualComponentResolver(store),
            bootstrapper = createFakeBootstrapper(record, onBoot = onBoot),
            controlChannel = fakeChannel(record, heartbeats, telemetries),
            earlyHandlerFactory = { _, _ -> handlerProxy },
            pidProvider = { 8888 },
        )
    }

    private fun fakeCarrier(
        record: VirtualPackageRecord,
        stubIntent: Intent,
        targetIntent: Intent,
    ): IntentCarrierBridge {
        val envelope = StubIntentEnvelope(
            slotIndex = 3,
            componentType = StubComponentType.ACTIVITY,
            hostPackageName = "com.modlab.sandbox",
            stubClassName = "com.modlab.sandbox.engine.sandbox.stub.StubActivity\$P3",
            targetPackageName = record.packageName,
            targetClassName = "com.example.guest.MainActivity",
            userId = VirtualApp.DEFAULT_USER_ID,
        )
        return object : IntentCarrierBridge {
            override fun wrapIntoStubIntent(targetIntent: Intent, envelope: StubIntentEnvelope): Intent = stubIntent

            override fun unwrapFromStubIntent(stubIntent: Intent): UnwrappedStubIntent =
                UnwrappedStubIntent(targetIntent, envelope)

            override fun readTargetComponent(intent: Intent): Pair<String, String> =
                record.packageName to "com.example.guest.MainActivity"

            override fun readAction(intent: Intent): String = Intent.ACTION_MAIN

            override fun readFlags(intent: Intent): Int = 0
        }
    }

    private fun fakeChannel(
        record: VirtualPackageRecord,
        heartbeats: MutableList<SlotHeartbeatPayload>,
        telemetries: MutableList<GuestTelemetryPayload>,
    ): GuestControlChannel = object : GuestControlChannel {
        override fun fetchLaunchBundle(
            targetPackageName: String,
            userId: Int,
            slotIndex: Int,
        ): AppResult<GuestLaunchBundle> = AppResult.Success(
            GuestLaunchBundle(
                slotIndex = slotIndex,
                sandboxRoot = "/tmp/modlab",
                hostPackageName = "com.modlab.sandbox",
                hostUid = 10200,
                packageRecord = record.toDto(),
                stealthPolicy = com.modlab.sandbox.core.model.StealthPolicy.DISABLED.toDto(),
            ),
        )

        override fun reportSlotHeartbeat(payload: SlotHeartbeatPayload): AppResult<Unit> {
            heartbeats.add(payload)
            return AppResult.Success(Unit)
        }

        override fun reportTelemetry(payload: GuestTelemetryPayload): AppResult<Unit> {
            telemetries.add(payload)
            return AppResult.Success(Unit)
        }
    }

    private fun noOpServiceManagerHook(): ServiceManagerHook = object : ServiceManagerHook {
        private fun unavailable(serviceName: String): AppResult.Failure = AppResult.Failure(
            EngineError.Binder(
                serviceName = serviceName,
                methodName = "getServiceBinder",
                code = "TEST_UNAVAILABLE",
                message = "No binder in JVM unit test",
            ),
        )

        override fun getServiceBinder(serviceName: String): AppResult<android.os.IBinder> = unavailable(serviceName)

        override fun asInterface(
            serviceName: String,
            stubClassName: String,
            binder: android.os.IBinder,
        ): AppResult<Any> = unavailable(serviceName)

        override fun replaceService(
            serviceName: String,
            proxyBinder: android.os.IBinder,
        ): AppResult<android.os.IBinder?> = AppResult.Success(null)

        override fun wrapBinder(
            serviceName: String,
            originalBinder: android.os.IBinder,
            proxyInterface: Any,
        ): AppResult<android.os.IBinder> = AppResult.Success(originalBinder)
    }

    private class CountingHandlerAdapter(private val handler: Handler) : ActivityThreadHandlerAdapter {
        var setCallbackCount = 0
        var installedCallback: Handler.Callback? = null

        override fun resolveMainHandler(): AppResult<Handler> = AppResult.Success(handler)

        override fun resolveExecuteTransactionWhat(): Int = 159

        override fun getHandlerCallback(handler: Handler): AppResult<Handler.Callback?> =
            AppResult.Success(installedCallback)

        override fun setHandlerCallback(handler: Handler, callback: Handler.Callback?): AppResult<Unit> {
            setCallbackCount++
            installedCallback = callback
            return AppResult.Success(Unit)
        }

        override fun extractLaunchActivityItem(clientTransaction: Any): Any? = null

        override fun readLaunchEvent(clientTransaction: Any, launchItem: Any): LaunchActivityEvent =
            LaunchActivityEvent(null, null, null)

        override fun applyRewrite(launchItem: Any, intent: Intent?, activityInfo: ActivityInfo?): AppResult<Unit> =
            AppResult.Success(Unit)

        override fun requeueMessage(handler: Handler, message: Message): Boolean = true
    }

    private fun createFakeBootstrapper(
        record: VirtualPackageRecord,
        binderStep: BinderProxyBootstrapStep = BinderProxyBootstrapStep {
            AppResult.Success(
                BinderInstallReport(
                    results = emptyMap(),
                    healthSnapshot = BinderHealthSnapshot(15, 15, 0, 0, 0, 0, emptyList()),
                ),
            )
        },
        onBoot: () -> Unit,
    ): GuestProcessBootstrapper = GuestProcessBootstrapper(
        hiddenApiStep = HiddenApiExemptionStep { AppResult.Success(Unit) },
        nativeIoStep = NativeIoBootstrapStep {
            AppResult.Success(
                NativeIoStatus(
                    libraryLoaded = true,
                    initialized = true,
                    interceptionEnabled = true,
                    backendName = "BYTEHOOK",
                    activeHookCount = 10,
                    ruleCount = 4,
                ),
            )
        },
        binderStep = binderStep,
        environmentBuilder = GuestEnvironmentBuilder {
            AppResult.Success(
                GuestEnvironment(
                    packageRecord = record,
                    applicationInfo = ApplicationInfo().apply { packageName = record.packageName },
                    classLoader = ClassLoader.getSystemClassLoader(),
                    loadedApk = Any(),
                    guestContext = mockk<Context>(relaxed = true),
                    appComponentFactory = null,
                ),
            )
        },
        xposedStep = XposedBootstrapStep { _, _ ->
            AppResult.Success(
                ModuleLoadReport(
                    loadedModulePackages = listOf("com.example.mod"),
                    failures = emptyList(),
                ),
            )
        },
        applicationLauncher = GuestApplicationLauncher { _, _ ->
            onBoot()
            AppResult.Success(GuestApplicationSession(mockk<Application>(relaxed = true), 0))
        },
    )

    private fun sampleRecord(): VirtualPackageRecord = VirtualPackageRecord(
        packageName = "com.example.guest",
        label = "Guest",
        versionName = "1.0",
        versionCode = 1L,
        baseApkPath = "/tmp/modlab/base.apk",
        nativeLibDir = "/tmp/modlab/lib/arm64-v8a",
        components = listOf(
            VirtualComponentRecord(
                packageName = "com.example.guest",
                className = "com.example.guest.MainActivity",
                kind = VirtualComponentKind.ACTIVITY,
            ),
        ),
    )
}
