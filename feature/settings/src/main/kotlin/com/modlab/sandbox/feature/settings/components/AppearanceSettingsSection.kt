package com.modlab.sandbox.feature.settings.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import com.modlab.sandbox.core.data.preferences.ThemeMode
import com.modlab.sandbox.core.data.preferences.UserPreferences
import com.modlab.sandbox.core.designsystem.components.ModLabIconTone
import com.modlab.sandbox.core.designsystem.components.ModLabOptionInfoSpec
import com.modlab.sandbox.core.designsystem.components.ModLabSingleChoiceSegmentedRow
import com.modlab.sandbox.core.designsystem.components.ModLabTonalIconBadge
import com.modlab.sandbox.core.designsystem.icon.ModLabIcons
import com.modlab.sandbox.core.designsystem.theme.ModLabSpacing
import com.modlab.sandbox.core.model.IconBadgePolicy
import com.modlab.sandbox.feature.settings.SettingsUiEvent

/**
 * Group 1: Appearance & Display (theme mode, dynamic color, and sandbox icon badge + live preview).
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun AppearanceSettingsSection(
    preferences: UserPreferences,
    iconBadgePolicy: IconBadgePolicy,
    isUpdating: Boolean,
    onEvent: (SettingsUiEvent) -> Unit,
    onShowInfo: (ModLabOptionInfoSpec) -> Unit,
    modifier: Modifier = Modifier,
) {
    val itemCount = if (iconBadgePolicy.enabled) EXPANDED_APPEARANCE_COUNT else COLLAPSED_APPEARANCE_COUNT

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(ModLabSpacing.Small),
    ) {
        SettingsSectionHeader(title = "外观与显示")
        Column(verticalArrangement = Arrangement.spacedBy(ListItemDefaults.SegmentedGap)) {
            ThemeModeCard(
                selectedMode = preferences.themeMode,
                enabled = !isUpdating,
                index = 0,
                count = itemCount,
                onSelectMode = { onEvent(SettingsUiEvent.SelectThemeMode(it)) },
            )
            SettingsSwitchRow(
                model = SettingsSwitchRowModel(
                    title = "壁纸动态取色",
                    supportingText = "自动提取系统壁纸色调，关闭后使用 ModLab 默认配色",
                    icon = ModLabIcons.Palette,
                    iconTone = ModLabIconTone.PRIMARY,
                    checked = preferences.dynamicColorEnabled,
                    enabled = !isUpdating,
                    onToggle = { onEvent(SettingsUiEvent.SetDynamicColorEnabled(it)) },
                ),
                index = 1,
                count = itemCount,
                onShowInfo = onShowInfo,
            )
            SettingsSwitchRow(
                model = SettingsSwitchRowModel(
                    title = "沙盒角标",
                    supportingText = "在应用图标、最近任务和桌面快捷方式上显示沙盒标识",
                    icon = ModLabIcons.VerifiedUser,
                    iconTone = ModLabIconTone.PRIMARY,
                    checked = iconBadgePolicy.enabled,
                    enabled = !isUpdating,
                    onToggle = { onEvent(SettingsUiEvent.SetShowSandboxIconBadge(it)) },
                ),
                index = 2,
                count = itemCount,
                onShowInfo = onShowInfo,
            )
            AnimatedVisibility(
                visible = iconBadgePolicy.enabled,
                enter = expandVertically(MaterialTheme.motionScheme.defaultSpatialSpec()) +
                    fadeIn(MaterialTheme.motionScheme.defaultEffectsSpec()),
                exit = shrinkVertically(MaterialTheme.motionScheme.defaultSpatialSpec()) +
                    fadeOut(MaterialTheme.motionScheme.defaultEffectsSpec()),
            ) {
                SandboxIconBadgePreviewCard(
                    selectedPosition = iconBadgePolicy.position,
                    enabled = !isUpdating,
                    index = 3,
                    count = EXPANDED_APPEARANCE_COUNT,
                    onSelectPosition = { onEvent(SettingsUiEvent.SetSandboxIconBadgePosition(it)) },
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun ThemeModeCard(
    selectedMode: ThemeMode,
    enabled: Boolean,
    index: Int,
    count: Int,
    onSelectMode: (ThemeMode) -> Unit,
) {
    val shapes = ListItemDefaults.segmentedShapes(index = index, count = count)
    Surface(
        shape = shapes.shape,
        color = MaterialTheme.colorScheme.surfaceContainerLowest,
        contentColor = MaterialTheme.colorScheme.onSurface,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(ModLabSpacing.Medium),
            verticalArrangement = Arrangement.spacedBy(ModLabSpacing.Small),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(ModLabSpacing.Medium),
            ) {
                ModLabTonalIconBadge(
                    icon = selectedMode.toIcon(),
                    tone = ModLabIconTone.PRIMARY,
                )
                Column(verticalArrangement = Arrangement.spacedBy(ModLabSpacing.ExtraSmall)) {
                    Text(
                        text = "深浅色主题",
                        style = MaterialTheme.typography.titleMedium,
                    )
                    Text(
                        text = "当前：${selectedMode.toLabel()}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            ModLabSingleChoiceSegmentedRow(
                items = ThemeMode.entries,
                selectedItem = selectedMode,
                labelProvider = { it.toLabel() },
                iconProvider = { it.toIcon() },
                enabled = enabled,
                onSelect = onSelectMode,
            )
        }
    }
}

private fun ThemeMode.toLabel(): String = when (this) {
    ThemeMode.SYSTEM -> "跟随系统"
    ThemeMode.LIGHT -> "浅色"
    ThemeMode.DARK -> "深色"
}

@Composable
private fun ThemeMode.toIcon(): ImageVector = when (this) {
    ThemeMode.SYSTEM -> ModLabIcons.BrightnessAuto
    ThemeMode.LIGHT -> ModLabIcons.LightMode
    ThemeMode.DARK -> ModLabIcons.DarkMode
}

private const val COLLAPSED_APPEARANCE_COUNT = 3
private const val EXPANDED_APPEARANCE_COUNT = 4
