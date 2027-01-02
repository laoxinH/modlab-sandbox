package com.modlab.sandbox.feature.modules

import androidx.compose.runtime.Immutable
import com.modlab.sandbox.core.error.ModLabError
import com.modlab.sandbox.core.model.IconBadgePolicy
import com.modlab.sandbox.core.model.ModuleDiscoveryFailure
import com.modlab.sandbox.core.model.ModuleSource
import com.modlab.sandbox.core.model.VirtualApp
import com.modlab.sandbox.core.model.XposedModule
import com.modlab.sandbox.engine.api.LocalModuleApkPreview
import kotlinx.serialization.Serializable

/**
 * Type-safe navigation destination marker for the Xposed Modules feature.
 */
@Serializable
data object ModulesDestination

enum class ModuleSourceFilter {
    ALL,
    HOST_INSTALLED,
    LOCAL_IMPORTED,
}

enum class ModuleStatusFilter {
    ENABLED,
    DISABLED,
}

@Immutable
data class ModulesEmptyStateModel(
    val hasAnyModules: Boolean,
    val isSearchActive: Boolean,
    val statusFilter: ModuleStatusFilter?,
    val enabledCountInSource: Int,
    val disabledCountInSource: Int,
    val isRefreshingHost: Boolean,
    val isImporting: Boolean,
)

@Immutable
sealed interface ModulesSnackbar {
    data class Info(val message: String) : ModulesSnackbar

    data class RecoverableError(val error: ModLabError) : ModulesSnackbar
}

@Immutable
data class ScopeTargetKey(val targetPackageName: String, val userId: Int = VirtualApp.DEFAULT_USER_ID)

@Immutable
data class ScopeEditorState(
    val module: XposedModule,
    val selectedTargets: Set<ScopeTargetKey> = emptySet(),
    val searchQuery: String = "",
    val isLoadingScopes: Boolean = false,
    val isSaving: Boolean = false,
) {
    val isSearchActive: Boolean
        get() = searchQuery.isNotBlank()

    fun filterApps(installedApps: List<VirtualApp>): List<VirtualApp> {
        val needle = searchQuery.trim()
        if (needle.isEmpty()) return installedApps
        return installedApps.filter { app ->
            app.label.contains(needle, ignoreCase = true) ||
                app.packageName.contains(needle, ignoreCase = true) ||
                app.displayAlias.orEmpty().contains(needle, ignoreCase = true)
        }
    }
}

enum class LocalModuleImportPromptKind {
    HOST_DIRECT_DUPLICATE,
    HOST_SAME_UID_SAME_VERSION,
    HOST_SAME_UID_UPDATE,
    LOCAL_UPDATE,
}

@Immutable
data class PendingLocalModuleImportState(val kind: LocalModuleImportPromptKind, val preview: LocalModuleApkPreview)

@Immutable
data class ModuleImportErrorState(val title: String, val message: String, val errorCode: String)

@Immutable
data class ModulesUiState(
    val isLoading: Boolean = true,
    val isRefreshingHost: Boolean = false,
    val isImporting: Boolean = false,
    val modules: List<XposedModule> = emptyList(),
    val installedApps: List<VirtualApp> = emptyList(),
    val sourceFilter: ModuleSourceFilter = ModuleSourceFilter.ALL,
    val statusFilter: ModuleStatusFilter? = null,
    val searchQuery: String = "",
    val iconBadgePolicy: IconBadgePolicy = IconBadgePolicy(),
    val busyModules: Set<String> = emptySet(),
    val scopeCounts: Map<String, Int> = emptyMap(),
    val discoveryFailures: Map<String, ModuleDiscoveryFailure> = emptyMap(),
    val inspectedFailure: ModuleDiscoveryFailure? = null,
    val scopeEditor: ScopeEditorState? = null,
    val compatSheetModulePackage: String? = null,
    val pendingRemoveLocalModule: XposedModule? = null,
    val pendingLocalModuleImport: PendingLocalModuleImportState? = null,
    val importErrorDialog: ModuleImportErrorState? = null,
    val bannerError: ModLabError? = null,
    val snackbar: ModulesSnackbar? = null,
) {
    val compatSheetModule: XposedModule?
        get() = compatSheetModulePackage?.let { pkg -> modules.firstOrNull { it.packageName == pkg } }
    val isSearchActive: Boolean
        get() = searchQuery.isNotBlank()

    val hostModules: List<XposedModule>
        get() = modules.filter { it.source == ModuleSource.HOST_INSTALLED }

    val localModules: List<XposedModule>
        get() = modules.filter { it.source == ModuleSource.LOCAL_IMPORTED }

    val sourceFilteredModules: List<XposedModule>
        get() = when (sourceFilter) {
            ModuleSourceFilter.ALL -> modules
            ModuleSourceFilter.HOST_INSTALLED -> hostModules
            ModuleSourceFilter.LOCAL_IMPORTED -> localModules
        }

    val sourceEnabledCount: Int
        get() = sourceFilteredModules.count { it.isEnabled }

    val sourceDisabledCount: Int
        get() = sourceFilteredModules.count { !it.isEnabled }

    val visibleModules: List<XposedModule>
        get() {
            val activeStatus = statusFilter
            val scoped = if (isSearchActive || activeStatus == null) {
                sourceFilteredModules
            } else {
                sourceFilteredModules.filter { it.matchesStatusFilter(activeStatus) }
            }
            return scoped.filterMatchesQuery(searchQuery)
        }

    val visibleHostModules: List<XposedModule>
        get() = visibleModules.filter { it.source == ModuleSource.HOST_INSTALLED }

    val visibleLocalModules: List<XposedModule>
        get() = visibleModules.filter { it.source == ModuleSource.LOCAL_IMPORTED }

    val hasVisibleModules: Boolean
        get() = visibleModules.isNotEmpty()

    val enabledCount: Int
        get() = modules.count { it.isEnabled }

    val sandboxInstalledPackages: Set<String>
        get() = installedApps.mapTo(linkedSetOf()) { it.packageName }

    val knownModulePackages: Set<String>
        get() = modules.mapTo(linkedSetOf()) { it.packageName }

    val scopeTargetApps: List<VirtualApp>
        get() = installedApps.filterNot { it.packageName in knownModulePackages }

    fun findSandboxApp(packageName: String): VirtualApp? =
        installedApps.firstOrNull { it.packageName == packageName && it.userId == VirtualApp.DEFAULT_USER_ID }
            ?: installedApps.firstOrNull { it.packageName == packageName }
}

