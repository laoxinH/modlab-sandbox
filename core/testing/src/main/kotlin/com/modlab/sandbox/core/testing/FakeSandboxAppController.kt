package com.modlab.sandbox.core.testing

import com.modlab.sandbox.core.error.AppError
import com.modlab.sandbox.core.error.AppResult
import com.modlab.sandbox.core.error.EngineError
import com.modlab.sandbox.core.error.ModLabError
import com.modlab.sandbox.core.model.ApkSignatureStatus
import com.modlab.sandbox.core.model.HostInstalledApp
import com.modlab.sandbox.core.model.SandboxApkPreview
import com.modlab.sandbox.core.model.SandboxAppStorageStats
import com.modlab.sandbox.core.model.SandboxBackupSummary
import com.modlab.sandbox.core.model.SandboxRestoreSummary
import com.modlab.sandbox.core.model.VirtualApp
import com.modlab.sandbox.engine.api.LaunchStage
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
    CREATE_CLONE,
    RENAME_APP,
    EXPORT_BACKUP,
    RESTORE_BACKUP,
    LAUNCH,
    FORCE_STOP,
    GET_STORAGE_STATS,
    CLEAR_CACHE,
    CLEAR_DATA,
    UNINSTALL,
}

data class RecordedAppCall(val operation: SandboxAppOperation, val target: String, val userId: Int)

