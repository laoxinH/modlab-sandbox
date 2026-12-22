package com.modlab.sandbox.feature.modules.components

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import com.modlab.sandbox.core.designsystem.components.ModLabSingleChoiceSegmentedRow
import com.modlab.sandbox.feature.modules.ModuleSourceFilter

@Composable
fun ModulesFilterBar(
    selectedFilter: ModuleSourceFilter,
    totalCount: Int,
    hostCount: Int,
    localCount: Int,
    onSelectFilter: (ModuleSourceFilter) -> Unit,
    modifier: Modifier = Modifier,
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
        modifier = modifier,
    )
}
