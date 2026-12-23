package com.modlab.sandbox.engine.sandbox.diagnostics

import android.app.ApplicationExitInfo
import android.content.Intent
import android.os.IBinder
import com.modlab.sandbox.core.error.AppResult
import com.modlab.sandbox.engine.sandbox.controller.SandboxPackageInstaller
import com.modlab.sandbox.engine.sandbox.ipc.SandboxHostIpcBridge
import com.modlab.sandbox.engine.sandbox.ipc.SandboxLaunchSnapshotStore
import com.modlab.sandbox.engine.sandbox.ipc.SlotDeathMonitor
import com.modlab.sandbox.engine.sandbox.ipc.SlotHeartbeatPayload
import com.modlab.sandbox.engine.sandbox.path.SandboxPathLayout
import com.modlab.sandbox.engine.sandbox.path.logsDir
import com.modlab.sandbox.engine.sandbox.persistence.InMemorySandboxPersistenceAdapter
import com.modlab.sandbox.engine.sandbox.pkg.VirtualComponentResolver
import com.modlab.sandbox.engine.sandbox.pkg.VirtualPackageStore
import com.modlab.sandbox.engine.sandbox.process.GuestProcessLauncher
import com.modlab.sandbox.engine.sandbox.process.ProcessSlotPool
import com.modlab.sandbox.engine.sandbox.process.SandboxCoreCoordinator
import com.modlab.sandbox.engine.sandbox.process.StubIntentRewriter
import io.mockk.mockk
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.util.concurrent.atomic.AtomicInteger

@OptIn(ExperimentalCoroutinesApi::class)
class GuestAbnormalExitRecorderTest {
    @TempDir
    lateinit var tempDir: File

    @Test
    fun `clean handleSlotExited and host stopPackage or stopSlot never record abnormal exit`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val deathScope = TestScope(dispatcher)
        val layout = SandboxPathLayout(tempDir.absolutePath)
        val logsDir = File(layout.logsDir())
        val deathMonitor = SlotDeathMonitor()
        val coordinator = createCoordinator(deathMonitor)
        val recorder = GuestAbnormalExitRecorder(
            logsDir = logsDir,
            exitReasonLookup = ProcessExitReasonLookup {
                ProcessExitSummary(
                    timestampMs = 1_700_000_000_000L,
                    processName = "com.modlab.sandbox:p0",
                    pid = it,
                    reasonCode = ApplicationExitInfo.REASON_SIGNALED,
                    reasonLabel = "SIGNALED",
                    statusCode = 9,
                    description = "killed by host",
                )
            },
            initialDelayMs = 0L,
            retryDelayMs = 0L,
        )
        val bridge = createBridge(layout, coordinator, deathMonitor, recorder, deathScope)

        // 1. Clean exit via handleSlotExited
        val token1 = FakeDeathToken()
        bridge.handleSlotHeartbeat(SlotHeartbeatPayload(0, "com.demo.clean", 0, 1001), token1)
        bridge.handleSlotExited(0)
        token1.fireDeath()
        deathScope.advanceUntilIdle()

        // 2. Host force-stop via stopPackage
        val token2 = FakeDeathToken()
        bridge.handleSlotHeartbeat(SlotHeartbeatPayload(1, "com.demo.force", 0, 1002), token2)
        coordinator.stopPackage("com.demo.force", 0)
        token2.fireDeath()
        deathScope.advanceUntilIdle()

        // 3. Host stopSlot
        val token3 = FakeDeathToken()
        bridge.handleSlotHeartbeat(SlotHeartbeatPayload(2, "com.demo.slot", 0, 1003), token3)
        coordinator.stopSlot(2)
        token3.fireDeath()
        deathScope.advanceUntilIdle()

