package com.modlab.sandbox.engine.sandbox.process

import android.content.Intent
import android.content.pm.ServiceInfo
import com.modlab.sandbox.core.error.AppResult
import com.modlab.sandbox.core.error.EngineError
import com.modlab.sandbox.engine.sandbox.bootstrap.GuestBootstrapRequest
import com.modlab.sandbox.engine.sandbox.bootstrap.IsolatedRouteDecision
import com.modlab.sandbox.engine.sandbox.bootstrap.IsolatedServiceRouteDecider
import com.modlab.sandbox.engine.sandbox.ipc.ComponentSlotResolutionPayload
import com.modlab.sandbox.engine.sandbox.ipc.GuestControlChannel
import com.modlab.sandbox.engine.sandbox.ipc.GuestLaunchBundle
import com.modlab.sandbox.engine.sandbox.ipc.GuestTelemetryPayload
import com.modlab.sandbox.engine.sandbox.ipc.SlotHeartbeatPayload
import com.modlab.sandbox.engine.sandbox.pkg.VirtualPackageRecord
import io.mockk.mockk
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File

class IsolatedSlotPoolAndRoutingTest {
    private class FakeControlChannel(private val pool: IsolatedSlotPool) : GuestControlChannel {
        var isolatedRequests = 0

        override fun fetchLaunchBundle(
            targetPackageName: String,
            userId: Int,
            slotIndex: Int,
        ): AppResult<GuestLaunchBundle> = throw UnsupportedOperationException()

        override fun reportSlotHeartbeat(payload: SlotHeartbeatPayload): AppResult<Unit> = AppResult.Success(Unit)

        override fun reportTelemetry(payload: GuestTelemetryPayload): AppResult<Unit> = AppResult.Success(Unit)

        override fun resolveComponentSlot(
            packageName: String,
            processName: String,
            userId: Int,
            isolated: Boolean,
        ): AppResult<ComponentSlotResolutionPayload> {
            if (!isolated) {
                return AppResult.Success(
                    ComponentSlotResolutionPayload(
                        slotIndex = 1,
                        processName = processName,
                        stubProviderAuthority = "com.modlab.sandbox.sandbox.stub.p1",
                        reused = false,
                        isIsolatedSlot = false,
                    ),
                )
            }
            isolatedRequests++
            return when (val res = pool.acquireSlot(packageName, processName, userId)) {
                is AppResult.Failure -> res

                is AppResult.Success -> AppResult.Success(
                    ComponentSlotResolutionPayload(
                        slotIndex = res.data.slotIndex,
                        processName = res.data.processName,
                        stubProviderAuthority = "",
                        reused = res.data.reused,
                        isIsolatedSlot = true,
                    ),
                )
            }
        }
    }

    private class InMemoryIsolatedCarrier : IsolatedIntentCarrierBridge {
        val wrapped = mutableListOf<Pair<Intent, IsolatedLaunchSpec>>()

        override fun wrapIsolatedIntent(targetIntent: Intent, spec: IsolatedLaunchSpec): Intent {
            val stub = mockk<Intent>(relaxed = true)
            wrapped.add(stub to spec)
            return stub
        }

        override fun unwrapIsolatedIntent(stubIntent: Intent): UnwrappedIsolatedIntent? = null
    }

    @Test
    fun `IsolatedSlotPool allocates, reuses, exhausts, and recycles 4 slots`() {
        val pool = IsolatedSlotPool()
        val a0 = (pool.acquireSlot("com.example.a", ":iso_svc", 0) as AppResult.Success).data
        assertEquals(0, a0.slotIndex)
        assertFalse(a0.reused)
        assertEquals("com.example.a:iso_svc", a0.processName)

        val a0Reuse = (pool.acquireSlot("com.example.a", "com.example.a:iso_svc", 0) as AppResult.Success).data
        assertEquals(0, a0Reuse.slotIndex)
        assertTrue(a0Reuse.reused)

        val b1 = (pool.acquireSlot("com.example.b", ":iso1", 0) as AppResult.Success).data
        val c2 = (pool.acquireSlot("com.example.c", ":iso2", 0) as AppResult.Success).data
        val d3 = (pool.acquireSlot("com.example.d", ":iso3", 0) as AppResult.Success).data
        assertEquals(listOf(1, 2, 3), listOf(b1.slotIndex, c2.slotIndex, d3.slotIndex))
        assertEquals(4, pool.activeSlotCount())

        val exhausted = pool.acquireSlot("com.example.e", ":iso4", 0)
        assertTrue(exhausted is AppResult.Failure)
        assertEquals(IsolatedSlotPool.CODE_ISOLATED_SLOTS_EXHAUSTED, (exhausted as AppResult.Failure).error.code)

        val released = pool.releaseAllByPackage("com.example.b", 0)
        assertEquals(1, released.size)
        assertEquals(1, released.first().slotIndex)
        assertEquals(3, pool.activeSlotCount())

        val recycled = (pool.acquireSlot("com.example.e", ":iso4", 0) as AppResult.Success).data
        assertEquals(1, recycled.slotIndex)
        assertFalse(recycled.reused)
    }

