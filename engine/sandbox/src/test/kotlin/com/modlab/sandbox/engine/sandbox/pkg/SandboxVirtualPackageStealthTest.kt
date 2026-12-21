package com.modlab.sandbox.engine.sandbox.pkg

import android.content.pm.ActivityInfo
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.ResolveInfo
import com.modlab.sandbox.core.model.PackageSignatureSnapshot
import com.modlab.sandbox.core.model.StealthPolicy
import com.modlab.sandbox.engine.sandbox.path.SandboxPathLayout
import com.modlab.sandbox.engine.stealth.path.StealthVirtualCodePath
import com.modlab.sandbox.engine.stealth.signature.PackageSignatureCache
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.security.MessageDigest
import java.util.Base64

class SandboxVirtualPackageStealthTest {
    private val sampleCertBytes = byteArrayOf(0x30, 0x05, 0x01, 0x02, 0x03, 0x04, 0x05)
    private val sampleCertBase64 = Base64.getEncoder().encodeToString(sampleCertBytes)
    private val sampleCertSha256 = MessageDigest.getInstance("SHA-256").digest(sampleCertBytes)

    @Test
    fun `hides host and xposed modules while preserving active guest and spoofing installer`() = runTest {
        val store = VirtualPackageStore()
        val guestRecord = sampleRecord()
        store.put(guestRecord)

        val delegate = SandboxVirtualPackageDelegate(
            packageStore = store,
            resolver = VirtualComponentResolver(store),
            pathLayout = SandboxPathLayout("/data/user/0/com.modlab.sandbox/files/modlab_sandbox"),
            hostUid = 10421,
            stealthPolicy = StealthPolicy(
                enabled = true,
                hideHostAndXposedPackages = true,
                spoofedInstallerPackage = "com.android.vending",
            ),
            hiddenPackageNames = setOf("com.xposed.mod1", "com.example.guest"),
            hostPackageName = "com.modlab.sandbox",
            activeGuestPackageName = "com.example.guest",
            installSourceInfoFactory = { installer -> "InstallSource($installer)" },
        )

        assertTrue(delegate.isHiddenPackage("com.modlab.sandbox"))
        assertTrue(delegate.isHiddenPackage("com.xposed.mod1"))
        assertFalse(delegate.isHiddenPackage("com.example.guest"))
        assertFalse(delegate.isHiddenPackage("com.android.settings"))

        assertEquals(
            "com.android.vending",
            delegate.resolvePackageQuery("getInstallerPackageName", "com.example.guest", emptyArray()),
        )
        assertEquals(
            "InstallSource(com.android.vending)",
            delegate.resolveInstallSourceInfo("com.example.guest"),
        )
        assertNull(delegate.resolveInstallSourceInfo("com.other.uninstalled"))

        assertArrayEquals(arrayOf("com.example.guest"), delegate.resolvePackagesForUid(10421))
        assertNull(delegate.resolvePackagesForUid(99999))
    }

    @Test
    fun `filters PackageInfo ApplicationInfo and ResolveInfo lists and ParceledListSlice`() {
        val store = VirtualPackageStore()
        val delegate = SandboxVirtualPackageDelegate(
            packageStore = store,
            resolver = VirtualComponentResolver(store),
            stealthPolicy = StealthPolicy(enabled = true, hideHostAndXposedPackages = true),
            hiddenPackageNames = setOf("com.xposed.secret"),
            hostPackageName = "com.modlab.sandbox",
            activeGuestPackageName = "com.example.guest",
        )

        val pkgList = listOf(
            PackageInfo().apply { packageName = "com.modlab.sandbox" },
            PackageInfo().apply { packageName = "com.xposed.secret" },
            PackageInfo().apply { packageName = "com.example.guest" },
            PackageInfo().apply { packageName = "com.android.chrome" },
        )

        @Suppress("UNCHECKED_CAST")
        val filteredPkgs = delegate.filterInstalledResult("getInstalledPackages", pkgList) as List<PackageInfo>
        assertEquals(listOf("com.example.guest", "com.android.chrome"), filteredPkgs.map { it.packageName })

        val appList = listOf(
            ApplicationInfo().apply { packageName = "com.modlab.sandbox" },
            ApplicationInfo().apply { packageName = "com.android.chrome" },
        )

        @Suppress("UNCHECKED_CAST")
        val filteredApps = delegate.filterInstalledResult("getInstalledApplications", appList) as List<ApplicationInfo>
        assertEquals(listOf("com.android.chrome"), filteredApps.map { it.packageName })

        val resolveList = listOf(
            ResolveInfo().apply { activityInfo = ActivityInfo().apply { packageName = "com.xposed.secret" } },
            ResolveInfo().apply { activityInfo = ActivityInfo().apply { packageName = "com.example.guest" } },
        )
        val fakeSlice = FakeParceledListSlice(resolveList)
        val filteredSlice = delegate.filterInstalledResult("queryIntentActivities", fakeSlice) as FakeParceledListSlice
        assertEquals(
            listOf("com.example.guest"),
            filteredSlice.list.map {
                (it as ResolveInfo).activityInfo.packageName
            },
        )
    }

