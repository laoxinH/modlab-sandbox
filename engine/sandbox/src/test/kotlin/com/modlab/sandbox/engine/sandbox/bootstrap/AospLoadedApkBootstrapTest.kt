package com.modlab.sandbox.engine.sandbox.bootstrap

import android.app.AppComponentFactory
import android.content.Context
import android.content.pm.ApplicationInfo
import com.modlab.sandbox.core.error.AppResult
import com.modlab.sandbox.core.error.EngineError
import com.modlab.sandbox.engine.sandbox.pkg.VirtualComponentResolver
import com.modlab.sandbox.engine.sandbox.pkg.VirtualPackageRecord
import com.modlab.sandbox.engine.sandbox.pkg.VirtualPackageStore
import io.mockk.every
import io.mockk.mockk
import io.mockk.verifyOrder
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

class AospLoadedApkBootstrapTest {
    @TempDir
    lateinit var tempDir: File

    @Test
    fun `DefaultGuestEnvironmentBuilder prefers AOSP LoadedApk getClassLoader over manual PathClassLoader`() {
        val store = VirtualPackageStore()
        val resolver = VirtualComponentResolver(store)
        val hostContext = mockk<Context>(relaxed = true) {
            every { packageName } returns "com.modlab.sandbox"
            every { classLoader } returns javaClass.classLoader
        }
        val fakeLoadedApk = Any()
        val aospClassLoader = object : ClassLoader(javaClass.classLoader) {}
        val factory = mockk<AppComponentFactory>(relaxed = true)
        var fallbackCreateClassLoaderCalled = false

        val bridge = object : GuestFrameworkBridge {
            override fun createClassLoader(dexPath: String, nativeLibDir: String, parent: ClassLoader): ClassLoader {
                fallbackCreateClassLoaderCalled = true
                return parent
            }

            override fun createLoadedApk(applicationInfo: ApplicationInfo, classLoader: ClassLoader): AppResult<Any?> =
                AppResult.Success(fakeLoadedApk)

            override fun createRawLoadedApk(applicationInfo: ApplicationInfo): AppResult<Any?> =
                AppResult.Success(fakeLoadedApk)

            override fun resolveLoadedApkClassLoader(loadedApk: Any, nativeLibDir: String): AppResult<ClassLoader?> =
                AppResult.Success(aospClassLoader)

            override fun readLoadedApkAppComponentFactory(loadedApk: Any): AppComponentFactory = factory

            override fun createIsolatedContext(loadedApk: Any?, hostContext: Context): AppResult<Context> =
                AppResult.Success(hostContext)
        }
        val adapter = mockk<ActivityThreadBindingAdapter>(relaxed = true) {
            every { clearActivityThreadInitialApplication() } returns AppResult.Success(Unit)
            every { clearActivityThreadAllApplications() } returns AppResult.Success(Unit)
            every { registerLoadedApkInPackages(any(), any()) } returns AppResult.Success(Unit)
            every { updateBoundApplication(any(), any(), any()) } returns AppResult.Success(Unit)
        }
        val builder = DefaultGuestEnvironmentBuilder(
            hostContext = hostContext,
            packageStore = store,
            componentResolver = resolver,
            frameworkBridge = bridge,
            stateBinder = ActivityThreadStateBinder(adapter),
            sharedLibraryJarProvider = { listOf("/system/framework/org.apache.http.legacy.jar") },
        )

        val result = builder.buildEnvironment(sampleRequest())

        assertTrue(result is AppResult.Success)
        val env = (result as AppResult.Success).data
        assertFalse(fallbackCreateClassLoaderCalled)
        assertSame(aospClassLoader, env.classLoader)
        assertSame(fakeLoadedApk, env.loadedApk)
        assertSame(factory, env.appComponentFactory)
        verifyOrder {
            adapter.clearActivityThreadInitialApplication()
            adapter.clearActivityThreadAllApplications()
            adapter.registerLoadedApkInPackages("com.example.aosp", fakeLoadedApk)
            adapter.updateBoundApplication(fakeLoadedApk, any(), "com.example.aosp")
        }
    }

