package com.modlab.sandbox.engine.binder

import android.os.LocaleList
import com.modlab.sandbox.engine.binder.proxies.LocaleManagerProxy
import com.modlab.sandbox.engine.binder.proxies.WifiManagerProxy
import io.mockk.mockk
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Test

class LocaleManagerProxyTest {
    interface FakeILocaleManager {
        fun setApplicationLocales(appPackageName: String, userId: Int, locales: LocaleList?, fromDelegate: Boolean)

        fun getApplicationLocales(appPackageName: String, userId: Int): LocaleList?
    }

    @Test
    fun `LocaleManagerProxy isolates guest per-app locales without invoking system CHANGE_CONFIGURATION`() {
        val context = BinderContext(
            hostPackageName = "com.modlab.sandbox",
            guestPackageName = "tv.danmaku.bili",
        )
        var setForwarded = false
        var queriedPkg: String? = null
        val fallbackLocales = mockk<LocaleList>(relaxed = true)
        val guestLocales = mockk<LocaleList>(relaxed = true)

        val target = object : FakeILocaleManager {
            override fun setApplicationLocales(
                appPackageName: String,
                userId: Int,
                locales: LocaleList?,
                fromDelegate: Boolean,
            ) {
                setForwarded = true
            }

            override fun getApplicationLocales(appPackageName: String, userId: Int): LocaleList {
                queriedPkg = appPackageName
                return fallbackLocales
            }
        }
        val proxy = LocaleManagerProxy(context, ServiceManagerHook.Default)
        val invoke = AbstractBinderProxy::class.java.getDeclaredMethod(
            "invokeOnTarget",
            Any::class.java,
            Any::class.java,
            java.lang.reflect.Method::class.java,
            Array<Any?>::class.java,
        ).apply { isAccessible = true }
        val rawProxy = java.lang.reflect.Proxy.newProxyInstance(
            javaClass.classLoader,
            arrayOf(FakeILocaleManager::class.java),
        ) { p, m, args -> invoke.invoke(proxy, target, p, m, args) } as FakeILocaleManager

        assertSame(fallbackLocales, rawProxy.getApplicationLocales("tv.danmaku.bili", 0))
        assertEquals("com.modlab.sandbox", queriedPkg)

        rawProxy.setApplicationLocales("tv.danmaku.bili", 0, guestLocales, false)
        assertFalse(setForwarded)
        assertSame(guestLocales, rawProxy.getApplicationLocales("tv.danmaku.bili", 0))
    }

    interface FakeIWifiManager {
        fun getConnectionInfo(callingPackage: String, callingFeatureId: String?): String
    }

    @Test
    fun `WifiManagerProxy rewrites guest callingPackage to host package`() {
        val context = BinderContext(
            hostPackageName = "com.modlab.sandbox",
            guestPackageName = "tv.danmaku.bili",
        )
        var capturedPkg: String? = null
        val target = object : FakeIWifiManager {
            override fun getConnectionInfo(callingPackage: String, callingFeatureId: String?): String {
                capturedPkg = callingPackage
                return "wifi:$callingPackage"
            }
        }
        val proxy = WifiManagerProxy(context, ServiceManagerHook.Default)
        val invoke = AbstractBinderProxy::class.java.getDeclaredMethod(
            "invokeOnTarget",
            Any::class.java,
            Any::class.java,
            java.lang.reflect.Method::class.java,
            Array<Any?>::class.java,
        ).apply { isAccessible = true }
        val rawProxy = java.lang.reflect.Proxy.newProxyInstance(
            javaClass.classLoader,
            arrayOf(FakeIWifiManager::class.java),
        ) { p, m, args -> invoke.invoke(proxy, target, p, m, args) } as FakeIWifiManager

        assertEquals("wifi:com.modlab.sandbox", rawProxy.getConnectionInfo("tv.danmaku.bili", null))
        assertEquals("com.modlab.sandbox", capturedPkg)
    }
}
