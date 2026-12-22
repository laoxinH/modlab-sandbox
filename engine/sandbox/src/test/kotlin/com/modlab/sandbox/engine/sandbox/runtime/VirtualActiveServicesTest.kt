package com.modlab.sandbox.engine.sandbox.runtime

import android.app.Service
import android.content.Intent
import android.os.IBinder
import com.modlab.sandbox.core.error.AppResult
import com.modlab.sandbox.engine.sandbox.bootstrap.GuestBootstrapReport
import com.modlab.sandbox.engine.sandbox.process.IntentCarrierBridge
import com.modlab.sandbox.engine.sandbox.process.StubComponentNames
import com.modlab.sandbox.engine.sandbox.process.StubComponentType
import com.modlab.sandbox.engine.sandbox.process.StubIntentEnvelope
import com.modlab.sandbox.engine.sandbox.process.StubIntentRewriter
import com.modlab.sandbox.engine.sandbox.process.UnwrappedStubIntent
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class VirtualActiveServicesTest {
    private class InMemoryCarrier : IntentCarrierBridge {
        private val map = mutableMapOf<Intent, UnwrappedStubIntent>()

        override fun wrapIntoStubIntent(targetIntent: Intent, envelope: StubIntentEnvelope): Intent {
            val stub = mockk<Intent>(relaxed = true)
            map[stub] = UnwrappedStubIntent(targetIntent, envelope)
            return stub
        }

        override fun unwrapFromStubIntent(stubIntent: Intent): UnwrappedStubIntent? = map[stubIntent]

        override fun readTargetComponent(intent: Intent): Pair<String, String>? = null

        override fun readAction(intent: Intent): String? = null

        override fun readFlags(intent: Intent): Int = 0
    }

    @Test
    fun `onBind instantiates guest Service once and returns its real IBinder`() {
        val carrier = InMemoryCarrier()
        val rewriter = StubIntentRewriter("com.modlab.sandbox", carrier)
        val guestLoader = object : ClassLoader(null) {}
        val report = mockk<GuestBootstrapReport>(relaxed = true)
        every { report.environment.classLoader } returns guestLoader
        val hostService = mockk<Service>(relaxed = true)
        val guestService = mockk<Service>(relaxed = true)
        val guestBinder = mockk<IBinder>(relaxed = true)
        every { guestService.onBind(any()) } returns guestBinder

        var factoryCalls = 0
        val dispatcher = VirtualActiveServices(
            intentRewriter = rewriter,
            ensureBootstrapped = { _, _, _ -> AppResult.Success(report) },
            serviceFactory = object : GuestServiceFactory {
                override fun createAndAttach(
                    hostService: Service,
                    report: GuestBootstrapReport,
                    targetClassName: String,
                    targetIntent: Intent,
                ): AppResult<Service> {
                    factoryCalls++
                    return AppResult.Success(guestService)
                }
            },
        )

        val targetIntent = mockk<Intent>(relaxed = true)
        val stubIntent = (
            rewriter.rewriteServiceIntent(
                targetIntent = targetIntent,
                slotIndex = 0,
                targetPackageName = "tv.danmaku.bili",
                targetClassName = "com.bilibili.VideoDownloadService",
            ) as AppResult.Success
            ).data

        val returnedBinder1 = dispatcher.onBind(0, hostService, stubIntent)
        val returnedBinder2 = dispatcher.onBind(0, hostService, stubIntent)

        assertSame(guestBinder, returnedBinder1)
        assertSame(guestBinder, returnedBinder2)
        assertEquals(1, factoryCalls)
        assertEquals(1, dispatcher.activeServiceCount())
        verify(exactly = 1) { guestService.onCreate() }
        verify(exactly = 2) { guestService.onBind(targetIntent) }

        dispatcher.onUnbind(0, hostService, stubIntent)
        assertTrue(dispatcher.isServiceActive("tv.danmaku.bili", "com.bilibili.VideoDownloadService"))
        dispatcher.onRebind(0, hostService, stubIntent)
        dispatcher.onUnbind(0, hostService, stubIntent)
        dispatcher.onUnbind(0, hostService, stubIntent)
        assertFalse(dispatcher.isServiceActive("tv.danmaku.bili", "com.bilibili.VideoDownloadService"))
        verify(exactly = 1) { guestService.onRebind(targetIntent) }
        verify(exactly = 1) { guestService.onDestroy() }
        verify(atLeast = 5) { targetIntent.setExtrasClassLoader(guestLoader) }
    }

    @Test
    fun `onStartCommand and stopVirtualService isolate sibling services on same StubService`() {
        val carrier = InMemoryCarrier()
        val rewriter = StubIntentRewriter("com.modlab.sandbox", carrier)
        val guestLoader = object : ClassLoader(null) {}
        val report = mockk<GuestBootstrapReport>(relaxed = true)
        every { report.environment.classLoader } returns guestLoader
        val hostService = mockk<Service>(relaxed = true)
        val serviceA = mockk<Service>(relaxed = true)
        val serviceB = mockk<Service>(relaxed = true)
        every { serviceA.onStartCommand(any(), any(), any()) } returns Service.START_STICKY
        every { serviceB.onStartCommand(any(), any(), any()) } returns Service.START_NOT_STICKY

        val dispatcher = VirtualActiveServices(
            intentRewriter = rewriter,
            ensureBootstrapped = { _, _, _ -> AppResult.Success(report) },
            serviceFactory = object : GuestServiceFactory {
                override fun createAndAttach(
                    hostService: Service,
                    report: GuestBootstrapReport,
                    targetClassName: String,
                    targetIntent: Intent,
                ): AppResult<Service> = AppResult.Success(
                    if (targetClassName.endsWith("ServiceA")) serviceA else serviceB,
                )
            },
        )

        val stubA = (
            rewriter.rewriteServiceIntent(
                targetIntent = mockk(relaxed = true),
                slotIndex = 0,
                targetPackageName = "tv.danmaku.bili",
                targetClassName = "tv.danmaku.bili.ServiceA",
            ) as AppResult.Success
            ).data
        val stubB = (
            rewriter.rewriteServiceIntent(
                targetIntent = mockk(relaxed = true),
                slotIndex = 0,
                targetPackageName = "tv.danmaku.bili",
                targetClassName = "tv.danmaku.bili.ServiceB",
            ) as AppResult.Success
            ).data

        // StubService$PN always clamps host start mode to START_NOT_STICKY so AMS cannot
        // auto-resurrect killed/stopped slots as zombie processes holding WebView locks.
        assertEquals(Service.START_NOT_STICKY, dispatcher.onStartCommand(0, hostService, stubA, 0, 1))
        verify(exactly = 1) { serviceA.onStartCommand(any(), 0, 1) }
        assertEquals(Service.START_NOT_STICKY, dispatcher.onStartCommand(0, hostService, stubB, 0, 2))
        assertEquals(2, dispatcher.activeServiceCount())

        assertTrue(dispatcher.stopVirtualService("tv.danmaku.bili", "tv.danmaku.bili.ServiceA"))
        assertFalse(dispatcher.isServiceActive("tv.danmaku.bili", "tv.danmaku.bili.ServiceA"))
        assertTrue(dispatcher.isServiceActive("tv.danmaku.bili", "tv.danmaku.bili.ServiceB"))
        verify(exactly = 1) { serviceA.onDestroy() }
        verify(exactly = 0) { serviceB.onDestroy() }

        dispatcher.onStubDestroyed(0, hostService)
        assertEquals(0, dispatcher.activeServiceCount())
        verify(exactly = 1) { serviceB.onDestroy() }
    }
}
