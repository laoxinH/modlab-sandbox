package com.modlab.sandbox.feature.apps.components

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
import com.modlab.sandbox.core.designsystem.theme.ModLabSpacing
import com.modlab.sandbox.core.model.VirtualApp
import com.modlab.sandbox.feature.apps.AppFilter
import com.modlab.sandbox.feature.apps.AppsUiEvent
import com.modlab.sandbox.feature.apps.AppsUiState

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun AppsListContent(
    uiState: AppsUiState,
    onEvent: (AppsUiEvent) -> Unit,
    onRequestImportApk: () -> Unit,
    onRequestExportBackup: (VirtualApp) -> Unit,
    onNavigateToDiagnostics: () -> Unit,
    modifier: Modifier = Modifier,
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
        item(key = "apps_error_banner") {
            AppsErrorBannerSlot(
                uiState = uiState,
                onNavigateToDiagnostics = onNavigateToDiagnostics,
                onDismiss = { onEvent(AppsUiEvent.DismissErrorBanner) },
            )
        }
        item(key = "apps_filter_bar") {
            AppsFilterBar(
                selectedFilter = uiState.filter,
                totalCount = uiState.apps.size,
                runningCount = uiState.runningCount,
                stoppedCount = uiState.stoppedCount,
                onSelectFilter = { onEvent(AppsUiEvent.SelectFilter(it)) },
                modifier = Modifier.padding(bottom = ModLabSpacing.Small),
            )
        }
        if (uiState.filteredApps.isEmpty()) {
            item(key = "apps_empty_state") {
                AppsEmptyState(
                    isFiltered = uiState.apps.isNotEmpty(),
                    isImporting = uiState.isImporting,
                    onImportApk = onRequestImportApk,
                    onResetFilter = { onEvent(AppsUiEvent.SelectFilter(AppFilter.ALL)) },
                )
            }
        } else {
            renderGroupedApps(
                uiState = uiState,
                onEvent = onEvent,
                onRequestExportBackup = onRequestExportBackup,
            )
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

private fun LazyListScope.renderGroupedApps(
    uiState: AppsUiState,
    onEvent: (AppsUiEvent) -> Unit,
    onRequestExportBackup: (VirtualApp) -> Unit,
) {
    val showSeparateGroups = uiState.filter == AppFilter.ALL &&
        uiState.runningApps.isNotEmpty() &&
        uiState.stoppedApps.isNotEmpty()

    if (showSeparateGroups) {
        appSection(
            sectionKey = "section_running",
            title = "正在运行 (${uiState.runningApps.size})",
            apps = uiState.runningApps,
            busyInstances = uiState.busyInstances,
            onEvent = onEvent,
            onRequestExportBackup = onRequestExportBackup,
        )
        item(key = "section_divider_spacer") {
            Spacer(modifier = Modifier.height(ModLabSpacing.Small))
        }
        appSection(
            sectionKey = "section_stopped",
            title = "未运行 (${uiState.stoppedApps.size})",
            apps = uiState.stoppedApps,
            busyInstances = uiState.busyInstances,
            onEvent = onEvent,
            onRequestExportBackup = onRequestExportBackup,
        )
    } else {
        val header = when (uiState.filter) {
            AppFilter.ALL -> "全部沙盒应用 (${uiState.filteredApps.size})"
            AppFilter.RUNNING -> "正在运行 (${uiState.filteredApps.size})"
            AppFilter.STOPPED -> "已停止 (${uiState.filteredApps.size})"
        }
        appSection(
            sectionKey = "section_${uiState.filter.name}",
            title = header,
            apps = uiState.filteredApps,
            busyInstances = uiState.busyInstances,
            onEvent = onEvent,
            onRequestExportBackup = onRequestExportBackup,
        )
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
private fun LazyListScope.appSection(
    sectionKey: String,
    title: String,
    apps: List<VirtualApp>,
    busyInstances: Set<String>,
    onEvent: (AppsUiEvent) -> Unit,
    onRequestExportBackup: (VirtualApp) -> Unit,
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
        items = apps,
        key = { _, app -> app.instanceKey },
    ) { index, app ->
        AppListItem(
            app = app,
            index = index,
            count = apps.size,
            isBusy = app.instanceKey in busyInstances,
            onLaunch = { onEvent(AppsUiEvent.LaunchApp(app.packageName, app.userId)) },
            onForceStop = { onEvent(AppsUiEvent.ForceStopApp(app.packageName, app.userId)) },
            onCreateClone = { onEvent(AppsUiEvent.RequestCreateClone(app)) },
            onExportBackup = { onRequestExportBackup(app) },
            onRestoreBackup = { onEvent(AppsUiEvent.RequestRestoreBackup(app)) },
            onUninstall = { onEvent(AppsUiEvent.RequestUninstall(app)) },
        )
    }
}
