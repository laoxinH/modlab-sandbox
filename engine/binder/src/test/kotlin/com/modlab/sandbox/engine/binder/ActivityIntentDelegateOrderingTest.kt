package com.modlab.sandbox.engine.binder

import android.content.ComponentName
import android.content.Intent
import com.modlab.sandbox.engine.binder.proxies.ActivityManagerProxy
import com.modlab.sandbox.engine.binder.proxies.ActivityTaskManagerProxy
import io.mockk.every
import io.mockk.mockk
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Test

class ActivityIntentDelegateOrderingTest {
    interface FakeIActivityTaskManager {
        fun startActivity(callingPackage: String, intent: Intent): Int
    }

    interface FakeIActivityManager {
        fun startService(callingPackage: String, intent: Intent): String
    }

    @Test
    fun `ActivityTaskManagerProxy invokes startIntentDelegate before rewriting calling package`() {
        val context = BinderContext(
            hostPackageName = "com.modlab.sandbox",
            guestPackageName = "tv.danmaku.bili",
        )
        val guestComponent = mockk<ComponentName>(relaxed = true)
        every { guestComponent.packageName } returns "tv.danmaku.bili"
        every { guestComponent.className } returns "tv.danmaku.bili.MainActivityV2"

        val guestIntent = mockk<Intent>(relaxed = true)
        every { guestIntent.component } returns guestComponent
        val stubIntent = mockk<Intent>(relaxed = true)

        var delegateSawPackage: String? = null
        var targetSawCallingPkg: String? = null
        var targetSawIntent: Intent? = null

        val target = object : FakeIActivityTaskManager {
            override fun startActivity(callingPackage: String, intent: Intent): Int {
                targetSawCallingPkg = callingPackage
                targetSawIntent = intent
                return 0
            }
        }
        val proxy = ActivityTaskManagerProxy(
            binderContext = context,
            serviceManagerHook = ServiceManagerHook.Default,
            startIntentDelegate = { _, intent ->
                delegateSawPackage = intent.component?.packageName
                if (delegateSawPackage == "tv.danmaku.bili") stubIntent else null
            },
        )
        val rawProxy = createProxy(proxy, target, FakeIActivityTaskManager::class.java)

        rawProxy.startActivity("tv.danmaku.bili", guestIntent)

        assertEquals("tv.danmaku.bili", delegateSawPackage)
        assertEquals("com.modlab.sandbox", targetSawCallingPkg)
        assertSame(stubIntent, targetSawIntent)
    }

    @Test
    fun `ActivityManagerProxy invokes service intentDelegate before rewriting calling package`() {
        val context = BinderContext(
            hostPackageName = "com.modlab.sandbox",
            guestPackageName = "org.telegram.messenger",
        )
        val guestComponent = mockk<ComponentName>(relaxed = true)
        every { guestComponent.packageName } returns "org.telegram.messenger"
        val guestIntent = mockk<Intent>(relaxed = true)
        every { guestIntent.component } returns guestComponent
        val stubServiceIntent = mockk<Intent>(relaxed = true)

        var delegateSawPackage: String? = null
        var targetSawCallingPkg: String? = null
        var targetSawIntent: Intent? = null

        val target = object : FakeIActivityManager {
            override fun startService(callingPackage: String, intent: Intent): String {
                targetSawCallingPkg = callingPackage
                targetSawIntent = intent
                return "ok"
            }
        }
        val proxy = ActivityManagerProxy(
            binderContext = context,
            serviceManagerHook = ServiceManagerHook.Default,
            intentDelegate = { _, intent ->
                delegateSawPackage = intent.component?.packageName
                if (delegateSawPackage == "org.telegram.messenger") stubServiceIntent else null
            },
        )
        val rawProxy = createProxy(proxy, target, FakeIActivityManager::class.java)

        rawProxy.startService("org.telegram.messenger", guestIntent)

        assertEquals("org.telegram.messenger", delegateSawPackage)
        assertEquals("com.modlab.sandbox", targetSawCallingPkg)
        assertSame(stubServiceIntent, targetSawIntent)
    }

    @Suppress("UNCHECKED_CAST")
    private fun <T> createProxy(proxy: AbstractBinderProxy, target: Any, iface: Class<T>): T {
        val invoke = AbstractBinderProxy::class.java.getDeclaredMethod(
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