@Suppress("TooManyFunctions")
class FakeSandboxAppController(
    initialApps: List<VirtualApp> = emptyList(),
    initialHostApps: List<HostInstalledApp> = emptyList(),
    private val apkInstaller: (apkPath: String, userId: Int) -> VirtualApp = ::defaultInstallFromPath,
) : SandboxAppController {
    private val appsState = MutableStateFlow(initialApps)
    private val hostAppsState = MutableStateFlow(initialHostApps)
    private val storageStatsMap = java.util.concurrent.ConcurrentHashMap<String, SandboxAppStorageStats>()
    private val errorInjector = FakeErrorInjector<SandboxAppOperation>()
    private val calls = CopyOnWriteArrayList<RecordedAppCall>()

    val recordedCalls: List<RecordedAppCall>
        get() = calls.toList()

    override fun observeInstalledApps(userId: Int): Flow<List<VirtualApp>> =
        appsState.map { apps -> apps.filter { it.userId == userId } }

    override fun observeAllInstalledApps(): Flow<List<VirtualApp>> = appsState.map { apps ->
        apps.sortedWith(
            compareBy<VirtualApp> {
                it.label.lowercase()
            }.thenBy { it.packageName }.thenBy { it.userId },
        )
    }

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

    override suspend fun inspectApkForInstall(
        apkPath: String,
        userId: Int,
        explicitSplitPaths: List<String>,
    ): AppResult<SandboxApkPreview> {
        if (apkPath.isBlank()) {
            return AppResult.Failure(
                AppError.Validation(
                    field = "apkPath",
                    code = "APP_VALID_APK_001",
                    message = "APK path must not be blank",
                ),
            )
        }
        errorInjector.consumeError(SandboxAppOperation.INSTALL)?.let { return AppResult.Failure(it) }
        val candidate = apkInstaller(apkPath, userId)
        val existing = appsState.value.firstOrNull {
            it.packageName == candidate.packageName && it.userId == userId
        }
        return AppResult.Success(
            SandboxApkPreview(
                packageName = candidate.packageName,
                label = candidate.label,
                versionName = candidate.versionName,
                versionCode = candidate.versionCode,
                userId = userId,
                sourceApkPath = apkPath,
                splitApkPaths = explicitSplitPaths,
                isUpdate = existing != null,
                installedVersionName = existing?.versionName,
                installedVersionCode = existing?.versionCode,
                installedDisplayAlias = existing?.displayAlias,
                installedIconPath = existing?.iconPath,
                isDowngrade = existing != null && candidate.versionCode < existing.versionCode,
                signatureStatus = if (existing != null) {
                    ApkSignatureStatus.MATCHED
                } else {
                    ApkSignatureStatus.NOT_APPLICABLE
                },
            ),
        )
    }

    override suspend fun listHostInstalledApps(
        includeSystemApps: Boolean,
        userId: Int,
    ): AppResult<List<HostInstalledApp>> {
        calls += RecordedAppCall(SandboxAppOperation.LIST_HOST_APPS, includeSystemApps.toString(), userId)
        errorInjector.consumeError(SandboxAppOperation.LIST_HOST_APPS)?.let { return AppResult.Failure(it) }
        val installedVersions = appsState.value
            .groupBy { it.packageName }
            .mapValues { (_, instances) -> instances.minOf { it.versionCode } }
        val result = hostAppsState.value
            .filter { includeSystemApps || !it.isSystemApp }
            .map { app ->
                app.copy(
                    isAlreadyInSandbox = app.packageName in installedVersions,
                    sandboxVersionCode = installedVersions[app.packageName],
                )
            }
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

    override suspend fun createAppClone(
        packageName: String,
        sourceUserId: Int,
        displayAlias: String?,
    ): AppResult<VirtualApp> {
        calls += RecordedAppCall(SandboxAppOperation.CREATE_CLONE, packageName, sourceUserId)
        val injected = errorInjector.consumeError(SandboxAppOperation.CREATE_CLONE)
        val source = appsState.value.firstOrNull { it.packageName == packageName && it.userId == sourceUserId }
        val existingUsers = appsState.value.filter { it.packageName == packageName }.map { it.userId }.toSet()
        val nextUserId = (1..VirtualApp.MAX_CLONES_PER_PACKAGE).firstOrNull { it !in existingUsers }
        return when {
            injected != null -> AppResult.Failure(injected)

            source == null -> AppResult.Failure(
                EngineError.Package(
                    packageName = packageName,
                    code = "ENG_PKG_NOT_FOUND",
                    message = "Source app $packageName is not installed for user $sourceUserId",
                ),
            )

            nextUserId == null -> AppResult.Failure(
                AppError.Validation(
                    field = "userId",
                    code = "APP_VALID_CLONE_LIMIT",
                    message = "Clone limit reached for $packageName",
                ),
            )

            else -> {
                val clone = source.copy(
                    userId = nextUserId,
                    isRunning = false,
                    displayAlias = displayAlias?.trim()?.ifBlank { null },
                )
                appsState.update { current -> current + clone }
                AppResult.Success(clone)
            }
        }
    }

    override suspend fun renameApp(packageName: String, userId: Int, displayAlias: String?): AppResult<VirtualApp> {
        calls += RecordedAppCall(SandboxAppOperation.RENAME_APP, packageName, userId)
        errorInjector.consumeError(SandboxAppOperation.RENAME_APP)?.let { return AppResult.Failure(it) }
        val existing = appsState.value.firstOrNull { it.packageName == packageName && it.userId == userId }
            ?: return AppResult.Failure(
                EngineError.Package(
                    packageName = packageName,
                    code = "ENG_PKG_NOT_FOUND",
                    message = "App $packageName is not installed for user $userId",
                ),
            )
        val updated = existing.copy(displayAlias = displayAlias?.trim()?.ifBlank { null })
        appsState.update { list ->
            list.map { if (it.packageName == packageName && it.userId == userId) updated else it }
        }
        return AppResult.Success(updated)
    }

    override suspend fun exportAppDataBackup(
        packageName: String,
        userId: Int,
        outputZipPath: String,
        onProgress: (Float) -> Unit,
    ): AppResult<SandboxBackupSummary> {
        calls += RecordedAppCall(SandboxAppOperation.EXPORT_BACKUP, "$packageName->$outputZipPath", userId)
        errorInjector.consumeError(SandboxAppOperation.EXPORT_BACKUP)?.let { return AppResult.Failure(it) }
        if (appsState.value.none { it.packageName == packageName && it.userId == userId }) {
            return AppResult.Failure(
                EngineError.Package(
                    packageName = packageName,
                    code = "ENG_PKG_NOT_FOUND",
                    message = "App $packageName is not installed for user $userId",
                ),
            )
        }
        onProgress(0.5f)
        updateRunningState(packageName, userId, running = false)
        onProgress(1.0f)
        return AppResult.Success(
            SandboxBackupSummary(
                packageName = packageName,
                userId = userId,
                fileCount = 3,
                totalBytes = 4096L,
                exportedAtMs = System.currentTimeMillis(),
            ),
        )
    }

    override suspend fun restoreAppDataBackup(
        packageName: String,
        userId: Int,
        inputZipPath: String,
        onProgress: (Float) -> Unit,
    ): AppResult<SandboxRestoreSummary> {
        calls += RecordedAppCall(SandboxAppOperation.RESTORE_BACKUP, "$packageName<-$inputZipPath", userId)
        errorInjector.consumeError(SandboxAppOperation.RESTORE_BACKUP)?.let { return AppResult.Failure(it) }
        if (appsState.value.none { it.packageName == packageName && it.userId == userId }) {
            return AppResult.Failure(
                EngineError.Package(
                    packageName = packageName,
                    code = "ENG_PKG_NOT_FOUND",
                    message = "App $packageName is not installed for user $userId",
                ),
            )
        }
        onProgress(0.5f)
        updateRunningState(packageName, userId, running = false)
        onProgress(1.0f)
        return AppResult.Success(
            SandboxRestoreSummary(
                packageName = packageName,
                sourceUserId = VirtualApp.DEFAULT_USER_ID,
                targetUserId = userId,
                restoredFileCount = 3,
                restoredBytes = 4096L,
            ),
        )
    }

    override suspend fun launchApp(packageName: String, userId: Int): AppResult<Unit> {
        calls += RecordedAppCall(SandboxAppOperation.LAUNCH, packageName, userId)
        errorInjector.consumeError(SandboxAppOperation.LAUNCH)?.let { return AppResult.Failure(it) }
        return updateRunningState(packageName, userId, running = true)
    }

    override suspend fun launchAppWithProgress(
        packageName: String,
        userId: Int,
        onStageChanged: (LaunchStage) -> Unit,
    ): AppResult<Unit> {
        onStageChanged(LaunchStage.PREPARING_ENVIRONMENT)
        onStageChanged(LaunchStage.PREWARMING_PROCESS)
        onStageChanged(LaunchStage.STARTING_ACTIVITY)
        return launchApp(packageName, userId)
    }

    override suspend fun forceStopApp(packageName: String, userId: Int): AppResult<Unit> {
        calls += RecordedAppCall(SandboxAppOperation.FORCE_STOP, packageName, userId)
        errorInjector.consumeError(SandboxAppOperation.FORCE_STOP)?.let { return AppResult.Failure(it) }
        return updateRunningState(packageName, userId, running = false)
    }

    override suspend fun getAppStorageStats(packageName: String, userId: Int): AppResult<SandboxAppStorageStats> {
        calls += RecordedAppCall(SandboxAppOperation.GET_STORAGE_STATS, packageName, userId)
        errorInjector.consumeError(SandboxAppOperation.GET_STORAGE_STATS)?.let { return AppResult.Failure(it) }
        if (appsState.value.none { it.packageName == packageName && it.userId == userId }) {
            return notInstalledError(packageName, userId)
        }
        val stats = storageStatsMap["$packageName:$userId"]
            ?: SandboxAppStorageStats(packageName = packageName, userId = userId, dataBytes = 0L, cacheBytes = 0L)
        return AppResult.Success(stats)
    }

    override suspend fun clearAppCache(packageName: String, userId: Int): AppResult<SandboxAppStorageStats> {
        calls += RecordedAppCall(SandboxAppOperation.CLEAR_CACHE, packageName, userId)
        errorInjector.consumeError(SandboxAppOperation.CLEAR_CACHE)?.let { return AppResult.Failure(it) }
        if (appsState.value.none { it.packageName == packageName && it.userId == userId }) {
            return notInstalledError(packageName, userId)
        }
        val current = storageStatsMap["$packageName:$userId"]
            ?: SandboxAppStorageStats(packageName = packageName, userId = userId, dataBytes = 0L, cacheBytes = 0L)
        val updated = current.copy(cacheBytes = 0L)
        storageStatsMap["$packageName:$userId"] = updated
        return AppResult.Success(updated)
    }

    override suspend fun clearAppData(packageName: String, userId: Int): AppResult<SandboxAppStorageStats> {
        calls += RecordedAppCall(SandboxAppOperation.CLEAR_DATA, packageName, userId)
        errorInjector.consumeError(SandboxAppOperation.CLEAR_DATA)?.let { return AppResult.Failure(it) }
        if (appsState.value.none { it.packageName == packageName && it.userId == userId }) {
            return notInstalledError(packageName, userId)
        }
        updateRunningState(packageName, userId, running = false)
        val cleared = SandboxAppStorageStats(
            packageName = packageName,
            userId = userId,
            dataBytes = 0L,
            cacheBytes = 0L,
            externalBytes = 0L,
        )
        storageStatsMap["$packageName:$userId"] = cleared
        return AppResult.Success(cleared)
    }

    fun setStorageStats(stats: SandboxAppStorageStats) {
        storageStatsMap["${stats.packageName}:${stats.userId}"] = stats
    }

    private fun notInstalledError(packageName: String, userId: Int): AppResult.Failure = AppResult.Failure(
        EngineError.Package(
            packageName = packageName,
            code = "ENG_PKG_NOT_FOUND",
            message = "App $packageName is not installed for user $userId",
        ),
    )

    override suspend fun uninstallApp(packageName: String, userId: Int): AppResult<Unit> {
        calls += RecordedAppCall(SandboxAppOperation.UNINSTALL, packageName, userId)
        errorInjector.consumeError(SandboxAppOperation.UNINSTALL)?.let { return AppResult.Failure(it) }
        val exists = appsState.value.any { it.packageName == packageName && it.userId == userId }
        return if (!exists) {
            notInstalledError(packageName, userId)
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
        storageStatsMap.clear()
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
