package com.modlab.sandbox.engine.sandbox.bootstrap

import android.app.Application
import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.ProviderInfo
import com.modlab.sandbox.core.error.AppResult
import com.modlab.sandbox.core.error.EngineError
import com.modlab.sandbox.engine.sandbox.pkg.VirtualComponentKind
import com.modlab.sandbox.engine.sandbox.pkg.VirtualComponentRecord
import com.modlab.sandbox.engine.sandbox.pkg.VirtualPackageRecord
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import io.mockk.verifyOrder
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Test

class ActivityThreadStateBinderTest {
    @Test
    fun `bindLoadedApkState updates LoadedApk fields, registers mPackages, and updates mBoundApplication`() {
        val adapter = mockk<ActivityThreadBindingAdapter>()
        every { adapter.updateLoadedApkFields(any(), any(), any()) } returns AppResult.Success(Unit)
        every { adapter.registerLoadedApkInPackages(any(), any()) } returns AppResult.Success(Unit)
        every { adapter.updateBoundApplication(any(), any(), any()) } returns AppResult.Success(Unit)

        val loadedApk = Any()
        val appInfo = ApplicationInfo().apply {
            packageName = "com.example.guest"
            processName = "com.example.guest"
        }
        val loader = ClassLoader.getSystemClassLoader()

        val binder = ActivityThreadStateBinder(adapter)
        val result = binder.bindLoadedApkState(loadedApk, appInfo, loader)

        assertInstanceOf(AppResult.Success::class.java, result)
        verifyOrder {
            adapter.updateLoadedApkFields(loadedApk, appInfo, loader)
            adapter.registerLoadedApkInPackages("com.example.guest", loadedApk)
            adapter.updateBoundApplication(loadedApk, appInfo, "com.example.guest")
        }
    }

    @Test
    fun `bindLoadedApkState short-circuits on mPackages registration failure`() {
        val adapter = mockk<ActivityThreadBindingAdapter>()
        val expectedError = EngineError.Process(
            slotIndex = null,
            packageName = "com.example.guest",
            code = AndroidActivityThreadBindingAdapter.CODE_BIND_MPACKAGES,
            message = "mPackages unavailable",
        )
        every { adapter.updateLoadedApkFields(any(), any(), any()) } returns AppResult.Success(Unit)
        every { adapter.registerLoadedApkInPackages(any(), any()) } returns AppResult.Failure(expectedError)

        val appInfo = ApplicationInfo().apply { packageName = "com.example.guest" }
        val result = ActivityThreadStateBinder(adapter).bindLoadedApkState(
            loadedApk = Any(),
            applicationInfo = appInfo,
            classLoader = ClassLoader.getSystemClassLoader(),
        )

        val failure = assertInstanceOf(AppResult.Failure::class.java, result)
        assertEquals(AndroidActivityThreadBindingAdapter.CODE_BIND_MPACKAGES, failure.error.code)
    }

    @Test
    fun `bindApplicationState binds LoadedApk mApplication, outer context, and ActivityThread initial app`() {
        val adapter = mockk<ActivityThreadBindingAdapter>()
        every { adapter.bindLoadedApkApplication(any(), any()) } returns AppResult.Success(Unit)
        every { adapter.bindOuterContext(any(), any()) } returns AppResult.Success(Unit)
        every { adapter.bindActivityThreadApplication(any()) } returns AppResult.Success(Unit)

        val loadedApk = Any()
        val app = mockk<Application>()
        val guestCtx = mockk<Context>()

        val result = ActivityThreadStateBinder(adapter).bindApplicationState(loadedApk, app, guestCtx)

        assertInstanceOf(AppResult.Success::class.java, result)
        verifyOrder {
            adapter.bindLoadedApkApplication(loadedApk, app)
            adapter.bindOuterContext(guestCtx, app)
            adapter.bindActivityThreadApplication(app)
        }
    }

