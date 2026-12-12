package com.modlab.sandbox.feature.settings.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.BrightnessAuto
import androidx.compose.material.icons.rounded.DarkMode
import androidx.compose.material.icons.rounded.LightMode
import androidx.compose.material.icons.rounded.Palette
import androidx.compose.material3.ButtonGroupDefaults
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalToggleButton
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.ToggleButtonDefaults
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import com.modlab.sandbox.core.data.preferences.ThemeMode
import com.modlab.sandbox.core.data.preferences.UserPreferences
import com.modlab.sandbox.core.designsystem.components.ModLabSegmentedListItem
import com.modlab.sandbox.core.designsystem.theme.ModLabSpacing
import com.modlab.sandbox.feature.settings.SettingsUiEvent

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun AppearanceSettingsSection(
    preferences: UserPreferences,
    isUpdating: Boolean,
    onEvent: (SettingsUiEvent) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(ModLabSpacing.Small),
    ) {
        SettingsSectionHeader(title = "外观")
        Column(verticalArrangement = Arrangement.spacedBy(ListItemDefaults.SegmentedGap)) {
            ModLabSegmentedListItem(
                index = 0,
                count = APPEARANCE_ITEM_COUNT,
                onClick = {},
                enabled = !isUpdating,
                supportingContent = {
                    ThemeModeSelectorRow(
                        selectedMode = preferences.themeMode,
                        enabled = !isUpdating,
                        onSelectMode = { onEvent(SettingsUiEvent.SelectThemeMode(it)) },
                    )
                },
            ) {
                Text(
                    text = "深浅色主题",
                    style = MaterialTheme.typography.titleMedium,
                )
            }
            ModLabSegmentedListItem(
                index = 1,
                count = APPEARANCE_ITEM_COUNT,
                onClick = { onEvent(SettingsUiEvent.SetDynamicColorEnabled(!preferences.dynamicColorEnabled)) },
                enabled = !isUpdating,
                leadingContent = {
                    Icon(
                        imageVector = Icons.Rounded.Palette,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                    )
                },
                supportingContent = {
                    Text(
                        text = "启用 Material You 壁纸动态取色（关闭时回退 ModLab 品牌配色）",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                },
                trailingContent = {
                    ExpressiveToggleControl(
                        checked = preferences.dynamicColorEnabled,
                        onCheckedChange = { onEvent(SettingsUiEvent.SetDynamicColorEnabled(it)) },
                        enabled = !isUpdating,
                    )
                },
            ) {
                Text(
                    text = "Dynamic Color 动态取色",
                    style = MaterialTheme.typography.titleMedium,
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun ThemeModeSelectorRow(selectedMode: ThemeMode, enabled: Boolean, onSelectMode: (ThemeMode) -> Unit) {
    val modes = ThemeMode.entries
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = ModLabSpacing.Small),
        horizontalArrangement = Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween),
    ) {
        modes.forEachIndexed { index, mode ->
            val shapes = when (index) {
                0 -> ButtonGroupDefaults.connectedLeadingButtonShapes()
                modes.lastIndex -> ButtonGroupDefaults.connectedTrailingButtonShapes()
                else -> ButtonGroupDefaults.connectedMiddleButtonShapes()
            }
            FilledTonalToggleButton(
                checked = selectedMode == mode,
                onCheckedChange = { if (it) onSelectMode(mode) },
                enabled = enabled,
                shapes = shapes,
                modifier = Modifier.weight(1f),
            ) {
                Icon(
                    imageVector = mode.toIcon(),
                    contentDescription = null,
                    modifier = Modifier.size(ToggleButtonDefaults.IconSize),
                )
                Spacer(modifier = Modifier.width(ToggleButtonDefaults.IconSpacing))
                Text(
                    text = mode.toLabel(),
                    style = MaterialTheme.typography.labelLargeEmphasized,
                    maxLines = 1,
                )
            }
        }
    }
}

private fun ThemeMode.toLabel(): String = when (this) {
    ThemeMode.SYSTEM -> "跟随系统"
    ThemeMode.LIGHT -> "浅色"
    ThemeMode.DARK -> "深色"
}

private fun ThemeMode.toIcon(): ImageVector = when (this) {
    ThemeMode.SYSTEM -> Icons.Rounded.BrightnessAuto
    ThemeMode.LIGHT -> Icons.Rounded.LightMode
    ThemeMode.DARK -> Icons.Rounded.DarkMode
}

private const val APPEARANCE_ITEM_COUNT = 2
