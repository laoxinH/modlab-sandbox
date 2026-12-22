package com.modlab.sandbox.engine.binder

import android.app.ActivityManager
import android.app.BackgroundServiceStartNotAllowedException
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BadParcelableException
import com.modlab.sandbox.core.error.AppResult
import com.modlab.sandbox.engine.binder.proxies.ActivityManagerProxy
import com.modlab.sandbox.engine.binder.proxies.BroadcastPermissionSanitizer
import com.modlab.sandbox.engine.binder.proxies.NewIntentTransactionUnwrapper
import com.modlab.sandbox.engine.binder.proxies.NewIntentUnwrapper
import com.modlab.sandbox.engine.binder.proxies.VirtualBroadcastReceiverSupport
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.lang.ref.WeakReference

class BroadcastAndWindowHardeningTest {
    @Test
    fun `stripCustomRegisterReceiverPermission clears custom permission after IntentFilter but keeps system perms`() {
        val filter = mockk<IntentFilter>(relaxed = true)
        val customArgs = arrayOf<Any?>(
            null,
            "com.guest.app",
            "featureTag",
            "receiverId",
            Any(),
            filter,
            "com.guest.app.permission.PRIVATE_BUS",
            0,
            2,
        )
        assertTrue(BroadcastPermissionSanitizer.stripCustomRegisterReceiverPermission(customArgs))
        assertEquals("com.guest.app", customArgs[1])
        assertNull(customArgs[6])

        val systemArgs = arrayOf<Any?>(
            null,
            "com.guest.app",
            null,
            Any(),
            filter,
            "android.permission.BROADCAST_STICKY",
            0,
        )
        assertFalse(BroadcastPermissionSanitizer.stripCustomRegisterReceiverPermission(systemArgs))
        assertEquals("android.permission.BROADCAST_STICKY", systemArgs[5])
    }

    @Test
    fun `ensureReceiverExportFlag adds RECEIVER_EXPORTED when flags omit export bits`() {
        val filter = mockk<IntentFilter>(relaxed = true)
        val missingFlagsArgs = arrayOf<Any?>(null, "com.guest.legacy", null, Any(), filter, null, 0, 0)
        assertTrue(BroadcastPermissionSanitizer.ensureReceiverExportFlag(missingFlagsArgs))
        assertEquals(Context.RECEIVER_EXPORTED, missingFlagsArgs[7])

        val explicitNotExported = arrayOf<Any?>(
            null,
            "com.guest.modern",
            null,
            Any(),
            filter,
            null,
            0,
            Context.RECEIVER_NOT_EXPORTED,
        )
        assertFalse(BroadcastPermissionSanitizer.ensureReceiverExportFlag(explicitNotExported))
        assertEquals(Context.RECEIVER_NOT_EXPORTED, explicitNotExported[7])
    }

    @Test
    fun `stripCustomBroadcastPermissions removes custom permissions from requiredPermissions array`() {
        val intent = mockk<Intent>(relaxed = true)
        val allCustom = arrayOf<Any?>(
            null,
            null,
            intent,
            null,
            null,
            0,
            null,
            null,
            arrayOf("com.guest.app.permission.DIAGNOSTICS"),
        )
        assertTrue(BroadcastPermissionSanitizer.stripCustomBroadcastPermissions(allCustom))
        assertNull(allCustom[8])

        val mixed = arrayOf<Any?>(
            null,
            intent,
            arrayOf("com.guest.app.permission.DIAGNOSTICS", "android.permission.ACCESS_NETWORK_STATE"),
        )
        assertTrue(BroadcastPermissionSanitizer.stripCustomBroadcastPermissions(mixed))
        assertArrayEquals(arrayOf("android.permission.ACCESS_NETWORK_STATE"), mixed[2] as Array<*>)
    }

