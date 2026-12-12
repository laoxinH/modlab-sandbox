package com.modlab.sandbox.feature.modules

import androidx.compose.runtime.Immutable
import com.modlab.sandbox.core.error.ModLabError
import com.modlab.sandbox.core.model.ModuleSource
import com.modlab.sandbox.core.model.VirtualApp
import com.modlab.sandbox.core.model.XposedModule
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
    val isLoadingScopes: Boolean = false,
    val isSaving: Boolean = false,
)

@Immutable
data class ModulesUiState(
    val isLoading: Boolean = true,
    val isRefreshingHost: Boolean = false,
    val isImporting: Boolean = false,
    val modules: List<XposedModule> = emptyList(),
    val installedApps: List<VirtualApp> = emptyList(),
    val sourceFilter: ModuleSourceFilter = ModuleSourceFilter.ALL,
    val busyModules: Set<String> = emptySet(),
    val scopeCounts: Map<String, Int> = emptyMap(),
    val scopeEditor: ScopeEditorState? = null,
    val bannerError: ModLabError? = null,
    val snackbar: ModulesSnackbar? = null,
) {
    val hostModules: List<XposedModule>
        get() = modules.filter { it.source == ModuleSource.HOST_INSTALLED }

    val localModules: List<XposedModule>
        get() = modules.filter { it.source == ModuleSource.LOCAL_IMPORTED }

    val visibleHostModules: List<XposedModule>
        get() = when (sourceFilter) {
            ModuleSourceFilter.ALL,
            ModuleSourceFilter.HOST_INSTALLED,
            -> hostModules

            ModuleSourceFilter.LOCAL_IMPORTED -> emptyList()
        }

    val visibleLocalModules: List<XposedModule>
        get() = when (sourceFilter) {
            ModuleSourceFilter.ALL,
            ModuleSourceFilter.LOCAL_IMPORTED,
            -> localModules

            ModuleSourceFilter.HOST_INSTALLED -> emptyList()
        }

    val hasVisibleModules: Boolean
        get() = visibleHostModules.isNotEmpty() || visibleLocalModules.isNotEmpty()

    val enabledCount: Int
        get() = modules.count { it.isEnabled }
}

sealed interface ModulesUiEvent {
    sealed interface ScopeEvent : ModulesUiEvent

    data object RefreshHostModules : ModulesUiEvent

    data class ImportLocalModulePath(val apkPath: String) : ModulesUiEvent

    data class ImportFailed(val error: ModLabError) : ModulesUiEvent

    data class ToggleModuleEnabled(val packageName: String, val enabled: Boolean) : ModulesUiEvent

    data class SelectSourceFilter(val filter: ModuleSourceFilter) : ModulesUiEvent

    data class OpenScopeEditor(val module: XposedModule) : ScopeEvent

    data class ToggleScopeTarget(val target: ScopeTargetKey) : ScopeEvent

    data object SelectAllScopeTargets : ScopeEvent

    data object ClearAllScopeTargets : ScopeEvent

    data object SaveScopes : ScopeEvent

    data object DismissScopeEditor : ScopeEvent

    data object DismissErrorBanner : ModulesUiEvent

    data object DismissSnackbar : ModulesUiEvent
}
