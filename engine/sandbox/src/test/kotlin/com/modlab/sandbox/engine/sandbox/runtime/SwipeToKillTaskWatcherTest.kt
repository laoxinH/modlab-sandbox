package com.modlab.sandbox.engine.sandbox.runtime

import android.content.Intent
import com.modlab.sandbox.core.error.AppResult
import com.modlab.sandbox.core.model.VirtualApp
import com.modlab.sandbox.engine.sandbox.controller.SandboxPackageInstaller
import com.modlab.sandbox.engine.sandbox.diagnostics.ModLabEngineDiagnosticsProvider
import com.modlab.sandbox.engine.sandbox.ipc.SandboxHostBridgeRegistry
import com.modlab.sandbox.engine.sandbox.ipc.SandboxHostIpcBridge
import com.modlab.sandbox.engine.sandbox.ipc.SandboxLaunchSnapshotStore
import com.modlab.sandbox.engine.sandbox.path.SandboxPathLayout
import com.modlab.sandbox.engine.sandbox.persistence.InMemorySandboxPersistenceAdapter
import com.modlab.sandbox.engine.sandbox.pkg.VirtualComponentResolver
import com.modlab.sandbox.engine.sandbox.pkg.VirtualPackageStore
import com.modlab.sandbox.engine.sandbox.process.GuestProcessLauncher
import com.modlab.sandbox.engine.sandbox.process.ProcessSlotPool
import com.modlab.sandbox.engine.sandbox.process.SandboxCoreCoordinator
import com.modlab.sandbox.engine.sandbox.process.StubComponentNames
import com.modlab.sandbox.engine.sandbox.process.StubIntentRewriter
import com.modlab.sandbox.engine.sandbox.stub.StubLifecycleHook
import com.modlab.sandbox.engine.sandbox.stub.StubRuntimeHooks
import com.modlab.sandbox.engine.sandbox.stub.StubService
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

class SwipeToKillTaskWatcherTest {
    @TempDir
    lateinit var tempDir: File

    @AfterEach
    fun tearDown() {
        StubRuntimeHooks.lifecycleHook = null
        SandboxHostBridgeRegistry.activeBridge = null
        SandboxTaskWatcherRegistry.resetForTest()
        SandboxTaskWatcherController.markServiceRunning(false)
    }

    @Test
    fun `parseSlotIndexFromClassName parses valid stub classes and rejects host or out-of-range classes`() {
        assertEquals(
            0,
            StubComponentNames.parseSlotIndexFromClassName("com.modlab.sandbox.engine.sandbox.stub.StubActivity\$P0"),
        )
        assertEquals(
            15,
            StubComponentNames.parseSlotIndexFromClassName(
                "com.modlab.sandbox.engine.sandbox.stub.StubTranslucentActivity\$P15",
            ),
        )
        assertEquals(
            0,
            StubComponentNames.parseActivitySlotIndexFromClassName(
                "com.modlab.sandbox.engine.sandbox.stub.StubActivity\$P0",
            ),
        )
        assertEquals(
            15,
            StubComponentNames.parseActivitySlotIndexFromClassName(
                "com.modlab.sandbox.engine.sandbox.stub.StubTranslucentActivity\$P15",
            ),
        )

        assertNull(StubComponentNames.parseSlotIndexFromClassName("com.modlab.sandbox.MainActivity"))
        assertNull(
            StubComponentNames.parseSlotIndexFromClassName("com.modlab.sandbox.launch.GuestLaunchSplashActivity"),
        )
        assertNull(
            StubComponentNames.parseSlotIndexFromClassName("com.modlab.sandbox.engine.sandbox.stub.StubActivity\$P99"),
        )
        assertNull(
            StubComponentNames.parseSlotIndexFromClassName("com.modlab.sandbox.engine.sandbox.stub.StubActivity\$P-1"),
        )
        assertNull(
            StubComponentNames.parseSlotIndexFromClassName("com.modlab.sandbox.engine.sandbox.stub.StubActivity\$P01"),
        )
        assertNull(StubComponentNames.parseSlotIndexFromClassName(null))
        assertNull(StubComponentNames.parseSlotIndexFromClassName(""))
        assertNull(
            StubComponentNames.parseActivitySlotIndexFromClassName(
                "com.modlab.sandbox.engine.sandbox.stub.StubService\$P2",
            ),
        )
    }

    @Test
    fun `StubService ignores unrelated slot or host task removals and only kills matching slot`() {
        val reportedSlots = mutableListOf<Int>()
        StubRuntimeHooks.lifecycleHook = object : StubLifecycleHook {
            override fun onStubComponentCreated(componentKind: String, slotIndex: Int, component: Any) = Unit

            override fun onStubTaskRemoved(slotIndex: Int) {
                reportedSlots.add(slotIndex)
            }
        }

        val serviceSlot2 = StubService.P2()
        var killedSlot2 = false
        assertFalse(
            serviceSlot2.handleTaskRemoved("com.modlab.sandbox.engine.sandbox.stub.StubActivity\$P0") {
                killedSlot2 = true
            },
        )
        assertFalse(serviceSlot2.handleTaskRemoved("com.modlab.sandbox.MainActivity") { killedSlot2 = true })
        assertFalse(serviceSlot2.handleTaskRemoved(null) { killedSlot2 = true })
        assertFalse(killedSlot2)
        assertTrue(reportedSlots.isEmpty())

        val serviceSlot0 = StubService.P0()
        var killedSlot0 = false
        assertTrue(
            serviceSlot0.handleTaskRemoved("com.modlab.sandbox.engine.sandbox.stub.StubActivity\$P0") {
                killedSlot0 = true
            },
        )
        assertTrue(killedSlot0)
        assertEquals(listOf(0), reportedSlots)

        val serviceSlot4 = StubService.P4()
        var killedSlot4 = false
        assertTrue(
            serviceSlot4.handleTaskRemoved("com.modlab.sandbox.engine.sandbox.stub.StubTranslucentActivity\$P4") {
                killedSlot4 = true
            },
        )
        assertTrue(killedSlot4)
        assertEquals(listOf(0, 4), reportedSlots)
    }

