package com.modlab.sandbox.engine.binder.proxies

import android.content.Intent
import android.content.pm.ActivityInfo
import android.os.Handler
import android.os.IBinder
import android.os.Message
import com.modlab.sandbox.core.error.AppResult
import com.modlab.sandbox.core.error.EngineError
import com.modlab.sandbox.engine.binder.ActivityLaunchCallback
import com.modlab.sandbox.engine.binder.BinderContext
import com.modlab.sandbox.engine.binder.BinderErrorCodes
import com.modlab.sandbox.engine.binder.BinderHookResult
import com.modlab.sandbox.engine.binder.BinderProxyDelegates
import com.modlab.sandbox.engine.binder.BinderProxyRegistry
import com.modlab.sandbox.engine.binder.BinderProxyState
import com.modlab.sandbox.engine.binder.BinderReflection
import com.modlab.sandbox.engine.binder.LaunchActivityEvent
import com.modlab.sandbox.engine.binder.LaunchActivityResolution
import io.mockk.mockk
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ActivityThreadHandlerProxyTest {
    private val diagnostics = mutableListOf<EngineError.Binder>()
    private val context = BinderContext(
        hostPackageName = "com.modlab.sandbox",
        guestPackageName = "com.example.guest",
        onDiagnostic = diagnostics::add,
    )

    private class FakeLaunchItem(var intent: Intent?, var info: ActivityInfo?, val token: IBinder?)

    private class FakeClientTransaction(val launchItem: FakeLaunchItem?)

    private class FakeHandlerAdapter(
        private val handlerResult: AppResult<Handler>,
        var installedCallback: Handler.Callback? = null,
        private val executeWhat: Int = 159,
        private val hostStubServicePredicate: (Message, String) -> Boolean = { _, _ -> false },
    ) : ActivityThreadHandlerAdapter {
        val requeuedMessages = mutableListOf<Message>()
        var setCallbackCount = 0

        override fun resolveMainHandler(): AppResult<Handler> = handlerResult

        override fun resolveExecuteTransactionWhat(): Int = executeWhat

        override fun getHandlerCallback(handler: Handler): AppResult<Handler.Callback?> =
            AppResult.Success(installedCallback)

        override fun setHandlerCallback(handler: Handler, callback: Handler.Callback?): AppResult<Unit> {
            setCallbackCount++
            installedCallback = callback
            return AppResult.Success(Unit)
        }

        override fun extractLaunchActivityItem(clientTransaction: Any): Any? =
            (clientTransaction as? FakeClientTransaction)?.launchItem

        override fun readLaunchEvent(clientTransaction: Any, launchItem: Any): LaunchActivityEvent {
            val item = launchItem as FakeLaunchItem
            return LaunchActivityEvent(item.intent, item.info, item.token)
        }

        override fun applyRewrite(launchItem: Any, intent: Intent?, activityInfo: ActivityInfo?): AppResult<Unit> {
            val item = launchItem as FakeLaunchItem
            if (intent != null) item.intent = intent
            if (activityInfo != null) item.info = activityInfo
            return AppResult.Success(Unit)
        }

        override fun requeueMessage(handler: Handler, message: Message): Boolean {
            requeuedMessages += message
            return true
        }

        override fun isHostStubServiceMessage(message: Message, hostPackageName: String): Boolean =
            hostStubServicePredicate(message, hostPackageName)
    }

    @Test
    fun `install hooks ActivityThread mH callback and handles Rewrite resolution`() {
        val handler = mockk<Handler>()
        val adapter = FakeHandlerAdapter(AppResult.Success(handler))
        val stubIntent = mockk<Intent>()
        val realIntent = mockk<Intent>()
        val realInfo = mockk<ActivityInfo>()
        val token = mockk<IBinder>()
        val launchItem = FakeLaunchItem(stubIntent, null, token)

        val proxy = ActivityThreadHandlerProxy(
            binderContext = context,
            handlerAdapter = adapter,
            initialCallback = ActivityLaunchCallback { event ->
                assertSame(stubIntent, event.intent)
                assertSame(token, event.activityToken)
                LaunchActivityResolution.Rewrite(realIntent, realInfo)
            },
        )

        assertInstanceOf(BinderHookResult.Installed::class.java, proxy.install())
        assertSame(proxy, adapter.installedCallback)

        val message = mockMessage(what = 159, obj = FakeClientTransaction(launchItem))
        assertFalse(proxy.handleMessage(message))
        assertSame(realIntent, launchItem.intent)
        assertSame(realInfo, launchItem.info)
        assertTrue(adapter.requeuedMessages.isEmpty())
    }

    @Test
    fun `DeferAndRequeue updates launch item requeues message and consumes current dispatch`() {
        val handler = mockk<Handler>()
        val adapter = FakeHandlerAdapter(AppResult.Success(handler))
        val updatedIntent = mockk<Intent>()
        val launchItem = FakeLaunchItem(mockk(), null, mockk())
        val proxy = ActivityThreadHandlerProxy(
            binderContext = context,
            handlerAdapter = adapter,
            initialCallback = ActivityLaunchCallback {
                LaunchActivityResolution.DeferAndRequeue(updatedIntent = updatedIntent)
            },
        )
        proxy.install()

        val message = mockMessage(what = 159, obj = FakeClientTransaction(launchItem))
        assertTrue(proxy.handleMessage(message))
        assertSame(updatedIntent, launchItem.intent)
        assertEquals(listOf(message), adapter.requeuedMessages)
    }

    @Test
    fun `non transaction messages and PassThrough forward to previous Handler Callback`() {
        val handler = mockk<Handler>()
        val seenWhats = mutableListOf<Int>()
        val previous = Handler.Callback { msg ->
            seenWhats += msg.what
            msg.what == 114
        }
        val adapter = FakeHandlerAdapter(AppResult.Success(handler), installedCallback = previous)
        val proxy = ActivityThreadHandlerProxy(binderContext = context, handlerAdapter = adapter)
        proxy.install()

        val createServiceMsg = mockMessage(what = 114, obj = "service-data")
        val launchMsg = mockMessage(what = 159, obj = FakeClientTransaction(FakeLaunchItem(mockk(), null, null)))

        assertTrue(proxy.handleMessage(createServiceMsg))
        assertFalse(proxy.handleMessage(launchMsg))
        assertEquals(listOf(114, 159), seenWhats)
    }

    @Test
    fun `callback exception and install failure report EngineError Binder without crashing`() {
        val handler = mockk<Handler>()
        val adapter = FakeHandlerAdapter(AppResult.Success(handler))
        val proxy = ActivityThreadHandlerProxy(
            binderContext = context,
            handlerAdapter = adapter,
            initialCallback = ActivityLaunchCallback { throw IllegalStateException("sandbox not ready") },
        )
        proxy.install()

        val launchMsg = mockMessage(what = 159, obj = FakeClientTransaction(FakeLaunchItem(mockk(), null, null)))
        assertFalse(proxy.handleMessage(launchMsg))
        assertEquals(1, diagnostics.size)
        assertEquals(BinderErrorCodes.LAUNCH_CALLBACK_FAILED, diagnostics.single().code)

        val brokenError = EngineError.Binder(
            serviceName = ActivityThreadHandlerProxy.SERVICE_NAME,
            methodName = "mH",
            code = BinderErrorCodes.HANDLER_HOOK_FAILED,
            message = "mH missing",
        )
        val failingProxy = ActivityThreadHandlerProxy(
            binderContext = context,
            handlerAdapter = FakeHandlerAdapter(AppResult.Failure(brokenError)),
        )
        val result = failingProxy.install()
        assertInstanceOf(BinderHookResult.Failed::class.java, result)
        assertEquals(BinderProxyState.FAILED, failingProxy.state)
        assertEquals(2, diagnostics.size)
    }

    @Test
    fun `shared ActivityThreadHandlerProxy reuses single mCallback without double wrapping`() {
        val handler = mockk<Handler>()
        val original = Handler.Callback { false }
        val adapter = FakeHandlerAdapter(AppResult.Success(handler), installedCallback = original)
        val firstCallback = ActivityLaunchCallback { LaunchActivityResolution.PassThrough }
        val secondCallback = ActivityLaunchCallback {
            LaunchActivityResolution.Rewrite(targetIntent = mockk(), targetActivityInfo = null)
        }
        val sharedProxy = ActivityThreadHandlerProxy(
            binderContext = context,
            handlerAdapter = adapter,
            initialCallback = firstCallback,
        )

        assertInstanceOf(BinderHookResult.Installed::class.java, sharedProxy.install())
        assertEquals(1, adapter.setCallbackCount)
        assertSame(sharedProxy, adapter.installedCallback)

        val registry = BinderProxyRegistry.createDefault(
            binderContext = context,
            delegates = BinderProxyDelegates(
                activityLaunchCallback = secondCallback,
                sharedActivityThreadHandlerProxy = sharedProxy,
            ),
        )
        assertSame(
            sharedProxy,
            registry.getTypedProxy(ActivityThreadHandlerProxy.SERVICE_NAME, ActivityThreadHandlerProxy::class.java),
        )
        assertSame(secondCallback, sharedProxy.launchCallback)
        assertInstanceOf(
            BinderHookResult.Installed::class.java,
            registry.install(ActivityThreadHandlerProxy.SERVICE_NAME),
        )
        assertEquals(1, adapter.setCallbackCount)
        assertSame(sharedProxy, adapter.installedCallback)
    }

    @Test
    fun `ensureFrontmostCallback re-seats proxy when guest SDK overwrites mH mCallback`() {
        val handler = mockk<Handler>()
        val targetIntent = mockk<Intent>(relaxed = true)
        val launchItem = FakeLaunchItem(intent = mockk(relaxed = true), info = null, token = null)
        val adapter = FakeHandlerAdapter(handlerResult = AppResult.Success(handler))
        val proxy = ActivityThreadHandlerProxy(
            binderContext = context,
            handlerAdapter = adapter,
            initialCallback = ActivityLaunchCallback {
                LaunchActivityResolution.Rewrite(targetIntent = targetIntent, targetActivityInfo = null)
            },
        )
        assertInstanceOf(BinderHookResult.Installed::class.java, proxy.install())
        assertFalse(proxy.ensureFrontmostCallback())

        // Simulate a guest SDK hijacking ActivityThread.mH.mCallback with a wrapper that calls our proxy back.
        var guestCallbackInvoked = 0
        val hijacker = Handler.Callback { msg ->
            guestCallbackInvoked++
            proxy.handleMessage(msg)
            true
        }
        adapter.installedCallback = hijacker

        assertTrue(proxy.ensureFrontmostCallback())
        assertSame(proxy, adapter.installedCallback)

        val handled = proxy.handleMessage(mockMessage(what = 159, obj = FakeClientTransaction(launchItem)))
        assertTrue(handled)
        assertSame(targetIntent, launchItem.intent)
        assertEquals(1, guestCallbackInvoked)
    }

    @Test
    fun `host StubService messages bypass guest hijacker mCallback and execute directly on ActivityThread H`() {
        val handler = mockk<Handler>()
        val adapter = FakeHandlerAdapter(
            handlerResult = AppResult.Success(handler),
            hostStubServicePredicate = { msg, hostPkg ->
                hostPkg == "com.modlab.sandbox" && msg.what in setOf(114, 115, 116, 121, 122)
            },
        )
        val proxy = ActivityThreadHandlerProxy(binderContext = context, handlerAdapter = adapter)
        assertInstanceOf(BinderHookResult.Installed::class.java, proxy.install())

        val hijackedWhats = mutableListOf<Int>()
        adapter.installedCallback = Handler.Callback { msg ->
            hijackedWhats += msg.what
            true
        }
        assertTrue(proxy.ensureFrontmostCallback())

        for (stubWhat in listOf(114, 115, 116, 121, 122)) {
            assertFalse(proxy.handleMessage(mockMessage(what = stubWhat, obj = Any())))
        }
        assertTrue(hijackedWhats.isEmpty())

        assertTrue(proxy.handleMessage(mockMessage(what = 131, obj = Any())))
        assertEquals(listOf(131), hijackedWhats)
    }

    @Test
    fun `ensureFrontmostCallback preserves multiple displaced guest SDK callbacks in order`() {
        val handler = mockk<Handler>()
        val adapter = FakeHandlerAdapter(handlerResult = AppResult.Success(handler))
        val proxy = ActivityThreadHandlerProxy(binderContext = context, handlerAdapter = adapter)
        assertInstanceOf(BinderHookResult.Installed::class.java, proxy.install())

        val invocationOrder = mutableListOf<String>()
        val firstSdk = Handler.Callback { msg ->
            invocationOrder += "sdk1:${msg.what}"
            proxy.handleMessage(msg)
            false
        }
        adapter.installedCallback = firstSdk
        assertTrue(proxy.ensureFrontmostCallback())

        val secondSdk = Handler.Callback { msg ->
            invocationOrder += "sdk2:${msg.what}"
            proxy.handleMessage(msg)
            false
        }
        adapter.installedCallback = secondSdk
        assertTrue(proxy.ensureFrontmostCallback())

        // Re-seating an already-tracked callback must not duplicate it in the dispatch chain.
        adapter.installedCallback = firstSdk
        assertTrue(proxy.ensureFrontmostCallback())

        assertFalse(proxy.handleMessage(mockMessage(what = 131, obj = Any())))
        assertEquals(listOf("sdk2:131", "sdk1:131"), invocationOrder)
    }

    @Test
    fun `ActivityThreadServiceMessageGuard matches host StubService classes only`() {
        assertTrue(
            ActivityThreadServiceMessageGuard.isHostStubServiceClassName(
                "com.modlab.sandbox",
                "com.modlab.sandbox.engine.sandbox.stub.StubService\$P0",
            ),
        )
        assertFalse(
            ActivityThreadServiceMessageGuard.isHostStubServiceClassName(
                "com.modlab.sandbox",
                "com.example.guest.BackgroundSyncService",
            ),
        )
    }

    @Test
    fun `ClientTransaction item readers support Android 14 mActivityCallbacks and empty mTransactionItems`() {
        val callbackItem = Any()
        val api34Tx = object {
            @Suppress("unused")
            val mActivityCallbacks = listOf(callbackItem)
        }
        val api34QprHybridTx = object {
            @Suppress("unused")
            val mTransactionItems = emptyList<Any>()

            @Suppress("unused")
            val mActivityCallbacks = listOf(callbackItem)
        }
        val permissionRewriter = PermissionResultTransactionRewriter(LegacyStoragePermissionBridge(context))

        assertEquals(listOf(callbackItem), DefaultActivityThreadHandlerAdapter.readTransactionItems(api34Tx))
        assertEquals(listOf(callbackItem), DefaultActivityThreadHandlerAdapter.readTransactionItems(api34QprHybridTx))
        assertEquals(listOf(callbackItem), NewIntentTransactionUnwrapper.readTransactionItems(api34Tx))
        assertEquals(listOf(callbackItem), NewIntentTransactionUnwrapper.readTransactionItems(api34QprHybridTx))
        assertEquals(listOf(callbackItem), permissionRewriter.readTransactionItems(api34Tx))
        assertEquals(listOf(callbackItem), permissionRewriter.readTransactionItems(api34QprHybridTx))
    }

    @Test
    fun `DefaultActivityThreadHandlerAdapter reads mActivityToken from ClientTransaction on API 34`() {
        val intent = mockk<Intent>()
        val info = mockk<ActivityInfo>()
        val token = mockk<IBinder>()
        val api34LaunchItem = object {
            @Suppress("unused")
            val mIntent = intent

            @Suppress("unused")
            val mInfo = info
        }
        val api34Tx = object {
            @Suppress("unused")
            val mActivityToken = token
        }

        val event = DefaultActivityThreadHandlerAdapter.readLaunchEvent(api34Tx, api34LaunchItem)

        assertSame(intent, event.intent)
        assertSame(info, event.activityInfo)
        assertSame(token, event.activityToken)
        assertTrue(BinderReflection.isFieldCachedMissing(api34LaunchItem.javaClass, "mActivityToken"))
        assertFalse(BinderReflection.isFieldCachedMissing(api34Tx.javaClass, "mActivityToken"))
    }

    @Test
    fun `BinderReflection caches missing API 35 ClientTransaction fields on API 34`() {
        val item = Any()
        val api34Tx = object {
            @Suppress("unused")
            val mActivityCallbacks = listOf(item)
        }

        assertFalse(BinderReflection.isFieldCachedMissing(api34Tx.javaClass, "mTransactionItems"))
        assertEquals(listOf(item), DefaultActivityThreadHandlerAdapter.readTransactionItems(api34Tx))
        assertTrue(BinderReflection.isFieldCachedMissing(api34Tx.javaClass, "mTransactionItems"))
        assertFalse(BinderReflection.isFieldCachedMissing(api34Tx.javaClass, "mActivityCallbacks"))
        assertEquals(listOf(item), NewIntentTransactionUnwrapper.readTransactionItems(api34Tx))
    }

    private fun mockMessage(what: Int, obj: Any?): Message {
        val msg = mockk<Message>(relaxed = true)
        msg.what = what
        msg.obj = obj
        return msg
    }
}
