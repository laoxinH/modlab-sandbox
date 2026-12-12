package com.modlab.sandbox.core.testing

import com.modlab.sandbox.core.error.AppError
import com.modlab.sandbox.core.error.EngineError
import com.modlab.sandbox.core.model.ModuleScope
import com.modlab.sandbox.core.model.ModuleSource
import com.modlab.sandbox.core.model.VirtualApp
import com.modlab.sandbox.core.model.XposedLogEntry
import com.modlab.sandbox.core.model.XposedLogLevel
import com.modlab.sandbox.core.model.XposedModule
import com.modlab.sandbox.engine.api.EngineHealthSnapshot

object TestFixtures {
    fun virtualApp(
        packageName: String = "com.example.guest",
        label: String = "Guest App",
        versionName: String = "1.0.0",
        versionCode: Long = 100L,
        userId: Int = VirtualApp.DEFAULT_USER_ID,
        isRunning: Boolean = false,
        displayAlias: String? = null,
    ): VirtualApp = VirtualApp(
        packageName = packageName,
        label = label,
        versionName = versionName,
        versionCode = versionCode,
        userId = userId,
        isRunning = isRunning,
        displayAlias = displayAlias,
    )

    fun xposedModule(
        packageName: String = "com.example.xposed.demo",
        name: String = "Demo Hook",
        versionName: String = "2.1.0",
        apiVersion: Int = 102,
        source: ModuleSource = ModuleSource.LOCAL_IMPORTED,
        apkPath: String = "/data/user/0/com.modlab.sandbox/files/modules/demo.apk",
        isEnabled: Boolean = true,
    ): XposedModule = XposedModule(
        packageName = packageName,
        name = name,
        versionName = versionName,
        apiVersion = apiVersion,
        source = source,
        apkPath = apkPath,
        isEnabled = isEnabled,
    )

    fun moduleScope(
        modulePackageName: String = "com.example.xposed.demo",
        targetPackageName: String = "com.example.guest",
        userId: Int = VirtualApp.DEFAULT_USER_ID,
    ): ModuleScope = ModuleScope(
        modulePackageName = modulePackageName,
        targetPackageName = targetPackageName,
        userId = userId,
    )

    fun healthSnapshot(
        isHiddenApiExempted: Boolean = true,
        isNativeIoReady: Boolean = true,
        isXposedReady: Boolean = true,
        isPageSize16KbAligned: Boolean = true,
        activeBinderProxyCount: Int = 15,
        activeSlotCount: Int = 2,
        nativeIoBackend: String = "LSPLT",
        xposedLazySkipped: Boolean = false,
    ): EngineHealthSnapshot = EngineHealthSnapshot(
        isHiddenApiExempted = isHiddenApiExempted,
        isNativeIoReady = isNativeIoReady,
        isXposedReady = isXposedReady,
        isPageSize16KbAligned = isPageSize16KbAligned,
        activeBinderProxyCount = activeBinderProxyCount,
        activeSlotCount = activeSlotCount,
        nativeIoBackend = nativeIoBackend,
        xposedLazySkipped = xposedLazySkipped,
    )

    fun xposedLogEntry(
        id: Long = 1L,
        timestampMs: Long = 1_700_000_000_000L,
        level: XposedLogLevel = XposedLogLevel.INFO,
        modulePackage: String = "com.example.xposed.demo",
        targetPackage: String = "com.example.guest",
        userId: Int = VirtualApp.DEFAULT_USER_ID,
        slotIndex: Int = 0,
        tag: String = "DemoHook",
        message: String = "Hooked target method successfully",
        stackTrace: String? = null,
    ): XposedLogEntry = XposedLogEntry(
        id = id,
        timestampMs = timestampMs,
        level = level,
        modulePackage = modulePackage,
        targetPackage = targetPackage,
        userId = userId,
        slotIndex = slotIndex,
        tag = tag,
        message = message,
        stackTrace = stackTrace,
    )

    fun binderError(
        serviceName: String = "activity",
        methodName: String = "startActivity",
        message: String = "Simulated Binder hook failure",
    ): EngineError.Binder = EngineError.Binder(
        serviceName = serviceName,
        methodName = methodName,
        message = message,
    )

    fun xposedError(
        modulePackage: String = "com.example.xposed.demo",
        message: String = "Simulated LSPlant hook failure",
    ): EngineError.Xposed = EngineError.Xposed(
        modulePackage = modulePackage,
        message = message,
    )

    fun storageError(
        location: String = "datastore:user_preferences",
        message: String = "Simulated storage failure",
    ): AppError.Storage = AppError.Storage(
        location = location,
        message = message,
    )
}
