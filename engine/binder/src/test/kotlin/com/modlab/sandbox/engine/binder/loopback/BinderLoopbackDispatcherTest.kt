package com.modlab.sandbox.engine.binder.loopback

import android.os.BadParcelableException
import android.os.Binder
import android.os.IBinder
import android.os.IInterface
import android.os.Parcel
import com.modlab.sandbox.core.error.AppResult
import com.modlab.sandbox.core.error.EngineError
import com.modlab.sandbox.engine.binder.AbstractBinderProxy
import com.modlab.sandbox.engine.binder.BinderContext
import com.modlab.sandbox.engine.binder.BinderHookResult
import com.modlab.sandbox.engine.binder.BinderProxyRegistry
import com.modlab.sandbox.engine.binder.InvocationContext
import com.modlab.sandbox.engine.binder.MethodInterceptor
import com.modlab.sandbox.engine.binder.ServiceManagerHook
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.concurrent.atomic.AtomicInteger

class BinderLoopbackDispatcherTest {
    interface SampleAidlService : IInterface {
        fun echoCaller(pkg: String): String

        fun boom(): String
    }

    private class SampleTarget(private val passthroughDepth: AtomicInteger, private val realBinder: IBinder) :
        SampleAidlService {
        var lastDepthSeen: Int = 0
        var lastPkgSeen: String? = null

        override fun asBinder(): IBinder = realBinder

        override fun echoCaller(pkg: String): String {
            lastDepthSeen = passthroughDepth.get()
            lastPkgSeen = pkg
            return "kernel:$pkg"
        }

        override fun boom(): String = throw SecurityException("uid mismatch")
    }

    private class SampleProxy(context: BinderContext, hook: ServiceManagerHook) :
        AbstractBinderProxy("sample_svc", context, hook) {
        override val stubClassName: String = "com.example.ISample\$Stub"

        init {
            registerInterceptor(
                "echoCaller",
                MethodInterceptor { invocation: InvocationContext ->
                    invocation.rewriteArgs()
                    val res = invocation.proceed() as String
                    "$res|rewritten"
                },
            )
        }
    }

    @AfterEach
    fun tearDown() {
        BinderLoopbackDispatcher.clear()
    }

    @Test
    fun `bindLoopbackTarget routes proceed through NativePassthroughGuard without touching ServiceManager sCache`() {
        val passthroughDepth = AtomicInteger(0)
        val passthroughCalls = AtomicInteger(0)
        val guard = object : NativePassthroughGuard {
            override fun <T> runPassthrough(block: () -> T): T {
                passthroughCalls.incrementAndGet()
                passthroughDepth.incrementAndGet()
                return try {
                    block()
                } finally {
                    passthroughDepth.decrementAndGet()
                }
            }
        }

        val realBinder = mockk<IBinder>(relaxed = true)
        val target = SampleTarget(passthroughDepth, realBinder)
        val replacedServices = mutableListOf<String>()
        val fakeHook = object : ServiceManagerHook {
            override fun getServiceBinder(serviceName: String): AppResult<IBinder> = AppResult.Success(realBinder)

            override fun asInterface(serviceName: String, stubClassName: String, binder: IBinder): AppResult<Any> =
                AppResult.Success(target)

            override fun wrapBinder(
                serviceName: String,
                originalBinder: IBinder,
                proxyInterface: Any,
            ): AppResult<IBinder> = AppResult.Success(originalBinder)

            override fun replaceService(serviceName: String, proxyBinder: IBinder): AppResult<IBinder?> {
                replacedServices.add(serviceName)
                return AppResult.Success(null)
            }
        }

        val context = BinderContext(hostPackageName = "com.modlab.sandbox", guestPackageName = "com.guest.app")
        val proxy = SampleProxy(context, fakeHook)
        val registry = BinderProxyRegistry(context).apply { register(proxy) }

        val bindResult = proxy.bindLoopbackTarget("com.example.ISample\$Stub", guard)
        assertTrue(bindResult is AppResult.Success)
        assertTrue(proxy.isInstalled)
        assertTrue(replacedServices.isEmpty(), "Loopback must never replace ServiceManager.sCache")

        val report = registry.installAll(loopbackHandledServices = setOf("sample_svc"))
        assertTrue(report.results["sample_svc"] is BinderHookResult.Installed)
        assertTrue(replacedServices.isEmpty())

        val method = SampleAidlService::class.java.getMethod("echoCaller", String::class.java)
        val out = proxy.invoke(proxy, method, arrayOf("com.guest.app"))
        assertEquals("kernel:com.modlab.sandbox|rewritten", out)
        assertEquals("com.modlab.sandbox", target.lastPkgSeen)
        assertEquals(1, target.lastDepthSeen, "Real target call must execute inside NativePassthroughGuard")
        assertEquals(0, passthroughDepth.get(), "Passthrough depth must unwind cleanly")
        assertEquals(1, passthroughCalls.get())
    }