    @Test
    fun `DefaultGuestEnvironmentBuilder falls back cleanly when AOSP LoadedApk getClassLoader fails`() {
        val store = VirtualPackageStore()
        val resolver = VirtualComponentResolver(store)
        val hostContext = mockk<Context>(relaxed = true) {
            every { packageName } returns "com.modlab.sandbox"
            every { classLoader } returns javaClass.classLoader
        }
        val fakeLoadedApk = Any()
        val fallbackLoader = object : ClassLoader(javaClass.classLoader) {}
        var capturedDexPath = ""

        val bridge = object : GuestFrameworkBridge {
            override fun createClassLoader(dexPath: String, nativeLibDir: String, parent: ClassLoader): ClassLoader {
                capturedDexPath = dexPath
                return fallbackLoader
            }

            override fun createLoadedApk(applicationInfo: ApplicationInfo, classLoader: ClassLoader): AppResult<Any?> =
                AppResult.Success(fakeLoadedApk)

            override fun createRawLoadedApk(applicationInfo: ApplicationInfo): AppResult<Any?> =
                AppResult.Success(fakeLoadedApk)

            override fun resolveLoadedApkClassLoader(loadedApk: Any, nativeLibDir: String): AppResult<ClassLoader?> =
                AppResult.Failure(
                    EngineError.Process(
                        slotIndex = 0,
                        packageName = "com.example.aosp",
                        code = AndroidGuestFrameworkBridge.CODE_LOADED_APK_CLASSLOADER_FAILED,
                        message = "Simulated AOSP getClassLoader failure",
                    ),
                )

            override fun createIsolatedContext(loadedApk: Any?, hostContext: Context): AppResult<Context> =
                AppResult.Success(hostContext)
        }
        val adapter = mockk<ActivityThreadBindingAdapter>(relaxed = true) {
            every { clearActivityThreadInitialApplication() } returns AppResult.Success(Unit)
            every { clearActivityThreadAllApplications() } returns AppResult.Success(Unit)
            every { registerLoadedApkInPackages(any(), any()) } returns AppResult.Success(Unit)
            every { updateBoundApplication(any(), any(), any()) } returns AppResult.Success(Unit)
            every { updateLoadedApkFields(any(), any(), any()) } returns AppResult.Success(Unit)
        }
        val builder = DefaultGuestEnvironmentBuilder(
            hostContext = hostContext,
            packageStore = store,
            componentResolver = resolver,
            frameworkBridge = bridge,
            stateBinder = ActivityThreadStateBinder(adapter),
            sharedLibraryJarProvider = { listOf("/system/framework/org.apache.http.legacy.jar") },
        )

        val result = builder.buildEnvironment(sampleRequest())

        assertTrue(result is AppResult.Success)
        val env = (result as AppResult.Success).data
        assertSame(fallbackLoader, env.classLoader)
        assertTrue(capturedDexPath.contains("/system/framework/org.apache.http.legacy.jar"))
        assertEquals("com.example.aosp", env.packageRecord.packageName)
    }