    @Test
    fun `host-cloned isolated service routes to genuine isolated slot and rewrites stopService`() {
        val pool = IsolatedSlotPool()
        val channel = FakeControlChannel(pool)
        val carrier = InMemoryIsolatedCarrier()
        val request = sampleRequest(
            realInstallSourceDir = "/data/app/~~abc==/com.example.app-xyz==/base.apk",
            realInstallSplitDirs = listOf("/data/app/~~abc==/com.example.app-xyz==/split_arm64.apk"),
            realInstallNativeLibDir = "/data/app/~~abc==/com.example.app-xyz==/lib/arm64",
            realInstallNativeLibDirSafe = true,
        )
        val decider = IsolatedServiceRouteDecider(
            request = request,
            controlChannel = channel,
            carrier = carrier,
            isFileReadable = { path -> path.startsWith("/data/app/") },
        )

        val normalDecision = decider.evaluate("com.example.app", "com.example.app.RegularSvc", ":bg", 0)
        assertEquals(IsolatedRouteDecision.NotIsolated, normalDecision)

        val rawIntent = mockk<Intent>(relaxed = true)
        val rewritten = decider.tryRewriteIsolatedService(
            intent = rawIntent,
            targetPackageName = "com.example.app",
            targetClassName = "com.example.app.IsoSvc",
            targetProcessName = ":iso_worker",
            serviceFlags = ServiceInfo.FLAG_ISOLATED_PROCESS,
        )
        assertNotNull(rewritten)
        assertEquals(1, channel.isolatedRequests)
        assertEquals(1, carrier.wrapped.size)
        val spec = carrier.wrapped.single().second
        assertEquals(0, spec.slotIndex)
        assertEquals("com.example.app:iso_worker", spec.processName)
        assertEquals("/data/app/~~abc==/com.example.app-xyz==/base.apk", spec.apkPath)

        // Cached slot reused on stopService without another IPC call
        val stopRewritten = decider.tryRewriteStopIsolatedService(
            intent = rawIntent,
            targetPackageName = "com.example.app",
            targetClassName = "com.example.app.IsoSvc",
            targetProcessName = ":iso_worker",
            serviceFlags = ServiceInfo.FLAG_ISOLATED_PROCESS,
        )
        assertNotNull(stopRewritten)
        assertEquals(1, channel.isolatedRequests)
    }

    @Test
    fun `SAF-only package without world-readable APK gracefully falls back to simulated isolated slot`() {
        val pool = IsolatedSlotPool()
        val channel = FakeControlChannel(pool)
        val carrier = InMemoryIsolatedCarrier()
        val safRequest = sampleRequest(
            realInstallSourceDir = "",
            realInstallSplitDirs = emptyList(),
            realInstallNativeLibDir = "",
            realInstallNativeLibDirSafe = null,
        )
        val decider = IsolatedServiceRouteDecider(
            request = safRequest,
            controlChannel = channel,
            carrier = carrier,
            isFileReadable = { false },
        )

        val decision = decider.evaluate(
            targetPackageName = "com.example.app",
            targetClassName = "com.example.app.IsoSvc",
            targetProcessName = ":iso_worker",
            serviceFlags = ServiceInfo.FLAG_ISOLATED_PROCESS,
        )
        assertEquals(
            IsolatedRouteDecision.FallbackSimulated(IsolatedServiceRouteDecider.REASON_SAF_NO_WORLD_READABLE_APK),
            decision,
        )
        assertNull(
            decider.tryRewriteIsolatedService(
                mockk(relaxed = true),
                "com.example.app",
                "com.example.app.IsoSvc",
                ":iso_worker",
                ServiceInfo.FLAG_ISOLATED_PROCESS,
            ),
        )
        assertEquals(0, channel.isolatedRequests)
    }

