package com.modlab.sandbox.feature.settings.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.BugReport
import androidx.compose.material.icons.rounded.Code
import androidx.compose.material.icons.rounded.FolderCopy
import androidx.compose.material.icons.rounded.Terminal
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import com.modlab.sandbox.core.data.preferences.UserPreferences
import com.modlab.sandbox.core.designsystem.components.ModLabSegmentedListItem
import com.modlab.sandbox.core.designsystem.theme.ModLabSpacing
import com.modlab.sandbox.feature.settings.SettingsUiEvent

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun EngineSettingsSection(
    preferences: UserPreferences,
    isUpdating: Boolean,
    onEvent: (SettingsUiEvent) -> Unit,
    modifier: Modifier = Modifier,
) {
    val rows = buildEngineSettingRows(preferences, onEvent)

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(ModLabSpacing.Small),
    ) {
        SettingsSectionHeader(title = "引擎")
        Column(verticalArrangement = Arrangement.spacedBy(ListItemDefaults.SegmentedGap)) {
            rows.forEachIndexed { index, row ->
                EngineSettingRow(
                    row = row,
                    index = index,
                    count = rows.size,
                    enabled = !isUpdating,
                )
            }
        }
    }
}

@Composable
private fun EngineSettingRow(row: EngineSettingRowModel, index: Int, count: Int, enabled: Boolean) {
    ModLabSegmentedListItem(
        index = index,
        count = count,
        onClick = { row.onToggle(!row.checked) },
        enabled = enabled,
        leadingContent = {
            Icon(
                imageVector = row.icon,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
            )
        },
        supportingContent = {
            Text(
                text = row.supportingText,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        },
        trailingContent = {
            ExpressiveToggleControl(
                checked = row.checked,
                onCheckedChange = row.onToggle,
                enabled = enabled,
            )
        },
    ) {
        Text(
            text = row.title,
            style = MaterialTheme.typography.titleMedium,
        )
    }
}

private data class EngineSettingRowModel(
    val title: String,
    val supportingText: String,
    val icon: ImageVector,
    val checked: Boolean,
    val onToggle: (Boolean) -> Unit,
)

private fun buildEngineSettingRows(
    preferences: UserPreferences,
    onEvent: (SettingsUiEvent) -> Unit,
): List<EngineSettingRowModel> = listOf(
    EngineSettingRowModel(
        title = "Xposed 引擎",
        supportingText = "在客体进程冷启动时注入 LSPlant 与 libxposed API 102 运行时",
        icon = Icons.Rounded.Code,
        checked = preferences.xposedEnabled,
        onToggle = { onEvent(SettingsUiEvent.SetXposedEnabled(it)) },
    ),
    EngineSettingRowModel(
        title = "Native IO 隔离引擎",
        supportingText = "启用 ByteHook PltHookBackend 重定向 POSIX 文件与目录访问",
        icon = Icons.Rounded.FolderCopy,
        checked = preferences.nativeIoEnabled,
        onToggle = { onEvent(SettingsUiEvent.SetNativeIoEnabled(it)) },
    ),
    EngineSettingRowModel(
        title = "Xposed 调试日志",
        supportingText = "记录模块加载、作用域匹配与 Chain 拦截器详细诊断日志",
        icon = Icons.Rounded.BugReport,
        checked = preferences.xposedDebugLogEnabled,
        onToggle = { onEvent(SettingsUiEvent.SetXposedDebugLogEnabled(it)) },
    ),
    EngineSettingRowModel(
        title = "Native IO 调试日志",
        supportingText = "记录路径重定向命中详情与 PLT Hook 挂载状态（仅排查时开启）",
        icon = Icons.Rounded.Terminal,
        checked = preferences.nativeIoDebugLogEnabled,
        onToggle = { onEvent(SettingsUiEvent.SetNativeIoDebugLogEnabled(it)) },
    ),
)
