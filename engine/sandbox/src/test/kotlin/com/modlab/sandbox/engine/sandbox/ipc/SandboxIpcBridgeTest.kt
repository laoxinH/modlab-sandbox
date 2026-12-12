package com.modlab.sandbox.engine.sandbox.ipc

import android.content.Intent
import com.modlab.sandbox.core.error.AppResult
import com.modlab.sandbox.core.model.ModuleScope
import com.modlab.sandbox.core.model.ModuleSource
import com.modlab.sandbox.core.model.PackageSignatureSnapshot
import com.modlab.sandbox.core.model.StealthPolicy
import com.modlab.sandbox.core.model.VirtualApp
import com.modlab.sandbox.core.model.XposedModule
import com.modlab.sandbox.engine.sandbox.controller.SandboxPackageInstaller
import com.modlab.sandbox.engine.sandbox.diagnostics.ModLabEngineDiagnosticsProvider
import com.modlab.sandbox.engine.sandbox.path.SandboxPathLayout
import com.modlab.sandbox.engine.sandbox.persistence.InMemorySandboxPersistenceAdapter
import com.modlab.sandbox.engine.sandbox.persistence.StealthPolicyProvider
import com.modlab.sandbox.engine.sandbox.pkg.VirtualComponentKind
import com.modlab.sandbox.engine.sandbox.pkg.VirtualComponentRecord
import com.modlab.sandbox.engine.sandbox.pkg.VirtualComponentResolver
import com.modlab.sandbox.engine.sandbox.pkg.VirtualPackageRecord
import com.modlab.sandbox.engine.sandbox.pkg.VirtualPackageStore
import com.modlab.sandbox.engine.sandbox.process.GuestProcessLauncher
import com.modlab.sandbox.engine.sandbox.process.ProcessSlotPool
import com.modlab.sandbox.engine.sandbox.process.SandboxCoreCoordinator
import com.modlab.sandbox.engine.sandbox.process.StubIntentRewriter
import com.modlab.sandbox.engine.stealth.signature.PackageSignatureCache
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

class SandboxIpcBridgeTest {
    @TempDir
    lateinit var tempDir: File

    @Test
    fun `ProcessRole resolves HostMain, valid GuestSlot p0-p15, and Auxiliary processes`() {
        assertEquals(ProcessRole.HostMain, ProcessRole.resolve("com.modlab.sandbox", "com.modlab.sandbox"))
        assertEquals(ProcessRole.HostMain, ProcessRole.resolve(null, "com.modlab.sandbox"))
        assertEquals(ProcessRole.GuestSlot(0), ProcessRole.resolve("com.modlab.sandbox:p0", "com.modlab.sandbox"))
        assertEquals(ProcessRole.GuestSlot(15), ProcessRole.resolve("com.modlab.sandbox:p15", "com.modlab.sandbox"))
        assertInstanceOf(
            ProcessRole.Auxiliary::class.java,
            ProcessRole.resolve("com.modlab.sandbox:p16", "com.modlab.sandbox"),
        )
        assertInstanceOf(
            ProcessRole.Auxiliary::class.java,
            ProcessRole.resolve("com.modlab.sandbox:core", "com.modlab.sandbox"),
        )
    }

    @Test
    fun `prepareAndFetchLaunchBundle persists snapshot and includes enabled modules and scopes`() = runTest {
        val layout = SandboxPathLayout(tempDir.absolutePath)
        val snapshotStore = SandboxLaunchSnapshotStore(layout)
        val store = VirtualPackageStore()
        val pkg = samplePackageRecord(tempDir)
        store.put(pkg)

        val persistence = InMemorySandboxPersistenceAdapter()
        persistence.upsertModule(
            XposedModule(
                packageName = "com.example.mod.enabled",
                name = "Enabled Mod",
                versionName = "1.0",
                apiVersion = 102,
                source = ModuleSource.LOCAL_IMPORTED,
                apkPath = "/tmp/enabled.apk",
                isEnabled = true,
            ),
        )
        persistence.upsertModule(
            XposedModule(
                packageName = "com.example.mod.disabled",
                name = "Disabled Mod",
                versionName = "1.0",
                apiVersion = 102,
                source = ModuleSource.HOST_INSTALLED,
                apkPath = "/tmp/disabled.apk",
                isEnabled = false,
            ),
        )
        persistence.replaceScopes(
            "com.example.mod.enabled",
            listOf(ModuleScope("com.example.mod.enabled", pkg.packageName)),
        )

        val slotPool = ProcessSlotPool()
        val diagnostics = ModLabEngineDiagnosticsProvider(slotPool = slotPool)
        val bridge = createBridge(layout, store, persistence, slotPool, diagnostics, snapshotStore)

        val result = bridge.prepareAndFetchLaunchBundle(pkg.packageName, VirtualApp.DEFAULT_USER_ID, slotIndex = 2)
        val bundle = assertInstanceOf(AppResult.Success::class.java, result).data as GuestLaunchBundle
        assertEquals(2, bundle.slotIndex)
        assertEquals(1, bundle.moduleCandidates.size)
        assertEquals("com.example.mod.enabled", bundle.moduleCandidates.first().packageName)
        assertEquals(1, bundle.explicitScopes.size)

        val readBack = assertInstanceOf(AppResult.Success::class.java, snapshotStore.read(2)).data as? GuestLaunchBundle
        assertNotNull(readBack)
        assertEquals(pkg.packageName, readBack!!.packageRecord.packageName)
    }

