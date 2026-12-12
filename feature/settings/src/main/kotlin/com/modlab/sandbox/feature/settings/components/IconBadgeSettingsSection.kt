package com.modlab.sandbox.feature.settings.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import com.modlab.sandbox.core.designsystem.components.ModLabSegmentedListItem
import com.modlab.sandbox.core.designsystem.icon.ModLabIcons
import com.modlab.sandbox.core.designsystem.theme.ModLabSpacing
import com.modlab.sandbox.core.model.IconBadgePolicy
import com.modlab.sandbox.core.model.IconBadgePosition
import com.modlab.sandbox.feature.settings.SettingsUiEvent

private const val BADGE_SECTION_EXPANDED_COUNT = 2
private const val BADGE_SECTION_COLLAPSED_COUNT = 1

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun IconBadgeSettingsSection(
    iconBadgePolicy: IconBadgePolicy,
    isUpdating: Boolean,
    onEvent: (SettingsUiEvent) -> Unit,
    modifier: Modifier = Modifier,
) {
    val itemCount = if (iconBadgePolicy.enabled) BADGE_SECTION_EXPANDED_COUNT else BADGE_SECTION_COLLAPSED_COUNT

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(ModLabSpacing.Small),
    ) {
        SettingsSectionHeader(title = "应用图标角标")
        Column(verticalArrangement = Arrangement.spacedBy(ListItemDefaults.SegmentedGap)) {
            ModLabSegmentedListItem(
                index = 0,
                count = itemCount,
                onClick = { onEvent(SettingsUiEvent.SetShowSandboxIconBadge(!iconBadgePolicy.enabled)) },
                enabled = !isUpdating,
                leadingContent = {
                    Icon(ModLabIcons.VerifiedUser, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                },
                supportingContent = {
                    Text(
                        text = "在应用列表、系统后台卡片与桌面快捷方式中显示沙盒标识",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                },
                trailingContent = {
                    IconBadgeSwitch(
                        checked = iconBadgePolicy.enabled,
                        enabled = !isUpdating,
                        onCheckedChange = { onEvent(SettingsUiEvent.SetShowSandboxIconBadge(it)) },
                    )
                },
            ) {
                Text(text = "应用图标叠加沙盒角标", style = MaterialTheme.typography.titleMedium)
            }
            AnimatedVisibility(
                visible = iconBadgePolicy.enabled,
                enter = expandVertically(MaterialTheme.motionScheme.defaultSpatialSpec()) +
                    fadeIn(MaterialTheme.motionScheme.defaultEffectsSpec()),
                exit = shrinkVertically(MaterialTheme.motionScheme.defaultSpatialSpec()) +
                    fadeOut(MaterialTheme.motionScheme.defaultEffectsSpec()),
            ) {
                ModLabSegmentedListItem(
                    index = 1,
                    count = BADGE_SECTION_EXPANDED_COUNT,
                    onClick = {},
                    enabled = !isUpdating,
                    supportingContent = {
                        IconBadgePositionSelector(
                            selectedPosition = iconBadgePolicy.position,
                            enabled = !isUpdating,
                            onSelectPosition = { onEvent(SettingsUiEvent.SetSandboxIconBadgePosition(it)) },
                        )
                    },
                ) {
                    Text(text = "角标位置", style = MaterialTheme.typography.titleMedium)
                }
            }
        }
    }
}

@Composable
private fun IconBadgeSwitch(checked: Boolean, enabled: Boolean, onCheckedChange: (Boolean) -> Unit) {
    Switch(
        checked = checked,
        onCheckedChange = onCheckedChange,
        enabled = enabled,
        thumbContent = if (checked) {
            { Icon(ModLabIcons.Check, contentDescription = null, modifier = Modifier.size(SwitchDefaults.IconSize)) }
        } else {
            null
        },
    )
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun IconBadgePositionSelector(
    selectedPosition: IconBadgePosition,
    enabled: Boolean,
    onSelectPosition: (IconBadgePosition) -> Unit,
) {
    val positions = IconBadgePosition.entries
    SingleChoiceSegmentedButtonRow(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = ModLabSpacing.Small),
    ) {
        positions.forEachIndexed { index, position ->
            SegmentedButton(
                selected = selectedPosition == position,
                onClick = { onSelectPosition(position) },
                shape = SegmentedButtonDefaults.itemShape(index = index, count = positions.size),
                enabled = enabled,
                label = {
                    Text(
                        text = position.displayName,
                        style = MaterialTheme.typography.labelLargeEmphasized,
                        maxLines = 1,
                    )
                },
            )
        }
    }
}
