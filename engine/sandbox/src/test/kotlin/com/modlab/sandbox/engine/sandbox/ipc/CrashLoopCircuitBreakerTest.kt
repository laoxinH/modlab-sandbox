package com.modlab.sandbox.engine.sandbox.ipc

import android.content.Intent
import com.modlab.sandbox.core.error.AppResult
import com.modlab.sandbox.engine.binder.LaunchActivityEvent
import com.modlab.sandbox.engine.binder.LaunchActivityResolution
import com.modlab.sandbox.engine.sandbox.bootstrap.GuestProcessBootstrapper
import com.modlab.sandbox.engine.sandbox.bootstrap.GuestSlotRuntimeCoordinator
import com.modlab.sandbox.engine.sandbox.bootstrap.HiddenApiExemptionStep
import com.modlab.sandbox.engine.sandbox.path.SandboxPathLayout
import com.modlab.sandbox.engine.sandbox.pkg.VirtualComponentResolver
import com.modlab.sandbox.engine.sandbox.pkg.VirtualPackageStore
import com.modlab.sandbox.engine.sandbox.process.StubComponentType
import com.modlab.sandbox.engine.sandbox.process.StubIntentEnvelope
import com.modlab.sandbox.engine.sandbox.process.StubIntentRewriter
import com.modlab.sandbox.engine.sandbox.process.UnwrappedStubIntent
import com.modlab.sandbox.engine.sandbox.stub.StubRuntimeHooks
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

class CrashLoopCircuitBreakerTest {
    @AfterEach
    fun tearDown() {
        StubRuntimeHooks.clearCircuitBreakerTrips()
    }

    @Test
    fun `trips on third rapid cold start within 10s window and resets cleanly`(@TempDir tempDir: File) {
        var now = 10_000L
        val breaker = CrashLoopCircuitBreaker(
            pathLayout = SandboxPathLayout(tempDir.absolutePath),
            windowMs = 10_000L,
            tripThreshold = 3,
            clockMs = { now },
        )

        val d1 = breaker.recordAndEvaluate(slotIndex = 1, packageName = "com.coolapk.market")
        assertEquals(CrashLoopDecision.Allow(attemptCount = 1), d1)

        now += 1_500L
        val d2 = breaker.recordAndEvaluate(slotIndex = 1, packageName = "com.coolapk.market")
        assertEquals(CrashLoopDecision.Allow(attemptCount = 2), d2)

        now += 1_500L
        val d3 = breaker.recordAndEvaluate(slotIndex = 1, packageName = "com.coolapk.market")
        val trip = assertInstanceOf(CrashLoopDecision.Trip::class.java, d3)
        assertEquals(3, trip.attemptCount)

        breaker.reset(slotIndex = 1)
        val afterReset = breaker.recordAndEvaluate(slotIndex = 1, packageName = "com.coolapk.market")
        assertEquals(CrashLoopDecision.Allow(attemptCount = 1), afterReset)
    }

    @Test
    fun `prunes expired attempts outside window and resets on package switch`(@TempDir tempDir: File) {
        var now = 50_000L
        val breaker = CrashLoopCircuitBreaker(
            pathLayout = SandboxPathLayout(tempDir.absolutePath),
            windowMs = 10_000L,
            tripThreshold = 3,
            clockMs = { now },
        )

        assertEquals(CrashLoopDecision.Allow(1), breaker.recordAndEvaluate(0, "com.coolapk.market"))
        now += 2_000L
        assertEquals(CrashLoopDecision.Allow(2), breaker.recordAndEvaluate(0, "com.coolapk.market"))

        // Advance past window so prior attempts expire.
        now += 11_000L
        assertEquals(CrashLoopDecision.Allow(1), breaker.recordAndEvaluate(0, "com.coolapk.market"))

        // Switching package in same slot starts a fresh count.
        assertEquals(CrashLoopDecision.Allow(1), breaker.recordAndEvaluate(0, "tv.danmaku.bili"))
    }

