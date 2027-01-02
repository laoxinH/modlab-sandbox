package com.modlab.sandbox.feature.apps

import androidx.compose.runtime.Immutable
import com.modlab.sandbox.core.error.AppResult
import com.modlab.sandbox.core.error.ModLabError
import com.modlab.sandbox.core.model.ApkSignatureStatus
import com.modlab.sandbox.core.model.AppStealthMode
import com.modlab.sandbox.core.model.AppStealthPolicyOverride
import com.modlab.sandbox.core.model.HostInstalledApp
import com.modlab.sandbox.core.model.IconBadgePolicy
import com.modlab.sandbox.core.model.SandboxAppStorageStats
import com.modlab.sandbox.core.model.StealthPolicy
import com.modlab.sandbox.core.model.VirtualApp
import kotlinx.serialization.Serializable

/**
 * Type-safe navigation destination marker for the Sandbox Apps feature.
 */
@Serializable
data object AppsDestination

enum class AppFilter {
    ALL,
    RUNNING,
    STOPPED,
}

@Immutable
sealed interface AppsSnackbar {
    data class Info(val message: String) : AppsSnackbar

    data class RecoverableError(val error: ModLabError) : AppsSnackbar
}

@Immutable
data class HostImportPickerState(
    val isOpen: Boolean = false,
    val isLoading: Boolean = false,
    val apps: List<HostInstalledApp> = emptyList(),
    val searchQuery: String = "",
    val includeSystemApps: Boolean = false,
    val importingPackageName: String? = null,
    val error: ModLabError? = null,
) {
    val filteredApps: List<HostInstalledApp>
        get() {
            val query = searchQuery.trim()
            return if (query.isEmpty()) {
                apps
            } else {
                apps.filter { app ->
                    app.label.contains(query, ignoreCase = true) ||
                        app.packageName.contains(query, ignoreCase = true)
                }
            }
        }
}

@Immutable
data class BackupProgressState(val app: VirtualApp, val isRestore: Boolean, val progress: Float = 0f)

@Immutable
data class AppStorageDialogState(
    val app: VirtualApp,
    val isLoading: Boolean = true,
    val isClearingCache: Boolean = false,
    val isClearingData: Boolean = false,
    val confirmClearData: Boolean = false,
    val stats: SandboxAppStorageStats? = null,
    val error: ModLabError? = null,
) {
    val isBusy: Boolean
        get() = isLoading || isClearingCache || isClearingData
}

@Immutable
data class AppStealthSheetState(
    val app: VirtualApp,
    val mode: AppStealthMode = AppStealthMode.FOLLOW_GLOBAL,
    val customPolicy: StealthPolicy = StealthPolicy(),
    val globalPolicy: StealthPolicy = StealthPolicy(),
    val isSaving: Boolean = false,
)

@Immutable
sealed interface ManualUpdateSource {
    data class ApkFile(val apkPath: String) : ManualUpdateSource

    data class HostPackage(val packageName: String) : ManualUpdateSource
}

@Immutable
enum class ManualUpdateChangeKind {
    UPGRADE,
    SAME_VERSION,
    DOWNGRADE,
}

@Immutable
data class PendingManualUpdateState(
    val source: ManualUpdateSource,
    val packageName: String,
    val label: String,
    val targetVersionName: String,
    val targetVersionCode: Long,
    val instances: List<VirtualApp>,
    val selectedUserIds: Set<Int> = instances.mapTo(linkedSetOf()) { it.userId },
    val isDowngrade: Boolean = false,
    val isSignatureMismatched: Boolean = false,
    val signatureStatus: ApkSignatureStatus? = null,
    val isUpdating: Boolean = false,
) {
    val isMultiInstance: Boolean
        get() = instances.size > 1

    val allSelected: Boolean
        get() = instances.isNotEmpty() && selectedUserIds.size == instances.size

    fun changeKindFor(instance: VirtualApp): ManualUpdateChangeKind = when {
        targetVersionCode > instance.versionCode -> ManualUpdateChangeKind.UPGRADE
        targetVersionCode < instance.versionCode -> ManualUpdateChangeKind.DOWNGRADE
        else -> ManualUpdateChangeKind.SAME_VERSION
    }
}

@Immutable
data class PendingModuleRedirectState(
    val packageName: String,
    val label: String,
    val alreadyRecognizedInModules: Boolean = true,
)

