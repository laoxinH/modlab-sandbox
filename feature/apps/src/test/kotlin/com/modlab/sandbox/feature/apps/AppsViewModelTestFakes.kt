package com.modlab.sandbox.feature.apps

import com.modlab.sandbox.core.data.preferences.ThemeMode
import com.modlab.sandbox.core.data.preferences.UserPreferences
import com.modlab.sandbox.core.data.repository.UserPreferencesRepository
import com.modlab.sandbox.core.error.AppResult
import com.modlab.sandbox.core.model.HostInstalledApp
import com.modlab.sandbox.core.model.IconBadgePolicy
import com.modlab.sandbox.core.model.IconBadgePosition
import com.modlab.sandbox.core.model.IconBadgeStyle
import com.modlab.sandbox.core.model.SharedPublicDirectory
import com.modlab.sandbox.core.model.StealthPolicy
import com.modlab.sandbox.core.model.VirtualApp
import com.modlab.sandbox.engine.api.SandboxAppController
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flow

internal class FakeAppsPreferencesRepository(initial: UserPreferences = UserPreferences()) : UserPreferencesRepository {
    private val mutableFlow = MutableStateFlow<AppResult<UserPreferences>>(AppResult.Success(initial))
    private var current = initial

    fun emitIconBadgePolicy(policy: IconBadgePolicy) {
        current = current.copy(iconBadgePolicy = policy)
        mutableFlow.value = AppResult.Success(current)
    }

    override fun observePreferences(): Flow<AppResult<UserPreferences>> = mutableFlow.asStateFlow()

    override suspend fun setThemeMode(mode: ThemeMode): AppResult<Unit> = AppResult.Success(Unit)

    override suspend fun setDynamicColorEnabled(enabled: Boolean): AppResult<Unit> = AppResult.Success(Unit)

    override suspend fun setXposedEnabled(enabled: Boolean): AppResult<Unit> = AppResult.Success(Unit)

    override suspend fun setXposedDebugLogEnabled(enabled: Boolean): AppResult<Unit> = AppResult.Success(Unit)

    override suspend fun setNativeIoEnabled(enabled: Boolean): AppResult<Unit> = AppResult.Success(Unit)

    override suspend fun setNativeIoDebugLogEnabled(enabled: Boolean): AppResult<Unit> = AppResult.Success(Unit)

    override suspend fun setSharedPublicDirectoryEnabled(
        directory: SharedPublicDirectory,
        enabled: Boolean,
    ): AppResult<Unit> = AppResult.Success(Unit)

    override suspend fun setStealthPolicy(policy: StealthPolicy): AppResult<Unit> = AppResult.Success(Unit)

    override suspend fun setIconBadgePolicy(policy: IconBadgePolicy): AppResult<Unit> {
        emitIconBadgePolicy(policy)
        return AppResult.Success(Unit)
    }

    override suspend fun setShowSandboxIconBadge(enabled: Boolean): AppResult<Unit> {
        emitIconBadgePolicy(current.iconBadgePolicy.copy(enabled = enabled))
        return AppResult.Success(Unit)
    }

    override suspend fun setSandboxIconBadgePosition(position: IconBadgePosition): AppResult<Unit> {
        emitIconBadgePolicy(current.iconBadgePolicy.copy(position = position))
        return AppResult.Success(Unit)
    }

    override suspend fun setSandboxIconBadgeStyle(style: IconBadgeStyle): AppResult<Unit> {
        emitIconBadgePolicy(current.iconBadgePolicy.copy(style = style))
        return AppResult.Success(Unit)
    }

    override suspend fun setShowModulesInAppList(show: Boolean): AppResult<Unit> {
        current = current.copy(showModulesInAppList = show)
        mutableFlow.value = AppResult.Success(current)
        return AppResult.Success(Unit)
    }

    override suspend fun resetToDefaults(): AppResult<Unit> {
        current = UserPreferences()
        mutableFlow.value = AppResult.Success(current)
        return AppResult.Success(Unit)
    }
}

internal class FailingObserveAppsController : SandboxAppController {
    override fun observeInstalledApps(userId: Int): Flow<List<VirtualApp>> = flow {
        throw IllegalStateException("sandbox database offline")
    }

    override fun observeAllInstalledApps(): Flow<List<VirtualApp>> = flow {
        throw IllegalStateException("sandbox database offline")
    }

    override suspend fun installFromApkPath(apkPath: String, userId: Int) = error("unused")

    override suspend fun listHostInstalledApps(includeSystemApps: Boolean, userId: Int) = error("unused")

    override suspend fun installFromHostPackage(packageName: String, userId: Int) = error("unused")

    override suspend fun createAppClone(packageName: String, sourceUserId: Int, displayAlias: String?) = error("unused")

    override suspend fun renameApp(packageName: String, userId: Int, displayAlias: String?) = error("unused")

    override suspend fun exportAppDataBackup(
        packageName: String,
        userId: Int,
        outputZipPath: String,
        onProgress: (Float) -> Unit,
    ) = error("unused")

    override suspend fun restoreAppDataBackup(
        packageName: String,
        userId: Int,
        inputZipPath: String,
        onProgress: (Float) -> Unit,
    ) = error("unused")

    override suspend fun launchApp(packageName: String, userId: Int) = error("unused")

    override suspend fun forceStopApp(packageName: String, userId: Int) = error("unused")

    override suspend fun getAppStorageStats(packageName: String, userId: Int) = error("unused")

    override suspend fun clearAppCache(packageName: String, userId: Int) = error("unused")

    override suspend fun clearAppData(packageName: String, userId: Int) = error("unused")

    override suspend fun uninstallApp(packageName: String, userId: Int) = error("unused")
}

internal fun sampleHostApps(): List<HostInstalledApp> = listOf(
    HostInstalledApp(
        packageName = "io.github.vvb2060.keyattestation",
        label = "Key Attestation",
        versionName = "1.8.4",
        versionCode = 184L,
        sourceApkPath = "/data/app/key/base.apk",
    ),
    HostInstalledApp(
        packageName = "ru.zdevs.zarchiver.pro",
        label = "ZArchiver Pro",
        versionName = "1.0.10",
        versionCode = 1010L,
        sourceApkPath = "/data/app/zarchiver/base.apk",
        splitApkPaths = listOf("/data/app/zarchiver/split_config.arm64_v8a.apk"),
    ),
    HostInstalledApp(
        packageName = "com.android.settings",
        label = "Settings",
        versionName = "17",
        versionCode = 37L,
        sourceApkPath = "/system/priv-app/Settings/Settings.apk",
        isSystemApp = true,
    ),
)
