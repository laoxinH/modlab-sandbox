package com.modlab.sandbox.engine.sandbox.bootstrap

import android.content.Intent
import com.modlab.sandbox.engine.sandbox.pkg.VirtualComponentKind
import com.modlab.sandbox.engine.sandbox.pkg.VirtualComponentRecord
import com.modlab.sandbox.engine.sandbox.pkg.VirtualComponentResolver
import com.modlab.sandbox.engine.sandbox.pkg.VirtualIntentFilter
import com.modlab.sandbox.engine.sandbox.pkg.VirtualPackageRecord
import com.modlab.sandbox.engine.sandbox.pkg.VirtualPackageStore
import com.modlab.sandbox.engine.sandbox.process.StubIntentRewriter
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class GuestSlotProcessRouterExternalIntentTest {
    private fun createRouter(): GuestSlotProcessRouter {
        val store = VirtualPackageStore()
        val record = VirtualPackageRecord(
            packageName = "com.guest.app",
            label = "Guest",
            versionName = "1.0",
            versionCode = 1L,
            userId = 0,
            baseApkPath = "/sandbox/base.apk",
            nativeLibDir = "/sandbox/lib",
            components = listOf(
                VirtualComponentRecord(
                    packageName = "com.guest.app",
                    className = "com.guest.app.WildcardViewActivity",
                    kind = VirtualComponentKind.ACTIVITY,
                    intentFilters = listOf(
                        VirtualIntentFilter(actions = setOf(Intent.ACTION_VIEW, Intent.ACTION_GET_CONTENT)),
                    ),
                ),
            ),
        )
        runBlocking { store.put(record) }
        val resolver = VirtualComponentResolver(store)
        val request = GuestBootstrapRequest(
            packageRecord = record,
            slotIndex = 0,
            hostPackageName = "com.modlab.sandbox",
            sandboxRoot = "/sandbox",
        )
        return GuestSlotProcessRouter(
            request = request,
            packageStore = store,
            componentResolver = resolver,
            intentRewriter = StubIntentRewriter("com.modlab.sandbox"),
        )
    }

    @Test
    fun `passes through system pickers and external https links even when virtual app has wildcard filters`() {
        val router = createRouter()
        val delegate = router.createStartActivityDelegate()

        val pickerActions = listOf(
            Intent.ACTION_GET_CONTENT,
            Intent.ACTION_OPEN_DOCUMENT,
            Intent.ACTION_PICK,
            "android.provider.action.PICK_IMAGES",
            Intent.ACTION_CHOOSER,
        )
        for (pickerAction in pickerActions) {
            val intent = mockk<Intent>(relaxed = true) {
                every { component } returns null
                every { `package` } returns null
                every { action } returns pickerAction
                every { scheme } returns null
                every { categories } returns null
                every { type } returns "image/*"
                every { data } returns null
            }
            assertTrue(router.isExternalSystemIntent(intent), "Expected external pass-through for $pickerAction")
            assertNull(delegate.rewriteStartIntent("startActivity", intent))
        }

        val browserIntent = mockk<Intent>(relaxed = true) {
            every { component } returns null
            every { `package` } returns null
            every { action } returns Intent.ACTION_VIEW
            every { scheme } returns "https"
            every { categories } returns null
            every { type } returns null
            every { data } returns null
        }
        assertTrue(router.isExternalSystemIntent(browserIntent))
        assertNull(delegate.rewriteStartIntent("startActivity", browserIntent))

        val internalExplicitIntent = mockk<Intent>(relaxed = true) {
            every { component } returns null
            every { `package` } returns "com.guest.app"
            every { action } returns Intent.ACTION_VIEW
            every { scheme } returns "https"
        }
        assertFalse(router.isExternalSystemIntent(internalExplicitIntent))
    }

    @Test
    fun `strips FLAG_ACTIVITY_SINGLE_TOP only on outer stub envelope when switching guest Activity classes`() {
        var capturedFlags = 0
        val recordingCarrier = object : com.modlab.sandbox.engine.sandbox.process.IntentCarrierBridge {
            override fun wrapIntoStubIntent(
                targetIntent: Intent,
                envelope: com.modlab.sandbox.engine.sandbox.process.StubIntentEnvelope,
            ): Intent {
                capturedFlags = envelope.flags
                return mockk(relaxed = true)
            }

            override fun unwrapFromStubIntent(stubIntent: Intent) = null

            override fun readTargetComponent(intent: Intent) = "com.guest.app" to "com.guest.app.SecondActivity"

            override fun readAction(intent: Intent) = null

            override fun readFlags(intent: Intent) = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val rewriter = StubIntentRewriter("com.modlab.sandbox", recordingCarrier)
        val intent = mockk<Intent>(relaxed = true)

        rewriter.rewriteActivityIntent(intent, slotIndex = 0, stripOuterSingleTop = true)
        assertEquals(Intent.FLAG_ACTIVITY_CLEAR_TOP, capturedFlags)

        rewriter.rewriteActivityIntent(intent, slotIndex = 0, stripOuterSingleTop = false)
        assertEquals(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP, capturedFlags)
    }
}