private fun XposedModule.matchesStatusFilter(statusFilter: ModuleStatusFilter): Boolean = when (statusFilter) {
    ModuleStatusFilter.ENABLED -> isEnabled
    ModuleStatusFilter.DISABLED -> !isEnabled
}

private fun List<XposedModule>.filterMatchesQuery(query: String): List<XposedModule> {
    val needle = query.trim()
    if (needle.isEmpty()) return this
    return filter { module ->
        module.name.contains(needle, ignoreCase = true) ||
            module.packageName.contains(needle, ignoreCase = true)
    }
}

sealed interface ModulesUiEvent {
    sealed interface ScopeEvent : ModulesUiEvent

    sealed interface CompatEvent : ModulesUiEvent

    sealed interface LocalImportEvent : ModulesUiEvent

    data object RefreshHostModules : ModulesUiEvent

    data object SilentResumeSyncHostModules : ModulesUiEvent

    data class InspectDiscoveryFailure(val failure: ModuleDiscoveryFailure) : ModulesUiEvent

    data object DismissDiscoveryFailureDialog : ModulesUiEvent

    data class ImportLocalModulePath(val apkPath: String) : LocalImportEvent

    data class ImportFailed(val error: ModLabError) : LocalImportEvent

    data class ToggleModuleEnabled(val packageName: String, val enabled: Boolean) : ModulesUiEvent

    data class ImportModuleToSandbox(val module: XposedModule) : ModulesUiEvent

    data class RemoveModuleFromSandbox(val module: XposedModule) : ModulesUiEvent

    data class RequestRemoveLocalModule(val module: XposedModule) : LocalImportEvent

    data object DismissRemoveLocalModuleDialog : LocalImportEvent

    data object ConfirmRemoveLocalModule : LocalImportEvent

    data object DismissPendingLocalModuleImport : LocalImportEvent

    data object OpenCompatForPendingLocalModuleImport : LocalImportEvent

    data object ConfirmPendingLocalModuleImport : LocalImportEvent

    data object DismissImportErrorDialog : LocalImportEvent

    data class SelectSourceFilter(val filter: ModuleSourceFilter) : ModulesUiEvent

    data class ToggleStatusFilter(val filter: ModuleStatusFilter) : ModulesUiEvent

    data class SelectStatusFilter(val filter: ModuleStatusFilter?) : ModulesUiEvent

    data class UpdateSearchQuery(val query: String) : ModulesUiEvent

    data class OpenScopeEditor(val module: XposedModule) : ScopeEvent

    data class UpdateScopeSearchQuery(val query: String) : ScopeEvent

    data class ToggleScopeTarget(val target: ScopeTargetKey) : ScopeEvent

    data object SelectAllScopeTargets : ScopeEvent

    data object ClearAllScopeTargets : ScopeEvent

    data object ApplyRecommendedScopes : ScopeEvent

    data object SaveScopes : ScopeEvent

    data object DismissScopeEditor : ScopeEvent

    data class OpenCompatSheet(val module: XposedModule) : CompatEvent

    data object DismissCompatSheet : CompatEvent

    data class SetSandboxSameUidHosting(val module: XposedModule, val enabled: Boolean) : CompatEvent

    data class SetSystemCapCompat(val module: XposedModule, val enabled: Boolean) : CompatEvent

    data class ShowInfoMessage(val message: String) : ModulesUiEvent

    data object DismissErrorBanner : ModulesUiEvent

    data object DismissSnackbar : ModulesUiEvent
}
