package com.modlab.sandbox.feature.apps.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import com.modlab.sandbox.core.designsystem.components.ModLabErrorBanner
import com.modlab.sandbox.core.designsystem.motion.ModLabMotion
import com.modlab.sandbox.core.designsystem.theme.ModLabSpacing
import com.modlab.sandbox.core.model.IconBadgePolicy
import com.modlab.sandbox.core.model.VirtualApp
import com.modlab.sandbox.feature.apps.AppFilter
import com.modlab.sandbox.feature.apps.AppsUiEvent
import com.modlab.sandbox.feature.apps.AppsUiState

private data class AppListCallbacks(
    val onEvent: (AppsUiEvent) -> Unit,
    val onRequestExportBackup: (VirtualApp) -> Unit,
    val onRequestExportLaunchLog: (VirtualApp) -> Unit,
    val onRequestLaunchApp: ((VirtualApp) -> Unit)?,
    val onRequestPinShortcut: (VirtualApp, IconBadgePolicy) -> Unit,
)

@Suppress("LongParameterList")
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun AppsListContent(
    uiState: AppsUiState,
    onEvent: (AppsUiEvent) -> Unit,
    onRequestImportApk: () -> Unit,
    onRequestExportBackup: (VirtualApp) -> Unit,
    onNavigateToDiagnostics: () -> Unit,
    modifier: Modifier = Modifier,
    listState: LazyListState = rememberLazyListState(),
    onRequestExportLaunchLog: (VirtualApp) -> Unit = {},
    onRequestLaunchApp: ((VirtualApp) -> Unit)? = null,
    onRequestPinShortcut: (VirtualApp, IconBadgePolicy) -> Unit = { _, _ -> },
) {
    val callbacks = AppListCallbacks(
        onEvent = onEvent,
        onRequestExportBackup = onRequestExportBackup,
        onRequestExportLaunchLog = onRequestExportLaunchLog,
        onRequestLaunchApp = onRequestLaunchApp,
        onRequestPinShortcut = onRequestPinShortcut,
    )

    LazyColumn(
        state = listState,
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(
            start = ModLabSpacing.Medium,
            top = ModLabSpacing.Small,
            end = ModLabSpacing.Medium,
            bottom = LIST_FAB_CLEARANCE,
        ),
        verticalArrangement = Arrangement.spacedBy(ListItemDefaults.SegmentedGap),
    ) {
        item(key = "apps_error_banner") {
            AppsErrorBannerSlot(
                uiState = uiState,
                onNavigateToDiagnostics = onNavigateToDiagnostics,
                onDismiss = { onEvent(AppsUiEvent.DismissErrorBanner) },
            )
        }
        item(key = "apps_search_bar") {
            AppsSearchBar(
                query = uiState.searchQuery,
                onQueryChange = { onEvent(AppsUiEvent.UpdateSearchQuery(it)) },
                modifier = Modifier.padding(bottom = ModLabSpacing.Small),
            )
        }
        item(key = "apps_filter_bar") {
            AppsFilterBar(
                selectedFilter = uiState.filter,
                totalCount = uiState.visibleAppCount,
                runningCount = uiState.runningCount,
                stoppedCount = uiState.stoppedCount,
                onSelectFilter = { onEvent(AppsUiEvent.SelectFilter(it)) },
                modifier = Modifier.padding(bottom = ModLabSpacing.Small),
            )
        }
        if (uiState.filteredApps.isEmpty()) {
            item(key = "apps_empty_state") {
                if (uiState.isSearchActive && uiState.visibleBaseApps.isNotEmpty()) {
                    AppsSearchEmptyState(
                        searchQuery = uiState.searchQuery,
                        onClearSearch = { onEvent(AppsUiEvent.UpdateSearchQuery("")) },
                        hasActiveFilter = uiState.filter != AppFilter.ALL,
                        onResetFilter = { onEvent(AppsUiEvent.SelectFilter(AppFilter.ALL)) },
                    )
                } else {
                    AppsEmptyState(
                        isFiltered = uiState.apps.isNotEmpty(),
                        isImporting = uiState.isImporting,
                        onImportApk = onRequestImportApk,
                        onResetFilter = { onEvent(AppsUiEvent.SelectFilter(AppFilter.ALL)) },
                    )
                }
            }
        } else {
            renderGroupedApps(uiState = uiState, callbacks = callbacks)
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun AppsErrorBannerSlot(uiState: AppsUiState, onNavigateToDiagnostics: () -> Unit, onDismiss: () -> Unit) {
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

private fun LazyListScope.renderGroupedApps(uiState: AppsUiState, callbacks: AppListCallbacks) {
    val runningApps = uiState.filteredApps.filter { it.isRunning }
    val stoppedApps = uiState.filteredApps.filterNot { it.isRunning }
    val showSeparateGroups = uiState.filter == AppFilter.ALL &&
        runningApps.isNotEmpty() &&
        stoppedApps.isNotEmpty()

    if (showSeparateGroups) {
        appSection(
            sectionKey = "section_running",
            title = "正在运行 (${runningApps.size})",
            showRunningDot = true,
            apps = runningApps,
            uiState = uiState,
            callbacks = callbacks,
        )
        item(key = "section_divider_spacer") {
            Spacer(modifier = Modifier.height(ModLabSpacing.Small))
        }
        appSection(
            sectionKey = "section_stopped",
            title = "未运行 (${stoppedApps.size})",
            showRunningDot = false,
            apps = stoppedApps,
            uiState = uiState,
            callbacks = callbacks,
        )
    } else {
        val header = when (uiState.filter) {
            AppFilter.ALL -> if (uiState.isSearchActive) {
                "搜索结果 (${uiState.filteredApps.size})"
            } else {
                "全部沙盒应用 (${uiState.filteredApps.size})"
            }

            AppFilter.RUNNING -> "正在运行 (${uiState.filteredApps.size})"

            AppFilter.STOPPED -> "已停止 (${uiState.filteredApps.size})"
        }
        appSection(
            sectionKey = "section_${uiState.filter.name}",
            title = header,
            showRunningDot = uiState.filter == AppFilter.RUNNING,
            apps = uiState.filteredApps,
            uiState = uiState,
            callbacks = callbacks,
        )
    }
}

@Suppress("LongParameterList")
private fun LazyListScope.appSection(
    sectionKey: String,
    title: String,
    showRunningDot: Boolean,
    apps: List<VirtualApp>,
    uiState: AppsUiState,
    callbacks: AppListCallbacks,
) {
    item(key = sectionKey) {
        AppSectionHeader(title = title, showRunningDot = showRunningDot)
    }
    itemsIndexed(
        items = apps,
        key = { _, app -> app.instanceKey },
    ) { index, app ->
        val hasCustomStealth = uiState.customStealthOverrides[app.instanceKey]?.mode ==
            com.modlab.sandbox.core.model.AppStealthMode.CUSTOM
        AppListItem(
            app = app,
            iconBadgePolicy = uiState.iconBadgePolicy,
            index = index,
            count = apps.size,
            isBusy = app.instanceKey in uiState.busyInstances,
            isXposedModule = app.packageName in uiState.xposedModulePackages,
            hasCustomStealth = hasCustomStealth,
            modifier = Modifier.animateItem(
                fadeInSpec = ModLabMotion.listItemFadeSpec(),
                placementSpec = ModLabMotion.listItemPlacementSpec(),
                fadeOutSpec = ModLabMotion.listItemFadeSpec(),
            ),
            onLaunch = {
                val customLauncher = callbacks.onRequestLaunchApp
                if (customLauncher != null) {
                    customLauncher(app)
                } else {
                    callbacks.onEvent(AppsUiEvent.LaunchApp(app.packageName, app.userId))
                }
            },
            onForceStop = { callbacks.onEvent(AppsUiEvent.ForceStopApp(app.packageName, app.userId)) },
            onRename = { callbacks.onEvent(AppsUiEvent.RequestRenameApp(app)) },
            onCreateClone = { callbacks.onEvent(AppsUiEvent.RequestCreateClone(app)) },
            onPinShortcut = { callbacks.onRequestPinShortcut(app, uiState.iconBadgePolicy) },
            onExportBackup = { callbacks.onRequestExportBackup(app) },
            onRestoreBackup = { callbacks.onEvent(AppsUiEvent.RequestRestoreBackup(app)) },
            onManageStorage = { callbacks.onEvent(AppsUiEvent.OpenStorageDialog(app)) },
            onConfigureStealth = { callbacks.onEvent(AppsUiEvent.OpenStealthPolicySheet(app)) },
            onExportLaunchLog = { callbacks.onRequestExportLaunchLog(app) },
            onUninstall = { callbacks.onEvent(AppsUiEvent.RequestUninstall(app)) },
        )
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun AppSectionHeader(title: String, showRunningDot: Boolean) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(ModLabSpacing.Small),
        modifier = Modifier.padding(vertical = ModLabSpacing.ExtraSmall),
    ) {
        if (showRunningDot) {
            Box(
                modifier = Modifier
                    .size(8.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.primary),
            )
        }
        Text(
            text = title,
            style = MaterialTheme.typography.titleMediumEmphasized,
            color = MaterialTheme.colorScheme.primary,
        )
    }
}

private val LIST_FAB_CLEARANCE = 96.dp
