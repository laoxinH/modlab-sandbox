package com.modlab.sandbox.engine.binder

import android.content.ComponentName
import android.os.IBinder
import android.os.IInterface
import com.modlab.sandbox.core.error.AppResult
import com.modlab.sandbox.core.error.EngineError
import com.modlab.sandbox.engine.binder.proxies.AppWidgetManagerProxy
import com.modlab.sandbox.engine.binder.proxies.GenericPackageRewriteProxy
import io.mockk.every
import io.mockk.mockk
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class AppWidgetAndFallbackProxyTest {
    interface FakeIAppWidgetService : IInterface {
        fun getAppWidgetIds(provider: ComponentName): IntArray

        fun getInstalledProvidersForPackage(packageName: String, profileId: Int): List<String>

        fun getAppWidgetInfo(appWidgetId: Int): String?
    }

    interface FakeIClipboard : IInterface {
        fun hasPrimaryClip(callingPackage: String, userId: Int): Boolean

        fun getPrimaryClipDescription(
            callingPackage: String,
            attributionTag: String?,
            userId: Int,
            deviceId: Int,
        ): String
    }

    @Test
    fun `AppWidgetManagerProxy rewrites package and gracefully degrades SecurityException to empty results`() {
        val diagnostics = mutableListOf<EngineError.Binder>()
        val context = BinderContext(
            hostPackageName = "com.modlab.sandbox",
            guestPackageName = "tv.danmaku.bili",
            onDiagnostic = diagnostics::add,
        )
        var seenPkg: String? = null
        val target = object : FakeIAppWidgetService {
            override fun asBinder(): IBinder = mockk(relaxed = true)

            override fun getAppWidgetIds(provider: ComponentName): IntArray =
                throw SecurityException("Package tv.danmaku.bili does not belong to 10421")

            override fun getInstalledProvidersForPackage(packageName: String, profileId: Int): List<String> {
                seenPkg = packageName
                throw SecurityException("Cross-package widget query denied")
            }

            override fun getAppWidgetInfo(appWidgetId: Int): String? = throw SecurityException("Denied")
        }
        val proxy = AppWidgetManagerProxy(context, ServiceManagerHook.Default)
        val rawProxy = createProxy(proxy, target, FakeIAppWidgetService::class.java)
        val component = mockk<ComponentName>(relaxed = true)
        every { component.packageName } returns "tv.danmaku.bili"

        assertArrayEquals(IntArray(0), rawProxy.getAppWidgetIds(component))
        assertEquals(emptyList<String>(), rawProxy.getInstalledProvidersForPackage("tv.danmaku.bili", 0))
        assertEquals("com.modlab.sandbox", seenPkg)
        assertNull(rawProxy.getAppWidgetInfo(42))
        assertEquals(3, diagnostics.size)
        assertTrue(diagnostics.all { it.code == BinderErrorCodes.SECURITY_DEGRADED })
    }

    @Test
    fun `GenericPackageRewriteProxy rewrites guest package on secondary Java AIDL service`() {
        val context = BinderContext(
            hostPackageName = "com.modlab.sandbox",
            guestPackageName = "tv.danmaku.bili",
        )
        var capturedPkg: String? = null
        val target = object : FakeIClipboard {
            override fun asBinder(): IBinder = mockk(relaxed = true)

            override fun hasPrimaryClip(callingPackage: String, userId: Int): Boolean {
                capturedPkg = callingPackage
                return true
            }

            override fun getPrimaryClipDescription(
                callingPackage: String,
                attributionTag: String?,
                userId: Int,
                deviceId: Int,
            ): String = callingPackage
        }
        val proxy = GenericPackageRewriteProxy(
            serviceName = "clipboard",
            stubClassName = "android.content.IClipboard\$Stub",
            binderContext = context,
        )
        val rawProxy = createProxy(proxy, target, FakeIClipboard::class.java)

        assertTrue(rawProxy.hasPrimaryClip("tv.danmaku.bili", 0))
        assertEquals("com.modlab.sandbox", capturedPkg)
    }

    @Test
    fun `ServiceManagerFallbackHook excludes native low-level services and caches secondary AIDL wrappers`() {
        val dedicated = setOf("activity", "package", AppWidgetManagerProxy.SERVICE_NAME)
        assertFalse(
            ServiceManagerFallbackHook.shouldAutoProxy("SurfaceFlinger", "android.ui.ISurfaceComposer", dedicated),
        )
        assertFalse(ServiceManagerFallbackHook.shouldAutoProxy("gpu", "android.hardware.graphics.IGpu", dedicated))
        assertFalse(
            ServiceManagerFallbackHook.shouldAutoProxy("media.audio_flinger", "android.media.IAudioFlinger", dedicated),
        )
        assertFalse(
            ServiceManagerFallbackHook.shouldAutoProxy(
                "appwidget",
                "com.android.internal.appwidget.IAppWidgetService",
                dedicated,
            ),
        )
        assertTrue(ServiceManagerFallbackHook.shouldAutoProxy("clipboard", "android.content.IClipboard", dedicated))
        assertTrue(
            ServiceManagerFallbackHook.shouldAutoProxy("autofill", "android.view.autofill.IAutoFillManager", dedicated),
        )

        val context = BinderContext("com.modlab.sandbox", "tv.danmaku.bili")
        val rawBinder = mockk<IBinder>(relaxed = true)
        every { rawBinder.interfaceDescriptor } returns "android.content.IClipboard"
        val wrappedBinder = mockk<IBinder>(relaxed = true)
        val fakeTarget = object : FakeIClipboard {
            override fun asBinder(): IBinder = rawBinder
            override fun hasPrimaryClip(callingPackage: String, userId: Int): Boolean = true
            override fun getPrimaryClipDescription(
                callingPackage: String,
                attributionTag: String?,
                userId: Int,
                deviceId: Int,
            ): String = callingPackage
        }
        val fakeHook = object : ServiceManagerHook {
            override fun getServiceBinder(serviceName: String): AppResult<IBinder> = AppResult.Success(rawBinder)
            override fun asInterface(serviceName: String, stubClassName: String, binder: IBinder): AppResult<Any> =
                AppResult.Success(fakeTarget)
            override fun replaceService(serviceName: String, proxyBinder: IBinder): AppResult<IBinder?> =
                AppResult.Success(null)
            override fun wrapBinder(
                serviceName: String,
                originalBinder: IBinder,
                proxyInterface: Any,
            ): AppResult<IBinder> = AppResult.Success(wrappedBinder)
        }
        val fallback = ServiceManagerFallbackHook(
            binderContext = context,
            dedicatedServices = dedicated,
            serviceManagerHook = fakeHook,
            stubClassExists = { _, _ -> true },
        )

        val first = fallback.maybeWrapBinder("clipboard", rawBinder)
        val second = fallback.maybeWrapBinder("clipboard", rawBinder)
        assertSame(wrappedBinder, first)
        assertSame(first, second)
        assertEquals(1, fallback.wrappedServiceCount())
    }

    @Test
    fun `ServiceManagerFallbackHook wraps unregistered clipboard service and rewrites guest package end-to-end`() {
        val context = BinderContext("com.modlab.sandbox", "tv.danmaku.bili")
        val rawBinder = mockk<IBinder>(relaxed = true)
        every { rawBinder.interfaceDescriptor } returns "android.content.IClipboard"

        var observedPkg: String? = null
        val targetClipboard = object : FakeIClipboard {
            override fun asBinder(): IBinder = rawBinder

            override fun hasPrimaryClip(callingPackage: String, userId: Int): Boolean = true

            override fun getPrimaryClipDescription(
                callingPackage: String,
                attributionTag: String?,
                userId: Int,
                deviceId: Int,
            ): String {
                observedPkg = callingPackage
                return "desc:$callingPackage"
            }
        }
        val realWrappingHook = object : ServiceManagerHook {
            override fun getServiceBinder(serviceName: String): AppResult<IBinder> = AppResult.Success(rawBinder)
            override fun asInterface(serviceName: String, stubClassName: String, binder: IBinder): AppResult<Any> =
                AppResult.Success(targetClipboard)
            override fun replaceService(serviceName: String, proxyBinder: IBinder): AppResult<IBinder?> =
                AppResult.Success(null)
            override fun wrapBinder(
                serviceName: String,
                originalBinder: IBinder,
                proxyInterface: Any,
            ): AppResult<IBinder> = DefaultServiceManagerHook().wrapBinder(serviceName, originalBinder, proxyInterface)
        }
        val fallback = ServiceManagerFallbackHook(
            binderContext = context,
            dedicatedServices = setOf("activity", "package"),
            serviceManagerHook = realWrappingHook,
            stubClassExists = { _, _ -> true },
        )

        val wrappedBinder = fallback.maybeWrapBinder("clipboard", rawBinder)
        val localClipboard = wrappedBinder.queryLocalInterface("android.content.IClipboard") as FakeIClipboard
        val result = localClipboard.getPrimaryClipDescription("tv.danmaku.bili", null, 0, 0)

        assertEquals("com.modlab.sandbox", observedPkg)
        assertEquals("desc:com.modlab.sandbox", result)
    }

    @Suppress("UNCHECKED_CAST")
    private fun <T> createProxy(proxy: AbstractBinderProxy, target: Any, iface: Class<T>): T {
        val invoke = AbstractBinderProxy::class.java.getDeclaredMethod(
            "invokeOnTarget",
            Any::class.java,
            Any::class.java,
            java.lang.reflect.Method::class.java,
            Array<Any?>::class.java,
        ).apply { isAccessible = true }
        return java.lang.reflect.Proxy.newProxyInstance(javaClass.classLoader, arrayOf(iface)) { p, m, args ->
            invoke.invoke(proxy, target, p, m, args)
        } as T
    }
}
