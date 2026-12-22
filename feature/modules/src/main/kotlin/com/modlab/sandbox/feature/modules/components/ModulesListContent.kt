package com.modlab.sandbox.feature.modules.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FloatingToolbarDefaults
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import com.modlab.sandbox.core.designsystem.components.ModLabErrorBanner
import com.modlab.sandbox.core.designsystem.components.ModLabSearchBar
import com.modlab.sandbox.core.designsystem.theme.ModLabSpacing
import com.modlab.sandbox.core.model.XposedModule
import com.modlab.sandbox.feature.modules.ModuleSourceFilter
import com.modlab.sandbox.feature.modules.ModulesUiEvent
import com.modlab.sandbox.feature.modules.ModulesUiState

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun ModulesListContent(
    uiState: ModulesUiState,
    onEvent: (ModulesUiEvent) -> Unit,
    onRequestImportLocalApk: () -> Unit,
    onNavigateToDiagnostics: () -> Unit,
    modifier: Modifier = Modifier,
    onOpenModuleLogs: (String) -> Unit = {},
    onOpenModuleSettings: (XposedModule) -> Unit = {},
) {
    val bottomClearance = FloatingToolbarDefaults.ContainerSize +
        FloatingToolbarDefaults.ScreenOffset +
        ModLabSpacing.Large

    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(
            start = ModLabSpacing.Medium,
            top = ModLabSpacing.Medium,
            end = ModLabSpacing.Medium,
            bottom = bottomClearance,
        ),
        verticalArrangement = Arrangement.spacedBy(ListItemDefaults.SegmentedGap),
    ) {
        item(key = "modules_error_banner") {
            ModulesErrorBannerSlot(
                uiState = uiState,
                onNavigateToDiagnostics = onNavigateToDiagnostics,
                onDismiss = { onEvent(ModulesUiEvent.DismissErrorBanner) },
            )
        }
        item(key = "modules_search_bar") {
            ModLabSearchBar(
                query = uiState.searchQuery,
                onQueryChange = { onEvent(ModulesUiEvent.UpdateSearchQuery(it)) },
                placeholder = "搜索模块名称或包名",
                modifier = Modifier.padding(bottom = ModLabSpacing.Small),
            )
        }
        item(key = "modules_filter_bar") {
            ModulesFilterBar(
                selectedFilter = uiState.sourceFilter,
                totalCount = uiState.modules.size,
                hostCount = uiState.hostModules.size,
                localCount = uiState.localModules.size,
                onSelectFilter = { onEvent(ModulesUiEvent.SelectSourceFilter(it)) },
                modifier = Modifier.padding(bottom = ModLabSpacing.Small),
            )
        }
        if (!uiState.hasVisibleModules) {
            item(key = "modules_empty_state") {
                ModulesEmptyState(
                    isFiltered = uiState.modules.isNotEmpty(),
                    isSearchActive = uiState.isSearchActive,
                    isRefreshingHost = uiState.isRefreshingHost,
                    isImporting = uiState.isImporting,
                    onRefreshHostModules = { onEvent(ModulesUiEvent.RefreshHostModules) },
                    onImportLocalApk = onRequestImportLocalApk,
                    onResetFilter = {
                        onEvent(ModulesUiEvent.UpdateSearchQuery(""))
                        onEvent(ModulesUiEvent.SelectSourceFilter(ModuleSourceFilter.ALL))
                    },
                )
            }
        } else {
            renderDualSourceSections(
                uiState = uiState,
                onEvent = onEvent,
                onOpenModuleLogs = onOpenModuleLogs,
                onOpenModuleSettings = onOpenModuleSettings,
            )
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun ModulesErrorBannerSlot(
    uiState: ModulesUiState,
    onNavigateToDiagnostics: () -> Unit,
    onDismiss: () -> Unit,
) {
    AnimatedVisibility(
        visible = uiState.bannerError != null,
        enter = fadeIn(MaterialTheme.motionScheme.defaultEffectsSpec()) +
            expandVertically(MaterialTheme.motionScheme.defaultSpatialSpec()),
        exit = fadeOut(MaterialTheme.motionScheme.fastEffectsSpec()) +
            shrinkVertically(MaterialTheme.motionScheme.fastSpatialSpec()),
    ) {
        uiState.bannerError?.let { error ->
            ModLabErrorBanner(
                error = error,
                onInspectDiagnostics = onNavigateToDiagnostics,
                onDismiss = onDismiss,
                modifier = Modifier.padding(bottom = ModLabSpacing.Small),
            )
        }
    }
}

private fun LazyListScope.renderDualSourceSections(
    uiState: ModulesUiState,
    onEvent: (ModulesUiEvent) -> Unit,
    onOpenModuleLogs: (String) -> Unit,
    onOpenModuleSettings: (XposedModule) -> Unit,
) {
    if (uiState.visibleHostModules.isNotEmpty()) {
        moduleSection(
            sectionKey = "section_host_modules",
            title = "宿主机已装 (${uiState.visibleHostModules.size})",
            modules = uiState.visibleHostModules,
            uiState = uiState,
            onEvent = onEvent,
            onOpenModuleLogs = onOpenModuleLogs,
            onOpenModuleSettings = onOpenModuleSettings,
        )
    }
    if (uiState.visibleHostModules.isNotEmpty() && uiState.visibleLocalModules.isNotEmpty()) {
        item(key = "section_source_spacer") {
            Spacer(modifier = Modifier.height(ModLabSpacing.Small))
        }
    }
    if (uiState.visibleLocalModules.isNotEmpty()) {
        moduleSection(
            sectionKey = "section_local_modules",
            title = "本地导入 (${uiState.visibleLocalModules.size})",
            modules = uiState.visibleLocalModules,
            uiState = uiState,
            onEvent = onEvent,
            onOpenModuleLogs = onOpenModuleLogs,
            onOpenModuleSettings = onOpenModuleSettings,
        )
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
private fun LazyListScope.moduleSection(
    sectionKey: String,
    title: String,
    modules: List<XposedModule>,
    uiState: ModulesUiState,
    onEvent: (ModulesUiEvent) -> Unit,
    onOpenModuleLogs: (String) -> Unit,
    onOpenModuleSettings: (XposedModule) -> Unit,
) {
    item(key = sectionKey) {
        Text(
            text = title,
            style = MaterialTheme.typography.titleMediumEmphasized,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.padding(vertical = ModLabSpacing.ExtraSmall),
        )
    }
    itemsIndexed(
        items = modules,
        key = { _, module -> module.packageName },
    ) { index, module ->
        ModuleListItem(
            module = module,
            index = index,
            count = modules.size,
            isBusy = module.packageName in uiState.busyModules,
            isInstalledInSandbox = module.packageName in uiState.sandboxInstalledPackages,
            scopeCount = uiState.scopeCounts[module.packageName],
            onToggleEnabled = { enabled ->
                onEvent(ModulesUiEvent.ToggleModuleEnabled(module.packageName, enabled))
            },
            onOpenScopes = { onEvent(ModulesUiEvent.OpenScopeEditor(module)) },
            onOpenLogs = { onOpenModuleLogs(module.packageName) },
            onOpenSettings = { onOpenModuleSettings(module) },
            onImportToSandbox = { onEvent(ModulesUiEvent.ImportModuleToSandbox(module)) },
            onRemoveFromSandbox = { onEvent(ModulesUiEvent.RemoveModuleFromSandbox(module)) },
        )
    }
}