    @Test
    fun `VirtualBroadcastReceiverSupport wraps ReceiverDispatcher mReceiver idempotently and patches sender`() {
        val original = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) = Unit
        }
        val dispatcher = FakeReceiverDispatcher(original)
        val inner = FakeInnerReceiver(WeakReference(dispatcher))

        assertTrue(VirtualBroadcastReceiverSupport.wrapInnerReceiverDispatcher(inner))
        val wrapped = assertInstanceOf(
            VirtualBroadcastReceiverSupport.VirtualBroadcastReceiverWrapper::class.java,
            dispatcher.mReceiver,
        )
        assertSame(original, wrapped.delegate)

        // Second wrap call must be idempotent without double-wrapping.
        assertTrue(VirtualBroadcastReceiverSupport.wrapInnerReceiverDispatcher(inner))
        assertSame(wrapped, dispatcher.mReceiver)

        val pending = FakePendingResultArgs(mSentFromPackage = "com.modlab.sandbox")
        assertTrue(VirtualBroadcastReceiverSupport.patchPendingResultSender(pending, "com.example.module"))
        assertEquals("com.example.module", pending.mSentFromPackage)
    }

    @Test
    fun `VirtualBroadcastReceiverWrapper binds guest ClassLoader before reading extras`() {
        val guestLoader = object : ClassLoader(null) {}
        val guestContext = mockk<Context>(relaxed = true)
        every { guestContext.classLoader } returns guestLoader

        var boundLoader: ClassLoader? = null
        var receivedExtra: String? = null
        val intent = mockk<Intent>(relaxed = true)
        every { intent.setExtrasClassLoader(any()) } answers {
            boundLoader = firstArg()
        }
        every { intent.hasExtra(VirtualBroadcastReceiverSupport.EXTRA_SENT_FROM_PACKAGE) } answers {
            if (boundLoader !== guestLoader) {
                throw BadParcelableException("ClassNotFoundException reading guest Serializable extra")
            }
            true
        }
        every {
            intent.getStringExtra(VirtualBroadcastReceiverSupport.EXTRA_SENT_FROM_PACKAGE)
        } returns "com.guest.sender"
        every { intent.getStringExtra("payload") } answers {
            if (boundLoader !== guestLoader) {
                throw BadParcelableException("Guest ClassLoader not bound")
            }
            "custom_serializable_ok"
        }

        val delegate = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, received: Intent?) {
                receivedExtra = received?.getStringExtra("payload")
            }
        }
        val wrapper = VirtualBroadcastReceiverSupport.VirtualBroadcastReceiverWrapper(delegate)
        wrapper.onReceive(guestContext, intent)

        assertSame(guestLoader, boundLoader)
        assertEquals("custom_serializable_ok", receivedExtra)
        verify(exactly = 1) { intent.setExtrasClassLoader(guestLoader) }
        verify(exactly = 1) { intent.removeExtra(VirtualBroadcastReceiverSupport.EXTRA_SENT_FROM_PACKAGE) }
    }

    @Test
    fun `resolveGuestClassLoader ignores host loader and honors GuestClassLoaderAware`() {
        val hostDelegate = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) = Unit
        }
        assertNull(VirtualBroadcastReceiverSupport.resolveGuestClassLoader(hostDelegate, null))

        val guestLoader = object : ClassLoader(null) {}
        val awareDelegate = object : BroadcastReceiver(), VirtualBroadcastReceiverSupport.GuestClassLoaderAware {
            override fun guestClassLoader(): ClassLoader = guestLoader
            override fun onReceive(context: Context?, intent: Intent?) = Unit
        }
        assertSame(guestLoader, VirtualBroadcastReceiverSupport.resolveGuestClassLoader(awareDelegate, null))
    }

    @Test
    fun `NewIntentTransactionUnwrapper binds guest ClassLoader onto unwrapped and pass-through intents`() {
        val guestLoader = object : ClassLoader(null) {}
        val stubIntent = mockk<Intent>(relaxed = true)
        val unwrappedTarget = mockk<Intent>(relaxed = true)
        val rawIntent = mockk<Intent>(relaxed = true)
        val newIntentItem = FakeNewIntentItem(mutableListOf(stubIntent, rawIntent))

        val unwrappedCount = NewIntentTransactionUnwrapper.unwrapNewIntentItem(
            newIntentItem = newIntentItem,
            unwrapper = NewIntentUnwrapper { incoming -> if (incoming === stubIntent) unwrappedTarget else null },
            guestClassLoader = guestLoader,
        )

        assertEquals(1, unwrappedCount)
        assertSame(unwrappedTarget, newIntentItem.mIntents[0])
        assertSame(rawIntent, newIntentItem.mIntents[1])
        verify(atLeast = 1) { unwrappedTarget.setExtrasClassLoader(guestLoader) }
        verify(exactly = 1) { rawIntent.setExtrasClassLoader(guestLoader) }
    }

    @Test
    fun `ActivityManagerProxy getRunningAppProcesses rewrites current process and hides host main process`() {
        val myProc = ActivityManager.RunningAppProcessInfo().apply {
            pid = 4242
            processName = "com.modlab.sandbox:p0"
            pkgList = arrayOf("com.modlab.sandbox")
        }
        val hostMainProc = ActivityManager.RunningAppProcessInfo().apply {
            pid = 9999
            processName = "com.modlab.sandbox"
            pkgList = arrayOf("com.modlab.sandbox")
        }
        val siblingSlotProc = ActivityManager.RunningAppProcessInfo().apply {
            pid = 5151
            processName = "com.modlab.sandbox:p1"
            pkgList = arrayOf("com.modlab.sandbox")
        }
        val proxy = ActivityManagerProxy(
            binderContext = BinderContext(
                hostPackageName = "com.modlab.sandbox",
                guestPackageName = "com.guest.app",
                guestProcessName = "com.guest.app:remote",
            ),
            myPidProvider = { 4242 },
        )
        val target = object : FakeIActivityManager {
            override fun getRunningAppProcesses(): List<ActivityManager.RunningAppProcessInfo> =
                listOf(myProc, hostMainProc, siblingSlotProc)
        }
        val wrapped = (proxy.createProxyForTarget(target) as AppResult.Success).data as FakeIActivityManager

        val result = wrapped.getRunningAppProcesses()
        assertEquals(2, result.size)
        assertSame(myProc, result[0])
        assertSame(siblingSlotProc, result[1])
        assertEquals("com.guest.app:remote", myProc.processName)
        assertArrayEquals(arrayOf("com.guest.app"), myProc.pkgList)
        assertEquals("com.modlab.sandbox:p1", siblingSlotProc.processName)
    }

    @Test
    fun `ActivityManagerProxy startService gracefully degrades BackgroundServiceStartNotAllowedException`() {
        val diagnostics = mutableListOf<com.modlab.sandbox.core.error.EngineError.Binder>()
        val proxy = ActivityManagerProxy(
            binderContext = BinderContext(
                hostPackageName = "com.modlab.sandbox",
                guestPackageName = "com.guest.app",
                onDiagnostic = { diagnostics.add(it) },
            ),
        )
        val target = object : FakeIActivityManagerStartService {
            override fun startService(service: Intent, callingPackage: String): Any? =
                throw BackgroundServiceStartNotAllowedException("Not allowed to start service while in background")
        }
        val wrapped =
            (proxy.createProxyForTarget(target) as AppResult.Success).data as FakeIActivityManagerStartService

        val result = wrapped.startService(mockk<Intent>(relaxed = true), "com.guest.app")
        assertNull(result)
        assertEquals(1, diagnostics.size)
        assertEquals(BinderErrorCodes.BACKGROUND_SERVICE_BLOCKED, diagnostics.single().code)
    }

    private class FakeReceiverDispatcher(var mReceiver: BroadcastReceiver)

    private class FakeInnerReceiver(val mDispatcher: WeakReference<FakeReceiverDispatcher>)

    private open class FakePendingResultBase(var mSentFromPackage: String?)

    private class FakePendingResultArgs(mSentFromPackage: String?) : FakePendingResultBase(mSentFromPackage)

    private class FakeNewIntentItem(val mIntents: MutableList<Any?>)

    private interface FakeIActivityManager {
        fun getRunningAppProcesses(): List<ActivityManager.RunningAppProcessInfo>
    }

    private interface FakeIActivityManagerStartService {
        fun startService(service: Intent, callingPackage: String): Any?
    }
}