    @Test
    fun `recents swipe kills and releases all sibling slots of swiped app without collateral kills`() = runTest {
        val slotPool = ProcessSlotPool()
        val killedSlots = mutableListOf<Pair<Int, Int?>>()
        val watcherSyncCounts = mutableListOf<Int>()
        val bridge = createBridge(slotPool, killedSlots, watcherSyncCounts)
        SandboxHostBridgeRegistry.activeBridge = bridge

        // Guest Demo (u0): :p0 (main) + :p1 (:remote)
        slotPool.acquireSlot("com.modlab.sample.guest", VirtualApp.DEFAULT_USER_ID, "com.modlab.sample.guest")
        slotPool.markRunning(slotIndex = 0, pid = 18519)
        slotPool.acquireSlot("com.modlab.sample.guest", VirtualApp.DEFAULT_USER_ID, ":remote")
        slotPool.markRunning(slotIndex = 1, pid = 18587)

        // Bilibili (u0): :p2 (main) + :p3 (:push)
        slotPool.acquireSlot("tv.danmaku.bili", VirtualApp.DEFAULT_USER_ID, "tv.danmaku.bili")
        slotPool.markRunning(slotIndex = 2, pid = 20337)
        slotPool.acquireSlot("tv.danmaku.bili", VirtualApp.DEFAULT_USER_ID, ":push")
        slotPool.markRunning(slotIndex = 3, pid = 21011)

        // Guest Demo Clone (u1): :p4
        slotPool.acquireSlot("com.modlab.sample.guest", userId = 1, processName = "com.modlab.sample.guest")
        slotPool.markRunning(slotIndex = 4, pid = 22000)

        val watcherService = SandboxTaskWatcherService()
        var idleStopCount = 0

        // Swiping Host MainActivity does nothing
        assertFalse(watcherService.handleTaskRemoved("com.modlab.sandbox.MainActivity") { idleStopCount++ })
        assertTrue(killedSlots.isEmpty())
        assertEquals(5, slotPool.activeSlotCount())

        // Swiping Guest Demo u0 (StubActivity$P0) kills & releases BOTH :p0 and :p1, leaving Bilibili + u1 clone intact
        assertTrue(
            watcherService.handleTaskRemoved("com.modlab.sandbox.engine.sandbox.stub.StubActivity\$P0") {
                idleStopCount++
            },
        )
        assertEquals(listOf(0 to 18519, 1 to 18587), killedSlots)
        assertEquals(0, slotPool.findSlotsByPackage("com.modlab.sample.guest", 0).size)
        assertEquals(2, slotPool.findSlotsByPackage("tv.danmaku.bili", 0).size)
        assertEquals(1, slotPool.findSlotsByPackage("com.modlab.sample.guest", 1).size)
        assertEquals(0, idleStopCount)

        // Even if StubService$P2 raced and reported exit first, task watcher still stops sibling :p3
        assertTrue(bridge.handleSlotExited(2) is AppResult.Success)
        assertTrue(
            watcherService.handleTaskRemoved("com.modlab.sandbox.engine.sandbox.stub.StubActivity\$P2") {
                idleStopCount++
            },
        )
        assertEquals(listOf(0 to 18519, 1 to 18587, 3 to 21011), killedSlots)
        assertEquals(0, slotPool.findSlotsByPackage("tv.danmaku.bili", 0).size)
        assertEquals(1, slotPool.activeSlotCount())
        assertEquals(0, idleStopCount)

        // Swiping the last remaining slot stops the watcher service when activeSlotCount reaches 0
        assertTrue(
            watcherService.handleTaskRemoved("com.modlab.sandbox.engine.sandbox.stub.StubActivity\$P4") {
                idleStopCount++
            },
        )
        assertEquals(0, slotPool.activeSlotCount())
        assertEquals(1, idleStopCount)
        assertEquals(0, watcherSyncCounts.last())
    }

    private fun createBridge(
        slotPool: ProcessSlotPool,
        killedSlots: MutableList<Pair<Int, Int?>>,
        watcherSyncCounts: MutableList<Int>,
    ): SandboxHostIpcBridge {
        val layout = SandboxPathLayout(tempDir.absolutePath)
        val store = VirtualPackageStore()
        val launcher = object : GuestProcessLauncher {
            override fun createTargetActivityIntent(packageName: String, className: String): Intent =
                mockk(relaxed = true)

            override fun startStubActivity(stubIntent: Intent, slotIndex: Int): AppResult<Unit> =
                AppResult.Success(Unit)

            override fun terminateSlotProcess(slotIndex: Int, pid: Int?): AppResult<Unit> {
                killedSlots.add(slotIndex to pid)
                return AppResult.Success(Unit)
            }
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
            persistence = InMemorySandboxPersistenceAdapter(),
            coreCoordinator = coordinator,
            telemetrySink = ModLabEngineDiagnosticsProvider(slotPool = slotPool),
            snapshotStore = SandboxLaunchSnapshotStore(layout),
            onSyncTaskWatcher = { count -> watcherSyncCounts.add(count) },
        )
    }
}
