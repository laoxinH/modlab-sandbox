package com.modlab.sandbox.engine.sandbox.process

import android.content.Intent
import com.modlab.sandbox.core.error.AppResult
import com.modlab.sandbox.core.model.ProcessSlotStatus
import com.modlab.sandbox.core.model.StealthPolicy
import com.modlab.sandbox.engine.sandbox.diagnostics.ModLabEngineDiagnosticsProvider
import com.modlab.sandbox.engine.sandbox.ipc.SandboxHostIpcBridge
import com.modlab.sandbox.engine.sandbox.ipc.SandboxLaunchSnapshotStore
import com.modlab.sandbox.engine.sandbox.path.SandboxPathLayout
import com.modlab.sandbox.engine.sandbox.persistence.SandboxPersistenceAdapter
import com.modlab.sandbox.engine.sandbox.persistence.StealthPolicyProvider
import com.modlab.sandbox.engine.sandbox.pkg.VirtualComponentKind
import com.modlab.sandbox.engine.sandbox.pkg.VirtualComponentRecord
import com.modlab.sandbox.engine.sandbox.pkg.VirtualComponentResolver
import com.modlab.sandbox.engine.sandbox.pkg.VirtualIntentFilter
import com.modlab.sandbox.engine.sandbox.pkg.VirtualPackageRecord
import com.modlab.sandbox.engine.sandbox.pkg.VirtualPackageStore
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

class ProcessSlotManagerAndPerAppStealthTest {
    @Test
    fun `ModLabEngineDiagnosticsProvider exposes 16 managed slots and supports stopSlot and stopAllActiveSlots`() =
        runTest {
            val store = VirtualPackageStore()
            store.put(sampleRecord("com.example.alpha", "Alpha"))
            store.put(sampleRecord("com.example.beta", "Beta"))
            val slotPool = ProcessSlotPool()
            val killedSlots = mutableListOf<Pair<Int, Int?>>()
            val coordinator = SandboxCoreCoordinator(
                packageStore = store,
                componentResolver = VirtualComponentResolver(store),
                slotPool = slotPool,
                intentRewriter = StubIntentRewriter("com.modlab.sandbox"),
                processLauncher = object : GuestProcessLauncher {
                    override fun createTargetActivityIntent(packageName: String, className: String): Intent =
                        mockk(relaxed = true)

                    override fun startStubActivity(stubIntent: Intent, slotIndex: Int): AppResult<Unit> =
                        AppResult.Success(Unit)

                    override fun terminateSlotProcess(slotIndex: Int, pid: Int?): AppResult<Unit> {
                        killedSlots.add(slotIndex to pid)
                        return AppResult.Success(Unit)
                    }
                },
            )
            val diagnostics = ModLabEngineDiagnosticsProvider(
                slotPool = slotPool,
                coreCoordinator = coordinator,
                packageStore = store,
            )

            assertEquals(16, diagnostics.processSlots.value.size)
            assertTrue(diagnostics.processSlots.value.all { !it.isActive })

            val allocA = (slotPool.acquireSlot("com.example.alpha", 0, "com.example.alpha") as AppResult.Success).data
            val allocB = (
                slotPool.acquireSlot(
                    "com.example.beta",
                    0,
                    "com.example.beta:push",
                ) as AppResult.Success
                ).data
            slotPool.markRunning(allocA.slotIndex, 1001)
            slotPool.markRunning(allocB.slotIndex, 1002)

            val active = diagnostics.processSlots.value.filter { it.isActive }
            assertEquals(2, active.size)
            assertEquals("Alpha", active[0].appLabel)
            assertEquals(ProcessSlotStatus.RUNNING, active[0].status)
            assertEquals(1001, active[0].pid)
            assertEquals("com.example.beta:push", active[1].processName)

            assertTrue(diagnostics.stopSlot(allocA.slotIndex) is AppResult.Success)
            assertEquals(listOf(allocA.slotIndex to 1001), killedSlots)
            assertEquals(1, diagnostics.processSlots.value.count { it.isActive })

            val stoppedAll = (diagnostics.stopAllActiveSlots() as AppResult.Success).data
            assertEquals(1, stoppedAll)
            assertEquals(0, diagnostics.processSlots.value.count { it.isActive })
            assertEquals(listOf(allocA.slotIndex to 1001, allocB.slotIndex to 1002), killedSlots)
        }

