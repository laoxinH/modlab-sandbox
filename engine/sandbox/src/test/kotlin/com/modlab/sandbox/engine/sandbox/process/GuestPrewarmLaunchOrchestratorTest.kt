package com.modlab.sandbox.engine.sandbox.process

import android.content.Intent
import com.modlab.sandbox.core.error.AppResult
import com.modlab.sandbox.core.model.VirtualApp
import com.modlab.sandbox.engine.api.LaunchStage
import com.modlab.sandbox.engine.sandbox.pkg.VirtualComponentKind
import com.modlab.sandbox.engine.sandbox.pkg.VirtualComponentRecord
import com.modlab.sandbox.engine.sandbox.pkg.VirtualComponentResolver
import com.modlab.sandbox.engine.sandbox.pkg.VirtualIntentFilter
import com.modlab.sandbox.engine.sandbox.pkg.VirtualPackageRecord
import com.modlab.sandbox.engine.sandbox.pkg.VirtualPackageStore
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class GuestPrewarmLaunchOrchestratorTest {
    @Test
    fun `cold start emits prewarm stages in order and launches stub activity`() = runTest {
        val launcher = FakePrewarmLauncher()
        val coordinator = createCoordinator(launcher)
        val stages = mutableListOf<LaunchStage>()

        val result = coordinator.prepareAndLaunchActivity(
            packageName = GUEST_PKG,
            userId = 0,
            onStageChanged = stages::add,
        )

        val plan = assertInstanceOf(AppResult.Success::class.java, result).data as StubLaunchPlan
        assertEquals(0, plan.allocation.slotIndex)
        assertEquals(
            listOf(
                LaunchStage.PREPARING_ENVIRONMENT,
                LaunchStage.PREWARMING_PROCESS,
                LaunchStage.STARTING_ACTIVITY,
            ),
            stages,
        )
        assertEquals(listOf(0), launcher.prewarmedSlots)
        assertEquals(listOf(0), launcher.startedSlots)
        assertEquals(listOf(0 to true), launcher.startedClearTaskFlags)
    }

    @Test
    fun `hot running live slot skips prewarm and launches immediately`() = runTest {
        val launcher = FakePrewarmLauncher(aliveSlots = mutableSetOf(0))
        val slotPool = ProcessSlotPool()
        val coordinator = createCoordinator(launcher, slotPool)

        val first = coordinator.prepareAndLaunchActivity(GUEST_PKG, 0)
        assertInstanceOf(AppResult.Success::class.java, first)
        slotPool.markRunning(0, pid = 1234)
        launcher.prewarmedSlots.clear()
        launcher.startedSlots.clear()

        val stages = mutableListOf<LaunchStage>()
        val second = coordinator.prepareAndLaunchActivity(GUEST_PKG, 0, onStageChanged = stages::add)

        val plan = assertInstanceOf(AppResult.Success::class.java, second).data as StubLaunchPlan
        assertTrue(plan.allocation.reused)
        assertEquals(0, plan.allocation.slotIndex)
        assertTrue(launcher.prewarmedSlots.isEmpty())
        assertEquals(listOf(LaunchStage.PREPARING_ENVIRONMENT, LaunchStage.STARTING_ACTIVITY), stages)
        assertEquals(listOf(0), launcher.startedSlots)
        assertEquals(listOf(0 to false), launcher.startedClearTaskFlags.takeLast(1))
    }

    @Test
    fun `dead slot on first prewarm automatically retries on a different clean slot`() = runTest {
        val launcher = FakePrewarmLauncher(deadOnSlots = mutableSetOf(0))
        val coordinator = createCoordinator(launcher)

        val result = coordinator.prepareAndLaunchActivity(GUEST_PKG, 0)

        val plan = assertInstanceOf(AppResult.Success::class.java, result).data as StubLaunchPlan
        assertNotEquals(0, plan.allocation.slotIndex)
        assertEquals(1, plan.allocation.slotIndex)
        assertEquals(listOf(0, 1), launcher.prewarmedSlots)
        assertEquals(listOf(0), launcher.terminatedSlots)
        assertEquals(listOf(1), launcher.startedSlots)
    }

    @Test
    fun `zombie reused slot whose os process died is cleaned up and relaunched cleanly`() = runTest {
        val launcher = FakePrewarmLauncher(aliveSlots = mutableSetOf())
        val slotPool = ProcessSlotPool()
        val coordinator = createCoordinator(launcher, slotPool)

        slotPool.acquireSlot(GUEST_PKG, 0)
        slotPool.markRunning(0, pid = 9999)

        val result = coordinator.prepareAndLaunchActivity(GUEST_PKG, 0)

        val plan = assertInstanceOf(AppResult.Success::class.java, result).data as StubLaunchPlan
        assertFalse(plan.allocation.reused)
        assertEquals(1, plan.allocation.slotIndex)
        assertEquals(listOf(0), launcher.terminatedSlots)
        assertEquals(listOf(1), launcher.prewarmedSlots)
    }

    @Test
    fun `manual stop resets crash loop breaker while crash loop stop preserves it`() = runTest {
        val resetSlots = mutableListOf<Int>()
        val launcher = FakePrewarmLauncher()
        val slotPool = ProcessSlotPool()
        val coordinator = createCoordinator(launcher, slotPool, onSlotManuallyStopped = resetSlots::add)

        slotPool.acquireSlot(GUEST_PKG, 0)
        coordinator.stopPackage(GUEST_PKG, 0, resetCrashLoop = true)
        assertEquals(listOf(0), resetSlots)

        resetSlots.clear()
        slotPool.acquireSlot(GUEST_PKG, 0)
        coordinator.stopPackage(GUEST_PKG, 0, resetCrashLoop = false)
        assertTrue(resetSlots.isEmpty())
    }

    @Test
    fun `tryBringRunningTaskToFront brings live primary task to front without relaunch`() = runTest {
        val launcher = FakePrewarmLauncher(
            aliveSlots = mutableSetOf(0),
            resumableTaskSlots = mutableSetOf(0),
        )
        val slotPool = ProcessSlotPool()
        val coordinator = createCoordinator(launcher, slotPool)

        slotPool.acquireSlot(GUEST_PKG, 0, processName = GUEST_PKG)
        slotPool.markRunning(0, pid = 4321)

        assertTrue(coordinator.tryBringRunningTaskToFront(GUEST_PKG, 0))
        assertEquals(listOf(0), launcher.movedToFrontSlots)
        assertTrue(launcher.startedSlots.isEmpty())
        assertTrue(launcher.prewarmedSlots.isEmpty())
    }

    @Test
    fun `hot running slot with live task resumes via moveToFront inside launch orchestrator`() = runTest {
        val launcher = FakePrewarmLauncher(
            aliveSlots = mutableSetOf(0),
            resumableTaskSlots = mutableSetOf(0),
        )
        val slotPool = ProcessSlotPool()
        val coordinator = createCoordinator(launcher, slotPool)

        slotPool.acquireSlot(GUEST_PKG, 0, processName = GUEST_PKG)
        slotPool.markRunning(0, pid = 4321)

        val stages = mutableListOf<LaunchStage>()
        val result = coordinator.prepareAndLaunchActivity(GUEST_PKG, 0, onStageChanged = stages::add)

        val plan = assertInstanceOf(AppResult.Success::class.java, result).data as StubLaunchPlan
        assertTrue(plan.allocation.reused)
        assertEquals(listOf(0), launcher.movedToFrontSlots)
        assertTrue(launcher.prewarmedSlots.isEmpty())
        assertTrue(launcher.startedSlots.isEmpty())
        assertEquals(listOf(LaunchStage.PREPARING_ENVIRONMENT, LaunchStage.FIRST_FRAME_RENDERED), stages)
    }

    @Test
    fun `sub-process only slot does not report primary package as running or resumable`() = runTest {
        val launcher = FakePrewarmLauncher(
            aliveSlots = mutableSetOf(0),
            resumableTaskSlots = mutableSetOf(0),
        )
        val slotPool = ProcessSlotPool()
        val coordinator = createCoordinator(launcher, slotPool)

        slotPool.acquireSlot(GUEST_PKG, 0, processName = "$GUEST_PKG:push")
        slotPool.markRunning(0, pid = 5678)

        assertFalse(coordinator.isPackageRunning(GUEST_PKG, 0))
        assertFalse(coordinator.tryBringRunningTaskToFront(GUEST_PKG, 0))
        assertTrue(launcher.movedToFrontSlots.isEmpty())
    }

    @Test
    fun `acquireComponentSlot terminates stale cached slot process before allocating for sub-process`() = runTest {
        val launcher = FakePrewarmLauncher(aliveSlots = mutableSetOf(0))
        val slotPool = ProcessSlotPool()
        val coordinator = createCoordinator(launcher, slotPool)

        val first = coordinator.acquireComponentSlot(GUEST_PKG, "$GUEST_PKG:media", 0)
        val allocation = assertInstanceOf(AppResult.Success::class.java, first).data as SlotAllocation
        assertFalse(allocation.reused)
        assertEquals(0, allocation.slotIndex)
        assertEquals(listOf(0), launcher.terminatedSlots)

        launcher.terminatedSlots.clear()
        val second = coordinator.acquireComponentSlot(GUEST_PKG, "$GUEST_PKG:media", 0)
        val reused = assertInstanceOf(AppResult.Success::class.java, second).data as SlotAllocation
        assertTrue(reused.reused)
        assertTrue(launcher.terminatedSlots.isEmpty())
    }

    private suspend fun createCoordinator(
        launcher: FakePrewarmLauncher,
        slotPool: ProcessSlotPool = ProcessSlotPool(),
        onSlotManuallyStopped: (Int) -> Unit = {},
    ): SandboxCoreCoordinator {
        val store = VirtualPackageStore()
        store.put(
            VirtualPackageRecord(
                packageName = GUEST_PKG,
                label = "Guest",
                versionName = "1.0",
                versionCode = 1L,
                userId = VirtualApp.DEFAULT_USER_ID,
                baseApkPath = "/sandbox/base.apk",
                nativeLibDir = "/sandbox/lib/arm64-v8a",
                components = listOf(
                    VirtualComponentRecord(
                        kind = VirtualComponentKind.ACTIVITY,
                        packageName = GUEST_PKG,
                        className = "$GUEST_PKG.MainActivity",
                        processName = GUEST_PKG,
                        intentFilters = listOf(
                            VirtualIntentFilter(
                                actions = setOf(Intent.ACTION_MAIN),
                                categories = setOf(Intent.CATEGORY_LAUNCHER),
                            ),
                        ),
                    ),
                ),
            ),
        )
        return SandboxCoreCoordinator(
            packageStore = store,
            componentResolver = VirtualComponentResolver(store),
            slotPool = slotPool,
            intentRewriter = StubIntentRewriter(HOST_PKG, FakePrewarmIntentCarrier),
            processLauncher = launcher,
            onSlotManuallyStopped = onSlotManuallyStopped,
        )
    }

    private class FakePrewarmLauncher(
        private val aliveSlots: MutableSet<Int> = mutableSetOf(),
        private val deadOnSlots: MutableSet<Int> = mutableSetOf(),
        private val resumableTaskSlots: MutableSet<Int> = mutableSetOf(),
    ) : GuestProcessLauncher {
        val prewarmedSlots = mutableListOf<Int>()
        val startedSlots = mutableListOf<Int>()
        val startedClearTaskFlags = mutableListOf<Pair<Int, Boolean>>()
        val terminatedSlots = mutableListOf<Int>()
        val movedToFrontSlots = mutableListOf<Int>()

        override fun createTargetActivityIntent(packageName: String, className: String): Intent = mockk(relaxed = true)

        override fun startStubActivity(stubIntent: Intent, slotIndex: Int): AppResult<Unit> =
            startStubActivity(stubIntent, slotIndex, clearExistingTask = false)

        override fun startStubActivity(
            stubIntent: Intent,
            slotIndex: Int,
            clearExistingTask: Boolean,
        ): AppResult<Unit> {
            startedSlots += slotIndex
            startedClearTaskFlags += slotIndex to clearExistingTask
            return AppResult.Success(Unit)
        }

        override fun terminateSlotProcess(slotIndex: Int, pid: Int?): AppResult<Unit> {
            terminatedSlots += slotIndex
            aliveSlots.remove(slotIndex)
            return AppResult.Success(Unit)
        }

        override fun prewarmSlotProcess(slotIndex: Int, packageName: String, userId: Int): PrewarmOutcome {
            prewarmedSlots += slotIndex
            return if (slotIndex in deadOnSlots) {
                PrewarmOutcome(status = PrewarmOutcomeStatus.DEAD_SLOT)
            } else {
                aliveSlots.add(slotIndex)
                PrewarmOutcome(status = PrewarmOutcomeStatus.PREWARMED, elapsedMs = 120L)
            }
        }

        override fun isSlotProcessAlive(slotIndex: Int, pid: Int?): Boolean = slotIndex in aliveSlots

        override fun moveSlotTaskToFront(slotIndex: Int): Boolean {
            if (slotIndex !in resumableTaskSlots) return false
            movedToFrontSlots += slotIndex
            return true
        }
    }

    private object FakePrewarmIntentCarrier : IntentCarrierBridge {
        override fun wrapIntoStubIntent(targetIntent: Intent, envelope: StubIntentEnvelope): Intent = targetIntent

        override fun unwrapFromStubIntent(stubIntent: Intent): UnwrappedStubIntent? = null

        override fun readTargetComponent(intent: Intent): Pair<String, String>? = null

        override fun readAction(intent: Intent): String? = null

        override fun readFlags(intent: Intent): Int = 0
    }

    companion object {
        private const val HOST_PKG = "com.modlab.sandbox"
        private const val GUEST_PKG = "com.example.guest"
    }
}