    @Test
    fun `DefaultGuestEnvironmentBuilder sets FLAG_HAS_CODE and falls back on empty dexElements`() {
        val store = VirtualPackageStore()
        val resolver = VirtualComponentResolver(store)
        val hostContext = mockk<Context>(relaxed = true) {
            every { packageName } returns "com.modlab.sandbox"
            every { classLoader } returns javaClass.classLoader
        }
        val fakeLoadedApk = Any()
        val emptyAospLoader = object : ClassLoader(javaClass.classLoader) {}
        val fallbackLoader = object : ClassLoader(javaClass.classLoader) {}
        var capturedAppFlags = 0
        var capturedFallbackDexPath = ""

        val bridge = object : GuestFrameworkBridge {
            override fun createClassLoader(dexPath: String, nativeLibDir: String, parent: ClassLoader): ClassLoader {
                capturedFallbackDexPath = dexPath
                return fallbackLoader
            }

            override fun createLoadedApk(applicationInfo: ApplicationInfo, classLoader: ClassLoader): AppResult<Any?> =
                AppResult.Success(fakeLoadedApk)

            override fun createRawLoadedApk(applicationInfo: ApplicationInfo): AppResult<Any?> {
                capturedAppFlags = applicationInfo.flags
                return AppResult.Success(fakeLoadedApk)
            }

            override fun resolveLoadedApkClassLoader(loadedApk: Any, nativeLibDir: String): AppResult<ClassLoader?> =
                AppResult.Success(emptyAospLoader)

            override fun hasLoadedDexCode(classLoader: ClassLoader): Boolean = classLoader !== emptyAospLoader

            override fun createIsolatedContext(loadedApk: Any?, hostContext: Context): AppResult<Context> =
                AppResult.Success(hostContext)
        }
        val adapter = mockk<ActivityThreadBindingAdapter>(relaxed = true) {
            every { clearActivityThreadInitialApplication() } returns AppResult.Success(Unit)
            every { clearActivityThreadAllApplications() } returns AppResult.Success(Unit)
            every { registerLoadedApkInPackages(any(), any()) } returns AppResult.Success(Unit)
            every { updateBoundApplication(any(), any(), any()) } returns AppResult.Success(Unit)
            every { updateLoadedApkFields(any(), any(), any()) } returns AppResult.Success(Unit)
        }
        val builder = DefaultGuestEnvironmentBuilder(
            hostContext = hostContext,
            packageStore = store,
            componentResolver = resolver,
            frameworkBridge = bridge,
            stateBinder = ActivityThreadStateBinder(adapter),
            sharedLibraryJarProvider = { listOf("/system/framework/org.apache.http.legacy.jar") },
        )

        val result = builder.buildEnvironment(sampleRequest())

        assertTrue(result is AppResult.Success)
        val env = (result as AppResult.Success).data
        assertTrue((capturedAppFlags and ApplicationInfo.FLAG_HAS_CODE) != 0)
        assertSame(fallbackLoader, env.classLoader)
        assertTrue(capturedFallbackDexPath.contains("base.apk"))
    }

    @Test
    fun `AndroidGuestFrameworkBridge repairs mIncludeCode false and detects empty dexElements`() {
        val bridge = AndroidGuestFrameworkBridge()

        class FakeLoadedApk {
            @JvmField
            var mIncludeCode: Boolean = false
        }

        class FakeDexPathList(@JvmField val dexElements: Array<Any>)

        class FakeDexClassLoader(@JvmField val pathList: FakeDexPathList)

        val loadedApk = FakeLoadedApk()
        bridge.ensureIncludeCodeEnabled(loadedApk)
        assertTrue(loadedApk.mIncludeCode)

        val emptyLoader = FakeDexClassLoader(FakeDexPathList(emptyArray()))
        val populatedLoader = FakeDexClassLoader(FakeDexPathList(arrayOf(Any())))
        assertFalse(bridge.hasNonEmptyDexElements(emptyLoader))
        assertTrue(bridge.hasNonEmptyDexElements(populatedLoader))

        val parentWithDex = object : ClassLoader(null) {
            @JvmField
            val pathList = FakeDexPathList(arrayOf(Any()))
        }
        val delegatingChild = object : ClassLoader(parentWithDex) {
            @JvmField
            val pathList = FakeDexPathList(emptyArray())
        }
        val emptyChainChild = object : ClassLoader(null) {
            @JvmField
            val pathList = FakeDexPathList(emptyArray())
        }
        assertTrue(bridge.hasLoadedDexCodeInChain(delegatingChild) { it === delegatingChild || it === parentWithDex })
        assertFalse(bridge.hasLoadedDexCodeInChain(emptyChainChild) { it === emptyChainChild })
    }