        val events = GuestCrashAndLaunchLogRecorder(logsDir).readRecentLaunchEvents()
        assertTrue(events.none { it.contains(GuestAbnormalExitFormatter.EVENT_GUEST_ABNORMAL_EXIT) })
    }

    @Test
    fun `silent abrupt death retries exit lookup and journals package, pid, signal, and silent_exit=true`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val deathScope = TestScope(dispatcher)
        val layout = SandboxPathLayout(tempDir.absolutePath)
        val logsDir = File(layout.logsDir())
        val deathMonitor = SlotDeathMonitor()
        val coordinator = createCoordinator(deathMonitor)
        val lookupAttempts = AtomicInteger(0)
        val recorder = GuestAbnormalExitRecorder(
            logsDir = logsDir,
            exitReasonLookup = ProcessExitReasonLookup { pid ->
                if (lookupAttempts.incrementAndGet() == 1) {
                    null
                } else {
                    ProcessExitSummary(
                        timestampMs = 1_700_000_001_000L,
                        processName = "com.modlab.sandbox:p0",
                        pid = pid,
                        reasonCode = ApplicationExitInfo.REASON_CRASH_NATIVE,
                        reasonLabel = "CRASH_NATIVE (Native Signal)",
                        statusCode = 7,
                        description = "signal 7 (SIGBUS)",
                    )
                }
            },
            clock = { 1_700_000_001_500L },
            initialDelayMs = 0L,
            retryDelayMs = 0L,
        )
        val bridge = createBridge(layout, coordinator, deathMonitor, recorder, deathScope)

        val token = FakeDeathToken()
        bridge.handleSlotHeartbeat(SlotHeartbeatPayload(0, "com.example.game", 0, 4242), token)
        token.fireDeath()
        deathScope.advanceUntilIdle()

        assertEquals(2, lookupAttempts.get())
        val events = GuestCrashAndLaunchLogRecorder(logsDir).readRecentLaunchEvents("com.example.game")
        assertEquals(1, events.size)
        val line = events.single()
        assertTrue(line.contains("[pid=4242 :p0] [com.example.game u0] GUEST_ABNORMAL_EXIT"))
        assertTrue(line.contains("exit_reason=CRASH_NATIVE"))
        assertTrue(line.contains("status=7(SIGBUS)"))
        assertTrue(line.contains("silent_exit=true"))
        assertTrue(line.contains("desc=signal 7 (SIGBUS)"))
        assertFalse(line.contains("native_or_anticheat_kill"))
    }

    @Test
    fun `abrupt death with recent Java or native crash dump marks silent_exit=false`() = runTest {
        val logsDir = File(tempDir, "logs").apply { mkdirs() }
        val nowMs = 1_700_000_010_000L
        File(logsDir, "crash_com.example.app_${nowMs - 2_000L}.log").writeText("java stack")

        val recorder = GuestAbnormalExitRecorder(
            logsDir = logsDir,
            exitReasonLookup = ProcessExitReasonLookup { pid ->
                ProcessExitSummary(
                    timestampMs = nowMs,
                    processName = "com.modlab.sandbox:p1",
                    pid = pid,
                    reasonCode = ApplicationExitInfo.REASON_CRASH_NATIVE,
                    reasonLabel = "CRASH_NATIVE (Native Signal)",
                    statusCode = 11,
                    description = "signal 11 (SIGSEGV)",
                )
            },
            clock = { nowMs },
            initialDelayMs = 0L,
            retryDelayMs = 0L,
        )

        val recorded = recorder.recordAbnormalExit(
            WatchedSlotContext(
                slotIndex = 1,
                packageName = "com.example.app",
                userId = 0,
                processName = "com.example.app:worker",
                reportedPid = 8899,
            ),
        )
        assertTrue(recorded)
        val line = GuestCrashAndLaunchLogRecorder(logsDir).readRecentLaunchEvents("com.example.app").single()
        assertTrue(line.contains("proc=com.example.app:worker"))
        assertTrue(line.contains("status=11(SIGSEGV)"))
        assertTrue(line.contains("silent_exit=false"))
    }

    @Test
    fun `mismatched pid or released slot never writes blank package dirty journal entry`() = runTest {
        val logsDir = File(tempDir, "logs").apply { mkdirs() }
        val deathMonitor = SlotDeathMonitor()
        val coordinator = createCoordinator(deathMonitor)
        val recorder = GuestAbnormalExitRecorder(
            logsDir = logsDir,
            initialDelayMs = 0L,
            retryDelayMs = 0L,
        )

        // Case A: Slot already released (snapshot == null / IDLE)
        val releasedResult = recorder.handleObservedSlotDeath(
            WatchedSlotContext(0, "com.example.gone", 0, "com.example.gone", 5555),
            coordinator,
        )
        assertFalse(releasedResult)

        // Case B: Slot now owned by a newer PID
        coordinator.adoptOrMarkSlotRunning(0, "com.example.gone", 0, pid = 6666)
        val mismatchResult = recorder.handleObservedSlotDeath(
            WatchedSlotContext(0, "com.example.gone", 0, "com.example.gone", 5555),
            coordinator,
        )
        assertFalse(mismatchResult)

        // Case C: Blank package guard
        assertFalse(recorder.recordAbnormalExit(WatchedSlotContext(0, "", 0, "", 7777)))

        assertTrue(GuestCrashAndLaunchLogRecorder(logsDir).readRecentLaunchEvents().isEmpty())
    }

    @Test
    fun `LaunchCrashReportBuilder renders friendly Chinese causes for abnormal exits in section 5`() {
        val journalLines = listOf(
            "2026-12-23T05:30:00.000Z [pid=4242 :p0] [com.demo.app u0] GUEST_ABNORMAL_EXIT | " +
                "proc=com.demo.app pid=4242 exit_reason=CRASH_NATIVE status=7(SIGBUS) " +
                "silent_exit=true desc=signal 7",
            "2026-12-23T05:31:00.000Z [pid=4243 :p1] [com.demo.app u0] GUEST_ABNORMAL_EXIT | " +
                "proc=com.demo.app:bg pid=4243 exit_reason=LOW_MEMORY status=0 " +
                "silent_exit=true desc=lmk",
            "2026-12-23T05:32:00.000Z [pid=4244 :p2] [com.demo.app u0] GUEST_ABNORMAL_EXIT | " +
                "proc=com.demo.app:bg pid=4244 exit_reason=FREEZER status=9(SIGKILL) " +
                "silent_exit=true desc=freezer",
        )
        val parsed = GuestAbnormalExitFormatter.parseJournalLine(journalLines[0])
        assertNotNull(parsed)
        assertEquals("7(SIGBUS)", parsed?.status)
        assertTrue(parsed?.silentExit == true)

        val report = LaunchCrashReportBuilder.build(
            LaunchCrashReportInput(
                generatedAtMs = 1_700_000_000_000L,
                targetPackageName = "com.demo.app",
                targetUserId = 0,
                targetAppLabel = "Demo",
                targetVersionName = "1.0",
                targetVersionCode = 1L,
                reportDto = SandboxDiagnosticReportDto(
                    schemaVersion = 1,
                    generatedAtMs = 1_700_000_000_000L,
                    isHiddenApiExempted = true,
                    pageAlignment = PageAlignmentDiagnosticDto(16384L, true, 8, emptyList()),
                    nativeIo = NativeIoDiagnosticDto(true, true, true, "LSPLT", 33, 8),
                    xposed = XposedDiagnosticDto(false, emptyList(), 0, emptyList(), lazySkipped = true),
                    binder = BinderDiagnosticDto(23, 23, 0, 0, 0L, 0L),
                    slotCapacity = 16,
                    activeSlotCount = 0,
                    activeSlots = emptyList(),
                ),
                runtimeSnapshot = RuntimeLogSnapshot(
                    device = DeviceEnvironmentInfo("Google", "google", "Pixel", "mustang", "fp", "17", 37, "arm64-v8a"),
                    processExits = emptyList(),
                    logcatLines = emptyList(),
                ),
                storedCrashes = emptyList(),
                launchEvents = journalLines,
                xposedLogs = emptyList(),
            ),
        )

        assertTrue(report.contains("【静默信号终止 (SIGBUS)】"))
        assertTrue(report.contains("【系统低内存回收 (LMK)】"))
        assertTrue(report.contains("【后台冻结终止】"))
    }

    private fun createCoordinator(deathMonitor: SlotDeathMonitor): SandboxCoreCoordinator {
        val store = VirtualPackageStore()
        return SandboxCoreCoordinator(
            packageStore = store,
            componentResolver = VirtualComponentResolver(store),
            slotPool = ProcessSlotPool(),
            intentRewriter = StubIntentRewriter("com.modlab.sandbox"),
            processLauncher = object : GuestProcessLauncher {
                override fun createTargetActivityIntent(packageName: String, className: String): Intent = Intent()
                override fun startStubActivity(stubIntent: Intent, slotIndex: Int): AppResult<Unit> =
                    AppResult.Success(Unit)

                override fun terminateSlotProcess(slotIndex: Int, pid: Int?): AppResult<Unit> = AppResult.Success(Unit)
            },
            onBeforeTerminateSlot = deathMonitor::unwatchSlot,
        )
    }

    private fun createBridge(
        layout: SandboxPathLayout,
        coordinator: SandboxCoreCoordinator,
        deathMonitor: SlotDeathMonitor,
        recorder: GuestAbnormalExitRecorder,
        deathScope: TestScope,
    ): SandboxHostIpcBridge {
        val store = VirtualPackageStore()
        val persistence = InMemorySandboxPersistenceAdapter()
        val diagnostics = ModLabEngineDiagnosticsProvider(slotPool = ProcessSlotPool())
        return SandboxHostIpcBridge(
            hostPackageName = "com.modlab.sandbox",
            hostUid = 10426,
            pathLayout = layout,
            packageStore = store,
            packageInstaller = SandboxPackageInstaller(layout, mockk(relaxed = true)),
            persistence = persistence,
            coreCoordinator = coordinator,
            telemetrySink = diagnostics,
            snapshotStore = SandboxLaunchSnapshotStore(layout),
            slotDeathMonitor = deathMonitor,
            abnormalExitRecorder = recorder,
            deathCleanupScope = deathScope,
        )
    }

    private class FakeDeathToken : IBinder by mockk(relaxed = true) {
        private var recipient: IBinder.DeathRecipient? = null

        override fun linkToDeath(recipient: IBinder.DeathRecipient, flags: Int) {
            this.recipient = recipient
        }

        override fun unlinkToDeath(recipient: IBinder.DeathRecipient, flags: Int): Boolean {
            if (this.recipient === recipient) {
                this.recipient = null
                return true
            }
            return false
        }

        fun fireDeath() {
            recipient?.binderDied()
        }
    }
}
