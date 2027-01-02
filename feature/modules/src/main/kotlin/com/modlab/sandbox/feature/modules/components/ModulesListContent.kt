package com.modlab.sandbox.feature.modules.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.modlab.sandbox.core.designsystem.components.ModLabErrorBanner
import com.modlab.sandbox.core.designsystem.components.ModLabSearchBar
import com.modlab.sandbox.core.designsystem.motion.LocalModLabReducedMotion
import com.modlab.sandbox.core.designsystem.motion.ModLabMotion
import com.modlab.sandbox.core.designsystem.theme.ModLabSpacing
import com.modlab.sandbox.core.model.XposedModule
import com.modlab.sandbox.feature.modules.ModuleSourceFilter
import com.modlab.sandbox.feature.modules.ModulesEmptyStateModel
import com.modlab.sandbox.feature.modules.ModulesUiEvent
import com.modlab.sandbox.feature.modules.ModulesUiState

@Suppress("LongParameterList")
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun ModulesListContent(
    uiState: ModulesUiState,
    onEvent: (ModulesUiEvent) -> Unit,
    onRequestImportLocalApk: () -> Unit,
    onNavigateToDiagnostics: () -> Unit,
    modifier: Modifier = Modifier,
    listState: LazyListState = rememberLazyListState(),
    onOpenModuleLogs: (String) -> Unit = {},
    onOpenModuleSettings: (XposedModule) -> Unit = {},
) {
    LazyColumn(
        state = listState,
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(
            start = ModLabSpacing.Medium,
            top = ModLabSpacing.Small,
            end = ModLabSpacing.Medium,
            bottom = MODULES_FAB_CLEARANCE,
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
                selectedStatusFilter = uiState.statusFilter,
                totalCount = uiState.modules.size,
                hostCount = uiState.hostModules.size,
                localCount = uiState.localModules.size,
                enabledCount = uiState.sourceEnabledCount,
                disabledCount = uiState.sourceDisabledCount,
                onSelectFilter = { onEvent(ModulesUiEvent.SelectSourceFilter(it)) },
                onToggleStatusFilter = { onEvent(ModulesUiEvent.ToggleStatusFilter(it)) },
                modifier = Modifier.padding(bottom = ModLabSpacing.Small),
            )
        }
        if (!uiState.hasVisibleModules) {
            item(key = "modules_empty_state") {
                ModulesEmptyState(
                    model = ModulesEmptyStateModel(
                        hasAnyModules = uiState.modules.isNotEmpty(),
                        isSearchActive = uiState.isSearchActive,
                        statusFilter = uiState.statusFilter,
                        enabledCountInSource = uiState.sourceEnabledCount,
                        disabledCountInSource = uiState.sourceDisabledCount,
                        isRefreshingHost = uiState.isRefreshingHost,
                        isImporting = uiState.isImporting,
                    ),
                    onRefreshHostModules = { onEvent(ModulesUiEvent.RefreshHostModules) },
                    onImportLocalApk = onRequestImportLocalApk,
                    onSwitchStatusFilter = { onEvent(ModulesUiEvent.SelectStatusFilter(it)) },
                    onResetFilter = {
                        onEvent(ModulesUiEvent.UpdateSearchQuery(""))
                        onEvent(ModulesUiEvent.SelectSourceFilter(ModuleSourceFilter.ALL))
                        onEvent(ModulesUiEvent.SelectStatusFilter(null))
                    },
                )
            }
        } else {
            renderFlatModuleList(
                modules = uiState.visibleModules,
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
    val motionScheme = MaterialTheme.motionScheme
    val reducedMotion = LocalModLabReducedMotion.current
    AnimatedVisibility(
        visible = uiState.bannerError != null,
        enter = ModLabMotion.expandSection(motionScheme, reducedMotion),
        exit = ModLabMotion.collapseSection(motionScheme, reducedMotion),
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

private fun LazyListScope.renderFlatModuleList(
    modules: List<XposedModule>,
    uiState: ModulesUiState,
    onEvent: (ModulesUiEvent) -> Unit,
    onOpenModuleLogs: (String) -> Unit,
    onOpenModuleSettings: (XposedModule) -> Unit,
) {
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
            discoveryFailure = uiState.discoveryFailures[module.packageName],
            onInspectFailure = { failure -> onEvent(ModulesUiEvent.InspectDiscoveryFailure(failure)) },
            modifier = Modifier.animateItem(
                fadeInSpec = ModLabMotion.listItemFadeSpec(),
                placementSpec = ModLabMotion.listItemPlacementSpec(),
                fadeOutSpec = ModLabMotion.listItemFadeSpec(),
            ),
            onToggleEnabled = { enabled ->
                onEvent(ModulesUiEvent.ToggleModuleEnabled(module.packageName, enabled))
            },
            onOpenScopes = { onEvent(ModulesUiEvent.OpenScopeEditor(module)) },
            onOpenLogs = { onOpenModuleLogs(module.packageName) },
            onOpenSettings = { onOpenModuleSettings(module) },
            onOpenCompat = { onEvent(ModulesUiEvent.OpenCompatSheet(module)) },
            onRemoveLocalModule = { onEvent(ModulesUiEvent.RequestRemoveLocalModule(module)) },
        )
    }
}

private val MODULES_FAB_CLEARANCE = 96.dp