    @Test
    fun `DefaultGuestEnvironmentBuilder forwards host sharedLibraryInfos alongside sharedLibraryFiles`() {
        val store = VirtualPackageStore()
        val resolver = VirtualComponentResolver(store)
        val hostAppInfo = ApplicationInfo()
        val hostContext = mockk<Context>(relaxed = true) {
            every { packageName } returns "com.modlab.sandbox"
            every { classLoader } returns javaClass.classLoader
            every { applicationInfo } returns hostAppInfo
        }
        val libName = "org.apache.http.legacy"
        val fakeSharedLibInfo = object {
            @Suppress("unused")
            fun getName(): String = libName
        }
        val storedInfos = mutableMapOf<ApplicationInfo, List<Any>>(hostAppInfo to listOf(fakeSharedLibInfo))
        val fakeAccessor = object : SharedLibraryInfoAccessor {
            override fun readSharedLibraryInfos(applicationInfo: ApplicationInfo?): List<Any> =
                applicationInfo?.let { storedInfos[it].orEmpty() }.orEmpty()

            override fun writeSharedLibraryInfos(applicationInfo: ApplicationInfo, infos: List<Any>) {
                storedInfos[applicationInfo] = infos
            }
        }
        var capturedAppInfo: ApplicationInfo? = null
        val bridge = object : GuestFrameworkBridge {
            override fun createClassLoader(dexPath: String, nativeLibDir: String, parent: ClassLoader): ClassLoader =
                parent

            override fun createLoadedApk(applicationInfo: ApplicationInfo, classLoader: ClassLoader): AppResult<Any?> =
                AppResult.Success(Any())

            override fun createRawLoadedApk(applicationInfo: ApplicationInfo): AppResult<Any?> {
                capturedAppInfo = applicationInfo
                return AppResult.Success(Any())
            }

            override fun resolveLoadedApkClassLoader(loadedApk: Any, nativeLibDir: String): AppResult<ClassLoader?> =
                AppResult.Success(object : ClassLoader(javaClass.classLoader) {})

            override fun createIsolatedContext(loadedApk: Any?, hostContext: Context): AppResult<Context> =
                AppResult.Success(hostContext)
        }
        val adapter = mockk<ActivityThreadBindingAdapter>(relaxed = true) {
            every { clearActivityThreadInitialApplication() } returns AppResult.Success(Unit)
            every { clearActivityThreadAllApplications() } returns AppResult.Success(Unit)
            every { registerLoadedApkInPackages(any(), any()) } returns AppResult.Success(Unit)
            every { updateBoundApplication(any(), any(), any()) } returns AppResult.Success(Unit)
        }
        val builder = DefaultGuestEnvironmentBuilder(
            hostContext = hostContext,
            packageStore = store,
            componentResolver = resolver,
            frameworkBridge = bridge,
            stateBinder = ActivityThreadStateBinder(adapter),
            sharedLibraryJarProvider = { listOf("/system/framework/org.apache.http.legacy.jar") },
            sharedLibraryInfoAccessor = fakeAccessor,
        )

        val result = builder.buildEnvironment(sampleRequest())

        assertTrue(result is AppResult.Success)
        val builtInfo = capturedAppInfo!!
        assertTrue(builtInfo.sharedLibraryFiles?.contains("/system/framework/org.apache.http.legacy.jar") == true)
        assertEquals(listOf(fakeSharedLibInfo), storedInfos[builtInfo])
    }