    @Test
    fun `verifies original signing certificates for raw X509 and SHA256`() = runTest {
        val record = sampleRecord()
        val delegate = buildStealthSignatureDelegate(record)

        assertEquals(
            true,
            delegate.resolveHasSigningCertificate(
                record.packageName,
                sampleCertBytes,
                PackageSignatureCache.CERT_INPUT_RAW_X509,
            ),
        )
        assertEquals(
            true,
            delegate.resolveHasSigningCertificate(
                record.packageName,
                sampleCertSha256,
                PackageSignatureCache.CERT_INPUT_SHA256,
            ),
        )
        assertEquals(
            false,
            delegate.resolveHasSigningCertificate(
                record.packageName,
                byteArrayOf(0x09, 0x08),
                PackageSignatureCache.CERT_INPUT_RAW_X509,
            ),
        )
    }

    @Test
    fun `exposes real install paths in ApplicationInfo when host install matches and lib dir is safe`() = runTest {
        val record = sampleRecord()
        val sibling = sampleRecord().copy(
            packageName = "com.example.sibling",
            baseApkPath = "$SANDBOX_ROOT/users/0/app/com.example.sibling/base.apk",
            splitApkPaths = emptyList(),
            nativeLibDir = "$SANDBOX_ROOT/users/0/lib/arm64-v8a/com.example.sibling",
        )
        val store = VirtualPackageStore().apply {
            put(record)
            put(sibling)
        }
        val realDir = "/data/app/~~RealTok==/com.example.guest-RealPkg=="
        val realApk = "$realDir/base.apk"
        val realSplit = "$realDir/split_config.arm64_v8a.apk"
        val realLib = "$realDir/lib/arm64"
        val delegate = SandboxVirtualPackageDelegate(
            packageStore = store,
            resolver = VirtualComponentResolver(store),
            pathLayout = SandboxPathLayout(SANDBOX_ROOT),
            hostUid = 10421,
            stealthPolicy = StealthPolicy(
                enabled = true,
                hideProcMapsAndMountInfo = true,
                spoofProcessAndCodePath = true,
            ),
            hostPackageName = "com.modlab.sandbox",
            activeGuestPackageName = record.packageName,
            realInstallPaths = GuestRealInstallPaths(
                sourceDir = realApk,
                splitDirs = listOf(realSplit),
                nativeLibDir = realLib,
                nativeLibDirSafe = true,
                fileExists = { it == realApk || it == realSplit },
                dirHasNativeLibs = { it == realLib },
            ),
        )

        val appInfo = delegate.toApplicationInfo(record)
        assertEquals(realApk, appInfo.sourceDir)
        assertEquals(realApk, appInfo.publicSourceDir)
        assertArrayEquals(arrayOf(realSplit), appInfo.splitSourceDirs)
        assertEquals(realLib, appInfo.nativeLibraryDir)

        val siblingInfo = delegate.toApplicationInfo(sibling)
        assertEquals(
            StealthVirtualCodePath.virtualBaseApkPath(sibling.packageName, sibling.userId),
            siblingInfo.sourceDir,
        )
    }

    @Test
    fun `falls back to synthetic nativeLibraryDir when realInstallNativeLibDirSafe is false`() = runTest {
        val record = sampleRecord()
        val store = VirtualPackageStore().apply { put(record) }
        val realDir = "/data/app/~~RealTok==/com.example.guest-RealPkg=="
        val realApk = "$realDir/base.apk"
        val realLib = "$realDir/lib/arm64"
        val delegate = SandboxVirtualPackageDelegate(
            packageStore = store,
            resolver = VirtualComponentResolver(store),
            pathLayout = SandboxPathLayout(SANDBOX_ROOT),
            hostUid = 10421,
            stealthPolicy = StealthPolicy(enabled = true, spoofProcessAndCodePath = true),
            hostPackageName = "com.modlab.sandbox",
            activeGuestPackageName = record.packageName,
            realInstallPaths = GuestRealInstallPaths(
                sourceDir = realApk,
                nativeLibDir = realLib,
                nativeLibDirSafe = false,
                fileExists = { it == realApk },
                dirHasNativeLibs = { true },
            ),
        )

        val appInfo = delegate.toApplicationInfo(record)
        assertEquals(realApk, appInfo.sourceDir)
        assertEquals(
            StealthVirtualCodePath.virtualNativeLibDir(record.packageName, record.userId),
            appInfo.nativeLibraryDir,
        )
    }