@Immutable
data class AppsUiState(
    val isLoading: Boolean = true,
    val isImporting: Boolean = false,
    val isImportSourceSheetOpen: Boolean = false,
    val hostPicker: HostImportPickerState = HostImportPickerState(),
    val apps: List<VirtualApp> = emptyList(),
    val xposedModulePackages: Set<String> = emptySet(),
    val showModulesInAppList: Boolean = false,
    val globalStealthPolicy: StealthPolicy = StealthPolicy(),
    val customStealthOverrides: Map<String, AppStealthPolicyOverride> = emptyMap(),
    val filter: AppFilter = AppFilter.ALL,
    val searchQuery: String = "",
    val iconBadgePolicy: IconBadgePolicy = IconBadgePolicy(),
    val busyInstances: Set<String> = emptySet(),
    val pendingUninstallApp: VirtualApp? = null,
    val pendingCloneSourceApp: VirtualApp? = null,
    val pendingRenameApp: VirtualApp? = null,
    val pendingRestoreConfirmApp: VirtualApp? = null,
    val pendingManualUpdate: PendingManualUpdateState? = null,
    val pendingModuleRedirect: PendingModuleRedirectState? = null,
    val backupProgress: BackupProgressState? = null,
    val storageDialog: AppStorageDialogState? = null,
    val stealthSheet: AppStealthSheetState? = null,
    val bannerError: ModLabError? = null,
    val snackbar: AppsSnackbar? = null,
) {
    val sandboxedModuleCount: Int
        get() = apps.count { it.packageName in xposedModulePackages }

    val visibleBaseApps: List<VirtualApp>
        get() = if (showModulesInAppList) {
            apps
        } else {
            apps.filterNot { it.packageName in xposedModulePackages }
        }

    val visibleAppCount: Int
        get() = visibleBaseApps.size

    val runningApps: List<VirtualApp>
        get() = visibleBaseApps.filter { it.isRunning }

    val stoppedApps: List<VirtualApp>
        get() = visibleBaseApps.filterNot { it.isRunning }

    val isSearchActive: Boolean
        get() = searchQuery.isNotBlank()

    val filteredApps: List<VirtualApp>
        get() {
            val byFilter = when (filter) {
                AppFilter.ALL -> visibleBaseApps
                AppFilter.RUNNING -> runningApps
                AppFilter.STOPPED -> stoppedApps
            }
            val query = searchQuery.trim()
            return if (query.isEmpty()) {
                byFilter
            } else {
                byFilter.filter { app ->
                    app.label.contains(query, ignoreCase = true) ||
                        app.displayAlias.orEmpty().contains(query, ignoreCase = true) ||
                        app.packageName.contains(query, ignoreCase = true)
                }
            }
        }

    val runningCount: Int
        get() = runningApps.size

    val stoppedCount: Int
        get() = stoppedApps.size
}

sealed interface AppsUiEvent {
    data object OpenImportSourceChooser : AppsUiEvent

    data object DismissImportSourceChooser : AppsUiEvent

    data object OpenHostAppPicker : AppsUiEvent

    data object DismissHostAppPicker : AppsUiEvent

    data class UpdateHostSearchQuery(val query: String) : AppsUiEvent

    data class ToggleIncludeSystemApps(val include: Boolean) : AppsUiEvent

    data class ImportHostPackage(val packageName: String) : AppsUiEvent

    data class ImportApkPath(val apkPath: String) : AppsUiEvent

    data class ToggleManualUpdateTarget(val userId: Int) : AppsUiEvent

    data class ToggleAllManualUpdateTargets(val selectAll: Boolean) : AppsUiEvent

    data object ConfirmManualUpdate : AppsUiEvent

    data object DismissManualUpdate : AppsUiEvent

    data object DismissModuleRedirect : AppsUiEvent

    data class ImportFailed(val error: ModLabError) : AppsUiEvent

    data class LaunchApp(val packageName: String, val userId: Int = VirtualApp.DEFAULT_USER_ID) : AppsUiEvent

    data class ForceStopApp(val packageName: String, val userId: Int = VirtualApp.DEFAULT_USER_ID) : AppsUiEvent

    data class RequestCreateClone(val app: VirtualApp) : AppsUiEvent

    data object CancelCreateClone : AppsUiEvent

    data class ConfirmCreateClone(val displayAlias: String? = null) : AppsUiEvent

    data class RequestRenameApp(val app: VirtualApp) : AppsUiEvent

    data object CancelRenameApp : AppsUiEvent

    data class ConfirmRenameApp(val displayAlias: String?) : AppsUiEvent

    data class RequestRestoreBackup(val app: VirtualApp) : AppsUiEvent

    data object CancelRestoreBackup : AppsUiEvent

    data class ExportAppData(
        val app: VirtualApp,
        val outputZipPath: String,
        val onArchiveReady: (suspend () -> AppResult<Unit>)? = null,
    ) : AppsUiEvent

    data class RestoreAppData(val app: VirtualApp, val inputZipPath: String, val deleteAfterRestore: Boolean = false) :
        AppsUiEvent

    data class ExportLaunchCrashLog(val app: VirtualApp, val onReportReady: suspend (String) -> AppResult<Unit>) :
        AppsUiEvent

    sealed interface StorageEvent : AppsUiEvent

    data class OpenStorageDialog(val app: VirtualApp) : StorageEvent

    data object DismissStorageDialog : StorageEvent

    data object ClearAppCache : StorageEvent

    data object RequestClearAppData : StorageEvent

    data object CancelClearAppData : StorageEvent

    data object ConfirmClearAppData : StorageEvent

    sealed interface StealthEvent : AppsUiEvent

    data class OpenStealthPolicySheet(val app: VirtualApp) : StealthEvent

    data object DismissStealthPolicySheet : StealthEvent

    data class SelectAppStealthMode(val mode: AppStealthMode) : StealthEvent

    data class UpdateAppStealthPolicy(val transform: (StealthPolicy) -> StealthPolicy) : StealthEvent

    data class RequestUninstall(val app: VirtualApp) : AppsUiEvent

    data object CancelUninstall : AppsUiEvent

    data object ConfirmUninstall : AppsUiEvent

    data class SelectFilter(val filter: AppFilter) : AppsUiEvent

    data class UpdateSearchQuery(val query: String) : AppsUiEvent

    data class ToggleShowModulesInAppList(val show: Boolean) : AppsUiEvent

    data object DismissErrorBanner : AppsUiEvent

    data object DismissSnackbar : AppsUiEvent
}
