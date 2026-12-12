package com.modlab.sandbox.feature.diagnostics.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import com.modlab.sandbox.core.designsystem.icon.ModLabIcons
import com.modlab.sandbox.core.designsystem.theme.ModLabSpacing
import com.modlab.sandbox.core.model.XposedLogLevel
import com.modlab.sandbox.feature.diagnostics.DiagnosticsUiEvent
import com.modlab.sandbox.feature.diagnostics.DiagnosticsUiState
import com.modlab.sandbox.feature.diagnostics.shortPackageLabel

private data class LevelFilterOption(val level: XposedLogLevel, val label: String)

private val LOG_LEVEL_OPTIONS = listOf(
    LevelFilterOption(level = XposedLogLevel.VERBOSE, label = "全部"),
    LevelFilterOption(level = XposedLogLevel.INFO, label = "Info+"),
    LevelFilterOption(level = XposedLogLevel.WARN, label = "Warn+"),
    LevelFilterOption(level = XposedLogLevel.ERROR, label = "Error"),
)

@Composable
internal fun XposedLogFilterBar(
    uiState: DiagnosticsUiState,
    onEvent: (DiagnosticsUiEvent) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(ModLabSpacing.Small),
    ) {
        SearchAndActionsRow(
            query = uiState.logSearchQuery,
            hasFilteredLogs = uiState.filteredXposedLogs.isNotEmpty(),
            hasAnyLogs = uiState.xposedLogs.isNotEmpty(),
            onQueryChange = { onEvent(DiagnosticsUiEvent.UpdateLogSearchQuery(it)) },
            onCopyLogs = { onEvent(DiagnosticsUiEvent.CopyFilteredLogs) },
            onClearLogs = { onEvent(DiagnosticsUiEvent.ClearXposedLogs) },
        )
        ModuleFilterChipRow(
            availableModules = uiState.availableLogModules,
            selectedModule = uiState.selectedModuleFilter,
            onSelectModule = { onEvent(DiagnosticsUiEvent.SelectModuleFilter(it)) },
        )
        LevelFilterChipRow(
            minLogLevel = uiState.minLogLevel,
            onSelectLevel = { onEvent(DiagnosticsUiEvent.SelectMinLogLevel(it)) },
        )
    }
}

@Composable
private fun SearchAndActionsRow(
    query: String,
    hasFilteredLogs: Boolean,
    hasAnyLogs: Boolean,
    onQueryChange: (String) -> Unit,
    onCopyLogs: () -> Unit,
    onClearLogs: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(ModLabSpacing.Small),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        OutlinedTextField(
            value = query,
            onValueChange = onQueryChange,
            modifier = Modifier.weight(1f),
            singleLine = true,
            shape = MaterialTheme.shapes.large,
            placeholder = { Text(text = "搜索日志内容、Tag 或包名") },
            leadingIcon = { Icon(imageVector = ModLabIcons.Search, contentDescription = null) },
            trailingIcon = {
                if (query.isNotEmpty()) {
                    IconButton(onClick = { onQueryChange("") }) {
                        Icon(imageVector = ModLabIcons.Close, contentDescription = "清除搜索词")
                    }
                }
            },
        )
        FilledTonalIconButton(
            onClick = onCopyLogs,
            enabled = hasFilteredLogs,
        ) {
            Icon(
                imageVector = ModLabIcons.ContentCopy,
                contentDescription = "复制当前过滤日志",
            )
        }
        FilledTonalIconButton(
            onClick = onClearLogs,
            enabled = hasAnyLogs,
        ) {
            Icon(
                imageVector = ModLabIcons.ClearAll,
                contentDescription = "清空模块日志",
            )
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun ModuleFilterChipRow(
    availableModules: List<String>,
    selectedModule: String?,
    onSelectModule: (String?) -> Unit,
) {
    LazyRow(
        modifier = Modifier.fillMaxWidth(),
        contentPadding = PaddingValues(horizontal = ModLabSpacing.ExtraSmall),
        horizontalArrangement = Arrangement.spacedBy(ModLabSpacing.Small),
    ) {
        item(key = "module_all") {
            SelectableLogFilterChip(
                label = "全部模块",
                selected = selectedModule == null,
                onClick = { onSelectModule(null) },
            )
        }
        items(items = availableModules, key = { it }) { modulePackage ->
            val isSelected = selectedModule == modulePackage
            SelectableLogFilterChip(
                label = shortPackageLabel(modulePackage),
                selected = isSelected,
                onClick = { onSelectModule(if (isSelected) null else modulePackage) },
            )
        }
    }
}

@Composable
private fun LevelFilterChipRow(minLogLevel: XposedLogLevel, onSelectLevel: (XposedLogLevel) -> Unit) {
    LazyRow(
        modifier = Modifier.fillMaxWidth(),
        contentPadding = PaddingValues(horizontal = ModLabSpacing.ExtraSmall),
        horizontalArrangement = Arrangement.spacedBy(ModLabSpacing.Small),
    ) {
        items(items = LOG_LEVEL_OPTIONS, key = { it.level.name }) { option ->
            SelectableLogFilterChip(
                label = option.label,
                selected = minLogLevel == option.level,
                onClick = { onSelectLevel(option.level) },
            )
        }
    }
}

@Composable
private fun SelectableLogFilterChip(label: String, selected: Boolean, onClick: () -> Unit) {
    FilterChip(
        selected = selected,
        onClick = onClick,
        label = { Text(text = label, style = MaterialTheme.typography.labelLarge) },
        leadingIcon = if (selected) {
            {
                Icon(
                    imageVector = ModLabIcons.Check,
                    contentDescription = null,
                    modifier = Modifier.size(FilterChipDefaults.IconSize),
                )
            }
        } else {
            null
        },
    )
}
