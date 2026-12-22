package com.modlab.sandbox.feature.diagnostics.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import com.modlab.sandbox.core.designsystem.icon.ModLabIcons
import com.modlab.sandbox.core.designsystem.theme.ModLabSpacing
import com.modlab.sandbox.core.model.XposedLogLevel
import com.modlab.sandbox.feature.diagnostics.DiagnosticsUiEvent
import com.modlab.sandbox.feature.diagnostics.DiagnosticsUiState

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun XposedLogTabContent(
    uiState: DiagnosticsUiState,
    onEvent: (DiagnosticsUiEvent) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(horizontal = ModLabSpacing.Medium, vertical = ModLabSpacing.Small),
        verticalArrangement = Arrangement.spacedBy(ModLabSpacing.Small),
    ) {
        XposedLogFilterBar(
            uiState = uiState,
            onEvent = onEvent,
        )
        LogSummaryHeader(
            filteredCount = uiState.filteredXposedLogs.size,
            totalCount = uiState.xposedLogs.size,
            hasActiveFilters = uiState.hasActiveLogFilters,
            onResetFilters = {
                onEvent(DiagnosticsUiEvent.SelectModuleFilter(null))
                onEvent(DiagnosticsUiEvent.SelectMinLogLevel(XposedLogLevel.VERBOSE))
                onEvent(DiagnosticsUiEvent.UpdateLogSearchQuery(""))
            },
        )
        if (uiState.filteredXposedLogs.isEmpty()) {
            XposedLogEmptyCard(
                hasAnyLogs = uiState.xposedLogs.isNotEmpty(),
                selectedModuleFilter = uiState.selectedModuleFilter,
                onResetFilters = {
                    onEvent(DiagnosticsUiEvent.SelectModuleFilter(null))
                    onEvent(DiagnosticsUiEvent.SelectMinLogLevel(XposedLogLevel.VERBOSE))
                    onEvent(DiagnosticsUiEvent.UpdateLogSearchQuery(""))
                },
            )
        } else {
            LazyColumn(
                modifier = Modifier.weight(1f),
                contentPadding = PaddingValues(bottom = ModLabSpacing.Large),
                verticalArrangement = Arrangement.spacedBy(ModLabSpacing.Small),
            ) {
                items(
                    items = uiState.filteredXposedLogs.asReversed(),
                    key = { it.id },
                ) { entry ->
                    XposedLogItemRow(
                        entry = entry,
                        isExpanded = entry.id in uiState.expandedLogIds,
                        onToggleExpand = { onEvent(DiagnosticsUiEvent.ToggleLogExpanded(entry.id)) },
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun LogSummaryHeader(
    filteredCount: Int,
    totalCount: Int,
    hasActiveFilters: Boolean,
    onResetFilters: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = ModLabSpacing.ExtraSmall),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = "显示 $filteredCount / $totalCount 条运行日志",
            style = MaterialTheme.typography.titleSmallEmphasized,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (hasActiveFilters) {
            TextButton(onClick = onResetFilters) {
                Text(text = "重置筛选")
            }
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun XposedLogEmptyCard(hasAnyLogs: Boolean, selectedModuleFilter: String?, onResetFilters: () -> Unit) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = ModLabSpacing.Medium),
        shape = MaterialTheme.shapes.large,
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerLowest,
        ),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(ModLabSpacing.Large),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(ModLabSpacing.Medium),
        ) {
            Surface(
                shape = MaterialTheme.shapes.extraLarge,
                color = MaterialTheme.colorScheme.secondaryContainer,
                contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
            ) {
                Icon(
                    imageVector = ModLabIcons.Terminal,
                    contentDescription = null,
                    modifier = Modifier.padding(ModLabSpacing.Medium),
                )
            }
            Text(
                text = if (hasAnyLogs) "当前筛选条件下无匹配日志" else "暂无模块运行日志",
                style = MaterialTheme.typography.titleMediumEmphasized,
                textAlign = TextAlign.Center,
            )
            Text(
                text = buildEmptyDescription(hasAnyLogs, selectedModuleFilter),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
            if (hasAnyLogs || selectedModuleFilter != null) {
                TextButton(onClick = onResetFilters) {
                    Text(text = "查看全部日志")
                }
            }
        }
    }
}

private fun buildEmptyDescription(hasAnyLogs: Boolean, selectedModuleFilter: String?): String = when {
    hasAnyLogs -> "请调整模块筛选、日志级别或搜索关键词以查看其他已捕获的 Xposed 日志。"

    selectedModuleFilter != null ->
        "尚未收到模块 $selectedModuleFilter 的运行时日志，启动命中该模块的沙盒应用后将实时回流。"

    else -> "启动命中已启用模块的沙盒应用后，模块运行日志与异常堆栈将实时显示在这里。"
}
