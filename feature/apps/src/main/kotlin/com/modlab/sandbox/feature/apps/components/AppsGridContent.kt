package com.modlab.sandbox.feature.apps.components

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.modlab.sandbox.core.designsystem.components.ModLabErrorBanner
import com.modlab.sandbox.core.designsystem.motion.ModLabMotion
import com.modlab.sandbox.core.designsystem.theme.ModLabSpacing
import com.modlab.sandbox.core.model.IconBadgePolicy
import com.modlab.sandbox.core.model.VirtualApp
import com.modlab.sandbox.feature.apps.AppFilter
import com.modlab.sandbox.feature.apps.AppsUiEvent
import com.modlab.sandbox.feature.apps.AppsUiState

/**
 * Launcher-drawer style 4-column grid view for Sandbox Apps:
 * single tap launches immediately; long-press opens the full action menu.
 */
@Suppress("LongParameterList")
@Composable
fun AppsGridContent(
    uiState: AppsUiState,
    gridState: LazyGridState,
    onEvent: (AppsUiEvent) -> Unit,
    onRequestImportApk: () -> Unit,
    onRequestExportBackup: (VirtualApp) -> Unit,
    onNavigateToDiagnostics: () -> Unit,
    modifier: Modifier = Modifier,
    onRequestExportLaunchLog: (VirtualApp) -> Unit = {},
    onRequestLaunchApp: ((VirtualApp) -> Unit)? = null,
    onRequestPinShortcut: (VirtualApp, IconBadgePolicy) -> Unit = { _, _ -> },
) {
    LazyVerticalGrid(
        state = gridState,
        columns = GridCells.Fixed(GRID_COLUMNS),
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(
            start = ModLabSpacing.Medium,
            top = ModLabSpacing.Small,
            end = ModLabSpacing.Medium,
            bottom = FAB_BOTTOM_CLEARANCE,
        ),
        horizontalArrangement = Arrangement.spacedBy(ModLabSpacing.Small),
        verticalArrangement = Arrangement.spacedBy(ModLabSpacing.Medium),
    ) {
        uiState.bannerError?.let { error ->
            item(key = "grid_error_banner", span = { GridItemSpan(maxLineSpan) }) {
                ModLabErrorBanner(
                    error = error,
                    onInspectDiagnostics = onNavigateToDiagnostics,
                    onDismiss = { onEvent(AppsUiEvent.DismissErrorBanner) },
                )
            }
        }
        item(key = "grid_search_bar", span = { GridItemSpan(maxLineSpan) }) {
            AppsSearchBar(
                query = uiState.searchQuery,
                onQueryChange = { onEvent(AppsUiEvent.UpdateSearchQuery(it)) },
            )
        }
        item(key = "grid_filter_bar", span = { GridItemSpan(maxLineSpan) }) {
            AppsFilterBar(
                selectedFilter = uiState.filter,
                totalCount = uiState.visibleAppCount,
                runningCount = uiState.runningCount,
                stoppedCount = uiState.stoppedCount,
                onSelectFilter = { onEvent(AppsUiEvent.SelectFilter(it)) },
            )
        }
        if (uiState.filteredApps.isEmpty()) {
            item(key = "grid_empty_state", span = { GridItemSpan(maxLineSpan) }) {
                AppsGridEmptySlot(
                    uiState = uiState,
                    onEvent = onEvent,
                    onRequestImportApk = onRequestImportApk,
                )
            }
        } else {
            val orderedApps = uiState.filteredApps.sortedByDescending { it.isRunning }
            items(items = orderedApps, key = { it.instanceKey }) { app ->
                AppGridTile(
                    app = app,
                    iconBadgePolicy = uiState.iconBadgePolicy,
                    isBusy = app.instanceKey in uiState.busyInstances,
                    modifier = Modifier.animateItem(
                        fadeInSpec = ModLabMotion.listItemFadeSpec(),
                        placementSpec = ModLabMotion.listItemPlacementSpec(),
                        fadeOutSpec = ModLabMotion.listItemFadeSpec(),
                    ),
                    onLaunch = {
                        val customLauncher = onRequestLaunchApp
                        if (customLauncher != null) {
                            customLauncher(app)
                        } else {
                            onEvent(AppsUiEvent.LaunchApp(app.packageName, app.userId))
                        }
                    },
                    onForceStop = { onEvent(AppsUiEvent.ForceStopApp(app.packageName, app.userId)) },
                    onRename = { onEvent(AppsUiEvent.RequestRenameApp(app)) },
                    onCreateClone = { onEvent(AppsUiEvent.RequestCreateClone(app)) },
                    onPinShortcut = { onRequestPinShortcut(app, uiState.iconBadgePolicy) },
                    onExportBackup = { onRequestExportBackup(app) },
                    onRestoreBackup = { onEvent(AppsUiEvent.RequestRestoreBackup(app)) },
                    onManageStorage = { onEvent(AppsUiEvent.OpenStorageDialog(app)) },
                    onConfigureStealth = { onEvent(AppsUiEvent.OpenStealthPolicySheet(app)) },
                    onExportLaunchLog = { onRequestExportLaunchLog(app) },
                    onUninstall = { onEvent(AppsUiEvent.RequestUninstall(app)) },
                )
            }
        }
    }
}

