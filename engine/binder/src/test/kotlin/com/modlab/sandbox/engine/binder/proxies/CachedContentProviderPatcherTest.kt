package com.modlab.sandbox.engine.binder.proxies

import com.modlab.sandbox.core.error.AppResult
import com.modlab.sandbox.engine.binder.BinderContext
import com.modlab.sandbox.engine.binder.ServiceManagerHook
import io.mockk.mockk
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.lang.reflect.Proxy

class CachedContentProviderPatcherTest {
    private interface FakeIContentProvider {
        fun call(callingPkg: String, authority: String, method: String, arg: String?): String
    }

    private class FakeSettingsHolder(var mContentProvider: FakeIContentProvider?)

    private class FakeNameValueCache(val mProviderHolder: FakeSettingsHolder)

    private object FakeSettingsGlobal {
        @JvmField
        val sProviderHolder = FakeSettingsHolder(null)

        @JvmField
        val sNameValueCache = FakeNameValueCache(sProviderHolder)
    }

    private object FakeOemSettings {
        @JvmField
        val sNameValueCache = FakeNameValueCache(FakeSettingsHolder(null))
    }

    private class FakeProviderKey(val authority: String)

    private class FakeProviderHolder(var provider: FakeIContentProvider?)

    private class FakeProviderClientRecord(
        val mNames: Array<String>?,
        var mProvider: FakeIContentProvider?,
        val mLocalProvider: Any? = null,
        val mHolder: FakeProviderHolder? = null,
    )

    @Test
    fun `patchSettingsClasses wraps pre-cached Settings holders idempotently and rewrites guest pkg`() {
        var seenPkg: String? = null
        val rawGlobal = object : FakeIContentProvider {
            override fun call(callingPkg: String, authority: String, method: String, arg: String?): String {
                seenPkg = callingPkg
                return "ok"
            }
        }
        val rawOem = object : FakeIContentProvider {
            override fun call(callingPkg: String, authority: String, method: String, arg: String?): String = "oem"
        }
        FakeSettingsGlobal.sProviderHolder.mContentProvider = rawGlobal
        FakeOemSettings.sNameValueCache.mProviderHolder.mContentProvider = rawOem

        val proxy = ContentProviderProxy(
            binderContext = BinderContext(
                hostPackageName = "com.modlab.sandbox",
                guestPackageName = "com.jingdong.app.mall",
            ),
            serviceManagerHook = mockk<ServiceManagerHook>(relaxed = true),
        )
        val wrapFn: (Any) -> Any? = { raw -> (proxy.wrap(raw) as? AppResult.Success)?.data }

        val firstPass = CachedContentProviderPatcher.patchSettingsClasses(
            classes = listOf(FakeSettingsGlobal::class.java, FakeOemSettings::class.java),
            wrapProvider = wrapFn,
        )
        assertEquals(2, firstPass)
        assertTrue(Proxy.isProxyClass(FakeSettingsGlobal.sProviderHolder.mContentProvider!!.javaClass))
        assertTrue(Proxy.isProxyClass(FakeOemSettings.sNameValueCache.mProviderHolder.mContentProvider!!.javaClass))

        val result = FakeSettingsGlobal.sProviderHolder.mContentProvider!!.call(
            "com.jingdong.app.mall",
            "settings",
            "GET_global",
            "miui_key",
        )
        assertEquals("ok", result)
        assertEquals("com.modlab.sandbox", seenPkg)

        // Second pass must be a strict no-op (no double wrapping).
        val secondPass = CachedContentProviderPatcher.patchSettingsClasses(
            classes = listOf(FakeSettingsGlobal::class.java, FakeOemSettings::class.java),
            wrapProvider = wrapFn,
        )
        assertEquals(0, secondPass)
    }

    @Test
    fun `patchProviderMap wraps remote system providers while skipping host IPC and local providers`() {
        val rawSettings = object : FakeIContentProvider {
            override fun call(callingPkg: String, authority: String, method: String, arg: String?): String = callingPkg
        }
        val rawHostIpc = object : FakeIContentProvider {
            override fun call(callingPkg: String, authority: String, method: String, arg: String?): String = callingPkg
        }
        val rawLocal = object : FakeIContentProvider {
            override fun call(callingPkg: String, authority: String, method: String, arg: String?): String = callingPkg
        }
        val settingsRecord = FakeProviderClientRecord(
            mNames = arrayOf("settings"),
            mProvider = rawSettings,
            mHolder = FakeProviderHolder(rawSettings),
        )
        val hostIpcRecord = FakeProviderClientRecord(
            mNames = arrayOf("com.modlab.sandbox.ipc"),
            mProvider = rawHostIpc,
            mHolder = FakeProviderHolder(rawHostIpc),
        )
        val localRecord = FakeProviderClientRecord(
            mNames = arrayOf("com.example.local"),
            mProvider = rawLocal,
            mLocalProvider = Any(),
            mHolder = FakeProviderHolder(rawLocal),
        )
        val map = linkedMapOf(
            FakeProviderKey("settings") to settingsRecord,
            FakeProviderKey("com.modlab.sandbox.ipc") to hostIpcRecord,
            FakeProviderKey("com.example.local") to localRecord,
        )
        val proxy = ContentProviderProxy(
            binderContext = BinderContext(
                hostPackageName = "com.modlab.sandbox",
                guestPackageName = "com.tencent.mobileqq",
            ),
            serviceManagerHook = mockk<ServiceManagerHook>(relaxed = true),
        )
        val wrapFn: (Any) -> Any? = { raw -> (proxy.wrap(raw) as? AppResult.Success)?.data }

        val count = CachedContentProviderPatcher.patchProviderMap(map, "com.modlab.sandbox", wrapFn)

        assertEquals(2, count)
        assertTrue(Proxy.isProxyClass(settingsRecord.mProvider!!.javaClass))
        assertTrue(Proxy.isProxyClass(settingsRecord.mHolder!!.provider!!.javaClass))
        assertEquals(
            "com.modlab.sandbox",
            settingsRecord.mProvider!!.call("com.tencent.mobileqq", "settings", "GET", null),
        )

        assertSame(rawHostIpc, hostIpcRecord.mProvider)
        assertFalse(Proxy.isProxyClass(hostIpcRecord.mProvider!!.javaClass))
        assertSame(rawLocal, localRecord.mProvider)
        assertFalse(Proxy.isProxyClass(localRecord.mProvider!!.javaClass))
    }
}
