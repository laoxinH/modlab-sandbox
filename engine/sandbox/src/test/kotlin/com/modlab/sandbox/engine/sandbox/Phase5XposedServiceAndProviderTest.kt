package com.modlab.sandbox.engine.sandbox

import com.modlab.sandbox.core.error.AppResult
import com.modlab.sandbox.core.error.EngineError
import com.modlab.sandbox.core.model.StealthPolicy
import com.modlab.sandbox.engine.sandbox.bootstrap.GuestBootstrapRequest
import com.modlab.sandbox.engine.sandbox.bootstrap.GuestSlotProcessRouter
import com.modlab.sandbox.engine.sandbox.bootstrap.XposedServiceHandshakeInjector
import com.modlab.sandbox.engine.sandbox.ipc.ComponentSlotResolutionPayload
import com.modlab.sandbox.engine.sandbox.ipc.GuestControlChannel
import com.modlab.sandbox.engine.sandbox.ipc.GuestLaunchBundle
import com.modlab.sandbox.engine.sandbox.ipc.GuestTelemetryPayload
import com.modlab.sandbox.engine.sandbox.ipc.SandboxVirtualProviderResolverHost
import com.modlab.sandbox.engine.sandbox.ipc.SlotHeartbeatPayload
import com.modlab.sandbox.engine.sandbox.pkg.SandboxVirtualPackageDelegate
import com.modlab.sandbox.engine.sandbox.pkg.VirtualComponentKind
import com.modlab.sandbox.engine.sandbox.pkg.VirtualComponentRecord
import com.modlab.sandbox.engine.sandbox.pkg.VirtualComponentResolver
import com.modlab.sandbox.engine.sandbox.pkg.VirtualPackageRecord
import com.modlab.sandbox.engine.sandbox.pkg.VirtualPackageStore
import com.modlab.sandbox.engine.sandbox.process.StubIntentRewriter
import com.modlab.sandbox.engine.sandbox.runtime.GuestProviderCallingIdentity
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class Phase5XposedServiceAndProviderTest {
    @Test
    fun `XposedServiceHandshakeInjector detects standard XposedProvider and suffix authorities`() {
        val components = listOf(
            VirtualComponentRecord(
                kind = VirtualComponentKind.PROVIDER,
                packageName = MODULE_PKG,
                className = "io.github.libxposed.service.XposedProvider",
                processName = MODULE_PKG,
                authorities = listOf("$MODULE_PKG.XposedService"),
            ),
            VirtualComponentRecord(
                kind = VirtualComponentKind.PROVIDER,
                packageName = MODULE_PKG,
                className = "$MODULE_PKG.OtherProvider",
                processName = MODULE_PKG,
                authorities = listOf("$MODULE_PKG.other"),
            ),
        )

        val authority = XposedServiceHandshakeInjector.findXposedServiceProviderAuthority(
            components = components,
            packageName = MODULE_PKG,
            processName = MODULE_PKG,
        )
        assertEquals("$MODULE_PKG.XposedService", authority)
        assertNull(
            XposedServiceHandshakeInjector.findXposedServiceProviderAuthority(
                components = components.drop(1),
                packageName = MODULE_PKG,
                processName = MODULE_PKG,
            ),
        )
    }

    @Test
    fun `SandboxVirtualProviderResolverHost routes cross-app authority to owner package slot`() = runTest {
        val store = VirtualPackageStore()
        store.put(sampleModuleRecord())
        val resolver = VirtualComponentResolver(store)
        var resolvedTargetPkg: String? = null
        val host = SandboxVirtualProviderResolverHost(
            packageStore = store,
            componentResolver = resolver,
            listPersistedPackagesForUser = { listOf(MODULE_PKG) },
            resolveOrHydratePackage = { pkg, _ ->
                store.get(pkg, 0)?.let { AppResult.Success(it) }
                    ?: AppResult.Failure(EngineError.Package(pkg, "NOT_FOUND", "not found"))
            },
            resolveComponentSlot = { pkg, proc, _ ->
                resolvedTargetPkg = pkg
                AppResult.Success(
                    ComponentSlotResolutionPayload(
                        slotIndex = 3,
                        processName = proc,
                        stubProviderAuthority = "$HOST_PKG.sandbox.stub.p3",
                        reused = false,
                    ),
                )
            },
        )

        val res = host.resolveProviderAuthority("$MODULE_PKG.admission", userId = 0)
        val payload = assertInstanceOf(AppResult.Success::class.java, res).data as ComponentSlotResolutionPayload
        assertEquals(MODULE_PKG, resolvedTargetPkg)
        assertEquals(3, payload.slotIndex)
        assertEquals("$HOST_PKG.sandbox.stub.p3", payload.stubProviderAuthority)
    }

    @Test
    fun `GuestSlotProcessRouter resolves cross-app virtual provider via control channel and caches misses`() = runTest {
        val store = VirtualPackageStore()
        val guestRecord = sampleGuestRecord()
        store.put(guestRecord)
        var remoteCalls = 0
        val fakeChannel = object : GuestControlChannel {
            override fun fetchLaunchBundle(
                targetPackageName: String,
                userId: Int,
                slotIndex: Int,
            ): AppResult<GuestLaunchBundle> = error("unused")

            override fun reportSlotHeartbeat(payload: SlotHeartbeatPayload): AppResult<Unit> = AppResult.Success(Unit)

            override fun reportTelemetry(payload: GuestTelemetryPayload): AppResult<Unit> = AppResult.Success(Unit)

            override fun resolveProviderAuthority(
                authority: String,
                userId: Int,
            ): AppResult<ComponentSlotResolutionPayload> {
                remoteCalls++
                return if (authority == "$MODULE_PKG.admission") {
                    AppResult.Success(
                        ComponentSlotResolutionPayload(
                            slotIndex = 4,
                            processName = MODULE_PKG,
                            stubProviderAuthority = "$HOST_PKG.sandbox.stub.p4",
                            reused = false,
                        ),
                    )
                } else {
                    AppResult.Failure(EngineError.Package(authority, "NOT_VIRTUAL", "not virtual"))
                }
            }
        }
        val router = GuestSlotProcessRouter(
            request = GuestBootstrapRequest(
                hostPackageName = HOST_PKG,
                hostUid = 10421,
                packageRecord = guestRecord,
                slotIndex = 0,
                sandboxRoot = "/sandbox",
            ),
            packageStore = store,
            componentResolver = VirtualComponentResolver(store),
            intentRewriter = StubIntentRewriter(HOST_PKG),
            controlChannel = fakeChannel,
        )

        val resolved = router.resolveStubProvider("$MODULE_PKG.admission")
        assertEquals("$HOST_PKG.sandbox.stub.p4", resolved?.stubAuthority)
        assertEquals(4, resolved?.slotIndex)

        assertNull(router.resolveStubProvider("$HOST_PKG.sandbox.ipc"))
        assertNull(router.resolveStubProvider("com.external.unknown.provider"))
        assertNull(router.resolveStubProvider("com.external.unknown.provider"))
        // 1 call for virtual authority + 1 call for unknown (host IPC skipped & second unknown hits cache)
        assertEquals(2, remoteCalls)
    }

    @Test
    fun `resolvePackagesForUid works with stealth off and prioritizes active cross-slot caller`() = runTest {
        val store = VirtualPackageStore()
        store.put(sampleModuleRecord())
        val delegate = SandboxVirtualPackageDelegate(
            packageStore = store,
            resolver = VirtualComponentResolver(store),
            userId = 0,
            hostUid = 10421,
            stealthPolicy = StealthPolicy(enabled = false),
            siblingSandboxPackages = setOf(GUEST_PKG, MODULE_PKG),
            hostPackageName = HOST_PKG,
            activeGuestPackageName = MODULE_PKG,
        )

        val defaultPackages = delegate.resolvePackagesForUid(10421)?.toList().orEmpty()
        assertEquals(listOf(MODULE_PKG, GUEST_PKG), defaultPackages)

        val callerScopedPackages = GuestProviderCallingIdentity.withThreadLocalCallerForTest(GUEST_PKG) {
            delegate.resolvePackagesForUid(10421)?.toList().orEmpty()
        }
        assertEquals(listOf(GUEST_PKG, MODULE_PKG), callerScopedPackages)
        assertEquals(10421, delegate.resolvePackageUid(MODULE_PKG))
        assertNull(delegate.resolvePackageUid("com.external.uninstalled"))
    }

    @Test
    fun `GuestSlotProcessRouter identifies sibling virtual broadcast targets cleanly`() = runTest {
        val store = VirtualPackageStore()
        val guestRecord = sampleGuestRecord()
        store.put(guestRecord)
        val router = GuestSlotProcessRouter(
            request = GuestBootstrapRequest(
                hostPackageName = HOST_PKG,
                hostUid = 10421,
                packageRecord = guestRecord,
                slotIndex = 0,
                sandboxRoot = "/sandbox",
                sandboxPackageNames = setOf(GUEST_PKG, MODULE_PKG),
            ),
            packageStore = store,
            componentResolver = VirtualComponentResolver(store),
            intentRewriter = StubIntentRewriter(HOST_PKG),
        )

        assertTrue(router.isSiblingVirtualBroadcastTarget(GUEST_PKG))
        assertTrue(router.isSiblingVirtualBroadcastTarget(MODULE_PKG))
        assertFalse(router.isSiblingVirtualBroadcastTarget("com.external.other"))
        assertFalse(router.isSiblingVirtualBroadcastTarget(null))
    }

    @Test
    fun `DefaultGuestApplicationLauncher isolates WebView suffix for non-main guest subprocesses only`() {
        assertNull(
            com.modlab.sandbox.engine.sandbox.bootstrap.DefaultGuestApplicationLauncher
                .computeSubprocessWebViewSuffix(GUEST_PKG, GUEST_PKG),
        )
        assertEquals(
            "download",
            com.modlab.sandbox.engine.sandbox.bootstrap.DefaultGuestApplicationLauncher
                .computeSubprocessWebViewSuffix(GUEST_PKG, "$GUEST_PKG:download"),
        )
        assertEquals(
            "web_v2",
            com.modlab.sandbox.engine.sandbox.bootstrap.DefaultGuestApplicationLauncher
                .computeSubprocessWebViewSuffix(GUEST_PKG, "$GUEST_PKG:web/v2"),
        )

        val appliedSuffixes = mutableListOf<String>()
        val launcher = com.modlab.sandbox.engine.sandbox.bootstrap.DefaultGuestApplicationLauncher(
            webViewSuffixSetter = { appliedSuffixes.add(it) },
        )
        val guestRecord = sampleGuestRecord()
        launcher.isolateSubprocessWebViewDirectory(
            GuestBootstrapRequest(
                hostPackageName = HOST_PKG,
                packageRecord = guestRecord,
                slotIndex = 0,
                sandboxRoot = "/sandbox",
                targetProcessName = GUEST_PKG,
            ),
        )
        launcher.isolateSubprocessWebViewDirectory(
            GuestBootstrapRequest(
                hostPackageName = HOST_PKG,
                packageRecord = guestRecord,
                slotIndex = 3,
                sandboxRoot = "/sandbox",
                targetProcessName = "$GUEST_PKG:download",
            ),
        )
        assertEquals(listOf("download"), appliedSuffixes)
    }

    @Test
    fun `StaticReceiverRegistrar selects only receivers with actions for the target guest process`() {
        val mainReceiver = VirtualComponentRecord(
            kind = VirtualComponentKind.RECEIVER,
            packageName = MODULE_PKG,
            className = "$MODULE_PKG.AdmissionReceiver",
            processName = MODULE_PKG,
            intentFilters = listOf(
                com.modlab.sandbox.engine.sandbox.pkg.VirtualIntentFilter(
                    actions = setOf("$MODULE_PKG.QUERY_ADMISSION"),
                ),
            ),
        )
        val remoteReceiver = VirtualComponentRecord(
            kind = VirtualComponentKind.RECEIVER,
            packageName = MODULE_PKG,
            className = "$MODULE_PKG.RemoteReceiver",
            processName = "$MODULE_PKG:remote",
            intentFilters = listOf(
                com.modlab.sandbox.engine.sandbox.pkg.VirtualIntentFilter(
                    actions = setOf("$MODULE_PKG.REMOTE_PING"),
                ),
            ),
        )
        val emptyReceiver = VirtualComponentRecord(
            kind = VirtualComponentKind.RECEIVER,
            packageName = MODULE_PKG,
            className = "$MODULE_PKG.NoFilterReceiver",
            processName = MODULE_PKG,
        )

        val selected = com.modlab.sandbox.engine.sandbox.bootstrap.StaticReceiverRegistrar.selectProcessReceivers(
            components = listOf(mainReceiver, remoteReceiver, emptyReceiver),
            packageName = MODULE_PKG,
            resolvedProcessName = MODULE_PKG,
        )
        assertEquals(listOf("$MODULE_PKG.AdmissionReceiver"), selected.map { it.className })
    }

    @Test
    fun `SandboxVirtualPackageDelegate resolves non-zero install timestamp from staged APK file`(
        @org.junit.jupiter.api.io.TempDir tempDir: java.io.File,
    ) {
        val apkFile = java.io.File(tempDir, "base.apk").apply { writeText("apk-stub") }
        apkFile.setLastModified(1_750_000_000_000L)
        val resolvedTs = SandboxVirtualPackageDelegate.resolvePackageInstallTimestampMs(apkFile.absolutePath)
        assertEquals(apkFile.lastModified(), resolvedTs)
        assertTrue(resolvedTs > 0L)
    }

    @Test
    fun `XposedServiceHostRegistry resolves real persisted module versionCode`() {
        val persistence = io.mockk.mockk<com.modlab.sandbox.engine.sandbox.persistence.SandboxPersistenceAdapter>(
            relaxed = true,
        )
        val persistedApp = com.modlab.sandbox.core.model.VirtualApp(
            packageName = MODULE_PKG,
            label = "Module",
            versionName = "1.2.4",
            versionCode = 25L,
            userId = 0,
        )
        io.mockk.coEvery { persistence.getApp(MODULE_PKG, 0) } returns AppResult.Success(persistedApp)
        val coordinator = io.mockk.mockk<com.modlab.sandbox.engine.sandbox.process.SandboxCoreCoordinator>(
            relaxed = true,
        )
        val registry = com.modlab.sandbox.engine.sandbox.ipc.XposedServiceHostRegistry(
            pathLayout = com.modlab.sandbox.engine.sandbox.path.SandboxPathLayout("/sandbox"),
            persistence = persistence,
            coreCoordinator = coordinator,
            hostUid = 10421,
        )
        assertEquals(25L, registry.resolveModuleVersionCode(MODULE_PKG))
    }

    private fun sampleGuestRecord(): VirtualPackageRecord = VirtualPackageRecord(
        packageName = GUEST_PKG,
        label = "Guest",
        versionName = "1.0",
        versionCode = 1L,
        userId = 0,
        baseApkPath = "/sandbox/guest/base.apk",
        nativeLibDir = "/sandbox/guest/lib/arm64-v8a",
    )

    private fun sampleModuleRecord(): VirtualPackageRecord = VirtualPackageRecord(
        packageName = MODULE_PKG,
        label = "Module",
        versionName = "1.0",
        versionCode = 1L,
        userId = 0,
        baseApkPath = "/sandbox/mod/base.apk",
        nativeLibDir = "/sandbox/mod/lib/arm64-v8a",
        components = listOf(
            VirtualComponentRecord(
                kind = VirtualComponentKind.PROVIDER,
                packageName = MODULE_PKG,
                className = "$MODULE_PKG.AdmissionProvider",
                processName = MODULE_PKG,
                authorities = listOf("$MODULE_PKG.admission"),
            ),
        ),
    )

    companion object {
        private const val HOST_PKG = "com.modlab.sandbox"
        private const val GUEST_PKG = "com.example.target"
        private const val MODULE_PKG = "com.example.module"
    }
}
