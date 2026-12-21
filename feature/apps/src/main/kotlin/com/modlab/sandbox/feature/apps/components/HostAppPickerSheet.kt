package com.modlab.sandbox.feature.apps.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ContainedLoadingIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import com.modlab.sandbox.core.designsystem.components.ModLabErrorBanner
import com.modlab.sandbox.core.designsystem.components.ModLabSegmentedListItem
import com.modlab.sandbox.core.designsystem.icon.ModLabIcons
import com.modlab.sandbox.core.designsystem.theme.ModLabSpacing
import com.modlab.sandbox.core.model.HostInstalledApp
import com.modlab.sandbox.feature.apps.HostImportPickerState

private const val PICKER_SHEET_HEIGHT_FRACTION = 0.88f

@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun HostAppPickerSheet(
    state: HostImportPickerState,
    onSearchQueryChange: (String) -> Unit,
    onToggleIncludeSystemApps: (Boolean) -> Unit,
    onImportPackage: (String) -> Unit,
    onNavigateToDiagnostics: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        modifier = modifier,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .fillMaxHeight(PICKER_SHEET_HEIGHT_FRACTION)
                .padding(horizontal = ModLabSpacing.Medium),
            verticalArrangement = Arrangement.spacedBy(ModLabSpacing.Small),
        ) {
            HostPickerHeader(
                matchedCount = state.filteredApps.size,
                totalCount = state.apps.size,
                includeSystemApps = state.includeSystemApps,
                onToggleIncludeSystemApps = onToggleIncludeSystemApps,
            )
            HostPickerSearchField(
                query = state.searchQuery,
                onQueryChange = onSearchQueryChange,
            )
            state.error?.let { error ->
                ModLabErrorBanner(
                    error = error,
                    onInspectDiagnostics = onNavigateToDiagnostics,
                )
            }
            HostPickerBody(
                state = state,
                onImportPackage = onImportPackage,
                modifier = Modifier.weight(1f),
            )
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun HostPickerHeader(
    matchedCount: Int,
    totalCount: Int,
    includeSystemApps: Boolean,
    onToggleIncludeSystemApps: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Column {
            Text(text = "从已安装应用导入", style = MaterialTheme.typography.titleLargeEmphasized)
            Text(
                text = "显示 $matchedCount / $totalCount 个应用",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        FilterChip(
            selected = includeSystemApps,
            onClick = { onToggleIncludeSystemApps(!includeSystemApps) },
            label = { Text(text = "显示系统应用") },
            leadingIcon = if (includeSystemApps) {
                {
                    Icon(
                        imageVector = ModLabIcons.Check,
                        contentDescription = null,
                        modifier = Modifier.size(ButtonDefaults.IconSize),
                    )
                }
            } else {
                null
            },
        )
    }
}

@Composable
private fun HostPickerSearchField(query: String, onQueryChange: (String) -> Unit) {
    OutlinedTextField(
        value = query,
        onValueChange = onQueryChange,
        modifier = Modifier.fillMaxWidth(),
        singleLine = true,
        shape = MaterialTheme.shapes.large,
        placeholder = { Text(text = "搜索应用名或包名") },
        leadingIcon = { Icon(imageVector = ModLabIcons.Search, contentDescription = null) },
        trailingIcon = if (query.isNotEmpty()) {
            {
                IconButton(onClick = { onQueryChange("") }) {
                    Icon(imageVector = ModLabIcons.Close, contentDescription = "清除搜索")
                }
            }
        } else {
            null
        },
    )
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun HostPickerBody(
    state: HostImportPickerState,
    onImportPackage: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val filtered = state.filteredApps
    when {
        state.isLoading -> Box(modifier = modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(ModLabSpacing.Medium),
            ) {
                ContainedLoadingIndicator()
                Text(
                    text = "正在扫描已安装应用...",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        filtered.isEmpty() -> Box(modifier = modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text(
                text = if (state.searchQuery.isBlank()) "未找到可导入的宿主机应用" else "未匹配到符合条件的应用",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        else -> LazyColumn(
            modifier = modifier.fillMaxSize(),
            contentPadding = PaddingValues(vertical = ModLabSpacing.Small),
            verticalArrangement = Arrangement.spacedBy(ListItemDefaults.SegmentedGap),
        ) {
            itemsIndexed(items = filtered, key = { _, app -> app.packageName }) { index, app ->
                HostAppPickerRow(
                    app = app,
                    index = index,
                    count = filtered.size,
                    isImportingThis = state.importingPackageName == app.packageName,
                    isAnyImporting = state.importingPackageName != null,
                    onImport = { onImportPackage(app.packageName) },
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun HostAppPickerRow(
    app: HostInstalledApp,
    index: Int,
    count: Int,
    isImportingThis: Boolean,
    isAnyImporting: Boolean,
    onImport: () -> Unit,
) {
    val canImport = (!app.isAlreadyInSandbox || app.hasUpdate) && !isAnyImporting
    ModLabSegmentedListItem(
        index = index,
        count = count,
        onClick = { if (canImport) onImport() },
        enabled = !isAnyImporting || isImportingThis,
        leadingContent = { HostAppIcon(packageName = app.packageName) },
        overlineContent = if (app.hasSplitApks || app.isSystemApp) {
            { HostAppTagBadges(hasSplitApks = app.hasSplitApks, isSystemApp = app.isSystemApp) }
        } else {
            null
        },
        supportingContent = {
            Text(
                text = "${app.packageName} · v${app.versionName}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        },
        trailingContent = {
            HostAppImportAction(
                isAlreadyInSandbox = app.isAlreadyInSandbox,
                hasUpdate = app.hasUpdate,
                isImportingThis = isImportingThis,
                enabled = canImport,
                onImport = onImport,
            )
        },
    ) {
        Text(
            text = app.label,
            style = MaterialTheme.typography.titleMediumEmphasized,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun HostAppTagBadges(hasSplitApks: Boolean, isSystemApp: Boolean) {
    Row(horizontalArrangement = Arrangement.spacedBy(ModLabSpacing.ExtraSmall)) {
        if (hasSplitApks) {
            CompactBadge(
                text = "Split APK",
                containerColor = MaterialTheme.colorScheme.secondaryContainer,
                contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
            )
        }
        if (isSystemApp) {
            CompactBadge(
                text = "系统应用",
                containerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun CompactBadge(
    text: String,
    containerColor: androidx.compose.ui.graphics.Color,
    contentColor: androidx.compose.ui.graphics.Color,
) {
    Surface(
        shape = MaterialTheme.shapes.extraSmall,
        color = containerColor,
        contentColor = contentColor,
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall,
            modifier = Modifier.padding(horizontal = ModLabSpacing.Small, vertical = ModLabSpacing.ExtraSmall),
        )
    }
}

@Composable
private fun HostAppImportAction(
    isAlreadyInSandbox: Boolean,
    hasUpdate: Boolean,
    isImportingThis: Boolean,
    enabled: Boolean,
    onImport: () -> Unit,
) {
    when {
        isImportingThis -> CircularProgressIndicator(modifier = Modifier.size(ButtonDefaults.IconSize))

        hasUpdate -> FilledTonalButton(onClick = onImport, enabled = enabled) {
            Text(text = "更新")
        }

        isAlreadyInSandbox -> CompactBadge(
            text = "已导入",
            containerColor = MaterialTheme.colorScheme.tertiaryContainer,
            contentColor = MaterialTheme.colorScheme.onTertiaryContainer,
        )

        else -> FilledTonalButton(onClick = onImport, enabled = enabled) {
            Text(text = "导入")
        }
    }
}
