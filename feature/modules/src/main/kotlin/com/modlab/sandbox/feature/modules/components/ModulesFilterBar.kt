package com.modlab.sandbox.feature.modules.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import com.modlab.sandbox.core.designsystem.components.ModLabSingleChoiceSegmentedRow
import com.modlab.sandbox.core.designsystem.icon.ModLabIcons
import com.modlab.sandbox.core.designsystem.theme.ModLabSpacing
import com.modlab.sandbox.feature.modules.ModuleSourceFilter
import com.modlab.sandbox.feature.modules.ModuleStatusFilter

@Suppress("LongParameterList")
@Composable
fun ModulesFilterBar(
    selectedFilter: ModuleSourceFilter,
    selectedStatusFilter: ModuleStatusFilter?,
    totalCount: Int,
    hostCount: Int,
    localCount: Int,
    enabledCount: Int,
    disabledCount: Int,
    onSelectFilter: (ModuleSourceFilter) -> Unit,
    onToggleStatusFilter: (ModuleStatusFilter) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(ModLabSpacing.Small),
    ) {
        ModLabSingleChoiceSegmentedRow(
            items = listOf(
                ModuleSourceFilter.ALL,
                ModuleSourceFilter.HOST_INSTALLED,
                ModuleSourceFilter.LOCAL_IMPORTED,
            ),
            selectedItem = selectedFilter,
            labelProvider = { filter ->
                when (filter) {
                    ModuleSourceFilter.ALL -> "全部 ($totalCount)"
                    ModuleSourceFilter.HOST_INSTALLED -> "本机 ($hostCount)"
                    ModuleSourceFilter.LOCAL_IMPORTED -> "本地 ($localCount)"
                }
            },
            onSelect = onSelectFilter,
        )
        ModulesStatusFilterBar(
            selectedStatusFilter = selectedStatusFilter,
            enabledCount = enabledCount,
            disabledCount = disabledCount,
            onToggleStatusFilter = onToggleStatusFilter,
        )
    }
}

@Composable
private fun ModulesStatusFilterBar(
    selectedStatusFilter: ModuleStatusFilter?,
    enabledCount: Int,
    disabledCount: Int,
    onToggleStatusFilter: (ModuleStatusFilter) -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(ModLabSpacing.Small),
    ) {
        StatusFilterChip(
            label = "已启用 ($enabledCount)",
            selected = selectedStatusFilter == ModuleStatusFilter.ENABLED,
            onClick = { onToggleStatusFilter(ModuleStatusFilter.ENABLED) },
        )
        StatusFilterChip(
            label = "未启用 ($disabledCount)",
            selected = selectedStatusFilter == ModuleStatusFilter.DISABLED,
            onClick = { onToggleStatusFilter(ModuleStatusFilter.DISABLED) },
        )
    }
}

@Composable
private fun StatusFilterChip(label: String, selected: Boolean, onClick: () -> Unit) {
    FilterChip(
        selected = selected,
        onClick = onClick,
        label = { Text(text = label) },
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
