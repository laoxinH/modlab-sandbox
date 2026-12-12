package com.modlab.sandbox.feature.modules.components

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
import com.modlab.sandbox.feature.modules.ModuleSourceFilter

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun ModulesFilterBar(
    selectedFilter: ModuleSourceFilter,
    totalCount: Int,
    hostCount: Int,
    localCount: Int,
    onSelectFilter: (ModuleSourceFilter) -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(ModLabSpacing.Small),
    ) {
        SourceFilterToggle(
            label = "全部 ($totalCount)",
            checked = selectedFilter == ModuleSourceFilter.ALL,
            onClick = { onSelectFilter(ModuleSourceFilter.ALL) },
        )
        SourceFilterToggle(
            label = "宿主机 ($hostCount)",
            checked = selectedFilter == ModuleSourceFilter.HOST_INSTALLED,
            onClick = { onSelectFilter(ModuleSourceFilter.HOST_INSTALLED) },
        )
        SourceFilterToggle(
            label = "本地 ($localCount)",
            checked = selectedFilter == ModuleSourceFilter.LOCAL_IMPORTED,
            onClick = { onSelectFilter(ModuleSourceFilter.LOCAL_IMPORTED) },
        )
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun SourceFilterToggle(label: String, checked: Boolean, onClick: () -> Unit) {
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
