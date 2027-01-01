package com.modlab.sandbox.engine.binder

import android.content.ComponentName
import com.modlab.sandbox.engine.binder.proxies.PackageManagerProxy
import com.modlab.sandbox.engine.binder.proxies.StorageManagerProxy
import com.modlab.sandbox.engine.binder.proxies.UriGrantsManagerProxy
import io.mockk.mockk
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Test

class UriGrantsAndPackageComponentProxyTest {
    interface FakeIUriGrantsManager {
        fun getUriPermissions(packageName: String, incoming: Boolean, persistedOnly: Boolean): String

        fun takePersistableUriPermission(uri: String, modeFlags: Int, toPackage: String, userId: Int): String
    }

    interface FakeIPackageManager {
        fun setComponentEnabledSetting(
            componentName: ComponentName,
            newState: Int,
            flags: Int,
            userId: Int,
            callingPackage: String,
        )

        fun setComponentEnabledSettings(settings: List<Any>, userId: Int, callingPackage: String)

        fun getComponentEnabledSetting(componentName: ComponentName, userId: Int): Int
    }

    @Test
    fun `UriGrantsManagerProxy rewrites guest package name regardless of parameter position`() {
        val context = BinderContext(
            hostPackageName = "com.modlab.sandbox",
            guestPackageName = "ru.zdevs.zarchiver.pro",
        )
        var capturedGetPkg: String? = null
        var capturedTakePkg: String? = null
        val target = object : FakeIUriGrantsManager {
            override fun getUriPermissions(packageName: String, incoming: Boolean, persistedOnly: Boolean): String {
                capturedGetPkg = packageName
                return "ok:$packageName"
            }

            override fun takePersistableUriPermission(
                uri: String,
                modeFlags: Int,
                toPackage: String,
                userId: Int,
            ): String {
                capturedTakePkg = toPackage
                return "taken:$toPackage"
            }
        }
        val proxy = UriGrantsManagerProxy(context, ServiceManagerHook.Default)
        val rawProxy = java.lang.reflect.Proxy.newProxyInstance(
            javaClass.classLoader,
            arrayOf(FakeIUriGrantsManager::class.java),
        ) { p, m, args ->
            proxy.invokeForTest(target, p, m, args)
        } as FakeIUriGrantsManager

        assertEquals("ok:com.modlab.sandbox", rawProxy.getUriPermissions("ru.zdevs.zarchiver.pro", true, true))
        assertEquals("com.modlab.sandbox", capturedGetPkg)
        assertEquals(
            "taken:com.modlab.sandbox",
            rawProxy.takePersistableUriPermission("content://doc", 1, "ru.zdevs.zarchiver.pro", 0),
        )
        assertEquals("com.modlab.sandbox", capturedTakePkg)
    }

    @Test
    fun `PackageManagerProxy short-circuits guest component enabled state queries and updates`() {
        val context = BinderContext(
            hostPackageName = "com.modlab.sandbox",
            guestPackageName = "ru.zdevs.zarchiver.pro",
        )
        var forwardedToSystem = false
        val target = object : FakeIPackageManager {
            override fun setComponentEnabledSetting(
                componentName: ComponentName,
                newState: Int,
                flags: Int,
                userId: Int,
                callingPackage: String,
            ) {
                forwardedToSystem = true
            }

            override fun setComponentEnabledSettings(settings: List<Any>, userId: Int, callingPackage: String) {
                forwardedToSystem = true
            }

            override fun getComponentEnabledSetting(componentName: ComponentName, userId: Int): Int {
                forwardedToSystem = true
                return 2
            }
        }
        val proxy = PackageManagerProxy(context, ServiceManagerHook.Default)
        val rawProxy = java.lang.reflect.Proxy.newProxyInstance(
            javaClass.classLoader,
            arrayOf(FakeIPackageManager::class.java),
        ) { p, m, args ->
            proxy.invokeForTest(target, p, m, args)
        } as FakeIPackageManager

        val guestComponent = mockk<ComponentName>(relaxed = true)
        io.mockk.every { guestComponent.packageName } returns "ru.zdevs.zarchiver.pro"
        val guestSetting = object {
            @Suppress("unused")
            fun getComponentName(): ComponentName = guestComponent
        }

        rawProxy.setComponentEnabledSetting(guestComponent, 1, 0, 0, "ru.zdevs.zarchiver.pro")
        rawProxy.setComponentEnabledSettings(listOf(guestSetting), 0, "ru.zdevs.zarchiver.pro")
        val state = rawProxy.getComponentEnabledSetting(guestComponent, 0)

        assertFalse(forwardedToSystem)
        assertEquals(PackageManagerProxy.COMPONENT_ENABLED_STATE_DEFAULT, state)
    }

    interface FakeIStorageManager {
        fun mkdirs(callingPkg: String, path: String)
    }

    @Test
    fun `StorageManagerProxy rewrites guest external Android data path in mkdirs`() {
        val context = BinderContext(
            hostPackageName = "com.modlab.sandbox",
            guestPackageName = "org.telegram.messenger",
        )
        var capturedPkg: String? = null
        var capturedPath: String? = null
        val target = object : FakeIStorageManager {
            override fun mkdirs(callingPkg: String, path: String) {
                capturedPkg = callingPkg
                capturedPath = path
            }
        }
        val proxy = StorageManagerProxy(context, ServiceManagerHook.Default)
        val rawProxy = java.lang.reflect.Proxy.newProxyInstance(
            javaClass.classLoader,
            arrayOf(FakeIStorageManager::class.java),
        ) { p, m, args ->
            proxy.invokeForTest(target, p, m, args)
        } as FakeIStorageManager

        rawProxy.mkdirs(
            "org.telegram.messenger",
            "/storage/emulated/0/Android/data/org.telegram.messenger/files",
        )

        assertEquals("com.modlab.sandbox", capturedPkg)
        assertEquals("/storage/emulated/0/Android/data/com.modlab.sandbox/files", capturedPath)
    }

    private fun AbstractBinderProxy.invokeForTest(
        target: Any,
        proxy: Any,
        method: java.lang.reflect.Method,
        args: Array<Any?>?,
    ): Any? {
        val m = AbstractBinderProxy::class.java.getDeclaredMethod(
            "invokeOnTarget",
            Any::class.java,
            Any::class.java,
            java.lang.reflect.Method::class.java,
            Array<Any?>::class.java,
        )
        m.isAccessible = true
        return m.invoke(this, target, proxy, method, args)
    }
}
