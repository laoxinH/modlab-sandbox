package com.modlab.sandbox.engine.sandbox.bootstrap

import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import com.modlab.sandbox.core.error.AppResult
import com.modlab.sandbox.core.model.StealthPolicy
import com.modlab.sandbox.engine.nativeio.IoRuleSnapshot
import com.modlab.sandbox.engine.nativeio.NativeIoStatus
import com.modlab.sandbox.engine.sandbox.pkg.VirtualComponentResolver
import com.modlab.sandbox.engine.sandbox.pkg.VirtualPackageRecord
import com.modlab.sandbox.engine.sandbox.pkg.VirtualPackageStore
import com.modlab.sandbox.engine.sandbox.process.StubIntentRewriter
import io.mockk.every
import io.mockk.mockk
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

class ColdStartAndSharedLibTest {
    @TempDir
    lateinit var tempDir: File

    @Test
    fun `shouldStripOuterNewTask strips only in-slot activity launches without CLEAR_TASK or MULTIPLE_TASK`() {
        val store = VirtualPackageStore()
        val resolver = VirtualComponentResolver(store)
        val record = sampleRecord(flags = 0)
        val router = GuestSlotProcessRouter(
            request = GuestBootstrapRequest(
                slotIndex = 0,
                sandboxRoot = tempDir.absolutePath,
                hostPackageName = "com.modlab.sandbox",
                hostUid = 10426,
                hostPid = 1000,
                packageRecord = record,
            ),
            packageStore = store,
            componentResolver = resolver,
            intentRewriter = StubIntentRewriter("com.modlab.sandbox"),
        )

        assertTrue(
            router.shouldStripOuterNewTask(hasResultTo = true, sameSlot = true, flags = Intent.FLAG_ACTIVITY_NEW_TASK),
        )
        assertFalse(
            router.shouldStripOuterNewTask(hasResultTo = false, sameSlot = true, flags = Intent.FLAG_ACTIVITY_NEW_TASK),
        )
        assertFalse(
            router.shouldStripOuterNewTask(hasResultTo = true, sameSlot = false, flags = Intent.FLAG_ACTIVITY_NEW_TASK),
        )
        assertFalse(
            router.shouldStripOuterNewTask(
                hasResultTo = true,
                sameSlot = true,
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK,
            ),
        )
        assertFalse(
            router.shouldStripOuterNewTask(
                hasResultTo = true,
                sameSlot = true,
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_MULTIPLE_TASK,
            ),
        )
        assertFalse(router.shouldStripOuterNewTask(hasResultTo = true, sameSlot = true, flags = 0))
    }

    @Test
    fun `DefaultGuestEnvironmentBuilder appends available standard framework shared jars to dexPath and appInfo`() {
        val store = VirtualPackageStore()
        val resolver = VirtualComponentResolver(store)
        val hostContext = mockk<Context>(relaxed = true)
        every { hostContext.packageName } returns "com.modlab.sandbox"
        every { hostContext.classLoader } returns javaClass.classLoader

        val capturedDexPaths = mutableListOf<String>()
        val capturedAppInfos = mutableListOf<ApplicationInfo>()
        val fakeBridge = object : GuestFrameworkBridge {
            override fun createClassLoader(dexPath: String, nativeLibDir: String, parent: ClassLoader): ClassLoader {
                capturedDexPaths.add(dexPath)
                return parent
            }

            override fun createLoadedApk(applicationInfo: ApplicationInfo, classLoader: ClassLoader): AppResult<Any?> {
                capturedAppInfos.add(applicationInfo)
                return AppResult.Success(null)
            }

            override fun createIsolatedContext(loadedApk: Any?, hostContext: Context): AppResult<Context> =
                AppResult.Success(hostContext)
        }
        val stateBinder = mockk<ActivityThreadStateBinder>(relaxed = true)
        every { stateBinder.clearHostApplicationState() } returns AppResult.Success(Unit)
        every { stateBinder.bindLoadedApkState(any(), any(), any(), any(), any()) } returns AppResult.Success(Unit)

        val builder = DefaultGuestEnvironmentBuilder(
            hostContext = hostContext,
            packageStore = store,
            componentResolver = resolver,
            frameworkBridge = fakeBridge,
            stateBinder = stateBinder,
            sharedLibraryJarProvider = { listOf("/system/framework/org.apache.http.legacy.jar") },
        )
        val result = builder.buildEnvironment(
            GuestBootstrapRequest(
                slotIndex = 0,
                sandboxRoot = tempDir.absolutePath,
                hostPackageName = "com.modlab.sandbox",
                hostUid = 10426,
                hostPid = 1000,
                packageRecord = sampleRecord(flags = 0),
                stealthPolicy = StealthPolicy(),
            ),
        )

        assertTrue(result is AppResult.Success)
        assertEquals(1, capturedDexPaths.size)
        assertTrue(capturedDexPaths[0].contains("/system/framework/org.apache.http.legacy.jar"))
        assertTrue(
            capturedAppInfos.single().sharedLibraryFiles?.contains("/system/framework/org.apache.http.legacy.jar") ==
                true,
        )
    }