@Composable
private fun AppsGridEmptySlot(uiState: AppsUiState, onEvent: (AppsUiEvent) -> Unit, onRequestImportApk: () -> Unit) {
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

@Suppress("LongParameterList")
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun AppGridTile(
    app: VirtualApp,
    iconBadgePolicy: IconBadgePolicy,
    isBusy: Boolean,
    onLaunch: () -> Unit,
    onForceStop: () -> Unit,
    onRename: () -> Unit,
    onCreateClone: () -> Unit,
    onPinShortcut: () -> Unit,
    onExportBackup: () -> Unit,
    onRestoreBackup: () -> Unit,
    onManageStorage: () -> Unit,
    onConfigureStealth: () -> Unit,
    onExportLaunchLog: () -> Unit,
    onUninstall: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var menuExpanded by remember { mutableStateOf(false) }

    Box(modifier = modifier, contentAlignment = Alignment.TopCenter) {
        Surface(
            shape = MaterialTheme.shapes.large,
            color = MaterialTheme.colorScheme.surfaceContainerLowest,
            contentColor = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier
                .fillMaxWidth()
                .clip(MaterialTheme.shapes.large)
                .combinedClickable(
                    enabled = !isBusy,
                    onClick = onLaunch,
                    onLongClick = { menuExpanded = true },
                ),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = ModLabSpacing.ExtraSmall, vertical = ModLabSpacing.Small),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(ModLabSpacing.ExtraSmall),
            ) {
                Box {
                    VirtualAppIcon(app = app, iconBadgePolicy = iconBadgePolicy)
                    if (app.isRunning) {
                        Box(
                            modifier = Modifier
                                .align(Alignment.TopEnd)
                                .size(11.dp)
                                .clip(CircleShape)
                                .background(MaterialTheme.colorScheme.primary)
                                .border(2.dp, MaterialTheme.colorScheme.surfaceContainerLowest, CircleShape),
                        )
                    }
                }
                Text(
                    text = app.displayTitle,
                    style = MaterialTheme.typography.labelMedium,
                    textAlign = TextAlign.Center,
                    maxLines = 2,
                    minLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        AppOverflowMenu(
            expanded = menuExpanded,
            isRunning = app.isRunning,
            onDismiss = { menuExpanded = false },
            onLaunch = onLaunch,
            onForceStop = onForceStop,
            onRename = onRename,
            onCreateClone = onCreateClone,
            onPinShortcut = onPinShortcut,
            onExportBackup = onExportBackup,
            onRestoreBackup = onRestoreBackup,
            onManageStorage = onManageStorage,
            onConfigureStealth = onConfigureStealth,
            onExportLaunchLog = onExportLaunchLog,
            onUninstall = onUninstall,
        )
    }
}

private const val GRID_COLUMNS = 4
private val FAB_BOTTOM_CLEARANCE = 96.dp
