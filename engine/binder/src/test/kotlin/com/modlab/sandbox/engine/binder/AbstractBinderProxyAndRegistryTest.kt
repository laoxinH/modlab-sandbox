package com.modlab.sandbox.engine.binder

import android.os.IBinder
import android.os.IInterface
import com.modlab.sandbox.core.error.AppResult
import com.modlab.sandbox.core.error.EngineError
import com.modlab.sandbox.engine.binder.proxies.ActivityClientProxy
import com.modlab.sandbox.engine.binder.proxies.ActivityManagerProxy
import com.modlab.sandbox.engine.binder.proxies.ActivityTaskManagerProxy
import com.modlab.sandbox.engine.binder.proxies.ActivityThreadHandlerProxy
import com.modlab.sandbox.engine.binder.proxies.AlarmManagerProxy
import com.modlab.sandbox.engine.binder.proxies.AppOpsManagerProxy
import com.modlab.sandbox.engine.binder.proxies.AppWidgetManagerProxy
import com.modlab.sandbox.engine.binder.proxies.AutofillManagerProxy
import com.modlab.sandbox.engine.binder.proxies.ConnectivityManagerProxy
import com.modlab.sandbox.engine.binder.proxies.ContentProviderProxy
import com.modlab.sandbox.engine.binder.proxies.ContentServiceProxy
import com.modlab.sandbox.engine.binder.proxies.InputMethodManagerProxy
import com.modlab.sandbox.engine.binder.proxies.JobSchedulerProxy
import com.modlab.sandbox.engine.binder.proxies.LocaleManagerProxy
import com.modlab.sandbox.engine.binder.proxies.NotificationManagerProxy
import com.modlab.sandbox.engine.binder.proxies.PackageManagerProxy
import com.modlab.sandbox.engine.binder.proxies.PermissionManagerProxy
import com.modlab.sandbox.engine.binder.proxies.ShortcutManagerProxy
import com.modlab.sandbox.engine.binder.proxies.StorageManagerProxy
import com.modlab.sandbox.engine.binder.proxies.UriGrantsManagerProxy
import com.modlab.sandbox.engine.binder.proxies.UserManagerProxy
import com.modlab.sandbox.engine.binder.proxies.WifiManagerProxy
import com.modlab.sandbox.engine.binder.proxies.WindowManagerProxy
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class AbstractBinderProxyAndRegistryTest {
    private interface SampleService : IInterface {
        fun queryByPkg(userId: Int, pkg: String): String

        fun unmatchedCall(pkg: String): String

        fun restrictedCall(pkg: String): String
    }

    private class SampleTarget(private val binder: IBinder) : SampleService {
        var lastPkg: String? = null

        override fun asBinder(): IBinder = binder

        override fun queryByPkg(userId: Int, pkg: String): String {
            lastPkg = pkg
            return "ok:$userId:$pkg"
        }

        override fun unmatchedCall(pkg: String): String {
            lastPkg = pkg
            return "unmatched:$pkg"
        }

        override fun restrictedCall(pkg: String): String = throw SecurityException("denied:$pkg")
    }

    private class TestSampleProxy(
        context: BinderContext,
        hook: ServiceManagerHook,
        private val postInstallError: EngineError.Binder? = null,
    ) : AbstractBinderProxy("sample", context, hook) {
        override val stubClassName: String = "com.modlab.test.ISample\$Stub"

        init {
            registerInterceptor("queryByPkg", RewriteArgsInterceptor())
        }

        override fun onPostInstall(proxyInterface: Any, proxyBinder: IBinder): EngineError.Binder? = postInstallError
    }

    @Test
    fun `install hooks ServiceManager dispatches interceptors and tracks metrics`() {
        val diagnostics = mutableListOf<EngineError.Binder>()
        val context = BinderContext("com.modlab.sandbox", "com.example.guest", onDiagnostic = diagnostics::add)
        val rawBinder = mockk<IBinder>(relaxed = true)
        val target = SampleTarget(rawBinder)
        val fakeHook = FakeServiceManagerHook(mapOf("sample" to (rawBinder to target)))
        val proxy = TestSampleProxy(context, fakeHook)

        val result = proxy.install()

        assertInstanceOf(BinderHookResult.Installed::class.java, result)
        assertTrue(proxy.isInstalled)
        assertNotNull(fakeHook.replacedBinders["sample"])

        val proxiedService = proxy.proxyInstance as SampleService
        assertEquals("ok:0:com.modlab.sandbox", proxiedService.queryByPkg(0, "com.example.guest"))
        assertEquals("unmatched:com.modlab.sandbox", proxiedService.unmatchedCall("com.example.guest"))
        assertEquals(proxiedService, proxiedService)
        assertTrue(proxiedService.toString().contains("service=sample"))

        val snapshot = proxy.snapshot()
        assertEquals(BinderProxyState.INSTALLED, snapshot.state)
        assertEquals(2L, snapshot.invocationCount)
        assertEquals(0L, snapshot.errorCount)
        assertTrue(diagnostics.isEmpty())
    }

    @Test
    fun `service lookup failure converts to EngineError Binder and emits diagnostic`() {
        val diagnostics = mutableListOf<EngineError.Binder>()
        val context = BinderContext("com.modlab.sandbox", "com.example.guest", onDiagnostic = diagnostics::add)
        val fakeHook = FakeServiceManagerHook(emptyMap())
        val proxy = TestSampleProxy(context, fakeHook)

        val result = proxy.install()

        val failed = assertInstanceOf(BinderHookResult.Failed::class.java, result)
        assertEquals(BinderErrorCodes.SERVICE_NOT_FOUND, failed.error.code)
        assertEquals("sample", failed.error.serviceName)
        assertEquals(BinderProxyState.FAILED, proxy.state)
        assertEquals(1, diagnostics.size)
        assertEquals(failed.error, diagnostics.single())
        assertInstanceOf(AppResult.Failure::class.java, failed.toAppResult())
    }

    @Test
    fun `target SecurityException reports EngineError Binder and rethrows original exception`() {
        val diagnostics = mutableListOf<EngineError.Binder>()
        val context = BinderContext("com.modlab.sandbox", "com.example.guest", onDiagnostic = diagnostics::add)
        val rawBinder = mockk<IBinder>(relaxed = true)
        val target = SampleTarget(rawBinder)
        val fakeHook = FakeServiceManagerHook(mapOf("sample" to (rawBinder to target)))
        val proxy = TestSampleProxy(context, fakeHook)
        proxy.install()

        val service = proxy.proxyInstance as SampleService
        assertThrows(SecurityException::class.java) {
            service.restrictedCall("com.example.guest")
        }

        assertEquals(1, diagnostics.size)
        assertEquals(BinderErrorCodes.SECURITY_DEGRADED, diagnostics.single().code)
        assertEquals("restrictedCall", diagnostics.single().methodName)
        assertEquals(1L, proxy.snapshot().errorCount)
    }

    @Test
    fun `createProxyForTarget rejects objects without interfaces as EngineError Binder`() {
        val context = BinderContext("com.modlab.sandbox", "com.example.guest")
        val proxy = TestSampleProxy(context, FakeServiceManagerHook(emptyMap()))

        val result = proxy.createProxyForTarget(Any())

        val failure = assertInstanceOf(AppResult.Failure::class.java, result)
        val error = assertInstanceOf(EngineError.Binder::class.java, failure.error)
        assertEquals(BinderErrorCodes.PROXY_CREATION_FAILED, error.code)
    }

    @Test
    fun `DefaultServiceManagerHook wrapBinder returns proxy interface on queryLocalInterface`() {
        val rawBinder = mockk<IBinder>()
        every { rawBinder.interfaceDescriptor } returns "android.app.ISample"
        val proxyInterface = mockk<IInterface>()

        val wrappedResult = DefaultServiceManagerHook().wrapBinder("sample", rawBinder, proxyInterface)

        val wrappedBinder = (wrappedResult as AppResult.Success).data
        assertSame(proxyInterface, wrappedBinder.queryLocalInterface("android.app.ISample"))
        assertEquals("android.app.ISample", wrappedBinder.interfaceDescriptor)
        verify { rawBinder.interfaceDescriptor }
    }

    @Test
    fun `DefaultServiceManagerHook wrapBinder fails when object is not IInterface`() {
        val rawBinder = mockk<IBinder>()

        val result = DefaultServiceManagerHook().wrapBinder("sample", rawBinder, "not-an-interface")

        val failure = assertInstanceOf(AppResult.Failure::class.java, result)
        assertEquals(BinderErrorCodes.PROXY_CREATION_FAILED, failure.error.code)
    }

    @Test
    fun `BinderProxyRegistry createDefault wires all 15 core system services`() {
        val context = BinderContext("com.modlab.sandbox", "com.example.guest")
        val registry = BinderProxyRegistry.createDefault(context, FakeServiceManagerHook(emptyMap()))

        val expectedServices = setOf(
            ActivityManagerProxy.SERVICE_NAME,
            ActivityTaskManagerProxy.SERVICE_NAME,
            ActivityClientProxy.SERVICE_NAME,
            PackageManagerProxy.SERVICE_NAME,
            PermissionManagerProxy.SERVICE_NAME,
            AppOpsManagerProxy.SERVICE_NAME,
            StorageManagerProxy.SERVICE_NAME,
            ContentServiceProxy.SERVICE_NAME,
            ContentProviderProxy.SERVICE_NAME,
            NotificationManagerProxy.SERVICE_NAME,
            WindowManagerProxy.SERVICE_NAME,
            JobSchedulerProxy.SERVICE_NAME,
            UserManagerProxy.SERVICE_NAME,
            ConnectivityManagerProxy.SERVICE_NAME,
            UriGrantsManagerProxy.SERVICE_NAME,
            ShortcutManagerProxy.SERVICE_NAME,
            LocaleManagerProxy.SERVICE_NAME,
            WifiManagerProxy.SERVICE_NAME,
            AppWidgetManagerProxy.SERVICE_NAME,
            AutofillManagerProxy.SERVICE_NAME,
            InputMethodManagerProxy.SERVICE_NAME,
            AlarmManagerProxy.SERVICE_NAME,
            ActivityThreadHandlerProxy.SERVICE_NAME,
        )

        assertEquals(BinderProxyRegistry.CORE_PROXY_COUNT, expectedServices.size)
        assertEquals(expectedServices, registry.registeredServiceNames().toSet())
    }

    @Test
    fun `BinderProxyRegistry installAll isolates per service failures and builds accurate health snapshot`() {
        val diagnostics = mutableListOf<EngineError.Binder>()
        val context = BinderContext("com.modlab.sandbox", "com.example.guest", onDiagnostic = diagnostics::add)
        val rawBinder = mockk<IBinder>(relaxed = true)
        val target = SampleTarget(rawBinder)
        val fakeHook = FakeServiceManagerHook(
            mapOf(
                "ok_svc" to (rawBinder to target),
                "deg_svc" to (rawBinder to target),
            ),
        )

        val okProxy = object : AbstractBinderProxy("ok_svc", context, fakeHook) {
            override val stubClassName: String = "Stub"
        }
        val degradedError = EngineError.Binder(
            "deg_svc",
            "onPostInstall",
            BinderErrorCodes.REFLECTION_FIELD_FAILED,
            "warn",
        )
        val degradedProxy = object : AbstractBinderProxy("deg_svc", context, fakeHook) {
            override val stubClassName: String = "Stub"
            override fun onPostInstall(proxyInterface: Any, proxyBinder: IBinder): EngineError.Binder = degradedError
        }
        val failingProxy = object : AbstractBinderProxy("missing_svc", context, fakeHook) {
            override val stubClassName: String = "Stub"
        }

        val registry = BinderProxyRegistry(context)
        registry.registerAll(listOf(okProxy, degradedProxy, failingProxy))

        val report = registry.installAll()
        val snapshot = report.healthSnapshot

        assertEquals(3, snapshot.totalCount)
        assertEquals(1, snapshot.installedCount)
        assertEquals(1, snapshot.degradedCount)
        assertEquals(1, snapshot.failedCount)
        assertFalse(snapshot.isHealthy)
        assertEquals(2, report.errors.size)

        val missingResult = registry.install("not_registered")
        assertInstanceOf(BinderHookResult.Failed::class.java, missingResult)
        assertEquals(BinderErrorCodes.SERVICE_NOT_FOUND, missingResult.toEngineError()?.code)
    }

    private class FakeServiceManagerHook(private val services: Map<String, Pair<IBinder, Any>>) : ServiceManagerHook {
        val replacedBinders = mutableMapOf<String, IBinder>()

        override fun getServiceBinder(serviceName: String): AppResult<IBinder> {
            val pair = services[serviceName]
            return if (pair != null) {
                AppResult.Success(pair.first)
            } else {
                AppResult.Failure(
                    EngineError.Binder(
                        serviceName = serviceName,
                        methodName = "getService",
                        code = BinderErrorCodes.SERVICE_NOT_FOUND,
                        message = "Service $serviceName missing in fake ServiceManager",
                    ),
                )
            }
        }

        override fun asInterface(serviceName: String, stubClassName: String, binder: IBinder): AppResult<Any> {
            val target = services[serviceName]?.second
            return if (target != null) {
                AppResult.Success(target)
            } else {
                AppResult.Failure(
                    EngineError.Binder(
                        serviceName = serviceName,
                        methodName = "asInterface",
                        code = BinderErrorCodes.PROXY_CREATION_FAILED,
                        message = "Interface missing for $serviceName",
                    ),
                )
            }
        }

        override fun replaceService(serviceName: String, proxyBinder: IBinder): AppResult<IBinder?> =
            AppResult.Success(replacedBinders.put(serviceName, proxyBinder))

        override fun wrapBinder(serviceName: String, originalBinder: IBinder, proxyInterface: Any): AppResult<IBinder> =
            DefaultServiceManagerHook().wrapBinder(serviceName, originalBinder, proxyInterface)
    }
}