    @Test
    fun `DefaultNativeIoBootstrapStep sets process dumpable only when guest declares FLAG_DEBUGGABLE`() {
        val dumpableCalls = mutableListOf<Boolean>()
        val fakeClient = object : NativeIoEngineClient {
            override fun initialize(debug: Boolean): AppResult<Unit> = AppResult.Success(Unit)

            override fun syncRules(snapshot: IoRuleSnapshot): AppResult<Unit> = AppResult.Success(Unit)

            override fun enableInterception(): AppResult<Unit> = AppResult.Success(Unit)

            override fun setProcessDumpable(dumpable: Boolean): AppResult<Unit> {
                dumpableCalls.add(dumpable)
                return AppResult.Success(Unit)
            }

            override fun status(): NativeIoStatus = NativeIoStatus(
                libraryLoaded = true,
                initialized = true,
                interceptionEnabled = true,
                backendName = "LSPLT",
                activeHookCount = 34,
                ruleCount = 8,
            )
        }
        val step = DefaultNativeIoBootstrapStep(fakeClient)

        val posixRoot = "/data/user/0/com.modlab.sandbox/files/modlab_sandbox"
        val releaseResult = step.initializeAndActivate(
            GuestBootstrapRequest(
                slotIndex = 0,
                sandboxRoot = posixRoot,
                hostPackageName = "com.modlab.sandbox",
                hostUid = 10426,
                hostPid = 1000,
                packageRecord = sampleRecord(flags = 0),
            ),
        )
        assertTrue(releaseResult is AppResult.Success)
        assertTrue(dumpableCalls.isEmpty())

        val debugResult = step.initializeAndActivate(
            GuestBootstrapRequest(
                slotIndex = 0,
                sandboxRoot = posixRoot,
                hostPackageName = "com.modlab.sandbox",
                hostUid = 10426,
                hostPid = 1000,
                packageRecord = sampleRecord(flags = ApplicationInfo.FLAG_DEBUGGABLE),
            ),
        )
        assertTrue(debugResult is AppResult.Success)
        assertEquals(listOf(true), dumpableCalls)
    }

