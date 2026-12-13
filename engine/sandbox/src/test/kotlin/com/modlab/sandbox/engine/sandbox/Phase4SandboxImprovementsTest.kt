package com.modlab.sandbox.engine.sandbox

import android.os.Bundle
import com.modlab.sandbox.core.error.AppResult
import com.modlab.sandbox.core.model.StealthPolicy
import com.modlab.sandbox.core.model.VirtualApp
import com.modlab.sandbox.engine.api.LaunchStage
import com.modlab.sandbox.engine.sandbox.bootstrap.BootstrapTelemetrySink
import com.modlab.sandbox.engine.sandbox.controller.ModLabSandboxAppController
import com.modlab.sandbox.engine.sandbox.controller.ModLabXposedModuleController
import com.modlab.sandbox.engine.sandbox.controller.SandboxPackageInstaller
import com.modlab.sandbox.engine.sandbox.ipc.GuestLaunchProgressBus
import com.modlab.sandbox.engine.sandbox.ipc.GuestTelemetryPayload
import com.modlab.sandbox.engine.sandbox.ipc.ModuleLoadFailureDto
import com.modlab.sandbox.engine.sandbox.ipc.SandboxHostIpcBridge
import com.modlab.sandbox.engine.sandbox.ipc.SandboxLaunchSnapshotStore
import com.modlab.sandbox.engine.sandbox.path.SandboxPathLayout
import com.modlab.sandbox.engine.sandbox.persistence.InMemorySandboxPersistenceAdapter
import com.modlab.sandbox.engine.sandbox.pkg.ApkPackageParser
import com.modlab.sandbox.engine.sandbox.pkg.SandboxStealthPackageHelper
import com.modlab.sandbox.engine.sandbox.pkg.VirtualComponentKind
import com.modlab.sandbox.engine.sandbox.pkg.VirtualComponentRecord
import com.modlab.sandbox.engine.sandbox.pkg.VirtualIntentFilter
import com.modlab.sandbox.engine.sandbox.pkg.VirtualPackageRecord
import com.modlab.sandbox.engine.sandbox.pkg.VirtualPackageStore
import com.modlab.sandbox.engine.sandbox.process.GuestProcessLauncher
import com.modlab.sandbox.engine.sandbox.process.ProcessSlotPool
import com.modlab.sandbox.engine.sandbox.process.SandboxCoreCoordinator
import com.modlab.sandbox.engine.sandbox.process.StubIntentRewriter
import com.modlab.sandbox.engine.sandbox.process.StubProviderUriCodec
import com.modlab.sandbox.engine.xposed.AndroidHostPackageProvider
import com.modlab.sandbox.engine.xposed.ModuleLoadReport
import io.mockk.mockk
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path

class Phase4SandboxImprovementsTest {
    @TempDir
    lateinit var tempDir: Path

    @Test
    fun `StubProviderUriCodec strips userId prefix and rewrites call authority using paramTypes`() {
        assertEquals("com.example.xpref", StubProviderUriCodec.stripUserIdPrefix("0@com.example.xpref"))
        assertEquals("com.example.xpref", StubProviderUriCodec.stripUserIdPrefix("com.example.xpref"))
        assertEquals("bad@auth", StubProviderUriCodec.stripUserIdPrefix("bad@auth"))

        val args = arrayOf<Any?>("attr", "0@com.example.xpref", "get_val", "key", null)
        val paramTypes = arrayOf<Class<*>>(
            Any::class.java,
            String::class.java,
            String::class.java,
            String::class.java,
            Bundle::class.java,
        )
        val packedBundle = mockk<Bundle>(relaxed = true)
        var packedAuthority: String? = null
        val rewritten = StubProviderUriCodec.rewriteProviderCallArguments(
            methodName = "call",
            args = args,
            targetGuestAuthority = "com.example.xpref",
            stubAuthority = "com.modlab.sandbox.sandbox.stub.p0",
            paramTypes = paramTypes,
            bundlePacker = { _, auth ->
                packedAuthority = auth
                packedBundle
            },
        )

        assertEquals("com.modlab.sandbox.sandbox.stub.p0", rewritten[1])
        assertEquals("com.example.xpref", packedAuthority)
        assertEquals(packedBundle, rewritten[4])
    }