    @Test
    fun `aligns PackageManager code paths with proc maps when only isProcHidingActive is enabled`() = runTest {
        val record = sampleRecord()
        val store = VirtualPackageStore().apply { put(record) }
        val realDir = "/data/app/~~RealTok==/com.example.guest-RealPkg=="
        val realApk = "$realDir/base.apk"
        val realLib = "$realDir/lib/arm64"
        val delegate = SandboxVirtualPackageDelegate(
            packageStore = store,
            resolver = VirtualComponentResolver(store),
            pathLayout = SandboxPathLayout(SANDBOX_ROOT),
            hostUid = 10421,
            stealthPolicy = StealthPolicy(
                enabled = true,
                hideProcMapsAndMountInfo = true,
                spoofProcessAndCodePath = false,
            ),
            hostPackageName = "com.modlab.sandbox",
            activeGuestPackageName = record.packageName,
            realInstallPaths = GuestRealInstallPaths(
                sourceDir = realApk,
                nativeLibDir = realLib,
                nativeLibDirSafe = true,
                fileExists = { it == realApk },
                dirHasNativeLibs = { it == realLib },
            ),
        )

        val appInfo = delegate.toApplicationInfo(record)
        assertEquals(realApk, appInfo.sourceDir)
        assertEquals(realLib, appInfo.nativeLibraryDir)
    }

    @Test
    fun `spoofs virtual code paths in ApplicationInfo without mutating record`() = runTest {
        val record = sampleRecord()
        val delegate = buildStealthSignatureDelegate(record)

        val appInfo = delegate.toApplicationInfo(record)
        val expectedBase = StealthVirtualCodePath.virtualBaseApkPath(record.packageName, record.userId)
        val expectedAppDir = StealthVirtualCodePath.virtualAppDir(record.packageName, record.userId)
        val expectedLib = StealthVirtualCodePath.virtualNativeLibDir(record.packageName, record.userId)
        assertEquals(expectedBase, appInfo.sourceDir)
        assertEquals(expectedBase, appInfo.publicSourceDir)
        assertArrayEquals(arrayOf("$expectedAppDir/split_config.arm64_v8a.apk"), appInfo.splitSourceDirs)
        assertArrayEquals(arrayOf("$expectedAppDir/split_config.arm64_v8a.apk"), appInfo.splitPublicSourceDirs)
        assertEquals(expectedLib, appInfo.nativeLibraryDir)
        assertEquals("/data/user/0/${record.packageName}", appInfo.dataDir)
        assertEquals("/data/user_de/0/${record.packageName}", appInfo.deviceProtectedDataDir)
        assertEquals(
            "$SANDBOX_ROOT/users/0/app/com.example.guest/base.apk",
            record.baseApkPath,
        )
    }

    private suspend fun buildStealthSignatureDelegate(record: VirtualPackageRecord): SandboxVirtualPackageDelegate {
        val store = VirtualPackageStore()
        store.put(record)
        return SandboxVirtualPackageDelegate(
            packageStore = store,
            resolver = VirtualComponentResolver(store),
            pathLayout = SandboxPathLayout(SANDBOX_ROOT),
            hostUid = 10421,
            stealthPolicy = StealthPolicy(
                enabled = true,
                spoofOriginalSignature = true,
                spoofProcessAndCodePath = true,
            ),
            packageSignature = PackageSignatureSnapshot(
                packageName = record.packageName,
                versionCode = record.versionCode,
                signerCertsBase64 = listOf(sampleCertBase64),
            ),
            hostPackageName = "com.modlab.sandbox",
            activeGuestPackageName = record.packageName,
        )
    }