    @Test
    fun `DefaultGuestEnvironmentBuilder feeds package record native lib dir to classloader under stealth`() {
        val store = VirtualPackageStore()
        val resolver = VirtualComponentResolver(store)
        val hostContext = mockk<Context>(relaxed = true)
        every { hostContext.packageName } returns "com.modlab.sandbox"
        every { hostContext.classLoader } returns javaClass.classLoader

        val capturedNativeLibDirs = mutableListOf<String>()
        val fakeBridge = object : GuestFrameworkBridge {
            override fun createClassLoader(dexPath: String, nativeLibDir: String, parent: ClassLoader): ClassLoader {
                capturedNativeLibDirs.add(nativeLibDir)
                return parent
            }

            override fun createLoadedApk(applicationInfo: ApplicationInfo, classLoader: ClassLoader): AppResult<Any?> =
                AppResult.Success(null)

            override fun createIsolatedContext(loadedApk: Any?, hostContext: Context): AppResult<Context> =
                AppResult.Success(hostContext)
        }
        val stateBinder = mockk<ActivityThreadStateBinder>(relaxed = true)
        every { stateBinder.clearHostApplicationState() } returns AppResult.Success(Unit)
        every { stateBinder.bindLoadedApkState(any(), any(), any(), any(), any()) } returns AppResult.Success(Unit)

        val record = sampleRecord(flags = 0)
        val builder = DefaultGuestEnvironmentBuilder(
            hostContext = hostContext,
            packageStore = store,
            componentResolver = resolver,
            frameworkBridge = fakeBridge,
            stateBinder = stateBinder,
        )
        val result = builder.buildEnvironment(
            GuestBootstrapRequest(
                slotIndex = 0,
                sandboxRoot = tempDir.absolutePath,
                hostPackageName = "com.modlab.sandbox",
                hostUid = 10426,
                hostPid = 1000,
                packageRecord = record,
                stealthPolicy = StealthPolicy(enabled = true),
            ),
        )

        assertTrue(result is AppResult.Success)
        // Stealth rewrites ApplicationInfo.nativeLibraryDir to a virtual /data/app path.
        // The linker must still receive the real sandbox extraction directory.
        assertEquals(record.nativeLibDir, capturedNativeLibDirs.single())
    }

    @Test
    fun `defaultFrameworkSharedLibraryJars includes standard optional framework jars only when present`() {
        val available = setOf(
            "/system/framework/org.apache.http.legacy.jar",
            "/system/framework/android.test.base.jar",
            "/system_ext/framework/androidx.window.extensions.jar",
        )
        val resolved = DefaultGuestEnvironmentBuilder.defaultFrameworkSharedLibraryJars { it in available }

        assertEquals(
            listOf(
                "/system/framework/org.apache.http.legacy.jar",
                "/system/framework/android.test.base.jar",
                "/system_ext/framework/androidx.window.extensions.jar",
            ),
            resolved,
        )

        val allPresent = DefaultGuestEnvironmentBuilder.defaultFrameworkSharedLibraryJars { true }
        assertTrue("/system/framework/android.test.base.jar" in allPresent)
        assertTrue("/system/framework/android.test.mock.jar" in allPresent)
        assertTrue("/system/framework/android.test.runner.jar" in allPresent)
        assertTrue("/system_ext/framework/androidx.window.extensions.jar" in allPresent)
        assertTrue("/system_ext/framework/androidx.window.sidecar.jar" in allPresent)
        assertTrue(DefaultGuestEnvironmentBuilder.defaultFrameworkSharedLibraryJars { false }.isEmpty())
    }

    @Test
    fun `fallback PathClassLoader receives android test and host shared library jars without duplicates`() {
        val store = VirtualPackageStore()
        val hostAppInfo = ApplicationInfo().apply {
            sharedLibraryFiles = arrayOf(
                "/system/framework/android.test.base.jar",
                "/product/framework/androidx.window.extensions.jar",
                "/vendor/app/ignored.apk",
            )
        }
        val hostContext = mockk<Context>(relaxed = true) {
            every { packageName } returns "com.modlab.sandbox"
            every { classLoader } returns javaClass.classLoader
            every { applicationInfo } returns hostAppInfo
        }
        val capturedDexPaths = mutableListOf<String>()
        val capturedAppInfos = mutableListOf<ApplicationInfo>()
        val builder = DefaultGuestEnvironmentBuilder(
            hostContext = hostContext,
            packageStore = store,
            componentResolver = VirtualComponentResolver(store),
            frameworkBridge = capturingFallbackBridge(capturedDexPaths, capturedAppInfos),
            stateBinder = relaxedStateBinder(),
            sharedLibraryJarProvider = {
                listOf(
                    "/system/framework/org.apache.http.legacy.jar",
                    "/system/framework/android.test.base.jar",
                    "/system/framework/android.test.runner.jar",
                )
            },
        )

        val result = builder.buildEnvironment(sampleBootstrapRequest(flags = 0))

        assertTrue(result is AppResult.Success)
        val dexEntries = capturedDexPaths.single().split(File.pathSeparator)
        assertTrue("/system/framework/android.test.base.jar" in dexEntries)
        assertTrue("/system/framework/android.test.runner.jar" in dexEntries)
        assertTrue("/product/framework/androidx.window.extensions.jar" in dexEntries)
        assertFalse("/vendor/app/ignored.apk" in dexEntries)
        assertEquals(1, dexEntries.count { it == "/system/framework/android.test.base.jar" })

        val sharedFiles = capturedAppInfos.single().sharedLibraryFiles?.toList().orEmpty()
        assertTrue("/system/framework/android.test.base.jar" in sharedFiles)
        assertTrue("/system/framework/android.test.runner.jar" in sharedFiles)
        assertTrue("/product/framework/androidx.window.extensions.jar" in sharedFiles)
        assertFalse("/vendor/app/ignored.apk" in sharedFiles)
    }

