package com.modlab.sandbox.engine.sandbox.bootstrap

import android.app.Application
import android.content.ComponentName
import android.content.ContentProvider
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.os.Bundle
import com.modlab.sandbox.core.error.AppResult
import com.modlab.sandbox.core.model.VirtualApp
import com.modlab.sandbox.engine.binder.BinderHealthSnapshot
import com.modlab.sandbox.engine.binder.BinderInstallReport
import com.modlab.sandbox.engine.nativeio.NativeIoStatus
import com.modlab.sandbox.engine.sandbox.ipc.ComponentSlotResolutionPayload
import com.modlab.sandbox.engine.sandbox.ipc.GuestControlChannel
import com.modlab.sandbox.engine.sandbox.ipc.GuestLaunchBundle
import com.modlab.sandbox.engine.sandbox.ipc.GuestTelemetryPayload
import com.modlab.sandbox.engine.sandbox.ipc.SlotHeartbeatPayload
import com.modlab.sandbox.engine.sandbox.pkg.VirtualComponentKind
import com.modlab.sandbox.engine.sandbox.pkg.VirtualComponentRecord
import com.modlab.sandbox.engine.sandbox.pkg.VirtualComponentResolver
import com.modlab.sandbox.engine.sandbox.pkg.VirtualPackageRecord
import com.modlab.sandbox.engine.sandbox.pkg.VirtualPackageStore
import com.modlab.sandbox.engine.sandbox.process.IntentCarrierBridge
import com.modlab.sandbox.engine.sandbox.process.StubComponentNames
import com.modlab.sandbox.engine.sandbox.process.StubIntentEnvelope
import com.modlab.sandbox.engine.sandbox.process.StubIntentRewriter
import com.modlab.sandbox.engine.sandbox.process.UnwrappedStubIntent
import com.modlab.sandbox.engine.sandbox.runtime.GuestProviderLookup
import com.modlab.sandbox.engine.sandbox.runtime.VirtualContentProviderDispatcher
import com.modlab.sandbox.engine.xposed.ModuleLoadReport
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Test

class MultiProcessRoutingAndProviderFilterTest {
    @Test
    fun `DefaultGuestApplicationLauncher filters providers strictly by targetProcessName`() {
        val pkg = multiProcessPackageRecord()
        val env = GuestEnvironment(
            packageRecord = pkg,
            applicationInfo = ApplicationInfo().apply { packageName = pkg.packageName },
            classLoader = ClassLoader.getSystemClassLoader(),
            loadedApk = null,
            guestContext = mockk(relaxed = true),
        )
        val launcher = DefaultGuestApplicationLauncher()

        val mainProviders = launcher.buildProviderInfos(env, targetProcessName = pkg.packageName)
        assertEquals(listOf("com.example.mp.MainProvider"), mainProviders.map { it.name })

        val remoteProvidersFull = launcher.buildProviderInfos(env, targetProcessName = "${pkg.packageName}:remote")
        assertEquals(listOf("com.example.mp.RemoteProvider"), remoteProvidersFull.map { it.name })

        val remoteProvidersShort = launcher.buildProviderInfos(env, targetProcessName = ":remote")
        assertEquals(listOf("com.example.mp.RemoteProvider"), remoteProvidersShort.map { it.name })
    }

    @Test
    fun `GuestSlotProcessRouter routes remote services and providers to host-allocated slot`() = runTest {
        val pkg = multiProcessPackageRecord()
        val store = VirtualPackageStore().apply { put(pkg) }
        val resolver = VirtualComponentResolver(store)
        val capturedEnvelopes = mutableListOf<StubIntentEnvelope>()
        val rewriter = StubIntentRewriter(
            hostPackageName = "com.modlab.sandbox",
            carrier = recordingCarrier(capturedEnvelopes),
        )
        val slotRequests = mutableListOf<Pair<String, String>>()
        val controlChannel = object : GuestControlChannel {
            override fun fetchLaunchBundle(
                targetPackageName: String,
                userId: Int,
                slotIndex: Int,
            ): AppResult<GuestLaunchBundle> = error("unused")

            override fun reportSlotHeartbeat(payload: SlotHeartbeatPayload): AppResult<Unit> = AppResult.Success(Unit)

            override fun reportTelemetry(payload: GuestTelemetryPayload): AppResult<Unit> = AppResult.Success(Unit)

            override fun resolveComponentSlot(
                packageName: String,
                processName: String,
                userId: Int,
                isolated: Boolean,
            ): AppResult<ComponentSlotResolutionPayload> {
                slotRequests.add(packageName to processName)
                return AppResult.Success(
                    ComponentSlotResolutionPayload(
                        slotIndex = 4,
                        processName = processName,
                        stubProviderAuthority = StubComponentNames.stubProviderAuthority("com.modlab.sandbox", 4),
                    ),
                )
            }
        }

        val request = GuestBootstrapRequest(
            hostPackageName = "com.modlab.sandbox",
            packageRecord = pkg,
            slotIndex = 0,
            sandboxRoot = "/tmp/modlab",
            targetProcessName = pkg.packageName,
        )
        val router = GuestSlotProcessRouter(
            request = request,
            packageStore = store,
            componentResolver = resolver,
            intentRewriter = rewriter,
            controlChannel = controlChannel,
        )

        val remoteServiceIntent = mockk<Intent>(relaxed = true)
        val remoteServiceComp = mockk<ComponentName>(relaxed = true)
        every { remoteServiceComp.packageName } returns pkg.packageName
        every { remoteServiceComp.className } returns "com.example.mp.RemoteService"
        every { remoteServiceIntent.component } returns remoteServiceComp

        router.createServiceIntentDelegate().rewriteIntent("startService", remoteServiceIntent)
        assertEquals(1, capturedEnvelopes.size)
        assertEquals(4, capturedEnvelopes.single().slotIndex)
        assertEquals(listOf(pkg.packageName to "${pkg.packageName}:remote"), slotRequests)

        val cpDelegate = router.createContentProviderResolutionDelegate()
        val resolvedMain = cpDelegate.resolveStubProvider("com.example.mp.main")
        assertNotNull(resolvedMain)
        assertEquals(0, resolvedMain!!.slotIndex)
        assertEquals(StubComponentNames.stubProviderAuthority("com.modlab.sandbox", 0), resolvedMain.stubAuthority)

        val resolvedRemote = cpDelegate.resolveStubProvider("com.example.mp.remote")
        assertNotNull(resolvedRemote)
        assertEquals(4, resolvedRemote!!.slotIndex)
        assertEquals(StubComponentNames.stubProviderAuthority("com.modlab.sandbox", 4), resolvedRemote.stubAuthority)
        // Cached after service resolution -> no duplicate IPC call!
        assertEquals(1, slotRequests.size)
    }

