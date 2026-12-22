package com.modlab.sandbox.feature.settings.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import com.modlab.sandbox.core.data.preferences.UserPreferences
import com.modlab.sandbox.core.designsystem.components.ModLabIconTone
import com.modlab.sandbox.core.designsystem.components.ModLabOptionInfoSpec
import com.modlab.sandbox.core.designsystem.components.ModLabSegmentedListItem
import com.modlab.sandbox.core.designsystem.components.ModLabStealthOptionSpecs
import com.modlab.sandbox.core.designsystem.components.ModLabTonalIconBadge
import com.modlab.sandbox.core.designsystem.icon.ModLabIcons
import com.modlab.sandbox.core.designsystem.motion.LocalModLabReducedMotion
import com.modlab.sandbox.core.designsystem.motion.ModLabMotion
import com.modlab.sandbox.core.designsystem.theme.ModLabSpacing
import com.modlab.sandbox.feature.settings.SettingsUiEvent

/**
 * Group 4: Engine & Developer Options (core engine toggles + default-collapsed developer debug logs).
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun EngineSettingsSection(
    preferences: UserPreferences,
    isUpdating: Boolean,
    onEvent: (SettingsUiEvent) -> Unit,
    onShowInfo: (ModLabOptionInfoSpec) -> Unit,
    modifier: Modifier = Modifier,
) {
    var developerExpanded by rememberSaveable { mutableStateOf(false) }
    val enabledDebugCount = listOf(
        preferences.xposedDebugLogEnabled,
        preferences.nativeIoDebugLogEnabled,
    ).count { it }
    val totalCount = if (developerExpanded) EXPANDED_ENGINE_COUNT else COLLAPSED_ENGINE_COUNT

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(ModLabSpacing.Small),
    ) {
        SettingsSectionHeader(title = "引擎与开发者选项")
        Column(verticalArrangement = Arrangement.spacedBy(ListItemDefaults.SegmentedGap)) {
            SettingsSwitchRow(
                model = SettingsSwitchRowModel(
                    title = "Xposed 模块引擎",
                    supportingText = "启动沙盒应用时自动加载已启用的模块",
                    icon = ModLabIcons.Code,
                    iconTone = ModLabIconTone.NEUTRAL,
                    checked = preferences.xposedEnabled,
                    enabled = !isUpdating,
                    infoSpec = ModLabStealthOptionSpecs.xposedEngine,
                    onToggle = { onEvent(SettingsUiEvent.SetXposedEnabled(it)) },
                ),
                index = 0,
                count = totalCount,
                onShowInfo = onShowInfo,
            )
            SettingsSwitchRow(
                model = SettingsSwitchRowModel(
                    title = "文件隔离引擎",
                    supportingText = "将沙盒应用的私有数据与本机彻底隔离",
                    icon = ModLabIcons.FolderCopy,
                    iconTone = ModLabIconTone.NEUTRAL,
                    checked = preferences.nativeIoEnabled,
                    enabled = !isUpdating,
                    infoSpec = ModLabStealthOptionSpecs.nativeIoEngine,
                    onToggle = { onEvent(SettingsUiEvent.SetNativeIoEnabled(it)) },
                ),
                index = 1,
                count = totalCount,
                onShowInfo = onShowInfo,
            )
            DeveloperExpanderRow(
                expanded = developerExpanded,
                enabledDebugCount = enabledDebugCount,
                index = 2,
                count = totalCount,
                onToggleExpanded = { developerExpanded = !developerExpanded },
            )
            val motionScheme = MaterialTheme.motionScheme
            val reducedMotion = LocalModLabReducedMotion.current
            AnimatedVisibility(
                visible = developerExpanded,
                enter = ModLabMotion.expandSection(motionScheme, reducedMotion),
                exit = ModLabMotion.collapseSection(motionScheme, reducedMotion),
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(ListItemDefaults.SegmentedGap)) {
                    SettingsSwitchRow(
                        model = SettingsSwitchRowModel(
                            title = "Xposed 调试日志",
                            supportingText = "输出更详细的模块加载与钩子执行记录（仅排错开启）",
                            icon = ModLabIcons.BugReport,
                            iconTone = ModLabIconTone.NEUTRAL,
                            checked = preferences.xposedDebugLogEnabled,
                            enabled = !isUpdating,
                            onToggle = { onEvent(SettingsUiEvent.SetXposedDebugLogEnabled(it)) },
                        ),
                        index = 3,
                        count = EXPANDED_ENGINE_COUNT,
                        onShowInfo = onShowInfo,
                    )
                    SettingsSwitchRow(
                        model = SettingsSwitchRowModel(
                            title = "文件隔离调试日志",
                            supportingText = "记录文件路径重定向详情，会增加日志量（仅排错开启）",
                            icon = ModLabIcons.Terminal,
                            iconTone = ModLabIconTone.NEUTRAL,
                            checked = preferences.nativeIoDebugLogEnabled,
                            enabled = !isUpdating,
                            onToggle = { onEvent(SettingsUiEvent.SetNativeIoDebugLogEnabled(it)) },
                        ),
                        index = 4,
                        count = EXPANDED_ENGINE_COUNT,
                        onShowInfo = onShowInfo,
                    )
                }
            }
        }
    }
}

@Composable
private fun DeveloperExpanderRow(
    expanded: Boolean,
    enabledDebugCount: Int,
    index: Int,
    count: Int,
    onToggleExpanded: () -> Unit,
) {
    val summary = when {
        enabledDebugCount > 0 -> "已开启 $enabledDebugCount 项调试日志 · 点击${if (expanded) "收起" else "展开"}"
        expanded -> "仅在排查崩溃或模块问题时开启调试日志"
        else -> "默认关闭 · 含 Xposed 与文件隔离调试日志"
    }
    ModLabSegmentedListItem(
        index = index,
        count = count,
        onClick = onToggleExpanded,
        leadingContent = {
            ModLabTonalIconBadge(
                icon = ModLabIcons.BugReport,
                tone = ModLabIconTone.NEUTRAL,
            )
        },
        supportingContent = {
            Text(
                text = summary,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        },
        trailingContent = {
            val chevronRotation by ModLabMotion.animateChevronRotationAsState(
                expanded = expanded,
                label = "DeveloperSectionChevron",
            )
            Icon(
                imageVector = ModLabIcons.KeyboardArrowDown,
                contentDescription = if (expanded) "收起开发者排错选项" else "展开开发者排错选项",
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.rotate(chevronRotation),
            )
        },
    ) {
        Text(
            text = "开发者排错选项",
            style = MaterialTheme.typography.titleMedium,
        )
    }
}

private const val COLLAPSED_ENGINE_COUNT = 3
private const val EXPANDED_ENGINE_COUNT = 5
