package com.modlab.sandbox.engine.binder

import com.modlab.sandbox.engine.binder.proxies.ShortcutManagerProxy
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ShortcutManagerProxyTest {
    interface FakeIShortcutService {
        fun setDynamicShortcuts(packageName: String, shortcuts: List<String>, userId: Int): Boolean

        fun pushDynamicShortcut(packageName: String, shortcut: String, userId: Int)

        fun getMaxShortcutCountPerActivity(packageName: String, userId: Int): Int
    }

    @Test
    fun `ShortcutManagerProxy virtualizes mutations and rewrites package name on queries`() {
        val context = BinderContext(
            hostPackageName = "com.modlab.sandbox",
            guestPackageName = "com.github.metacubex.clash.meta",
        )
        var mutationForwarded = false
        var queriedPkg: String? = null
        val target = object : FakeIShortcutService {
            override fun setDynamicShortcuts(packageName: String, shortcuts: List<String>, userId: Int): Boolean {
                mutationForwarded = true
                return false
            }

            override fun pushDynamicShortcut(packageName: String, shortcut: String, userId: Int) {
                mutationForwarded = true
            }

            override fun getMaxShortcutCountPerActivity(packageName: String, userId: Int): Int {
                queriedPkg = packageName
                return 10
            }
        }
        val proxy = ShortcutManagerProxy(context, ServiceManagerHook.Default)
        val rawProxy = java.lang.reflect.Proxy.newProxyInstance(
            javaClass.classLoader,
            arrayOf(FakeIShortcutService::class.java),
        ) { p, m, args ->
            val invoke = AbstractBinderProxy::class.java.getDeclaredMethod(
                "invokeOnTarget",
                Any::class.java,
                Any::class.java,
                java.lang.reflect.Method::class.java,
                Array<Any?>::class.java,
            )
            invoke.isAccessible = true
            invoke.invoke(proxy, target, p, m, args)
        } as FakeIShortcutService

        assertTrue(rawProxy.setDynamicShortcuts("com.github.metacubex.clash.meta", listOf("toggle"), 0))
        rawProxy.pushDynamicShortcut("com.github.metacubex.clash.meta", "toggle", 0)
        assertFalse(mutationForwarded)

        assertEquals(10, rawProxy.getMaxShortcutCountPerActivity("com.github.metacubex.clash.meta", 0))
        assertEquals("com.modlab.sandbox", queriedPkg)
    }
}
