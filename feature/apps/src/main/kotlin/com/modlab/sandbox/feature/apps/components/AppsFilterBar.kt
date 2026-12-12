package com.modlab.sandbox.feature.apps.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalToggleButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import com.modlab.sandbox.core.designsystem.theme.ModLabSpacing
import com.modlab.sandbox.feature.apps.AppFilter

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun AppsFilterBar(
    selectedFilter: AppFilter,
    totalCount: Int,
    runningCount: Int,
    stoppedCount: Int,
    onSelectFilter: (AppFilter) -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(ModLabSpacing.Small),
    ) {
        FilterToggleItem(
            label = "全部 ($totalCount)",
            checked = selectedFilter == AppFilter.ALL,
            onClick = { onSelectFilter(AppFilter.ALL) },
        )
        FilterToggleItem(
            label = "运行中 ($runningCount)",
            checked = selectedFilter == AppFilter.RUNNING,
            onClick = { onSelectFilter(AppFilter.RUNNING) },
        )
        FilterToggleItem(
            label = "已停止 ($stoppedCount)",
            checked = selectedFilter == AppFilter.STOPPED,
            onClick = { onSelectFilter(AppFilter.STOPPED) },
        )
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun FilterToggleItem(label: String, checked: Boolean, onClick: () -> Unit) {
    FilledTonalToggleButton(
        checked = checked,
        onCheckedChange = { onClick() },
    ) {
        Text(
            text = label,
            style = if (checked) {
                MaterialTheme.typography.labelLargeEmphasized
            } else {
                MaterialTheme.typography.labelLarge
            },
        )
    }
}
