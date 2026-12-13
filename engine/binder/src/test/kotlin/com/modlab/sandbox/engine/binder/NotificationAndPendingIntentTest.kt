package com.modlab.sandbox.engine.binder

import android.app.Notification
import android.content.Intent
import android.graphics.drawable.Icon
import com.modlab.sandbox.engine.binder.proxies.ActivityManagerProxy
import com.modlab.sandbox.engine.binder.proxies.ActivityServiceIntentDelegate
import com.modlab.sandbox.engine.binder.proxies.ActivityStartIntentDelegate
import com.modlab.sandbox.engine.binder.proxies.ActivityTaskManagerProxy
import com.modlab.sandbox.engine.binder.proxies.NotificationIconConverter
import com.modlab.sandbox.engine.binder.proxies.NotificationManagerProxy
import com.modlab.sandbox.engine.binder.proxies.NotificationSanitizer
import io.mockk.every
import io.mockk.mockk
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

private interface FakeActivityManagerForPendingIntent {
    @Suppress("LongParameterList")
    fun getIntentSenderWithFeature(
        type: Int,
        packageName: String,
        featureId: String?,
        requestCode: Int,
        intents: Array<Intent>,
        flags: Int,
    ): Any?
}

private interface FakeNotificationManager {
    fun enqueueNotificationWithTag(pkg: String, opPkg: String, tag: String?, id: Int, notification: Notification)
}

private interface FakeAtmForExternalIntent {
    fun startActivity(callingPackage: String, intent: Intent): Int
}

class NotificationAndPendingIntentTest {
    private val binderContext = BinderContext(
        hostPackageName = "com.modlab.sandbox",
        guestPackageName = "com.guest.app",
    )

    @Test
    fun `rewrites Intent array in getIntentSenderWithFeature for notification PendingIntent click-through`() {
        val originalGuestIntent = mockk<Intent>(relaxed = true)
        val stubIntent = mockk<Intent>(relaxed = true)
        var capturedMethodName: String? = null
        var receivedPkg: String? = null
        var receivedIntent: Intent? = null

        val fakeTarget = object : FakeActivityManagerForPendingIntent {
            override fun getIntentSenderWithFeature(
                type: Int,
                packageName: String,
                featureId: String?,
                requestCode: Int,
                intents: Array<Intent>,
                flags: Int,
            ): Any {
                receivedPkg = packageName
                receivedIntent = intents[0]
                return "intent-sender-token"
            }
        }
        val proxy = ActivityManagerProxy(
            binderContext = binderContext,
            intentDelegate = ActivityServiceIntentDelegate { methodName, intent ->
                capturedMethodName = methodName
                if (intent === originalGuestIntent) stubIntent else null
            },
        )
        val wrapped = (proxy.createProxyForTarget(fakeTarget) as com.modlab.sandbox.core.error.AppResult.Success)
            .data as FakeActivityManagerForPendingIntent

        val result = wrapped.getIntentSenderWithFeature(
            type = 2,
            packageName = "com.guest.app",
            featureId = null,
            requestCode = 42,
            intents = arrayOf(originalGuestIntent),
            flags = 0,
        )

        assertEquals("intent-sender-token", result)
        assertEquals(ActivityManagerProxy.METHOD_INTENT_SENDER_ACTIVITY, capturedMethodName)
        assertEquals("com.modlab.sandbox", receivedPkg)
        assertSame(stubIntent, receivedIntent)
    }

    @Test
    fun `detects foreign resource Icon and safely degrades SecurityException in NotificationManagerProxy`() {
        val guestIcon = mockk<Icon> {
            every { type } returns Icon.TYPE_RESOURCE
            every { resPackage } returns "com.guest.app"
        }
        val hostIcon = mockk<Icon> {
            every { type } returns Icon.TYPE_RESOURCE
            every { resPackage } returns "com.modlab.sandbox"
        }
        val systemIcon = mockk<Icon> {
            every { type } returns Icon.TYPE_RESOURCE
            every { resPackage } returns "android"
        }
        val bitmapIcon = mockk<Icon> {
            every { type } returns Icon.TYPE_BITMAP
        }

        assertTrue(NotificationSanitizer.isForeignResourceIcon(guestIcon, "com.modlab.sandbox"))
        assertFalse(NotificationSanitizer.isForeignResourceIcon(hostIcon, "com.modlab.sandbox"))
        assertFalse(NotificationSanitizer.isForeignResourceIcon(systemIcon, "com.modlab.sandbox"))
        assertFalse(NotificationSanitizer.isForeignResourceIcon(bitmapIcon, "com.modlab.sandbox"))

        val fakeNotification = mockk<Notification>(relaxed = true)
        var capturedPkg: String? = null
        val target = object : FakeNotificationManager {
            override fun enqueueNotificationWithTag(
                pkg: String,
                opPkg: String,
                tag: String?,
                id: Int,
                notification: Notification,
            ) {
                capturedPkg = pkg
                throw SecurityException("simulated Android 17 notification policy rejection")
            }
        }
        val proxy = NotificationManagerProxy(
            binderContext = binderContext,
            iconConverter = NotificationIconConverter { bitmapIcon },
        )
        val wrapped = (proxy.createProxyForTarget(target) as com.modlab.sandbox.core.error.AppResult.Success)
            .data as FakeNotificationManager

        wrapped.enqueueNotificationWithTag("com.guest.app", "com.guest.app", null, 1, fakeNotification)

        assertEquals("com.modlab.sandbox", capturedPkg)
        assertEquals(1L, proxy.snapshot().errorCount)
    }

    @Test
    fun `passes external picker and browser intents through ActivityTaskManagerProxy with host callingPackage`() {
        val externalPickerIntent = mockk<Intent>(relaxed = true)
        var receivedCallingPkg: String? = null
        var receivedIntent: Intent? = null

        val target = object : FakeAtmForExternalIntent {
            override fun startActivity(callingPackage: String, intent: Intent): Int {
                receivedCallingPkg = callingPackage
                receivedIntent = intent
                return 0
            }
        }
        val proxy = ActivityTaskManagerProxy(
            binderContext = binderContext,
            startIntentDelegate = ActivityStartIntentDelegate { _, _ -> null },
        )
        val wrapped = (proxy.createProxyForTarget(target) as com.modlab.sandbox.core.error.AppResult.Success)
            .data as FakeAtmForExternalIntent

        val code = wrapped.startActivity("com.guest.app", externalPickerIntent)
        assertEquals(0, code)
        assertEquals("com.modlab.sandbox", receivedCallingPkg)
        assertSame(externalPickerIntent, receivedIntent)
    }

    @Test
    fun `unwraps stub Intent inside NewIntentItem mIntents list for onNewIntent delivery`() {
        val wrappedStubIntent = mockk<Intent>(relaxed = true)
        val unwrappedGuestIntent = mockk<Intent>(relaxed = true)
        val fakeNewIntentItem = object {
            @Suppress("unused")
            val mIntents: MutableList<Intent> = mutableListOf(wrappedStubIntent)
        }

        val count = com.modlab.sandbox.engine.binder.proxies.NewIntentTransactionUnwrapper.unwrapNewIntentItem(
            newIntentItem = fakeNewIntentItem,
            unwrapper = com.modlab.sandbox.engine.binder.proxies.NewIntentUnwrapper { incoming ->
                if (incoming === wrappedStubIntent) unwrappedGuestIntent else null
            },
        )

        assertEquals(1, count)
        assertSame(unwrappedGuestIntent, fakeNewIntentItem.mIntents.first())
    }
}
