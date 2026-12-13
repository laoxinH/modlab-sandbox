package com.modlab.sandbox.engine.binder

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import com.modlab.sandbox.engine.binder.proxies.BroadcastPermissionSanitizer
import com.modlab.sandbox.engine.binder.proxies.VirtualBroadcastReceiverSupport
import io.mockk.mockk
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

    private class FakeReceiverDispatcher(var mReceiver: BroadcastReceiver)

    private class FakeInnerReceiver(val mDispatcher: WeakReference<FakeReceiverDispatcher>)

    private open class FakePendingResultBase(var mSentFromPackage: String?)

    private class FakePendingResultArgs(mSentFromPackage: String?) : FakePendingResultBase(mSentFromPackage)
}
