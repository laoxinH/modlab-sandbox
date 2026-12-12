package com.modlab.sandbox.engine.sandbox.pkg

import com.modlab.sandbox.core.error.AppResult
import com.modlab.sandbox.core.error.EngineError
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

class VirtualComponentResolverTest {
    private lateinit var store: VirtualPackageStore
    private lateinit var resolver: VirtualComponentResolver

    @BeforeEach
    fun setUp() = runTest {
        store = VirtualPackageStore()
        resolver = VirtualComponentResolver(store)
        store.put(samplePackageRecord())
    }

    @Test
    fun `resolves explicit components using short relative and fully-qualified names`() {
        val full = resolver.resolveComponent("com.example.shop", "com.example.shop.ui.MainActivity")
        val relative = resolver.resolveComponent("com.example.shop", ".ui.MainActivity", VirtualComponentKind.ACTIVITY)
        val wrongKind = resolver.resolveComponent("com.example.shop", ".ui.MainActivity", VirtualComponentKind.SERVICE)

        assertNotNull(full)
        assertEquals(full, relative)
        assertNull(wrongKind)
    }

    @Test
    fun `resolves launcher activity preferring MAIN and LAUNCHER intent filter`() {
        val result = resolver.resolveLauncherActivity("com.example.shop")
        val launcher = assertInstanceOf(AppResult.Success::class.java, result).data as VirtualComponentRecord
        assertEquals("com.example.shop.ui.MainActivity", launcher.className)
    }

    @Test
    fun `returns ENG_PKG_NO_LAUNCHER when package declares no activities`() = runTest {
        store.put(
            VirtualPackageRecord(
                packageName = "com.example.headless",
                label = "Headless",
                versionName = "1.0",
                versionCode = 1L,
                baseApkPath = "/sandbox/headless/base.apk",
                nativeLibDir = "/sandbox/headless/lib/arm64-v8a",
                components = listOf(
                    VirtualComponentRecord(
                        packageName = "com.example.headless",
                        className = "com.example.headless.SyncService",
                        kind = VirtualComponentKind.SERVICE,
                    ),
                ),
            ),
        )

        val result = resolver.resolveLauncherActivity("com.example.headless")
        val failure = assertInstanceOf(AppResult.Failure::class.java, result)
        val error = assertInstanceOf(EngineError.Package::class.java, failure.error)
        assertEquals(VirtualComponentResolver.CODE_NO_LAUNCHABLE_ACTIVITY, error.code)
    }

    @Test
    fun `matches implicit intent queries by action categories scheme and mimeType`() {
        val matches = resolver.resolveByQuery(
            query = VirtualIntentQuery(
                action = "android.intent.action.VIEW",
                categories = setOf("android.intent.category.DEFAULT"),
                scheme = "shop",
            ),
            kind = VirtualComponentKind.ACTIVITY,
        )
        assertEquals(listOf("com.example.shop.ui.DeepLinkActivity"), matches.map { it.className })

        val noMatch = resolver.resolveByQuery(
            query = VirtualIntentQuery(
                action = "android.intent.action.VIEW",
                scheme = "ftp",
            ),
            kind = VirtualComponentKind.ACTIVITY,
        )
        assertEquals(emptyList<VirtualComponentRecord>(), noMatch)
    }

    @Test
    fun `resolves ContentProvider by authority`() {
        val provider = resolver.resolveProviderByAuthority("com.example.shop.fileprovider")
        assertNotNull(provider)
        assertEquals("com.example.shop.data.ShopProvider", provider?.className)
        assertNull(resolver.resolveProviderByAuthority("com.unknown.provider"))
    }

    private fun samplePackageRecord(): VirtualPackageRecord = VirtualPackageRecord(
        packageName = "com.example.shop",
        label = "Shop",
        versionName = "2.1.0",
        versionCode = 21L,
        baseApkPath = "/sandbox/shop/base.apk",
        nativeLibDir = "/sandbox/shop/lib/arm64-v8a",
        components = listOf(
            VirtualComponentRecord(
                packageName = "com.example.shop",
                className = "com.example.shop.ui.DeepLinkActivity",
                kind = VirtualComponentKind.ACTIVITY,
                intentFilters = listOf(
                    VirtualIntentFilter(
                        actions = setOf("android.intent.action.VIEW"),
                        categories = setOf("android.intent.category.DEFAULT", "android.intent.category.BROWSABLE"),
                        schemes = setOf("shop", "https"),
                    ),
                ),
            ),
            VirtualComponentRecord(
                packageName = "com.example.shop",
                className = "com.example.shop.ui.MainActivity",
                kind = VirtualComponentKind.ACTIVITY,
                intentFilters = listOf(
                    VirtualIntentFilter(
                        actions = setOf(VirtualComponentResolver.ACTION_MAIN),
                        categories = setOf(VirtualComponentResolver.CATEGORY_LAUNCHER),
                    ),
                ),
            ),
            VirtualComponentRecord(
                packageName = "com.example.shop",
                className = "com.example.shop.data.ShopProvider",
                kind = VirtualComponentKind.PROVIDER,
                authorities = listOf("com.example.shop.fileprovider", "com.example.shop.sync"),
            ),
        ),
    )
}