    @Test
    fun `DefaultGuestApplicationLauncher invokes onCreate on swapped mInitialApplication`() {
        val shellApp = mockk<Application>(relaxed = true)
        val realApp = mockk<Application>(relaxed = true)
        val adapter = mockk<ActivityThreadBindingAdapter>(relaxed = true)
        every { adapter.clearActivityThreadInitialApplication() } returns AppResult.Success(Unit)
        every { adapter.bindLoadedApkApplication(any(), any()) } returns AppResult.Success(Unit)
        every { adapter.bindOuterContext(any(), any()) } returns AppResult.Success(Unit)
        every { adapter.bindActivityThreadApplication(any()) } returns AppResult.Success(Unit)
        every { adapter.readLoadedApkApplication(any()) } returns null
        every { adapter.readActivityThreadInitialApplication() } returns realApp

        val factory = mockk<android.app.AppComponentFactory>()
        every { factory.instantiateApplication(any(), "com.example.ShellApp") } returns shellApp

        val record = VirtualPackageRecord(
            packageName = "com.example.wrapped",
            label = "Wrapped",
            versionName = "1.0",
            versionCode = 1L,
            baseApkPath = "/tmp/base.apk",
            nativeLibDir = "/tmp/lib",
            applicationClassName = "com.example.ShellApp",
        )
        val environment = GuestEnvironment(
            packageRecord = record,
            applicationInfo = ApplicationInfo().apply { packageName = record.packageName },
            classLoader = ClassLoader.getSystemClassLoader(),
            loadedApk = Any(),
            guestContext = mockk(relaxed = true),
            appComponentFactory = factory,
        )
        val request = GuestBootstrapRequest(
            hostPackageName = "com.modlab.sandbox",
            packageRecord = record,
            slotIndex = 0,
            sandboxRoot = "/tmp/sandbox",
        )

        val launcher = DefaultGuestApplicationLauncher(stateBinder = ActivityThreadStateBinder(adapter))
        val result = launcher.launchApplication(request, environment)

        val session = assertInstanceOf(AppResult.Success::class.java, result).data as GuestApplicationSession
        assertSame(realApp, session.application)
        verify(exactly = 1) { realApp.onCreate() }
        verify(exactly = 0) { shellApp.onCreate() }
    }

    @Test
    fun `DefaultGuestApplicationLauncher preserves real Application swapped in attachBaseContext`() {
        val wrapperApp = mockk<Application>(relaxed = true)
        val realApp = mockk<Application>(relaxed = true)
        var loadedApkApp: Application? = null
        val adapter = mockk<ActivityThreadBindingAdapter>(relaxed = true)
        every { adapter.clearActivityThreadInitialApplication() } returns AppResult.Success(Unit)
        every { adapter.readLoadedApkApplication(any()) } answers { loadedApkApp }
        every { adapter.readActivityThreadInitialApplication() } answers { loadedApkApp }
        every { adapter.bindLoadedApkApplication(any(), any()) } answers {
            loadedApkApp = secondArg()
            AppResult.Success(Unit)
        }
        every { adapter.bindOuterContext(any(), any()) } returns AppResult.Success(Unit)
        every { adapter.bindActivityThreadApplication(any()) } returns AppResult.Success(Unit)

        // Simulate WrapperApplication.attachBaseContext swapping LoadedApk.mApplication to realApp.
        val factory = mockk<android.app.AppComponentFactory>()
        every { factory.instantiateApplication(any(), "com.example.WrapperApp") } answers {
            loadedApkApp = realApp
            wrapperApp
        }

        val record = VirtualPackageRecord(
            packageName = "com.example.packed",
            label = "Packed",
            versionName = "1.0",
            versionCode = 1L,
            baseApkPath = "/tmp/base.apk",
            nativeLibDir = "/tmp/lib",
            applicationClassName = "com.example.WrapperApp",
        )
        val environment = GuestEnvironment(
            packageRecord = record,
            applicationInfo = ApplicationInfo().apply { packageName = record.packageName },
            classLoader = ClassLoader.getSystemClassLoader(),
            loadedApk = Any(),
            guestContext = mockk(relaxed = true),
            appComponentFactory = factory,
        )
        val request = GuestBootstrapRequest(
            hostPackageName = "com.modlab.sandbox",
            packageRecord = record,
            slotIndex = 0,
            sandboxRoot = "/tmp/sandbox",
        )

        val launcher = DefaultGuestApplicationLauncher(stateBinder = ActivityThreadStateBinder(adapter))
        val result = launcher.launchApplication(request, environment)

        val session = assertInstanceOf(AppResult.Success::class.java, result).data as GuestApplicationSession
        assertSame(realApp, session.application)
        assertSame(realApp, loadedApkApp)
        verify(exactly = 1) { realApp.onCreate() }
        verify(exactly = 0) { wrapperApp.onCreate() }
    }