    @Test
    fun `handleSlotHeartbeat and handleGuestTelemetry synchronize slot PID and diagnostics health`() = runTest {
        val layout = SandboxPathLayout(tempDir.absolutePath)
        val slotPool = ProcessSlotPool()
        slotPool.acquireSlot("com.example.guest", VirtualApp.DEFAULT_USER_ID)
        val diagnostics = ModLabEngineDiagnosticsProvider(slotPool = slotPool)
        val bridge = createBridge(
            layout = layout,
            store = VirtualPackageStore(),
            persistence = InMemorySandboxPersistenceAdapter(),
            slotPool = slotPool,
            diagnostics = diagnostics,
            snapshotStore = SandboxLaunchSnapshotStore(layout),
        )

        val hbResult = bridge.handleSlotHeartbeat(
            SlotHeartbeatPayload(slotIndex = 0, packageName = "com.example.guest", pid = 4242),
        )
        assertInstanceOf(AppResult.Success::class.java, hbResult)
        assertEquals(4242, slotPool.findSlot("com.example.guest")?.pid)

        val telemetryResult = bridge.handleGuestTelemetry(
            GuestTelemetryPayload(
                slotIndex = 0,
                packageName = "com.example.guest",
                hiddenApiExempted = true,
                nativeIoReady = true,
                nativeIoBackend = "BYTEHOOK",
                activeHookCount = 10,
                ruleCount = 4,
                activeBinderProxyCount = 15,
                xposedReady = true,
                loadedModulePackages = listOf("com.example.mod.enabled"),
            ),
        )
        assertInstanceOf(AppResult.Success::class.java, telemetryResult)
        val health = diagnostics.health.value
        assertTrue(health.isHiddenApiExempted)
        assertTrue(health.isNativeIoReady)
        assertTrue(health.isXposedReady)
        assertEquals(15, health.activeBinderProxyCount)
        assertEquals(1, health.activeSlotCount)
    }

    @Test
    fun `prepareAndFetchLaunchBundle populates stealth policy hidden packages and caches signature`() = runTest {
        val layout = SandboxPathLayout(tempDir.absolutePath)
        val store = VirtualPackageStore()
        val pkg = samplePackageRecord(tempDir)
        store.put(pkg)
        val persistence = persistenceWithTwoModules()
        val diagnostics = ModLabEngineDiagnosticsProvider(slotPool = ProcessSlotPool())
        var extractCalls = 0
        val expectedSig = PackageSignatureSnapshot(pkg.packageName, pkg.versionCode, listOf("AQIDBA=="))
        val bridge = createBridge(
            layout = layout,
            store = store,
            persistence = persistence,
            slotPool = ProcessSlotPool(),
            diagnostics = diagnostics,
            snapshotStore = SandboxLaunchSnapshotStore(layout),
            stealthPolicyProvider = StealthPolicyProvider { StealthPolicy(enabled = true) },
            signatureExtractor = ApkSignatureExtractor { _, _, _ ->
                extractCalls++
                AppResult.Success(expectedSig)
            },
        )

        val first = bridge.prepareAndFetchLaunchBundle(pkg.packageName, VirtualApp.DEFAULT_USER_ID, slotIndex = 0)
        val bundle1 = assertInstanceOf(AppResult.Success::class.java, first).data as GuestLaunchBundle
        assertTrue(bundle1.stealthPolicy.enabled)
        assertEquals(listOf("com.mod.disabled", "com.mod.enabled"), bundle1.hiddenPackageNames)
        assertEquals(expectedSig, bundle1.packageSignature?.toDomain())
        assertEquals(1, extractCalls)
        assertTrue(File(layout.appDir(0, pkg.packageName), PackageSignatureCache.DEFAULT_CACHE_FILE_NAME).isFile)

        val second = bridge.prepareAndFetchLaunchBundle(pkg.packageName, VirtualApp.DEFAULT_USER_ID, slotIndex = 0)
        val bundle2 = assertInstanceOf(AppResult.Success::class.java, second).data as GuestLaunchBundle
        assertEquals(expectedSig, bundle2.packageSignature?.toDomain())
        assertEquals(1, extractCalls)
    }