    @Test
    fun `coordinator trips circuit breaker without bootstrapping and flags StubActivity finish`(
        @TempDir tempDir: File,
    ) {
        val breaker = preTrippedBreaker(tempDir)
        val reported = mutableListOf<CrashLoopPayload>()
        val channel = recordingChannel(reported)
        val stubIntent = mockk<Intent>(relaxed = true)
        val rewriter = coolapkStubRewriter(stubIntent)
        val bootstrapper = mockk<GuestProcessBootstrapper>(relaxed = true)
        val store = VirtualPackageStore()
        val coordinator = GuestSlotRuntimeCoordinator(
            hostPackageName = "com.modlab.sandbox",
            hiddenApiStep = HiddenApiExemptionStep { AppResult.Success(Unit) },
            intentRewriter = rewriter,
            packageStore = store,
            componentResolver = VirtualComponentResolver(store),
            bootstrapper = bootstrapper,
            controlChannel = channel,
            crashLoopBreaker = breaker,
        )

        val resolution = coordinator.onLaunchActivityIntercepted(
            slotIndex = 1,
            event = LaunchActivityEvent(intent = stubIntent, activityInfo = null, activityToken = null),
        )

        assertEquals(LaunchActivityResolution.PassThrough, resolution)
        val callback = StubRuntimeHooks.consumeCircuitBreakerCallback(1)
        assertTrue(callback != null)
        assertFalse(StubRuntimeHooks.consumeCircuitBreakerTrip(1))
        callback?.invoke()
        assertEquals(1, reported.size)
        assertEquals("com.coolapk.market", reported.first().packageName)
        assertEquals(3, reported.first().attemptCount)
        verify(exactly = 0) { bootstrapper.bootstrap(any()) }
    }

    private fun preTrippedBreaker(tempDir: File): CrashLoopCircuitBreaker {
        var now = 100_000L
        val breaker = CrashLoopCircuitBreaker(
            pathLayout = SandboxPathLayout(tempDir.absolutePath),
            windowMs = 10_000L,
            tripThreshold = 3,
            clockMs = { now },
        )
        breaker.recordAndEvaluate(1, "com.coolapk.market")
        now += 1_000L
        breaker.recordAndEvaluate(1, "com.coolapk.market")
        now += 1_000L
        return breaker
    }

    private fun recordingChannel(reported: MutableList<CrashLoopPayload>): GuestControlChannel =
        object : GuestControlChannel {
            override fun fetchLaunchBundle(targetPackageName: String, userId: Int, slotIndex: Int) =
                error("Should not fetch bundle when breaker trips")

            override fun reportSlotHeartbeat(payload: SlotHeartbeatPayload) = AppResult.Success(Unit)

            override fun reportTelemetry(payload: GuestTelemetryPayload) = AppResult.Success(Unit)

            override fun reportCrashLoop(payload: CrashLoopPayload): AppResult<Unit> {
                reported.add(payload)
                return AppResult.Success(Unit)
            }
        }

    private fun coolapkStubRewriter(stubIntent: Intent): StubIntentRewriter {
        val rewriter = mockk<StubIntentRewriter>()
        every { rewriter.unwrapStubIntent(stubIntent) } returns AppResult.Success(
            UnwrappedStubIntent(
                envelope = StubIntentEnvelope(
                    componentType = StubComponentType.ACTIVITY,
                    slotIndex = 1,
                    hostPackageName = "com.modlab.sandbox",
                    stubClassName = "com.modlab.sandbox.engine.sandbox.stub.StubActivity\$P1",
                    targetPackageName = "com.coolapk.market",
                    targetClassName = "com.coolapk.market.view.main.MainActivity",
                    userId = 0,
                ),
                targetIntent = mockk(relaxed = true),
            ),
        )
        return rewriter
    }
}