    @Test
    fun `AndroidGuestFrameworkBridge treats system_ext product vendor and apex shared jars as read-only`() {
        assertTrue(AndroidGuestFrameworkBridge.isReadOnlySystemPartitionPath("/system/framework/android.test.base.jar"))
        assertTrue(
            AndroidGuestFrameworkBridge.isReadOnlySystemPartitionPath(
                "/system_ext/framework/androidx.window.extensions.jar",
            ),
        )
        assertTrue(AndroidGuestFrameworkBridge.isReadOnlySystemPartitionPath("/product/framework/lib.jar"))
        assertTrue(AndroidGuestFrameworkBridge.isReadOnlySystemPartitionPath("/vendor/framework/lib.jar"))
        assertTrue(AndroidGuestFrameworkBridge.isReadOnlySystemPartitionPath("/apex/com.android.ipsec/javalib/ike.jar"))
        assertFalse(
            AndroidGuestFrameworkBridge.isReadOnlySystemPartitionPath(
                "/data/user/0/com.modlab.sandbox/files/modlab_sandbox/users/0/app/com.example/base.apk",
            ),
        )
    }

    private fun capturingFallbackBridge(
        capturedDexPaths: MutableList<String>,
        capturedAppInfos: MutableList<ApplicationInfo>,
    ): GuestFrameworkBridge = object : GuestFrameworkBridge {
        override fun createClassLoader(dexPath: String, nativeLibDir: String, parent: ClassLoader): ClassLoader {
            capturedDexPaths.add(dexPath)
            return parent
        }

        override fun createLoadedApk(applicationInfo: ApplicationInfo, classLoader: ClassLoader): AppResult<Any?> {
            capturedAppInfos.add(applicationInfo)
            return AppResult.Success(null)
        }

        override fun createIsolatedContext(loadedApk: Any?, hostContext: Context): AppResult<Context> =
            AppResult.Success(hostContext)
    }

    private fun relaxedStateBinder(): ActivityThreadStateBinder = mockk(relaxed = true) {
        every { clearHostApplicationState() } returns AppResult.Success(Unit)
        every { bindLoadedApkState(any(), any(), any(), any(), any()) } returns AppResult.Success(Unit)
    }

    private fun sampleBootstrapRequest(flags: Int): GuestBootstrapRequest = GuestBootstrapRequest(
        slotIndex = 0,
        sandboxRoot = tempDir.absolutePath,
        hostPackageName = "com.modlab.sandbox",
        hostUid = 10426,
        hostPid = 1000,
        packageRecord = sampleRecord(flags = flags),
        stealthPolicy = StealthPolicy(),
    )

    private fun sampleRecord(flags: Int): VirtualPackageRecord = VirtualPackageRecord(
        packageName = "com.example.guest",
        label = "Guest",
        versionName = "1.0",
        versionCode = 1L,
        userId = 0,
        baseApkPath = File(tempDir, "base.apk").absolutePath,
        nativeLibDir = File(tempDir, "lib").absolutePath,
        flags = flags,
    )
}