    @Test
    fun `SandboxHostIpcBridge resolves per-app stealth policy override with global fallback`(@TempDir tempDir: File) =
        runTest {
            val layout = SandboxPathLayout(tempDir.absolutePath)
            val store = VirtualPackageStore()
            store.put(sampleRecord("com.example.custom", "Custom"))
            store.put(sampleRecord("com.example.inherited", "Inherited"))
            val globalPolicy = StealthPolicy(enabled = false, lazyLoadXposedRuntime = true)
            val customPolicy = StealthPolicy(
                enabled = true,
                hideProcMapsAndMountInfo = true,
                spoofOriginalSignature = false,
                interceptRawSyscall = true,
            )
            val stealthProvider = object : StealthPolicyProvider {
                override suspend fun getStealthPolicy(): StealthPolicy = globalPolicy
                override suspend fun getStealthPolicyForApp(packageName: String, userId: Int): StealthPolicy =
                    if (packageName == "com.example.custom" && userId == 0) customPolicy else globalPolicy
            }
            val slotPool = ProcessSlotPool()
            val coordinator = SandboxCoreCoordinator(
                packageStore = store,
                componentResolver = VirtualComponentResolver(store),
                slotPool = slotPool,
                intentRewriter = StubIntentRewriter("com.modlab.sandbox"),
                processLauncher = mockk(relaxed = true),
            )
            val persistence = mockk<SandboxPersistenceAdapter>(relaxed = true).apply {
                every { observeApps(any()) } returns flowOf(AppResult.Success(emptyList()))
                every { observeModules() } returns flowOf(AppResult.Success(emptyList()))
                coEvery { getScopesForTarget(any(), any()) } returns AppResult.Success(emptyList())
                coEvery { getApp(any(), any()) } returns AppResult.Success(null)
            }
            val bridge = SandboxHostIpcBridge(
                hostPackageName = "com.modlab.sandbox",
                hostUid = 10421,
                pathLayout = layout,
                packageStore = store,
                packageInstaller = mockk(relaxed = true),
                persistence = persistence,
                coreCoordinator = coordinator,
                telemetrySink = mockk(relaxed = true),
                snapshotStore = SandboxLaunchSnapshotStore(layout),
                stealthPolicyProvider = stealthProvider,
            )

            val customResult = bridge.prepareAndFetchLaunchBundle("com.example.custom", 0, 0) as AppResult.Success
            val customBundle = customResult.data
            assertTrue(customBundle.stealthPolicy.enabled)
            assertFalse(customBundle.stealthPolicy.spoofOriginalSignature)
            assertTrue(customBundle.stealthPolicy.interceptRawSyscall)

            val inheritedResult = bridge.prepareAndFetchLaunchBundle("com.example.inherited", 0, 1) as AppResult.Success
            val inheritedBundle = inheritedResult.data
            assertFalse(inheritedBundle.stealthPolicy.enabled)
            assertFalse(inheritedBundle.stealthPolicy.interceptRawSyscall)
        }

    @Test
    fun `resolveLauncherActivity prefers enabled launcher over disabled activity`() = runTest {
        val store = VirtualPackageStore()
        val launcherFilter = listOf(
            VirtualIntentFilter(
                actions = setOf(VirtualComponentResolver.ACTION_MAIN),
                categories = setOf(VirtualComponentResolver.CATEGORY_LAUNCHER),
            ),
        )
        store.put(
            VirtualPackageRecord(
                packageName = "com.example.music",
                label = "Music",
                versionName = "1.0",
                versionCode = 1L,
                baseApkPath = "/tmp/base.apk",
                nativeLibDir = "/tmp/lib",
                components = listOf(
                    VirtualComponentRecord(
                        packageName = "com.example.music",
                        className = "com.squareup.leakcanary.internal.DisplayLeakActivity",
                        kind = VirtualComponentKind.ACTIVITY,
                        processName = "com.example.music:leakcanary",
                        enabled = false,
                        intentFilters = launcherFilter,
                    ),
                    VirtualComponentRecord(
                        packageName = "com.example.music",
                        className = "com.example.music.MainLauncherActivity",
                        kind = VirtualComponentKind.ACTIVITY,
                        processName = "com.example.music",
                        enabled = true,
                        intentFilters = launcherFilter,
                    ),
                ),
            ),
        )
        val resolvedResult = VirtualComponentResolver(store)
            .resolveLauncherActivity("com.example.music") as AppResult.Success
        val resolved = resolvedResult.data
        assertEquals("com.example.music.MainLauncherActivity", resolved.className)
        assertEquals("com.example.music", resolved.processName)
    }

    private fun sampleRecord(pkg: String, label: String): VirtualPackageRecord = VirtualPackageRecord(
        packageName = pkg,
        label = label,
        versionName = "1.0",
        versionCode = 1L,
        baseApkPath = "/tmp/$pkg.apk",
        nativeLibDir = "/tmp/$pkg-lib",
    )
}