    @Test
    fun `VirtualContentProviderDispatcher triggers cold-start bootstrap and dispatches call to resolved provider`() =
        runTest {
            val pkg = multiProcessPackageRecord()
            val store = VirtualPackageStore().apply { put(pkg) }
            val resolver = VirtualComponentResolver(store)
            val fakeRemoteProvider = mockk<ContentProvider>(relaxed = true)
            val expectedReply = mockk<Bundle>(relaxed = true)
            every {
                fakeRemoteProvider.call("com.example.mp.remote", "ping", null, null)
            } returns expectedReply

            var bootstrapSlot = -1
            val report = sampleReport(pkg, slotIndex = 1)
            val dispatcher = VirtualContentProviderDispatcher(
                componentResolver = resolver,
                ensureBootstrappedForProvider = { slot ->
                    bootstrapSlot = slot
                    AppResult.Success(report)
                },
                providerLookup = object : GuestProviderLookup {
                    override fun findInstalledProvider(authority: String): ContentProvider? =
                        if (authority == "com.example.mp.remote") fakeRemoteProvider else null

                    override fun instantiateAndAttach(
                        authority: String,
                        component: VirtualComponentRecord,
                        report: GuestBootstrapReport,
                    ): ContentProvider? = null
                },
            )

            val actual = dispatcher.call(
                slotIndex = 1,
                authority = "com.example.mp.remote",
                method = "ping",
                arg = null,
                extras = null,
            )

            assertEquals(1, bootstrapSlot)
            assertSame(expectedReply, actual)
            verify(exactly = 1) { fakeRemoteProvider.call("com.example.mp.remote", "ping", null, null) }
        }

    private fun recordingCarrier(recorded: MutableList<StubIntentEnvelope>): IntentCarrierBridge =
        object : IntentCarrierBridge {
            override fun wrapIntoStubIntent(targetIntent: Intent, envelope: StubIntentEnvelope): Intent {
                recorded.add(envelope)
                return targetIntent
            }

            override fun unwrapFromStubIntent(stubIntent: Intent): UnwrappedStubIntent? = null

            override fun readTargetComponent(intent: Intent): Pair<String, String>? =
                intent.component?.let { it.packageName to it.className }

            override fun readAction(intent: Intent): String? = null

            override fun readFlags(intent: Intent): Int = 0
        }

    private fun sampleReport(pkg: VirtualPackageRecord, slotIndex: Int): GuestBootstrapReport = GuestBootstrapReport(
        packageName = pkg.packageName,
        userId = VirtualApp.DEFAULT_USER_ID,
        slotIndex = slotIndex,
        sandboxRoot = "/tmp/modlab",
        completedSteps = GuestBootstrapStep.entries,
        nativeIoStatus = NativeIoStatus(true, true, true, "LSPLT", 33, 5),
        binderReport = BinderInstallReport(emptyMap(), BinderHealthSnapshot(1, 1, 0, 0, 0, 0, emptyList())),
        xposedReport = ModuleLoadReport(emptyList(), emptyList(), lazySkipped = true),
        environment = GuestEnvironment(
            packageRecord = pkg,
            applicationInfo = ApplicationInfo().apply { packageName = pkg.packageName },
            classLoader = ClassLoader.getSystemClassLoader(),
            loadedApk = null,
            guestContext = mockk<Context>(relaxed = true),
        ),
        applicationSession = GuestApplicationSession(mockk<Application>(relaxed = true), 1),
    )

    private fun multiProcessPackageRecord(): VirtualPackageRecord = VirtualPackageRecord(
        packageName = "com.example.mp",
        label = "MultiProc App",
        versionName = "1.0",
        versionCode = 1L,
        baseApkPath = "/tmp/mp/base.apk",
        nativeLibDir = "/tmp/mp/lib/arm64-v8a",
        components = listOf(
            VirtualComponentRecord(
                packageName = "com.example.mp",
                className = "com.example.mp.MainProvider",
                kind = VirtualComponentKind.PROVIDER,
                processName = "com.example.mp",
                authorities = listOf("com.example.mp.main"),
            ),
            VirtualComponentRecord(
                packageName = "com.example.mp",
                className = "com.example.mp.RemoteProvider",
                kind = VirtualComponentKind.PROVIDER,
                processName = ":remote",
                authorities = listOf("com.example.mp.remote"),
            ),
            VirtualComponentRecord(
                packageName = "com.example.mp",
                className = "com.example.mp.RemoteService",
                kind = VirtualComponentKind.SERVICE,
                processName = "com.example.mp:remote",
            ),
        ),
    )
}