    @Test
    fun `DefaultGuestApplicationLauncher syncs enabled guest providers and respects wrapper clearing them`() {
        val wrapperApp = mockk<Application>(relaxed = true)
        var syncedProviders: List<ProviderInfo>? = null
        val adapter = mockk<ActivityThreadBindingAdapter>(relaxed = true).apply {
            every { clearActivityThreadInitialApplication() } returns AppResult.Success(Unit)
            every { readLoadedApkApplication(any()) } returns null
            every { readActivityThreadInitialApplication() } returns null
            every { bindLoadedApkApplication(any(), any()) } returns AppResult.Success(Unit)
            every { bindOuterContext(any(), any()) } returns AppResult.Success(Unit)
            every { bindActivityThreadApplication(any()) } returns AppResult.Success(Unit)
            every { updateBoundApplicationProviders(any()) } answers {
                syncedProviders = firstArg()
                AppResult.Success(Unit)
            }
            every { readBoundApplicationProviders() } returns emptyList()
        }
        val factory = mockk<android.app.AppComponentFactory>()
        every { factory.instantiateApplication(any(), "com.example.WrapperApp") } returns wrapperApp
        val record = samplePackedRecordWithProviders()
        val environment = GuestEnvironment(
            packageRecord = record,
            applicationInfo = ApplicationInfo().apply { packageName = record.packageName },
            classLoader = ClassLoader.getSystemClassLoader(),
            loadedApk = Any(),
            guestContext = mockk(relaxed = true),
            appComponentFactory = factory,
        )
        val request = GuestBootstrapRequest(
            hostPackageName = "com.modlab.sandbox",
            packageRecord = record,
            slotIndex = 0,
            sandboxRoot = "/tmp/sandbox",
        )

        val result = DefaultGuestApplicationLauncher(stateBinder = ActivityThreadStateBinder(adapter))
            .launchApplication(request, environment)

        val session = assertInstanceOf(AppResult.Success::class.java, result).data as GuestApplicationSession
        assertSame(wrapperApp, session.application)
        assertEquals(listOf("com.example.packed.EnabledProvider"), syncedProviders?.map { it.name })
        assertEquals(0, session.installedProviderCount)
        verify(exactly = 1) { wrapperApp.onCreate() }
    }

    @Test
    fun `AndroidActivityThreadBindingAdapter updates runtime Process setArgV0 and sProcessName`() {
        FakeRuntimeProcessHolder.reset()
        val adapter = AndroidActivityThreadBindingAdapter()

        adapter.updateRuntimeProcessName("com.example.guest", FakeRuntimeProcessHolder::class.java.name)

        assertEquals("com.example.guest", FakeRuntimeProcessHolder.lastArgV0)
        assertEquals("com.example.guest", FakeRuntimeProcessHolder.sProcessName)
    }

    @Test
    fun `AndroidActivityThreadBindingAdapter ignores blank process name`() {
        FakeRuntimeProcessHolder.reset()
        val adapter = AndroidActivityThreadBindingAdapter()

        adapter.updateRuntimeProcessName("   ", FakeRuntimeProcessHolder::class.java.name)

        assertEquals(null, FakeRuntimeProcessHolder.lastArgV0)
        assertEquals(null, FakeRuntimeProcessHolder.sProcessName)
    }

    private object FakeRuntimeProcessHolder {
        @JvmField
        var sProcessName: String? = null

        @JvmStatic
        var lastArgV0: String? = null

        @JvmStatic
        @Suppress("unused")
        fun setArgV0(text: String) {
            lastArgV0 = text
        }

        fun reset() {
            sProcessName = null
            lastArgV0 = null
        }
    }

    private fun samplePackedRecordWithProviders(): VirtualPackageRecord = VirtualPackageRecord(
        packageName = "com.example.packed",
        label = "Packed",
        versionName = "1.0",
        versionCode = 1L,
        baseApkPath = "/tmp/base.apk",
        nativeLibDir = "/tmp/lib",
        applicationClassName = "com.example.WrapperApp",
        components = listOf(
            VirtualComponentRecord(
                packageName = "com.example.packed",
                className = "com.example.packed.EnabledProvider",
                kind = VirtualComponentKind.PROVIDER,
                processName = "com.example.packed",
                authorities = listOf("com.example.packed.provider"),
                enabled = true,
            ),
            VirtualComponentRecord(
                packageName = "com.example.packed",
                className = "com.example.packed.DisabledProvider",
                kind = VirtualComponentKind.PROVIDER,
                processName = "com.example.packed",
                authorities = listOf("com.example.packed.disabled"),
                enabled = false,
            ),
        ),
    )
}
