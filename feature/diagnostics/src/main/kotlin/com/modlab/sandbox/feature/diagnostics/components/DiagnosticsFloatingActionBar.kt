package com.modlab.sandbox.feature.diagnostics.components

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FloatingToolbarDefaults
import androidx.compose.material3.HorizontalFloatingToolbar
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.SplitButtonDefaults
import androidx.compose.material3.SplitButtonLayout
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import com.modlab.sandbox.core.designsystem.icon.ModLabIcons
import com.modlab.sandbox.core.designsystem.theme.ModLabSpacing
import com.modlab.sandbox.feature.diagnostics.DiagnosticsUiEvent

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun DiagnosticsFloatingActionBar(
    isExporting: Boolean,
    onEvent: (DiagnosticsUiEvent) -> Unit,
    modifier: Modifier = Modifier,
    onViewCrashLog: () -> Unit = {},
) {
    var menuExpanded by remember { mutableStateOf(false) }

    HorizontalFloatingToolbar(
        expanded = true,
        colors = FloatingToolbarDefaults.vibrantFloatingToolbarColors(),
        modifier = modifier.padding(bottom = FloatingToolbarDefaults.ScreenOffset),
    ) {
        Box {
            DiagnosticsExportSplitButton(
                isExporting = isExporting,
                menuExpanded = menuExpanded,
                onExportClick = { onEvent(DiagnosticsUiEvent.ExportDiagnosticJson) },
                onMenuToggle = { menuExpanded = it },
            )
            ExportOptionsMenu(
                expanded = menuExpanded,
                onDismiss = { menuExpanded = false },
                onEvent = onEvent,
                onViewCrashLog = onViewCrashLog,
            )
        }
        Spacer(modifier = Modifier.width(ModLabSpacing.ExtraSmall))
        IconButton(
            onClick = { onEvent(DiagnosticsUiEvent.CopyDiagnosticJson) },
            enabled = !isExporting,
        ) {
            Icon(
                imageVector = ModLabIcons.ContentCopy,
                contentDescription = "复制诊断 JSON",
            )
        }
        IconButton(
            onClick = { onEvent(DiagnosticsUiEvent.ShareDiagnosticJson) },
            enabled = !isExporting,
        ) {
            Icon(
                imageVector = ModLabIcons.Share,
                contentDescription = "系统分享诊断报告",
            )
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun DiagnosticsExportSplitButton(
    isExporting: Boolean,
    menuExpanded: Boolean,
    onExportClick: () -> Unit,
    onMenuToggle: (Boolean) -> Unit,
) {
    SplitButtonLayout(
        leadingButton = {
            SplitButtonDefaults.LeadingButton(
                onClick = onExportClick,
                enabled = !isExporting,
            ) {
                Icon(
                    imageVector = ModLabIcons.Download,
                    contentDescription = null,
                    modifier = Modifier.size(SplitButtonDefaults.LeadingIconSize),
                )
                Spacer(modifier = Modifier.width(ModLabSpacing.ExtraSmall))
                Text(text = if (isExporting) "导出中…" else "导出诊断")
            }
        },
        trailingButton = {
            SplitButtonDefaults.TrailingButton(
                checked = menuExpanded,
                onCheckedChange = onMenuToggle,
                enabled = !isExporting,
            ) {
                Icon(
                    imageVector = ModLabIcons.KeyboardArrowDown,
                    contentDescription = "更多导出操作",
                    modifier = Modifier.size(SplitButtonDefaults.TrailingIconSize),
                )
            }
        },
    )
}

@Composable
private fun ExportOptionsMenu(
    expanded: Boolean,
    onDismiss: () -> Unit,
    onEvent: (DiagnosticsUiEvent) -> Unit,
    onViewCrashLog: () -> Unit,
) {
    DropdownMenu(
        expanded = expanded,
        onDismissRequest = onDismiss,
    ) {
        DropdownMenuItem(
            text = { Text(text = "查看启动/闪退日志") },
            leadingIcon = { Icon(imageVector = ModLabIcons.BugReport, contentDescription = null) },
            onClick = {
                onDismiss()
                onViewCrashLog()
            },
        )
        DropdownMenuItem(
            text = { Text(text = "导出启动/闪退日志 (.txt)") },
            leadingIcon = { Icon(imageVector = ModLabIcons.Download, contentDescription = null) },
            onClick = {
                onDismiss()
                onEvent(DiagnosticsUiEvent.SaveLaunchCrashLog)
            },
        )
        DropdownMenuItem(
            text = { Text(text = "分享启动/闪退日志") },
            leadingIcon = { Icon(imageVector = ModLabIcons.Share, contentDescription = null) },
            onClick = {
                onDismiss()
                onEvent(DiagnosticsUiEvent.ShareLaunchCrashLog)
            },
        )
        DropdownMenuItem(
            text = { Text(text = "保存 JSON 文件 (SAF)") },
            leadingIcon = { Icon(imageVector = ModLabIcons.Download, contentDescription = null) },
            onClick = {
                onDismiss()
                onEvent(DiagnosticsUiEvent.SaveDiagnosticJson)
            },
        )
        DropdownMenuItem(
            text = { Text(text = "导出并复制 JSON") },
            leadingIcon = { Icon(imageVector = ModLabIcons.ContentCopy, contentDescription = null) },
            onClick = {
                onDismiss()
                onEvent(DiagnosticsUiEvent.CopyDiagnosticJson)
            },
        )
        DropdownMenuItem(
            text = { Text(text = "导出并系统分享") },
            leadingIcon = { Icon(imageVector = ModLabIcons.Share, contentDescription = null) },
            onClick = {
                onDismiss()
                onEvent(DiagnosticsUiEvent.ShareDiagnosticJson)
            },
        )
    }
}