    @Test
    fun `SandboxStealthPackageHelper allows active loaded module self-query while hiding from guest`() {
        val policy = StealthPolicy(enabled = true, hideHostAndXposedPackages = true)
        val guestCallerHelper = SandboxStealthPackageHelper(
            stealthPolicy = policy,
            hiddenPackageNames = setOf("com.example.mod", "com.other.mod"),
            activeLoadedModulePackages = setOf("com.example.mod"),
            activeGuestPackageName = "com.example.guest",
            callerStackProvider = { arrayOf(StackTraceElement("com.example.guest.Probe", "check", "Probe.kt", 10)) },
        )
        assertTrue(guestCallerHelper.isHiddenPackage("com.example.mod"))
        assertTrue(guestCallerHelper.isHiddenPackage("com.other.mod"))

        val moduleCallerHelper = SandboxStealthPackageHelper(
            stealthPolicy = policy,
            hiddenPackageNames = setOf("com.example.mod", "com.other.mod"),
            activeLoadedModulePackages = setOf("com.example.mod"),
            activeGuestPackageName = "com.example.guest",
            callerStackProvider = { arrayOf(StackTraceElement("com.example.mod.Init", "read", "Init.kt", 20)) },
        )
        assertFalse(moduleCallerHelper.isHiddenPackage("com.example.mod"))
        assertTrue(moduleCallerHelper.isHiddenPackage("com.other.mod"))
    }

    @Test
    fun `SandboxHostIpcBridge propagates moduleLoadFailures and streams LaunchStage events`() = runTest {
        val progressBus = GuestLaunchProgressBus()
        var recordedReport: ModuleLoadReport? = null
        val bridge = createTestHostBridge(
            progressBus = progressBus,
            telemetrySink = object : BootstrapTelemetrySink {
                override fun onXposedReady(ready: Boolean, report: ModuleLoadReport?) {
                    recordedReport = report
                }
            },
        )

        bridge.handleGuestTelemetry(sampleTelemetryWithFailure())
        assertEquals(1, recordedReport?.failures?.size)
        assertEquals("com.bad.mod", recordedReport?.failures?.first()?.modulePackage)

        val collected = mutableListOf<LaunchStage>()
        val job = launch(UnconfinedTestDispatcher(testScheduler)) {
            collected += progressBus.observe("com.example.guest", 0).first()
        }
        val stageRes = bridge.handleLaunchStageReport(
            slotIndex = 0,
            packageName = "com.example.guest",
            userId = 0,
            stageName = LaunchStage.LOADING_XPOSED_MODULES.name,
        )
        assertTrue(stageRes is AppResult.Success)
        assertEquals(listOf(LaunchStage.LOADING_XPOSED_MODULES), collected)
        job.cancel()
    }

    private fun createTestHostBridge(
        progressBus: GuestLaunchProgressBus,
        telemetrySink: BootstrapTelemetrySink,
    ): SandboxHostIpcBridge {
        val layout = SandboxPathLayout(tempDir.toFile().absolutePath)
        val store = VirtualPackageStore()
        return SandboxHostIpcBridge(
            hostPackageName = "com.modlab.sandbox",
            hostUid = 10000,
            pathLayout = layout,
            packageStore = store,
            packageInstaller = SandboxPackageInstaller(layout, mockk<ApkPackageParser>(relaxed = true)),
            persistence = InMemorySandboxPersistenceAdapter(),
            coreCoordinator = SandboxCoreCoordinator(
                packageStore = store,
                componentResolver = com.modlab.sandbox.engine.sandbox.pkg.VirtualComponentResolver(store),
                slotPool = ProcessSlotPool(),
                intentRewriter = StubIntentRewriter("com.modlab.sandbox"),
                processLauncher = mockk<GuestProcessLauncher>(relaxed = true),
            ),
            telemetrySink = telemetrySink,
            snapshotStore = SandboxLaunchSnapshotStore(layout),
            launchProgressBus = progressBus,
        )
    }

