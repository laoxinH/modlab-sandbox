package com.modlab.sandbox.engine.sandbox.process

import android.content.Intent
import com.modlab.sandbox.core.error.AppResult
import com.modlab.sandbox.core.error.EngineError
import io.mockk.mockk
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Test

class StubIntentRewriterTest {
    private class FakeIntentCarrierBridge : IntentCarrierBridge {
        private val wrappedStore = mutableMapOf<Intent, UnwrappedStubIntent>()
        private val components = mutableMapOf<Intent, Pair<String, String>>()
        private val actions = mutableMapOf<Intent, String?>()
        private val flagsMap = mutableMapOf<Intent, Int>()

        fun registerIntent(intent: Intent, pkg: String, cls: String, action: String? = null, flags: Int = 0) {
            components[intent] = pkg to cls
            actions[intent] = action
            flagsMap[intent] = flags
        }

        override fun wrapIntoStubIntent(targetIntent: Intent, envelope: StubIntentEnvelope): Intent {
            val stubIntent = mockk<Intent>(relaxed = true)
            wrappedStore[stubIntent] = UnwrappedStubIntent(targetIntent, envelope)
            return stubIntent
        }

        override fun unwrapFromStubIntent(stubIntent: Intent): UnwrappedStubIntent? = wrappedStore[stubIntent]

        override fun readTargetComponent(intent: Intent): Pair<String, String>? = components[intent]

        override fun readAction(intent: Intent): String? = actions[intent]

        override fun readFlags(intent: Intent): Int = flagsMap[intent] ?: 0
    }

    @Test
    fun `rewrites and unwraps Activity and Service intents bidirectionally`() {
        val carrier = FakeIntentCarrierBridge()
        val rewriter = StubIntentRewriter(hostPackageName = "com.modlab.sandbox", carrier = carrier)

        val guestActivityIntent = mockk<Intent>(relaxed = true)
        carrier.registerIntent(
            intent = guestActivityIntent,
            pkg = "com.example.notes",
            cls = "com.example.notes.EditorActivity",
            action = "android.intent.action.MAIN",
            flags = 0x10000000,
        )

        val stubActivityResult = rewriter.rewriteActivityIntent(guestActivityIntent, slotIndex = 3, userId = 0)
        val stubActivityIntent = assertInstanceOf(AppResult.Success::class.java, stubActivityResult).data as Intent

        val unwrappedActivityResult = rewriter.unwrapStubIntent(stubActivityIntent)
        val unwrappedActivity =
            assertInstanceOf(AppResult.Success::class.java, unwrappedActivityResult).data as UnwrappedStubIntent
        assertSame(guestActivityIntent, unwrappedActivity.targetIntent)
        assertEquals(3, unwrappedActivity.envelope.slotIndex)
        assertEquals(StubComponentType.ACTIVITY, unwrappedActivity.envelope.componentType)
        assertEquals(
            StubComponentNames.stubActivityClassName(
                3,
                StubComponentNames.activityLaneForTarget("com.example.notes.EditorActivity"),
            ),
            unwrappedActivity.envelope.stubClassName,
        )
        assertEquals("com.example.notes", unwrappedActivity.envelope.targetPackageName)
        assertEquals("com.example.notes.EditorActivity", unwrappedActivity.envelope.targetClassName)

        val guestServiceIntent = mockk<Intent>(relaxed = true)
        val stubServiceResult = rewriter.rewriteServiceIntent(
            targetIntent = guestServiceIntent,
            slotIndex = 12,
            targetPackageName = "com.example.notes",
            targetClassName = "com.example.notes.SyncService",
        )
        val stubServiceIntent = assertInstanceOf(AppResult.Success::class.java, stubServiceResult).data as Intent
        val unwrappedService = (rewriter.unwrapStubIntent(stubServiceIntent) as AppResult.Success).data
        assertSame(guestServiceIntent, unwrappedService.targetIntent)
        assertEquals(StubComponentType.SERVICE, unwrappedService.envelope.componentType)
        assertEquals(
            "com.modlab.sandbox.engine.sandbox.stub.StubService\$P12",
            unwrappedService.envelope.stubClassName,
        )
    }

    @Test
    fun `maps and clears ContentProvider authorities per slot`() {
        val rewriter = StubIntentRewriter(hostPackageName = "com.modlab.sandbox", carrier = FakeIntentCarrierBridge())

        val mappingResult = rewriter.registerProviderAuthority("com.example.notes.provider", slotIndex = 7)
        val mapping = assertInstanceOf(AppResult.Success::class.java, mappingResult).data as ProviderAuthorityMapping

        assertEquals("com.modlab.sandbox.sandbox.stub.p7", mapping.stubAuthority)
        assertEquals("com.modlab.sandbox.engine.sandbox.stub.StubContentProvider\$P7", mapping.stubProviderClassName)
        assertEquals("com.example.notes.provider", rewriter.resolveGuestAuthority(mapping.stubAuthority))
        assertEquals(mapping, rewriter.resolveStubAuthority("com.example.notes.provider"))
        assertEquals(7, StubComponentNames.parseSlotIndexFromAuthority(mapping.stubAuthority))

        rewriter.clearAuthoritiesForSlot(7)
        assertNull(rewriter.resolveStubAuthority("com.example.notes.provider"))
        assertNull(rewriter.resolveGuestAuthority(mapping.stubAuthority))
    }

