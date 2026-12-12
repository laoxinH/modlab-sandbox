package com.modlab.sandbox.engine.sandbox.bootstrap

import android.app.Application
import android.content.Context
import android.content.pm.ApplicationInfo
import com.modlab.sandbox.core.error.AppResult
import com.modlab.sandbox.core.error.EngineError
import io.mockk.every
import io.mockk.mockk
import io.mockk.verifyOrder
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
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
}
