package com.modlab.sandbox.engine.api

import com.modlab.sandbox.core.error.AppResult
import com.modlab.sandbox.core.model.HostInstalledApp
import com.modlab.sandbox.core.model.ManagedProcessSlot
import com.modlab.sandbox.core.model.ModuleDiscoveryFailure
import com.modlab.sandbox.core.model.ModuleHostingMode
import com.modlab.sandbox.core.model.ModuleScope
import com.modlab.sandbox.core.model.SandboxApkPreview
import com.modlab.sandbox.core.model.SandboxAppStorageStats
import com.modlab.sandbox.core.model.SandboxBackupSummary
import com.modlab.sandbox.core.model.SandboxRestoreSummary
import com.modlab.sandbox.core.model.VirtualApp
import com.modlab.sandbox.core.model.XposedLogEntry
import com.modlab.sandbox.core.model.XposedModule
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.emptyFlow

data class EngineHealthSnapshot(
    val isHiddenApiExempted: Boolean,
    val isNativeIoReady: Boolean,
    val isXposedReady: Boolean,
    val isPageSize16KbAligned: Boolean,
    val activeBinderProxyCount: Int,
    val activeSlotCount: Int,
    val nativeIoBackend: String = "LSPLT",
    val xposedLazySkipped: Boolean = false,
    val seccompRawSyscallActive: Boolean = false,
    val seccompTrapCount: Long = 0L,
    val seccompRedirectCount: Long = 0L,
    val seccompProcVirtualizedCount: Long = 0L,
)

enum class LaunchStage(val progress: Float) {
    PREPARING_ENVIRONMENT(0.15f),
    PREWARMING_PROCESS(0.28f),
    MOUNTING_SANDBOX_IO(0.45f),
    LOADING_XPOSED_MODULES(0.62f),
    INITIALIZING_APPLICATION(0.78f),
    STARTING_ACTIVITY(0.92f),
    FIRST_FRAME_RENDERED(1.0f),
}

enum class ModuleVersionChangeKind {
    UPGRADE,
    SAME_VERSION,
    DOWNGRADE,
    UNKNOWN,
}

data class LocalModuleApkPreview(
    val apkPath: String,
    val candidate: XposedModule,
    val targetVersionCode: Long?,
    val existingModule: XposedModule?,
    val existingVersionCode: Long?,
    val isInstalledOnHost: Boolean,
) {
    val versionChangeKind: ModuleVersionChangeKind
        get() = when {
            existingModule == null -> ModuleVersionChangeKind.UNKNOWN

            targetVersionCode != null && existingVersionCode != null -> when {
                targetVersionCode > existingVersionCode -> ModuleVersionChangeKind.UPGRADE
                targetVersionCode < existingVersionCode -> ModuleVersionChangeKind.DOWNGRADE
                else -> ModuleVersionChangeKind.SAME_VERSION
            }

            candidate.versionName.trim() == existingModule.versionName.trim() -> ModuleVersionChangeKind.SAME_VERSION

            else -> ModuleVersionChangeKind.UNKNOWN
        }
}

@Suppress("TooManyFunctions")
interface SandboxAppController {
    fun observeInstalledApps(userId: Int = VirtualApp.DEFAULT_USER_ID): Flow<List<VirtualApp>>

    fun observeAllInstalledApps(): Flow<List<VirtualApp>>

    suspend fun installFromApkPath(apkPath: String, userId: Int = VirtualApp.DEFAULT_USER_ID): AppResult<VirtualApp>

    suspend fun inspectApkForInstall(
        apkPath: String,
        userId: Int = VirtualApp.DEFAULT_USER_ID,
        explicitSplitPaths: List<String> = emptyList(),
    ): AppResult<SandboxApkPreview> = AppResult.Failure(
        com.modlab.sandbox.core.error.EngineError.Package(
            packageName = "",
            code = "ENG_PKG_PREVIEW_UNSUPPORTED",
            message = "APK inspection is not supported by this controller implementation",
        ),
    )

    suspend fun installOrUpdateFromApkPaths(
        apkPath: String,
        userId: Int = VirtualApp.DEFAULT_USER_ID,
        explicitSplitPaths: List<String> = emptyList(),
    ): AppResult<VirtualApp> = installFromApkPath(apkPath, userId)

    suspend fun listHostInstalledApps(
        includeSystemApps: Boolean = false,
        userId: Int = VirtualApp.DEFAULT_USER_ID,
    ): AppResult<List<HostInstalledApp>>

    suspend fun installFromHostPackage(
        packageName: String,
        userId: Int = VirtualApp.DEFAULT_USER_ID,
    ): AppResult<VirtualApp>

    suspend fun createAppClone(
        packageName: String,
        sourceUserId: Int = VirtualApp.DEFAULT_USER_ID,
        displayAlias: String? = null,
    ): AppResult<VirtualApp>

    suspend fun renameApp(
        packageName: String,
        userId: Int = VirtualApp.DEFAULT_USER_ID,
        displayAlias: String?,
    ): AppResult<VirtualApp>

    suspend fun exportAppDataBackup(
        packageName: String,
        userId: Int = VirtualApp.DEFAULT_USER_ID,
        outputZipPath: String,
        onProgress: (Float) -> Unit = {},
    ): AppResult<SandboxBackupSummary>

