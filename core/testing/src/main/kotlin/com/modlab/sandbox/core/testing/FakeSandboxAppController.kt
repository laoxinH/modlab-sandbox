package com.modlab.sandbox.core.testing

import com.modlab.sandbox.core.error.AppError
import com.modlab.sandbox.core.error.AppResult
import com.modlab.sandbox.core.error.EngineError
import com.modlab.sandbox.core.error.ModLabError
import com.modlab.sandbox.core.model.HostInstalledApp
import com.modlab.sandbox.core.model.VirtualApp
import com.modlab.sandbox.engine.api.SandboxAppController
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import java.util.concurrent.CopyOnWriteArrayList

enum class SandboxAppOperation {
    INSTALL,
    LIST_HOST_APPS,
    INSTALL_HOST_PACKAGE,
    LAUNCH,
    FORCE_STOP,
    UNINSTALL,
}

data class RecordedAppCall(val operation: SandboxAppOperation, val target: String, val userId: Int)

class FakeSandboxAppController(
    initialApps: List<VirtualApp> = emptyList(),
    initialHostApps: List<HostInstalledApp> = emptyList(),
    private val apkInstaller: (apkPath: String, userId: Int) -> VirtualApp = ::defaultInstallFromPath,
) : SandboxAppController {
    private val appsState = MutableStateFlow(initialApps)
    private val hostAppsState = MutableStateFlow(initialHostApps)
    private val errorInjector = FakeErrorInjector<SandboxAppOperation>()
    private val calls = CopyOnWriteArrayList<RecordedAppCall>()

    val recordedCalls: List<RecordedAppCall>
        get() = calls.toList()

    override fun observeInstalledApps(userId: Int): Flow<List<VirtualApp>> =
        appsState.map { apps -> apps.filter { it.userId == userId } }

    override suspend fun installFromApkPath(apkPath: String, userId: Int): AppResult<VirtualApp> {
        calls += RecordedAppCall(SandboxAppOperation.INSTALL, apkPath, userId)
        errorInjector.consumeError(SandboxAppOperation.INSTALL)?.let { return AppResult.Failure(it) }
        if (apkPath.isBlank()) {
            return AppResult.Failure(
                AppError.Validation(
                    field = "apkPath",
                    code = "APP_VALID_APK_001",
                    message = "APK path must not be blank",
                ),
            )
        }
        val installed = apkInstaller(apkPath, userId)
        appsState.update { current ->
            current.filterNot { it.packageName == installed.packageName && it.userId == userId } + installed
        }
        return AppResult.Success(installed)
    }

    override suspend fun listHostInstalledApps(
        includeSystemApps: Boolean,
        userId: Int,
    ): AppResult<List<HostInstalledApp>> {
        calls += RecordedAppCall(SandboxAppOperation.LIST_HOST_APPS, includeSystemApps.toString(), userId)
        errorInjector.consumeError(SandboxAppOperation.LIST_HOST_APPS)?.let { return AppResult.Failure(it) }
        val installedPackages = appsState.value
            .filter { it.userId == userId }
            .map { it.packageName }
            .toSet()
        val result = hostAppsState.value
            .filter { includeSystemApps || !it.isSystemApp }
            .map { app -> app.copy(isAlreadyInSandbox = app.packageName in installedPackages) }
            .sortedWith(compareBy<HostInstalledApp> { it.isAlreadyInSandbox }.thenBy { it.label.lowercase() })
        return AppResult.Success(result)
    }

    override suspend fun installFromHostPackage(packageName: String, userId: Int): AppResult<VirtualApp> {
        calls += RecordedAppCall(SandboxAppOperation.INSTALL_HOST_PACKAGE, packageName, userId)
        errorInjector.consumeError(SandboxAppOperation.INSTALL_HOST_PACKAGE)?.let { return AppResult.Failure(it) }
        val hostApp = hostAppsState.value.firstOrNull { it.packageName == packageName }
            ?: return AppResult.Failure(
                EngineError.Package(
                    packageName = packageName,
                    code = "ENG_PKG_HOST_NOT_FOUND",
                    message = "Host package $packageName not found",
                ),
            )
        val installed = VirtualApp(
            packageName = hostApp.packageName,
            label = hostApp.label,
            versionName = hostApp.versionName,
            versionCode = hostApp.versionCode,
            userId = userId,
            isRunning = false,
        )
        appsState.update { current ->
            current.filterNot { it.packageName == installed.packageName && it.userId == userId } + installed
        }
        return AppResult.Success(installed)
    }

    override suspend fun launchApp(packageName: String, userId: Int): AppResult<Unit> {
        calls += RecordedAppCall(SandboxAppOperation.LAUNCH, packageName, userId)
        errorInjector.consumeError(SandboxAppOperation.LAUNCH)?.let { return AppResult.Failure(it) }
        return updateRunningState(packageName, userId, running = true)
    }

    override suspend fun forceStopApp(packageName: String, userId: Int): AppResult<Unit> {
        calls += RecordedAppCall(SandboxAppOperation.FORCE_STOP, packageName, userId)
        errorInjector.consumeError(SandboxAppOperation.FORCE_STOP)?.let { return AppResult.Failure(it) }
        return updateRunningState(packageName, userId, running = false)
    }

    override suspend fun uninstallApp(packageName: String, userId: Int): AppResult<Unit> {
        calls += RecordedAppCall(SandboxAppOperation.UNINSTALL, packageName, userId)
        errorInjector.consumeError(SandboxAppOperation.UNINSTALL)?.let { return AppResult.Failure(it) }
        val exists = appsState.value.any { it.packageName == packageName && it.userId == userId }
        return if (!exists) {
            AppResult.Failure(
                EngineError.Package(
                    packageName = packageName,
                    code = "ENG_PKG_NOT_FOUND",
                    message = "App $packageName is not installed for user $userId",
                ),
            )
        } else {
            appsState.update { current ->
                current.filterNot { it.packageName == packageName && it.userId == userId }
            }
            AppResult.Success(Unit)
        }
    }

    fun setApps(apps: List<VirtualApp>) {
        appsState.value = apps
    }

    fun setHostApps(hostApps: List<HostInstalledApp>) {
        hostAppsState.value = hostApps
    }

    fun failNextOperation(error: ModLabError) = errorInjector.failNext(error)

    fun setOperationError(operation: SandboxAppOperation, error: ModLabError?) =
        errorInjector.setOperationError(operation, error)

    fun setGlobalError(error: ModLabError?) = errorInjector.setGlobalError(error)

    fun clearErrors() = errorInjector.clear()

    fun reset(apps: List<VirtualApp> = emptyList(), hostApps: List<HostInstalledApp> = emptyList()) {
        appsState.value = apps
        hostAppsState.value = hostApps
        calls.clear()
        errorInjector.clear()
    }

    private fun updateRunningState(packageName: String, userId: Int, running: Boolean): AppResult<Unit> {
        val exists = appsState.value.any { it.packageName == packageName && it.userId == userId }
        return if (!exists) {
            AppResult.Failure(
                EngineError.Process(
                    slotIndex = null,
                    packageName = packageName,
                    code = "ENG_PROC_NOT_FOUND",
                    message = "App $packageName is not installed for user $userId",
                ),
            )
        } else {
            appsState.update { current ->
                current.map { app ->
                    if (app.packageName == packageName && app.userId == userId) {
                        app.copy(isRunning = running)
                    } else {
                        app
                    }
                }
            }
            AppResult.Success(Unit)
        }
    }
}

private fun defaultInstallFromPath(apkPath: String, userId: Int): VirtualApp {
    val fileName = apkPath.substringAfterLast('/').substringAfterLast('\\').removeSuffix(".apk")
    val sanitized = fileName.lowercase().replace(Regex("[^a-z0-9_]"), "_").ifBlank { "app" }
    return VirtualApp(
        packageName = "com.example.$sanitized",
        label = fileName.ifBlank { "Imported App" },
        versionName = "1.0.0",
        versionCode = 1L,
        userId = userId,
        isRunning = false,
    )
}