    @Test
    fun `stealth disabled preserves default host installer and disables package hiding and signature spoof`() =
        runTest {
            val store = VirtualPackageStore()
            val record = sampleRecord()
            store.put(record)
            val delegate = SandboxVirtualPackageDelegate(
                packageStore = store,
                resolver = VirtualComponentResolver(store),
                stealthPolicy = StealthPolicy(enabled = false),
                packageSignature = PackageSignatureSnapshot(
                    packageName = record.packageName,
                    versionCode = record.versionCode,
                    signerCertsBase64 = listOf(sampleCertBase64),
                ),
                hiddenPackageNames = setOf("com.xposed.secret"),
                hostPackageName = "com.modlab.sandbox",
                hostUid = 10421,
                activeGuestPackageName = record.packageName,
            )

            assertFalse(delegate.isHiddenPackage("com.modlab.sandbox"))
            assertFalse(delegate.isHiddenPackage("com.xposed.secret"))
            assertNull(
                delegate.resolveHasSigningCertificate(
                    record.packageName,
                    sampleCertBytes,
                    PackageSignatureCache.CERT_INPUT_RAW_X509,
                ),
            )
            assertEquals(listOf(record.packageName), delegate.resolvePackagesForUid(10421)?.toList())
            assertEquals(
                "com.modlab.sandbox",
                delegate.resolvePackageQuery("getInstallerPackageName", record.packageName, emptyArray()),
            )
            val appInfo = delegate.toApplicationInfo(record)
            assertEquals(record.baseApkPath, appInfo.sourceDir)
            assertEquals(record.nativeLibDir, appInfo.nativeLibraryDir)
        }

    @Test
    fun `DefaultGuestEnvironmentBuilder passes virtual dexPath when code-path spoofing is enabled`() = runTest {
        val store = VirtualPackageStore()
        val record = sampleRecord()
        store.put(record)
        var capturedDexPath = ""
        val bridge = object : com.modlab.sandbox.engine.sandbox.bootstrap.GuestFrameworkBridge {
            override fun createClassLoader(dexPath: String, nativeLibDir: String, parent: ClassLoader): ClassLoader {
                capturedDexPath = dexPath
                return parent
            }

            override fun createLoadedApk(
                applicationInfo: android.content.pm.ApplicationInfo,
                classLoader: ClassLoader,
            ): com.modlab.sandbox.core.error.AppResult<Any?> = com.modlab.sandbox.core.error.AppResult.Success(null)

            override fun createIsolatedContext(
                loadedApk: Any?,
                hostContext: android.content.Context,
            ): com.modlab.sandbox.core.error.AppResult<android.content.Context> =
                com.modlab.sandbox.core.error.AppResult.Success(hostContext)
        }
        val hostContext = io.mockk.mockk<android.content.Context>(relaxed = true)
        io.mockk.every { hostContext.packageName } returns "com.modlab.sandbox"
        io.mockk.every { hostContext.classLoader } returns ClassLoader.getSystemClassLoader()
        val builder = com.modlab.sandbox.engine.sandbox.bootstrap.DefaultGuestEnvironmentBuilder(
            hostContext = hostContext,
            packageStore = store,
            componentResolver = VirtualComponentResolver(store),
            frameworkBridge = bridge,
        )
        val request = com.modlab.sandbox.engine.sandbox.bootstrap.GuestBootstrapRequest(
            hostPackageName = "com.modlab.sandbox",
            packageRecord = record,
            slotIndex = 0,
            sandboxRoot = SANDBOX_ROOT,
            stealthPolicy = StealthPolicy(enabled = true, spoofProcessAndCodePath = true),
        )

        val result = builder.buildEnvironment(request)

        assertTrue(result is com.modlab.sandbox.core.error.AppResult.Success)
        assertTrue(capturedDexPath.contains("/data/app/~~"))
        assertTrue(capturedDexPath.contains("/com.example.guest-"))
        assertTrue(capturedDexPath.contains("/base.apk"))
        assertTrue(capturedDexPath.contains("/split_config.arm64_v8a.apk"))
        assertFalse(capturedDexPath.contains("com.modlab.sandbox"))
    }

    private fun sampleRecord(): VirtualPackageRecord = VirtualPackageRecord(
        packageName = "com.example.guest",
        label = "Guest",
        versionName = "1.0.0",
        versionCode = 10L,
        baseApkPath = "$SANDBOX_ROOT/users/0/app/com.example.guest/base.apk",
        splitApkPaths = listOf(
            "$SANDBOX_ROOT/users/0/app/com.example.guest/split_config.arm64_v8a.apk",
        ),
        nativeLibDir = "$SANDBOX_ROOT/users/0/lib/arm64-v8a/com.example.guest",
    )

    private class FakeParceledListSlice(val list: List<*>)

    companion object {
        private const val SANDBOX_ROOT = "/data/user/0/com.modlab.sandbox/files/modlab_sandbox"
    }
}