    @Test
    fun `buildIsolatedLibrarySearchPath includes native dir and uncompressed APK arm64 paths`() {
        val path = IsolatedSlotLauncher.buildIsolatedLibrarySearchPath(
            nativeLibDir = "/data/app/pkg/lib/arm64",
            apkPath = "/data/app/pkg/base.apk",
            splitApkPaths = listOf("/data/app/pkg/split_arm64.apk"),
        )
        assertEquals(
            listOf(
                "/data/app/pkg/lib/arm64",
                "/data/app/pkg/base.apk!/lib/arm64-v8a",
                "/data/app/pkg/split_arm64.apk!/lib/arm64-v8a",
            ).joinToString(File.pathSeparator),
            path,
        )
    }

    @Test
    fun `unsafe native lib dir and exhausted isolated slots gracefully fall back`() {
        val unsafeReq = sampleRequest(
            realInstallSourceDir = "/data/app/pkg/base.apk",
            realInstallNativeLibDir = "/data/app/pkg/lib/arm64",
            realInstallNativeLibDirSafe = false,
        )
        val unsafeDecider = IsolatedServiceRouteDecider(
            request = unsafeReq,
            controlChannel = FakeControlChannel(IsolatedSlotPool()),
            isFileReadable = { true },
        )
        assertEquals(
            IsolatedRouteDecision.FallbackSimulated(IsolatedServiceRouteDecider.REASON_UNSAFE_REAL_NATIVE_LIB_DIR),
            unsafeDecider.evaluate(
                "com.example.app",
                "com.example.app.IsoSvc",
                ":iso",
                ServiceInfo.FLAG_ISOLATED_PROCESS,
            ),
        )

        val fullPool = IsolatedSlotPool()
        repeat(StubComponentNames.ISOLATED_SLOT_COUNT) { idx ->
            fullPool.acquireSlot("com.other.pkg$idx", ":iso", 0)
        }
        val exhaustedDecider = IsolatedServiceRouteDecider(
            request = sampleRequest(
                realInstallSourceDir = "/data/app/pkg/base.apk",
                realInstallNativeLibDirSafe = true,
            ),
            controlChannel = FakeControlChannel(fullPool),
            isFileReadable = { true },
        )
        assertEquals(
            IsolatedRouteDecision.FallbackSimulated(IsolatedServiceRouteDecider.REASON_SLOT_UNAVAILABLE),
            exhaustedDecider.evaluate(
                "com.example.app",
                "com.example.app.IsoSvc",
                ":iso",
                ServiceInfo.FLAG_ISOLATED_PROCESS,
            ),
        )
    }

    private fun sampleRequest(
        realInstallSourceDir: String,
        realInstallSplitDirs: List<String> = emptyList(),
        realInstallNativeLibDir: String = "",
        realInstallNativeLibDirSafe: Boolean? = null,
    ): GuestBootstrapRequest = GuestBootstrapRequest(
        hostPackageName = "com.modlab.sandbox",
        packageRecord = VirtualPackageRecord(
            packageName = "com.example.app",
            label = "Example",
            versionName = "1.0",
            versionCode = 1L,
            baseApkPath = "/data/user/0/com.modlab.sandbox/files/modlab_sandbox/users/0/apks/com.example.app/base.apk",
            nativeLibDir = "/data/user/0/com.modlab.sandbox/files/modlab_sandbox/users/0/lib/arm64-v8a/com.example.app",
        ),
        slotIndex = 0,
        sandboxRoot = "/data/user/0/com.modlab.sandbox/files/modlab_sandbox",
        realInstallSourceDir = realInstallSourceDir,
        realInstallSplitDirs = realInstallSplitDirs,
        realInstallNativeLibDir = realInstallNativeLibDir,
        realInstallNativeLibDirSafe = realInstallNativeLibDirSafe,
    )
}
