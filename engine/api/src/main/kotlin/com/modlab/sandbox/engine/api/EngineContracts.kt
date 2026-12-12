package com.modlab.sandbox.engine.api

import com.modlab.sandbox.core.error.AppResult
import com.modlab.sandbox.core.model.HostInstalledApp
import com.modlab.sandbox.core.model.ModuleScope
import com.modlab.sandbox.core.model.SandboxBackupSummary
import com.modlab.sandbox.core.model.SandboxRestoreSummary
import com.modlab.sandbox.core.model.VirtualApp
import com.modlab.sandbox.core.model.XposedModule
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow

data class EngineHealthSnapshot(
    val isHiddenApiExempted: Boolean,
    val isNativeIoReady: Boolean,
    val isXposedReady: Boolean,
    val isPageSize16KbAligned: Boolean,
    val activeBinderProxyCount: Int,
    val activeSlotCount: Int,
    val nativeIoBackend: String = "LSPLT",
    val xposedLazySkipped: Boolean = false,
)

interface SandboxAppController {
    fun observeInstalledApps(userId: Int = VirtualApp.DEFAULT_USER_ID): Flow<List<VirtualApp>>

    fun observeAllInstalledApps(): Flow<List<VirtualApp>>

    suspend fun installFromApkPath(apkPath: String, userId: Int = VirtualApp.DEFAULT_USER_ID): AppResult<VirtualApp>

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

    suspend fun forceStopApp(packageName: String, userId: Int = VirtualApp.DEFAULT_USER_ID): AppResult<Unit>

    suspend fun uninstallApp(packageName: String, userId: Int = VirtualApp.DEFAULT_USER_ID): AppResult<Unit>
}

interface XposedModuleController {
    fun observeModules(): Flow<List<XposedModule>>

    suspend fun refreshHostModules(): AppResult<List<XposedModule>>

    suspend fun importLocalModule(apkPath: String): AppResult<XposedModule>

    suspend fun setModuleEnabled(packageName: String, enabled: Boolean): AppResult<Unit>

    suspend fun updateScopes(modulePackageName: String, scopes: List<ModuleScope>): AppResult<Unit>
}

interface EngineDiagnosticsProvider {
    val health: StateFlow<EngineHealthSnapshot>

    suspend fun exportDiagnosticJson(): AppResult<String>
}