    private fun sampleTelemetryWithFailure(): GuestTelemetryPayload = GuestTelemetryPayload(
        slotIndex = 0,
        packageName = "com.example.guest",
        hiddenApiExempted = true,
        nativeIoReady = true,
        nativeIoBackend = "LSPLT",
        activeHookCount = 10,
        ruleCount = 8,
        activeBinderProxyCount = 20,
        xposedReady = true,
        loadedModulePackages = listOf("com.ok.mod"),
        moduleLoadFailures = listOf(
            ModuleLoadFailureDto("com.bad.mod", "ENG_XP_MODULE_LOAD_FAILED", "missing so"),
        ),
    )

    @Test
    fun `ModLabSandboxAppController renameApp updates and clears displayAlias`() = runTest {
        val layout = SandboxPathLayout(tempDir.toFile().absolutePath)
        val persistence = InMemorySandboxPersistenceAdapter()
        val store = VirtualPackageStore()
        persistence.upsertApp(
            VirtualApp(
                packageName = "com.example.demo",
                label = "Demo App",
                versionName = "1.0",
                versionCode = 1L,
            ),
        )
        val controller = ModLabSandboxAppController(
            persistence = persistence,
            packageInstaller = SandboxPackageInstaller(layout, mockk<ApkPackageParser>(relaxed = true)),
            packageStore = store,
            coreCoordinator = SandboxCoreCoordinator(
                packageStore = store,
                componentResolver = com.modlab.sandbox.engine.sandbox.pkg.VirtualComponentResolver(store),
                slotPool = ProcessSlotPool(),
                intentRewriter = StubIntentRewriter("com.modlab.sandbox"),
                processLauncher = mockk<GuestProcessLauncher>(relaxed = true),
            ),
        )

        val renamed = controller.renameApp("com.example.demo", 0, "  我的自定义名  ")
        assertTrue(renamed is AppResult.Success)
        assertEquals("我的自定义名", (renamed as AppResult.Success).data.displayAlias)
        assertEquals("我的自定义名", renamed.data.displayTitle)

        val reset = controller.renameApp("com.example.demo", 0, "   ")
        assertTrue(reset is AppResult.Success)
        assertNull((reset as AppResult.Success).data.displayAlias)
        assertEquals("Demo App", reset.data.displayTitle)
    }

    @Test
    fun `resolveLocalSettingsActivity prefers MODULE_SETTINGS over LAUNCHER`() {
        val record = VirtualPackageRecord(
            packageName = "com.example.mod",
            label = "Mod",
            versionName = "1.0",
            versionCode = 1L,
            baseApkPath = "/tmp/mod.apk",
            nativeLibDir = "/tmp/lib",
            components = listOf(
                VirtualComponentRecord(
                    packageName = "com.example.mod",
                    className = "com.example.mod.LauncherHome",
                    kind = VirtualComponentKind.ACTIVITY,
                    intentFilters = listOf(
                        VirtualIntentFilter(
                            actions = setOf("android.intent.action.MAIN"),
                            categories = setOf("android.intent.category.LAUNCHER"),
                        ),
                    ),
                ),
                VirtualComponentRecord(
                    packageName = "com.example.mod",
                    className = "com.example.mod.SettingsActivity",
                    kind = VirtualComponentKind.ACTIVITY,
                    intentFilters = listOf(
                        VirtualIntentFilter(
                            actions = setOf("android.intent.action.MAIN"),
                            categories = setOf(AndroidHostPackageProvider.CATEGORY_XPOSED_SETTINGS),
                        ),
                    ),
                ),
            ),
        )

        assertEquals(
            "com.example.mod.SettingsActivity",
            ModLabXposedModuleController.resolveLocalSettingsActivity(record),
        )
    }
}