    @Test
    fun `DefaultGuestEnvironmentBuilder merges android test and window optional shared libs without duplicates`() {
        val store = VirtualPackageStore()
        val hostAppInfo = ApplicationInfo().apply {
            sharedLibraryFiles = arrayOf(
                "/system/framework/org.apache.http.legacy.jar",
                "/system/framework/android.test.base.jar",
                "/system_ext/framework/androidx.window.extensions.jar",
            )
        }
        val hostContext = mockk<Context>(relaxed = true) {
            every { packageName } returns "com.modlab.sandbox"
            every { classLoader } returns javaClass.classLoader
            every { applicationInfo } returns hostAppInfo
        }
        val hostInfos = listOf(
            "org.apache.http.legacy",
            "android.test.base",
            "android.test.mock",
            "android.test.runner",
            "androidx.window.extensions",
            "androidx.window.sidecar",
        ).map(::fakeNamedSharedLibInfo)
        val storedInfos = mutableMapOf<ApplicationInfo, List<Any>>(hostAppInfo to hostInfos)
        var capturedAppInfo: ApplicationInfo? = null
        val builder = DefaultGuestEnvironmentBuilder(
            hostContext = hostContext,
            packageStore = store,
            componentResolver = VirtualComponentResolver(store),
            frameworkBridge = capturingAospBridge { capturedAppInfo = it },
            stateBinder = ActivityThreadStateBinder(relaxedBindingAdapter()),
            sharedLibraryJarProvider = { DefaultGuestEnvironmentBuilder.defaultFrameworkSharedLibraryJars { true } },
            sharedLibraryInfoAccessor = mapBackedSharedLibAccessor(storedInfos),
        )

        val result = builder.buildEnvironment(sampleRequest())

        assertTrue(result is AppResult.Success)
        val builtInfo = capturedAppInfo!!
        val files = builtInfo.sharedLibraryFiles?.toList().orEmpty()
        assertEquals(files.distinct(), files)
        assertTrue("/system/framework/android.test.base.jar" in files)
        assertTrue("/system/framework/android.test.mock.jar" in files)
        assertTrue("/system/framework/android.test.runner.jar" in files)
        assertTrue("/system/framework/org.apache.http.legacy.jar" in files)
        assertTrue("/system_ext/framework/androidx.window.extensions.jar" in files)
        assertTrue("/system_ext/framework/androidx.window.sidecar.jar" in files)
        assertEquals(hostInfos, storedInfos[builtInfo])
    }

    private fun fakeNamedSharedLibInfo(libName: String): Any = object {
        @Suppress("unused")
        fun getName(): String = libName
    }

    private fun mapBackedSharedLibAccessor(
        storedInfos: MutableMap<ApplicationInfo, List<Any>>,
    ): SharedLibraryInfoAccessor = object : SharedLibraryInfoAccessor {
        override fun readSharedLibraryInfos(applicationInfo: ApplicationInfo?): List<Any> =
            applicationInfo?.let { storedInfos[it].orEmpty() }.orEmpty()

        override fun writeSharedLibraryInfos(applicationInfo: ApplicationInfo, infos: List<Any>) {
            storedInfos[applicationInfo] = infos
        }
    }

    private fun capturingAospBridge(onRawAppInfo: (ApplicationInfo) -> Unit): GuestFrameworkBridge =
        object : GuestFrameworkBridge {
            override fun createClassLoader(dexPath: String, nativeLibDir: String, parent: ClassLoader): ClassLoader =
                parent

            override fun createLoadedApk(applicationInfo: ApplicationInfo, classLoader: ClassLoader): AppResult<Any?> =
                AppResult.Success(Any())

            override fun createRawLoadedApk(applicationInfo: ApplicationInfo): AppResult<Any?> {
                onRawAppInfo(applicationInfo)
                return AppResult.Success(Any())
            }

            override fun resolveLoadedApkClassLoader(loadedApk: Any, nativeLibDir: String): AppResult<ClassLoader?> =
                AppResult.Success(object : ClassLoader(javaClass.classLoader) {})

            override fun createIsolatedContext(loadedApk: Any?, hostContext: Context): AppResult<Context> =
                AppResult.Success(hostContext)
        }

    private fun relaxedBindingAdapter(): ActivityThreadBindingAdapter = mockk(relaxed = true) {
        every { clearActivityThreadInitialApplication() } returns AppResult.Success(Unit)
        every { clearActivityThreadAllApplications() } returns AppResult.Success(Unit)
        every { registerLoadedApkInPackages(any(), any()) } returns AppResult.Success(Unit)
        every { updateBoundApplication(any(), any(), any()) } returns AppResult.Success(Unit)
    }

    private fun sampleRequest(): GuestBootstrapRequest = GuestBootstrapRequest(
        slotIndex = 0,
        sandboxRoot = tempDir.absolutePath,
        hostPackageName = "com.modlab.sandbox",
        hostUid = 10426,
        hostPid = 1000,
        packageRecord = VirtualPackageRecord(
            packageName = "com.example.aosp",
            label = "AOSP Demo",
            versionName = "1.0",
            versionCode = 1L,
            userId = 0,
            baseApkPath = File(tempDir, "base.apk").absolutePath,
            nativeLibDir = File(tempDir, "lib").absolutePath,
            targetSdkVersion = 30,
        ),
    )
}
