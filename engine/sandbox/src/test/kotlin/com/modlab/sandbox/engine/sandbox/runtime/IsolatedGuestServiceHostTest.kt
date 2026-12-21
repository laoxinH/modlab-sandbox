package com.modlab.sandbox.engine.sandbox.runtime

import android.app.Service
import android.content.Intent
import android.os.IBinder
import com.modlab.sandbox.core.common.logging.NoOpModLabLogger
import com.modlab.sandbox.core.error.AppResult
import com.modlab.sandbox.engine.sandbox.process.IsolatedIntentCarrierBridge
import com.modlab.sandbox.engine.sandbox.process.IsolatedLaunchSpec
import com.modlab.sandbox.engine.sandbox.process.IsolatedSlotLauncher
import com.modlab.sandbox.engine.sandbox.process.UnwrappedIsolatedIntent
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class IsolatedGuestServiceHostTest {
    private class InMemoryIsolatedCarrier : IsolatedIntentCarrierBridge {
        private val map = mutableMapOf<Intent, UnwrappedIsolatedIntent>()

        override fun wrapIsolatedIntent(targetIntent: Intent, spec: IsolatedLaunchSpec): Intent {
            val stub = mockk<Intent>(relaxed = true)
            map[stub] = UnwrappedIsolatedIntent(spec, targetIntent)
            return stub
        }

        override fun unwrapIsolatedIntent(stubIntent: Intent): UnwrappedIsolatedIntent? = map[stubIntent]
    }

    @Test
    fun `onStartCommand followed by onBind creates isolated guest service once and forwards lifecycle`() {
        val carrier = InMemoryIsolatedCarrier()
        val guestLoader = object : ClassLoader(null) {}
        val hostService = mockk<Service>(relaxed = true)
        val guestService = mockk<Service>(relaxed = true)
        val guestBinder = mockk<IBinder>(relaxed = true)
        every { guestService.onStartCommand(any(), any(), any()) } returns Service.START_STICKY
        every { guestService.onBind(any()) } returns guestBinder
        every { guestService.onUnbind(any()) } returns true

        var factoryCalls = 0
        val host = IsolatedGuestServiceHost(
            runtimeFactory = { _, _, _ ->
                factoryCalls++
                AppResult.Success(IsolatedGuestServiceInstance(guestService, guestLoader))
            },
            carrier = carrier,
            logger = NoOpModLabLogger,
        )

        val targetIntent = mockk<Intent>(relaxed = true)
        val stubIntent = IsolatedSlotLauncher.wrapServiceIntent(
            targetIntent,
            sampleSpec(0, "IsolatedWorkerService"),
            carrier,
        )

        assertEquals(Service.START_STICKY, host.onStartCommand(0, hostService, stubIntent, 0, 1))
        assertSame(guestBinder, host.onBind(0, hostService, stubIntent))
        assertSame(guestBinder, host.onBind(0, hostService, stubIntent))
        assertEquals(1, factoryCalls)
        assertTrue(host.isServiceActive("com.example.app", "com.example.app.IsolatedWorkerService"))
        verify(exactly = 1) { guestService.onCreate() }
        verify(exactly = 1) { guestService.onStartCommand(targetIntent, 0, 1) }
        verify(exactly = 2) { guestService.onBind(targetIntent) }

        assertTrue(host.onUnbind(0, hostService, stubIntent))
        host.onRebind(0, hostService, stubIntent)
        assertTrue(host.onUnbind(0, hostService, stubIntent))
        assertTrue(host.onUnbind(0, hostService, stubIntent))
        assertTrue(host.isServiceActive("com.example.app", "com.example.app.IsolatedWorkerService"))
        verify(exactly = 1) { guestService.onRebind(targetIntent) }
        verify(exactly = 0) { guestService.onDestroy() }

        host.onStubDestroyed(0, hostService)
        assertFalse(host.isServiceActive("com.example.app", "com.example.app.IsolatedWorkerService"))
        verify(exactly = 1) { guestService.onDestroy() }
    }

    private fun sampleSpec(slotIndex: Int, simpleName: String): IsolatedLaunchSpec = IsolatedLaunchSpec(
        slotIndex = slotIndex,
        hostPackageName = "com.modlab.sandbox",
        packageName = "com.example.app",
        serviceClassName = "com.example.app.$simpleName",
        processName = "com.example.app:iso_worker",
        apkPath = "/data/app/pkg/base.apk",
        nativeLibDir = "/data/app/pkg/lib/arm64",
    )

    @Test
    fun `bind-only isolated guest service destroys automatically when last client unbinds`() {
        val carrier = InMemoryIsolatedCarrier()
        val guestLoader = object : ClassLoader(null) {}
        val hostService = mockk<Service>(relaxed = true)
        val guestService = mockk<Service>(relaxed = true)
        val guestBinder = mockk<IBinder>(relaxed = true)
        every { guestService.onBind(any()) } returns guestBinder

        val host = IsolatedGuestServiceHost(
            runtimeFactory = { _, _, _ ->
                AppResult.Success(IsolatedGuestServiceInstance(guestService, guestLoader))
            },
            carrier = carrier,
            logger = NoOpModLabLogger,
        )
        val spec = IsolatedLaunchSpec(
            slotIndex = 1,
            hostPackageName = "com.modlab.sandbox",
            packageName = "com.example.app",
            serviceClassName = "com.example.app.BindOnlyIsolatedService",
            processName = "com.example.app:iso_bind",
            apkPath = "/data/app/pkg/base.apk",
        )
        val targetIntent = mockk<Intent>(relaxed = true)
        val stubIntent = IsolatedSlotLauncher.wrapServiceIntent(targetIntent, spec, carrier)

        assertSame(guestBinder, host.onBind(1, hostService, stubIntent))
        assertTrue(host.isServiceActive("com.example.app", "com.example.app.BindOnlyIsolatedService"))

        host.onUnbind(1, hostService, stubIntent)
        assertFalse(host.isServiceActive("com.example.app", "com.example.app.BindOnlyIsolatedService"))
        verify(exactly = 1) { guestService.onDestroy() }
    }
}