    @Test
    fun `falls back cleanly when Stub onTransact returns false or fails before reaching interceptor`() {
        val diagnostics = mutableListOf<EngineError.Binder>()
        BinderLoopbackDispatcher.configureDiagnostics { diagnostics.add(it) }

        val data = mockk<Parcel>(relaxed = true)
        val reply = mockk<Parcel>(relaxed = true)
        val unknownCodeStub = object : Binder() {
            override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean = false
        }
        val badParcelStub = object : Binder() {
            override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean =
                throw BadParcelableException("corrupt parcel before interceptor")
        }

        val ep1 = BinderLoopbackDispatcher.LoopbackEndpoint("svc1", "com.test.ISvc1", unknownCodeStub)
        val ep2 = BinderLoopbackDispatcher.LoopbackEndpoint("svc2", "com.test.ISvc2", badParcelStub)

        assertFalse(BinderLoopbackDispatcher.invokeEndpoint(ep1, 999, data, reply, 0))
        assertFalse(BinderLoopbackDispatcher.invokeEndpoint(ep2, 1, data, reply, 0))
        assertEquals(2L, BinderLoopbackDispatcher.stats().fallbackCalls)
        assertEquals(1, diagnostics.size)
        assertEquals("svc2", diagnostics.single().serviceName)
    }

    @Test
    fun `writes parcelable SecurityException to reply when thrown after reaching interceptor`() {
        val data = mockk<Parcel>(relaxed = true)
        val reply = mockk<Parcel>(relaxed = true)
        every { reply.setDataPosition(any()) } returns Unit
        every { reply.writeException(any()) } returns Unit

        val throwingStub = object : Binder() {
            override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
                // Simulate interceptor entry before real service throws SecurityException
                val enteredField = BinderLoopbackDispatcher::class.java.getDeclaredField("enteredFlag")
                enteredField.isAccessible = true
                @Suppress("UNCHECKED_CAST")
                val tl = enteredField.get(BinderLoopbackDispatcher) as ThreadLocal<BooleanArray>
                tl.get()[0] = true
                throw SecurityException("denied by system_server")
            }
        }

        val ep = BinderLoopbackDispatcher.LoopbackEndpoint("pkg", "android.content.pm.IPackageManager", throwingStub)
        val handled = BinderLoopbackDispatcher.invokeEndpoint(ep, 3, data, reply, 0)

        assertTrue(handled)
        verify(exactly = 2) { reply.setDataPosition(0) }
        verify(exactly = 1) { reply.writeException(match { it is SecurityException }) }
        assertEquals(1L, BinderLoopbackDispatcher.stats().parcelableExceptions)
    }

    @Test
    fun `negative cache avoids repeated auto endpoint lookups for unknown descriptors`() {
        val factoryCalls = AtomicInteger(0)
        BinderLoopbackDispatcher.setAutoEndpointFactory { _, _ ->
            factoryCalls.incrementAndGet()
            null
        }

        val binder = mockk<IBinder>(relaxed = true)
        val data = mockk<Parcel>(relaxed = true)
        val reply = mockk<Parcel>(relaxed = true)

        assertFalse(BinderLoopbackDispatcher.dispatchTransact(binder, "com.vendor.IPrivate", 1, data, reply, 0))
        assertFalse(BinderLoopbackDispatcher.dispatchTransact(binder, "com.vendor.IPrivate", 2, data, reply, 0))
        assertEquals(1, factoryCalls.get(), "Unknown descriptors should be cached after first lookup")
        assertEquals(2L, BinderLoopbackDispatcher.stats().fallbackCalls)
    }

    @Test
    fun `full mode plan uses exact allowlist and skips ServiceManager fallback`() {
        val context = BinderContext(hostPackageName = "com.modlab.sandbox", guestPackageName = "com.guest.app")
        val registry = BinderProxyRegistry(context)
        val guard = object : NativePassthroughGuard {
            override fun <T> runPassthrough(block: () -> T): T = block()
        }

        val plan = BinderLoopbackInstaller.bindForMode(
            mode = BinderLoopbackMode.FULL_SYSTEM_SERVICES,
            registry = registry,
            binderContext = context,
            passthroughGuard = guard,
        )

        assertEquals(BinderLoopbackMode.FULL_SYSTEM_SERVICES, plan.mode)
        assertFalse(plan.interceptAllExceptDenylist, "Full mode must use exact allowlist to avoid main-thread DEX jank")
        assertTrue(plan.skipServiceManagerFallback)
        assertTrue("location" in BinderLoopbackInstaller.SECONDARY_SYSTEM_SERVICES)
        assertTrue("telephony.registry" in BinderLoopbackInstaller.SECONDARY_SYSTEM_SERVICES)
        assertTrue("grammatical_inflection" in BinderLoopbackInstaller.SECONDARY_SYSTEM_SERVICES)
    }

    @Test
    fun `ActivityClientProxy binds via singleton controller without touching ServiceManager`() {
        val realBinder = mockk<IBinder>(relaxed = true)
        val controller = SampleTarget(AtomicInteger(0), realBinder)
        var replaced = false
        val adapter = object : com.modlab.sandbox.engine.binder.proxies.ActivityClientSingletonAdapter {
            override fun getController(): AppResult<Any> = AppResult.Success(controller)

            override fun replaceController(proxyController: Any): AppResult<Unit> {
                replaced = true
                return AppResult.Success(Unit)
            }
        }
        val context = BinderContext(hostPackageName = "com.modlab.sandbox", guestPackageName = "com.guest.app")
        val proxy = com.modlab.sandbox.engine.binder.proxies.ActivityClientProxy(
            binderContext = context,
            singletonAdapter = adapter,
        )
        val guard = object : NativePassthroughGuard {
            override fun <T> runPassthrough(block: () -> T): T = block()
        }

        val result = proxy.bindLoopbackTarget(
            com.modlab.sandbox.engine.binder.proxies.ActivityClientProxy.STUB_CLASS,
            guard,
        )
        assertTrue(result is AppResult.Success)
        assertTrue(proxy.isInstalled)
        assertFalse(replaced, "Stub loopback must not replace ActivityClient.INTERFACE_SINGLETON")
    }
}