    @Test
    fun `handleGuestTelemetry forwards LSPLT backend and xposedLazySkipped to diagnostics`() = runTest {
        val layout = SandboxPathLayout(tempDir.absolutePath)
        val slotPool = ProcessSlotPool()
        val diagnostics = ModLabEngineDiagnosticsProvider(slotPool = slotPool)
        val bridge = createBridge(
            layout = layout,
            store = VirtualPackageStore(),
            persistence = InMemorySandboxPersistenceAdapter(),
            slotPool = slotPool,
            diagnostics = diagnostics,
            snapshotStore = SandboxLaunchSnapshotStore(layout),
        )

        bridge.handleGuestTelemetry(
            GuestTelemetryPayload(
                slotIndex = 0,
                packageName = "com.example.guest",
                hiddenApiExempted = true,
                nativeIoReady = true,
                nativeIoBackend = "LSPLT",
                activeHookCount = 33,
                ruleCount = 8,
                activeBinderProxyCount = 15,
                xposedReady = false,
                xposedLazySkipped = true,
            ),
        )
        assertEquals("LSPLT", diagnostics.health.value.nativeIoBackend)
        assertTrue(diagnostics.health.value.xposedLazySkipped)
    }

    private suspend fun persistenceWithTwoModules(): InMemorySandboxPersistenceAdapter =
        InMemorySandboxPersistenceAdapter().apply {
            upsertModule(
                XposedModule(
                    "com.mod.disabled",
                    "Disabled",
                    "1.0",
                    102,
                    ModuleSource.HOST_INSTALLED,
                    "/tmp/d.apk",
                    false,
                ),
            )
            upsertModule(
                XposedModule("com.mod.enabled", "Enabled", "1.0", 102, ModuleSource.LOCAL_IMPORTED, "/tmp/e.apk", true),
            )
        }

    private fun createBridge(
        layout: SandboxPathLayout,
        store: VirtualPackageStore,
        persistence: InMemorySandboxPersistenceAdapter,
        slotPool: ProcessSlotPool,
        diagnostics: ModLabEngineDiagnosticsProvider,
        snapshotStore: SandboxLaunchSnapshotStore,
        stealthPolicyProvider: StealthPolicyProvider = StealthPolicyProvider { StealthPolicy() },
        signatureExtractor: ApkSignatureExtractor = ApkSignatureExtractor { apkPath, pkg, ver ->
            com.modlab.sandbox.engine.stealth.signature.OriginalSignatureExtractor.extractFromApkJar(
                File(apkPath),
                pkg,
                ver,
            )
        },
    ): SandboxHostIpcBridge {
        val launcher = object : GuestProcessLauncher {
            override fun createTargetActivityIntent(packageName: String, className: String): Intent =
                mockk(relaxed = true)

            override fun startStubActivity(stubIntent: Intent, slotIndex: Int): AppResult<Unit> =
                AppResult.Success(Unit)

            override fun terminateSlotProcess(slotIndex: Int, pid: Int?): AppResult<Unit> = AppResult.Success(Unit)
        }
        val coordinator = SandboxCoreCoordinator(
            packageStore = store,
            componentResolver = VirtualComponentResolver(store),
            slotPool = slotPool,
            intentRewriter = StubIntentRewriter("com.modlab.sandbox"),
            processLauncher = launcher,
        )
        return SandboxHostIpcBridge(
            hostPackageName = "com.modlab.sandbox",
            hostUid = 10200,
            pathLayout = layout,
            packageStore = store,
            packageInstaller = SandboxPackageInstaller(layout, mockk(relaxed = true)),
            persistence = persistence,
            coreCoordinator = coordinator,
            telemetrySink = diagnostics,
            snapshotStore = snapshotStore,
            stealthPolicyProvider = stealthPolicyProvider,
            signatureExtractor = signatureExtractor,
        )
    }

    private fun samplePackageRecord(root: File): VirtualPackageRecord = VirtualPackageRecord(
        packageName = "com.example.guest",
        label = "Guest Demo",
        versionName = "1.0.0",
        versionCode = 1L,
        baseApkPath = File(root, "base.apk").absolutePath,
        nativeLibDir = File(root, "lib/arm64-v8a").absolutePath,
        components = listOf(
            VirtualComponentRecord(
                packageName = "com.example.guest",
                className = "com.example.guest.MainActivity",
                kind = VirtualComponentKind.ACTIVITY,
            ),
        ),
    )
}
