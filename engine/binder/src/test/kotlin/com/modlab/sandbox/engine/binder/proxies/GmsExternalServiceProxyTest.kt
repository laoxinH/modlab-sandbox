package com.modlab.sandbox.engine.binder.proxies

import android.content.ComponentName
import android.content.Intent
import android.content.ServiceConnection
import android.os.IBinder
import android.os.Parcel
import com.modlab.sandbox.core.error.EngineError
import com.modlab.sandbox.engine.binder.BinderContext
import com.modlab.sandbox.engine.binder.ServiceManagerHook
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.lang.ref.WeakReference

class GmsExternalServiceProxyTest {
    private class FakeServiceDispatcher(var mConnection: ServiceConnection) {
        inner class InnerConnection {
            val mDispatcher: WeakReference<FakeServiceDispatcher> = WeakReference(this@FakeServiceDispatcher)
        }
    }

    @Test
    fun `wrapExternalServiceConnection wraps mConnection idempotently and proxies IGmsServiceBroker`() {
        var receivedBinder: IBinder? = null
        val originalConn = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
                receivedBinder = service
            }

            override fun onServiceDisconnected(name: ComponentName?) = Unit
        }
        val dispatcher = FakeServiceDispatcher(originalConn)
        val inner = dispatcher.InnerConnection()
        val args = arrayOf<Any?>("other", inner, 1)

        assertTrue(
            ExternalServiceConnectionSupport.wrapExternalServiceConnection(
                args = args,
                hostPackageName = "com.modlab.sandbox",
                guestPackageName = "com.example.guest",
            ),
        )
        val wrappedOnce = dispatcher.mConnection
        assertInstanceOf(ExternalServiceConnectionWrapper::class.java, wrappedOnce)
        assertTrue(
            ExternalServiceConnectionSupport.wrapExternalServiceConnection(
                args = args,
                hostPackageName = "com.modlab.sandbox",
                guestPackageName = "com.example.guest",
            ),
        )
        assertSame(wrappedOnce, dispatcher.mConnection)

        val gmsBinder = mockk<IBinder>(relaxed = true) {
            every { interfaceDescriptor } returns GmsServiceBrokerBinderProxy.GMS_BROKER_DESCRIPTOR
        }
        dispatcher.mConnection.onServiceConnected(mockk(relaxed = true), gmsBinder)
        assertInstanceOf(GmsServiceBrokerBinderProxy::class.java, receivedBinder)

        val plainBinder = mockk<IBinder>(relaxed = true) {
            every { interfaceDescriptor } returns "com.example.IOtherService"
        }
        dispatcher.mConnection.onServiceConnected(mockk(relaxed = true), plainBinder)
        assertSame(plainBinder, receivedBinder)
    }

    @Test
    fun `GmsServiceBrokerBinderProxy rewrites callingPackage and retries when GMS rejects guest package`() {
        val delegate = mockk<IBinder>(relaxed = true)
        val reqData = mockk<Parcel>(relaxed = true)
        val patchedData = mockk<Parcel>(relaxed = true)
        val mainReply = mockk<Parcel>(relaxed = true)
        val retryReply = mockk<Parcel>(relaxed = true)
        val callbackBinder = mockk<IBinder>(relaxed = true)
        val diagnostics = mutableListOf<EngineError.Binder>()

        every { delegate.transact(GmsServiceBrokerBinderProxy.TRANSACTION_GET_SERVICE, reqData, mainReply, 0) } returns
            true
        every {
            delegate.transact(GmsServiceBrokerBinderProxy.TRANSACTION_GET_SERVICE, patchedData, retryReply, 0)
        } returns
            true

        var copiedRetry = false
        var degradedCallback = false
        val fakeOps = object : GmsBrokerParcelOps {
            override fun peekSecurityException(reply: Parcel): SecurityException? = if (reply === mainReply) {
                SecurityException("Unknown calling package name 'com.example.guest'.")
            } else {
                null
            }

            override fun extractCallbackBinder(data: Parcel): IBinder = callbackBinder

            override fun rewriteCallingPackage(
                data: Parcel,
                guestPackageName: String,
                hostPackageName: String,
            ): RewrittenGmsRequest = RewrittenGmsRequest(patchedData, callbackBinder)

            override fun obtainReply(): Parcel = retryReply

            override fun copyReply(source: Parcel, destination: Parcel) {
                copiedRetry = (source === retryReply && destination === mainReply)
            }

            override fun clearReplyToNoException(reply: Parcel) = Unit

            override fun dispatchServiceInvalid(callbackBinder: IBinder) {
                degradedCallback = true
            }

            override fun recycle(parcel: Parcel) = Unit
        }

        val proxy = GmsServiceBrokerBinderProxy(
            delegate = delegate,
            hostPackageName = "com.modlab.sandbox",
            guestPackageName = "com.example.guest",
            onDiagnostic = diagnostics::add,
            parcelOps = fakeOps,
        )

        assertTrue(proxy.transact(GmsServiceBrokerBinderProxy.TRANSACTION_GET_SERVICE, reqData, mainReply, 0))
        assertTrue(copiedRetry)
        assertFalse(degradedCallback)
        assertEquals(1, diagnostics.size)
        assertEquals(GmsServiceBrokerBinderProxy.CODE_GMS_CALLING_PKG_REWRITTEN, diagnostics.single().code)
    }

    @Test
    fun `GmsServiceBrokerBinderProxy degrades to SERVICE_INVALID when retry still fails`() {
        val delegate = mockk<IBinder>(relaxed = true)
        val reqData = mockk<Parcel>(relaxed = true)
        val patchedData = mockk<Parcel>(relaxed = true)
        val mainReply = mockk<Parcel>(relaxed = true)
        val retryReply = mockk<Parcel>(relaxed = true)
        val callbackBinder = mockk<IBinder>(relaxed = true)
        val diagnostics = mutableListOf<EngineError.Binder>()

        every { delegate.transact(any(), any(), any(), any()) } returns true

        var clearedReply = false
        var notifiedCallback: IBinder? = null
        val fakeOps = object : GmsBrokerParcelOps {
            override fun peekSecurityException(reply: Parcel): SecurityException =
                SecurityException("Unknown calling package name 'com.example.guest'.")

            override fun extractCallbackBinder(data: Parcel): IBinder = callbackBinder

            override fun rewriteCallingPackage(
                data: Parcel,
                guestPackageName: String,
                hostPackageName: String,
            ): RewrittenGmsRequest = RewrittenGmsRequest(patchedData, callbackBinder)

            override fun obtainReply(): Parcel = retryReply

            override fun copyReply(source: Parcel, destination: Parcel) = Unit

            override fun clearReplyToNoException(reply: Parcel) {
                clearedReply = (reply === mainReply)
            }

            override fun dispatchServiceInvalid(callbackBinder: IBinder) {
                notifiedCallback = callbackBinder
            }

            override fun recycle(parcel: Parcel) = Unit
        }

        val proxy = GmsServiceBrokerBinderProxy(
            delegate = delegate,
            hostPackageName = "com.modlab.sandbox",
            guestPackageName = "com.example.guest",
            onDiagnostic = diagnostics::add,
            parcelOps = fakeOps,
        )

        assertTrue(proxy.transact(GmsServiceBrokerBinderProxy.TRANSACTION_GET_SERVICE, reqData, mainReply, 0))
        assertTrue(clearedReply)
        assertSame(callbackBinder, notifiedCallback)
        assertEquals(1, diagnostics.size)
        assertEquals(GmsServiceBrokerBinderProxy.CODE_GMS_DEGRADED_SERVICE_INVALID, diagnostics.single().code)
    }

    private interface FakeActivityManager {
        fun bindServiceInstance(intent: Intent, connection: Any, callingPackage: String): Int
    }

    @Test
    fun `ActivityManagerProxy wraps external bindServiceInstance connection but skips virtual services`() {
        val binderCtx = BinderContext(
            hostPackageName = "com.modlab.sandbox",
            guestPackageName = "com.example.guest",
        )
        val externalDispatcher = FakeServiceDispatcher(mockk(relaxed = true))
        val virtualDispatcher = FakeServiceDispatcher(mockk(relaxed = true))
        val target = mockk<FakeActivityManager>(relaxed = true) {
            every { bindServiceInstance(any(), any(), any()) } returns 1
        }
        val externalIntent = mockk<Intent>(relaxed = true)
        val virtualIntent = mockk<Intent>(relaxed = true)
        val rewrittenIntent = mockk<Intent>(relaxed = true)

        val proxy = ActivityManagerProxy(
            binderContext = binderCtx,
            serviceManagerHook = mockk<ServiceManagerHook>(relaxed = true),
            intentDelegate = ActivityServiceIntentDelegate { _, intent ->
                if (intent === virtualIntent) rewrittenIntent else null
            },
        )
        val wrapped = createProxy(proxy, target, FakeActivityManager::class.java)

        wrapped.bindServiceInstance(externalIntent, externalDispatcher.InnerConnection(), "com.example.guest")
        assertInstanceOf(ExternalServiceConnectionWrapper::class.java, externalDispatcher.mConnection)

        wrapped.bindServiceInstance(virtualIntent, virtualDispatcher.InnerConnection(), "com.example.guest")
        assertFalse(virtualDispatcher.mConnection is ExternalServiceConnectionWrapper)
        verify(exactly = 1) { target.bindServiceInstance(externalIntent, any(), "com.modlab.sandbox") }
        verify(exactly = 1) { target.bindServiceInstance(rewrittenIntent, any(), "com.modlab.sandbox") }
    }

    @Suppress("UNCHECKED_CAST")
    private fun <T> createProxy(
        proxy: com.modlab.sandbox.engine.binder.AbstractBinderProxy,
        target: Any,
        iface: Class<T>,
    ): T {
        val invoke = com.modlab.sandbox.engine.binder.AbstractBinderProxy::class.java.getDeclaredMethod(
            "invokeOnTarget",
            Any::class.java,
            Any::class.java,
            java.lang.reflect.Method::class.java,
            Array<Any?>::class.java,
        )
        invoke.isAccessible = true
        return java.lang.reflect.Proxy.newProxyInstance(javaClass.classLoader, arrayOf(iface)) { p, m, args ->
            invoke.invoke(proxy, target, p, m, args)
        } as T
    }
}