    @Test
    fun `rejects out-of-range slot indices and non-stub unwrap attempts`() {
        val carrier = FakeIntentCarrierBridge()
        val rewriter = StubIntentRewriter(hostPackageName = "com.modlab.sandbox", carrier = carrier)

        val invalidSlot = rewriter.rewriteActivityIntent(
            targetIntent = mockk(relaxed = true),
            slotIndex = 16,
            targetPackageName = "com.example.app",
            targetClassName = "com.example.app.MainActivity",
        )
        val slotError = assertInstanceOf(EngineError.Process::class.java, (invalidSlot as AppResult.Failure).error)
        assertEquals(StubComponentNames.CODE_INVALID_SLOT, slotError.code)

        val unwrapPlain = rewriter.unwrapStubIntent(mockk(relaxed = true))
        val unwrapError = assertInstanceOf(EngineError.Binder::class.java, (unwrapPlain as AppResult.Failure).error)
        assertEquals(StubIntentRewriter.CODE_UNWRAP_FAILED, unwrapError.code)
    }

    @Test
    fun `routes translucent activities to StubTranslucentActivity and builds unique service actions`() {
        val carrier = FakeIntentCarrierBridge()
        val rewriter = StubIntentRewriter(hostPackageName = "com.modlab.sandbox", carrier = carrier)
        val loginIntent = mockk<Intent>(relaxed = true)

        val translucentResult = rewriter.rewriteActivityIntent(
            targetIntent = loginIntent,
            slotIndex = 4,
            targetPackageName = "tv.danmaku.bili",
            targetClassName = "com.bilibili.lib.accounts.LoginDialogActivity",
            isTranslucent = true,
        )
        val stubIntent = assertInstanceOf(AppResult.Success::class.java, translucentResult).data as Intent
        val unwrapped = (rewriter.unwrapStubIntent(stubIntent) as AppResult.Success).data
        assertEquals(
            StubComponentNames.stubTranslucentActivityClassName(
                4,
                StubComponentNames.activityLaneForTarget("com.bilibili.lib.accounts.LoginDialogActivity"),
            ),
            unwrapped.envelope.stubClassName,
        )
        assertEquals(4, StubComponentNames.parseSlotIndexFromClassName(unwrapped.envelope.stubClassName))

        val envA = StubIntentEnvelope(
            slotIndex = 0,
            componentType = StubComponentType.SERVICE,
            hostPackageName = "com.modlab.sandbox",
            stubClassName = StubComponentNames.stubServiceClassName(0),
            targetPackageName = "tv.danmaku.bili",
            targetClassName = "com.bilibili.lib.download.VideoDownloadService",
        )
        val envB = envA.copy(targetClassName = "com.bilibili.player.PlayerCoreServiceV2")
        val actionA = AndroidIntentCarrierBridge.buildServiceFilterAction(envA)
        val actionB = AndroidIntentCarrierBridge.buildServiceFilterAction(envB)
        assertEquals(
            "com.modlab.sandbox.stub.SERVICE:tv.danmaku.bili/com.bilibili.lib.download.VideoDownloadService",
            actionA,
        )
        assertEquals("com.modlab.sandbox.stub.SERVICE:tv.danmaku.bili/com.bilibili.player.PlayerCoreServiceV2", actionB)
    }

    @Test
    fun `strips outer NEW_TASK when requested and builds unique activity filter actions`() {
        val carrier = FakeIntentCarrierBridge()
        val rewriter = StubIntentRewriter(hostPackageName = "com.modlab.sandbox", carrier = carrier)
        val guestIntent = mockk<Intent>(relaxed = true)
        carrier.registerIntent(
            intent = guestIntent,
            pkg = "com.example.browser",
            cls = "com.example.browser.HomeActivity",
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION,
        )

        val stripped = rewriter.rewriteActivityIntent(
            targetIntent = guestIntent,
            slotIndex = 0,
            stripOuterNewTask = true,
        )
        val unwrapped = (rewriter.unwrapStubIntent((stripped as AppResult.Success).data) as AppResult.Success).data
        assertEquals(Intent.FLAG_ACTIVITY_NO_ANIMATION, unwrapped.envelope.flags)

        val actA = AndroidIntentCarrierBridge.buildActivityFilterAction(
            unwrapped.envelope.copy(targetClassName = "com.example.browser.SplashActivity"),
        )
        val actB = AndroidIntentCarrierBridge.buildActivityFilterAction(unwrapped.envelope)
        assertEquals("com.modlab.sandbox.stub.ACTIVITY:com.example.browser/com.example.browser.SplashActivity", actA)
        assertEquals("com.modlab.sandbox.stub.ACTIVITY:com.example.browser/com.example.browser.HomeActivity", actB)
    }

    @Test
    fun `strips outer REORDER_TO_FRONT for a different guest activity in the same slot`() {
        val carrier = FakeIntentCarrierBridge()
        val rewriter = StubIntentRewriter(hostPackageName = "com.modlab.sandbox", carrier = carrier)
        val guestIntent = mockk<Intent>(relaxed = true)
        carrier.registerIntent(
            intent = guestIntent,
            pkg = "com.example.browser",
            cls = "com.example.browser.MessageCenterActivity",
            flags = Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or Intent.FLAG_ACTIVITY_NO_ANIMATION,
        )

        val stripped = rewriter.rewriteActivityIntent(
            targetIntent = guestIntent,
            slotIndex = 0,
            stripOuterReorderToFront = true,
        )
        val unwrapped = (rewriter.unwrapStubIntent((stripped as AppResult.Success).data) as AppResult.Success).data
        assertEquals(Intent.FLAG_ACTIVITY_NO_ANIMATION, unwrapped.envelope.flags)

        val kept = rewriter.rewriteActivityIntent(
            targetIntent = guestIntent,
            slotIndex = 0,
            stripOuterReorderToFront = false,
        )
        val keptEnvelope = (rewriter.unwrapStubIntent((kept as AppResult.Success).data) as AppResult.Success).data
        assertEquals(
            Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or Intent.FLAG_ACTIVITY_NO_ANIMATION,
            keptEnvelope.envelope.flags,
        )
    }
}
