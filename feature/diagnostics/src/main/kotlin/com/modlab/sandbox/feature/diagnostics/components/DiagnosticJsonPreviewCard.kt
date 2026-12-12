package com.modlab.sandbox.feature.diagnostics.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.DataObject
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalToggleButton
import androidx.compose.material3.Icon
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import com.modlab.sandbox.core.designsystem.theme.ModLabSpacing
import com.modlab.sandbox.feature.diagnostics.DiagnosticsUiEvent
import com.modlab.sandbox.feature.diagnostics.DiagnosticsUiState

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun DiagnosticJsonPreviewCard(
    uiState: DiagnosticsUiState,
    onEvent: (DiagnosticsUiEvent) -> Unit,
    modifier: Modifier = Modifier,
) {
    Card(
        modifier = modifier
            .fillMaxWidth()
            .animateContentSize(animationSpec = MaterialTheme.motionScheme.defaultSpatialSpec()),
        shape = MaterialTheme.shapes.large,
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
            contentColor = MaterialTheme.colorScheme.onSurface,
        ),
    ) {
        Column(
            modifier = Modifier.padding(ModLabSpacing.Medium),
            verticalArrangement = Arrangement.spacedBy(ModLabSpacing.Small),
        ) {
            JsonPreviewHeader(
                hasJson = uiState.exportedJson != null,
                isExpanded = uiState.isJsonPreviewExpanded,
                onToggleExpanded = { onEvent(DiagnosticsUiEvent.ToggleJsonPreview) },
            )
            JsonPreviewBody(uiState = uiState, onEvent = onEvent)
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun JsonPreviewHeader(hasJson: Boolean, isExpanded: Boolean, onToggleExpanded: () -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            horizontalArrangement = Arrangement.spacedBy(ModLabSpacing.Small),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = Icons.Rounded.DataObject,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
            )
            Text(
                text = "诊断 JSON 快照",
                style = MaterialTheme.typography.titleMediumEmphasized,
            )
        }
        if (hasJson) {
            FilledTonalToggleButton(
                checked = isExpanded,
                onCheckedChange = { onToggleExpanded() },
            ) {
                Icon(
                    imageVector = if (isExpanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                    contentDescription = if (isExpanded) "收起预览" else "展开预览",
                )
                Text(
                    text = if (isExpanded) "收起" else "展开",
                    modifier = Modifier.padding(start = ModLabSpacing.ExtraSmall),
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun JsonPreviewBody(uiState: DiagnosticsUiState, onEvent: (DiagnosticsUiEvent) -> Unit) {
    val exportedJson = uiState.exportedJson
    when {
        uiState.isExporting -> {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = ModLabSpacing.Medium),
                horizontalArrangement = Arrangement.spacedBy(ModLabSpacing.Medium),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                LoadingIndicator()
                Text(
                    text = "正在采集引擎健康快照并生成 JSON…",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        exportedJson == null -> {
            Text(
                text = "点击下方操作栏导出当前引擎健康与运行环境 JSON 诊断报告，便于复制剪贴板或通过系统分享上报。",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        else -> {
            AnimatedVisibility(
                visible = uiState.isJsonPreviewExpanded,
                enter = expandVertically(MaterialTheme.motionScheme.defaultSpatialSpec()) +
                    fadeIn(MaterialTheme.motionScheme.defaultEffectsSpec()),
                exit = shrinkVertically(MaterialTheme.motionScheme.defaultSpatialSpec()) +
                    fadeOut(MaterialTheme.motionScheme.defaultEffectsSpec()),
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(ModLabSpacing.Small)) {
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = MaterialTheme.shapes.medium,
                        color = MaterialTheme.colorScheme.surfaceContainerHighest,
                    ) {
                        SelectionContainer {
                            Text(
                                text = exportedJson,
                                style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                                color = MaterialTheme.colorScheme.onSurface,
                                modifier = Modifier
                                    .horizontalScroll(rememberScrollState())
                                    .padding(ModLabSpacing.Medium),
                            )
                        }
                    }
                    JsonQuickActionRow(onEvent = onEvent)
                }
            }
        }
    }
}

@Composable
private fun JsonQuickActionRow(onEvent: (DiagnosticsUiEvent) -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.End,
    ) {
        TextButton(onClick = { onEvent(DiagnosticsUiEvent.CopyDiagnosticJson) }) {
            Icon(imageVector = Icons.Rounded.ContentCopy, contentDescription = null)
            Text(
                text = "复制 JSON",
                modifier = Modifier.padding(start = ModLabSpacing.ExtraSmall),
            )
        }
        TextButton(onClick = { onEvent(DiagnosticsUiEvent.ShareDiagnosticJson) }) {
            Icon(imageVector = Icons.Rounded.Share, contentDescription = null)
            Text(
                text = "系统分享",
                modifier = Modifier.padding(start = ModLabSpacing.ExtraSmall),
            )
        }
    }
}
