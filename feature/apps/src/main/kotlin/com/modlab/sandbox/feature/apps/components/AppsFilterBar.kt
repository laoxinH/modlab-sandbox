package com.modlab.sandbox.feature.apps.components

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import com.modlab.sandbox.core.designsystem.components.ModLabSingleChoiceSegmentedRow
import com.modlab.sandbox.feature.apps.AppFilter

@Composable
fun AppsFilterBar(
    selectedFilter: AppFilter,
    totalCount: Int,
    runningCount: Int,
    stoppedCount: Int,
    onSelectFilter: (AppFilter) -> Unit,
    modifier: Modifier = Modifier,
) {
    ModLabSingleChoiceSegmentedRow(
        items = listOf(AppFilter.ALL, AppFilter.RUNNING, AppFilter.STOPPED),
        selectedItem = selectedFilter,
        labelProvider = { filter ->
            when (filter) {
                AppFilter.ALL -> "全部 ($totalCount)"
                AppFilter.RUNNING -> "运行中 ($runningCount)"
                AppFilter.STOPPED -> "已停止 ($stoppedCount)"
            }
        },
        onSelect = onSelectFilter,
        modifier = modifier,
    )
}