    suspend fun restoreAppDataBackup(
        packageName: String,
        userId: Int = VirtualApp.DEFAULT_USER_ID,
        inputZipPath: String,
        onProgress: (Float) -> Unit = {},
    ): AppResult<SandboxRestoreSummary>

    suspend fun launchApp(packageName: String, userId: Int = VirtualApp.DEFAULT_USER_ID): AppResult<Unit>

    /**
     * Fast-path resume: if the app's primary process slot is already running and has a live task
     * in Android Recents, brings that existing task straight to front without showing the launch
     * splash or recreating the launcher Activity. Returns `true` when resumed immediately.
     */
    fun tryBringRunningTaskToFront(packageName: String, userId: Int = VirtualApp.DEFAULT_USER_ID): Boolean = false

    suspend fun launchAppWithProgress(
        packageName: String,
        userId: Int = VirtualApp.DEFAULT_USER_ID,
        onStageChanged: (LaunchStage) -> Unit = {},
    ): AppResult<Unit> {
        onStageChanged(LaunchStage.PREPARING_ENVIRONMENT)
        onStageChanged(LaunchStage.STARTING_ACTIVITY)
        return launchApp(packageName, userId)
    }

    fun observeLaunchProgress(packageName: String, userId: Int = VirtualApp.DEFAULT_USER_ID): Flow<LaunchStage> =
        emptyFlow()

    suspend fun forceStopApp(packageName: String, userId: Int = VirtualApp.DEFAULT_USER_ID): AppResult<Unit>

    suspend fun getAppStorageStats(
        packageName: String,
        userId: Int = VirtualApp.DEFAULT_USER_ID,
    ): AppResult<SandboxAppStorageStats>

    suspend fun clearAppCache(
        packageName: String,
        userId: Int = VirtualApp.DEFAULT_USER_ID,
    ): AppResult<SandboxAppStorageStats>

    suspend fun clearAppData(
        packageName: String,
        userId: Int = VirtualApp.DEFAULT_USER_ID,
    ): AppResult<SandboxAppStorageStats>

    suspend fun uninstallApp(packageName: String, userId: Int = VirtualApp.DEFAULT_USER_ID): AppResult<Unit>
}

interface XposedModuleController {
    val discoveryFailures: StateFlow<Map<String, ModuleDiscoveryFailure>>
        get() = EMPTY_DISCOVERY_FAILURES

    fun observeModules(): Flow<List<XposedModule>>

    suspend fun refreshHostModules(): AppResult<List<XposedModule>>

    /**
     * Read-only validation and version-comparison inspection of a local module APK prior to
     * staging or persisting. Returns `null` when separate pre-inspection is unsupported.
     */
    suspend fun inspectLocalModuleApk(apkPath: String): AppResult<LocalModuleApkPreview>? = null

    suspend fun importLocalModule(apkPath: String): AppResult<XposedModule>

    suspend fun setModuleEnabled(packageName: String, enabled: Boolean): AppResult<Unit>

    suspend fun updateScopes(modulePackageName: String, scopes: List<ModuleScope>): AppResult<Unit>

    /**
     * Permanently removes a locally imported Xposed module record, cascades all user scopes,
     * and deletes its staged APK inside the sandbox modules directory. Host-installed modules
     * are rejected with a structured [com.modlab.sandbox.core.error.EngineError.Xposed].
     */
    suspend fun removeLocalModule(packageName: String): AppResult<Unit> = AppResult.Success(Unit)

    /**
     * Attempts host-side `XposedProvider.SendBinder` handshake so a host-installed `libxposed`
     * module manager receives ModLab's [io.github.libxposed.service.IXposedService] directly
     * without being cloned into the sandbox. Returns `Success(true)` when delivered.
     */
    suspend fun deliverHostXposedServiceBinder(modulePackageName: String): AppResult<Boolean> = AppResult.Success(false)

    /** Returns true when [packageName] is currently installed on the host device. */
    suspend fun isHostPackageInstalled(packageName: String): Boolean = false

    /**
     * Updates per-module compatibility options ([hostingMode] and [advertiseSystemCapCompat])
     * persisted independently for [packageName] without affecting other modules.
     */
    suspend fun updateModuleCompatOptions(
        packageName: String,
        hostingMode: ModuleHostingMode,
        advertiseSystemCapCompat: Boolean,
    ): AppResult<Unit> = AppResult.Success(Unit)

    companion object {
        private val EMPTY_DISCOVERY_FAILURES: StateFlow<Map<String, ModuleDiscoveryFailure>> =
            MutableStateFlow<Map<String, ModuleDiscoveryFailure>>(emptyMap()).asStateFlow()
    }
}

interface EngineDiagnosticsProvider {
    val health: StateFlow<EngineHealthSnapshot>

    val xposedLogs: StateFlow<List<XposedLogEntry>>

    val processSlots: StateFlow<List<ManagedProcessSlot>>

    fun clearXposedLogs()

    suspend fun stopSlot(slotIndex: Int): AppResult<Unit>

    suspend fun stopAllActiveSlots(): AppResult<Int>

    suspend fun exportDiagnosticJson(): AppResult<String>

    suspend fun exportLaunchCrashReport(packageName: String? = null, userId: Int? = null): AppResult<String> =
        exportDiagnosticJson()
}
