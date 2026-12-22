package com.modlab.sandbox.feature.settings.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.width
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.style.TextOverflow
import com.modlab.sandbox.core.designsystem.components.ModLabExpressiveSwitch
import com.modlab.sandbox.core.designsystem.components.ModLabIconTone
import com.modlab.sandbox.core.designsystem.components.ModLabInfoIconButton
import com.modlab.sandbox.core.designsystem.components.ModLabOptionInfoSpec
import com.modlab.sandbox.core.designsystem.components.ModLabSectionHeader
import com.modlab.sandbox.core.designsystem.components.ModLabSegmentedListItem
import com.modlab.sandbox.core.designsystem.components.ModLabTonalIconBadge
import com.modlab.sandbox.core.designsystem.components.ModLabTonePill
import com.modlab.sandbox.core.designsystem.icon.ModLabIcons
import com.modlab.sandbox.core.designsystem.theme.ModLabSpacing

@Composable
internal fun SettingsSectionHeader(title: String, modifier: Modifier = Modifier) {
    ModLabSectionHeader(title = title, modifier = modifier)
}

internal data class SettingsSwitchRowModel(
    val title: String,
    val supportingText: String,
    val icon: ImageVector,
    val iconTone: ModLabIconTone,
    val checked: Boolean,
    val enabled: Boolean = true,
    val warningTag: String? = null,
    val warningTone: ModLabIconTone = ModLabIconTone.TERTIARY,
    val infoSpec: ModLabOptionInfoSpec? = null,
    val onToggle: (Boolean) -> Unit,
)

@Composable
internal fun SettingsSwitchRow(
    model: SettingsSwitchRowModel,
    index: Int,
    count: Int,
    onShowInfo: (ModLabOptionInfoSpec) -> Unit,
    modifier: Modifier = Modifier,
) {
    ModLabSegmentedListItem(
        index = index,
        count = count,
        onClick = { model.onToggle(!model.checked) },
        enabled = model.enabled,
        modifier = modifier,
        leadingContent = {
            ModLabTonalIconBadge(
                icon = model.icon,
                tone = model.iconTone,
            )
        },
        supportingContent = {
            Text(
                text = model.supportingText,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        },
        trailingContent = {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(ModLabSpacing.ExtraSmall),
            ) {
                model.infoSpec?.let { spec ->
                    ModLabInfoIconButton(
                        onClick = { onShowInfo(spec) },
                        contentDescription = "查看${model.title}说明",
                    )
                }
                ModLabExpressiveSwitch(
                    checked = model.checked,
                    onCheckedChange = model.onToggle,
                    enabled = model.enabled,
                )
            }
        },
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(ModLabSpacing.Small),
        ) {
            Text(
                text = model.title,
                style = MaterialTheme.typography.titleMedium,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false),
            )
            model.warningTag?.let { tag ->
                ModLabTonePill(text = tag, tone = model.warningTone)
            }
        }
    }
}

@Suppress("LongParameterList")
@Composable
internal fun SettingsNavigationRow(
    title: String,
    supportingText: String,
    icon: ImageVector,
    iconTone: ModLabIconTone,
    index: Int,
    count: Int,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    infoSpec: ModLabOptionInfoSpec? = null,
    onShowInfo: (ModLabOptionInfoSpec) -> Unit = {},
    leadingBadge: (@Composable () -> Unit)? = null,
) {
    ModLabSegmentedListItem(
        index = index,
        count = count,
        onClick = onClick,
        enabled = enabled,
        modifier = modifier,
        leadingContent = {
            if (leadingBadge != null) {
                leadingBadge()
            } else {
                ModLabTonalIconBadge(icon = icon, tone = iconTone)
            }
        },
        supportingContent = {
            Text(
                text = supportingText,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        },
        trailingContent = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                infoSpec?.let { spec ->
                    ModLabInfoIconButton(
                        onClick = { onShowInfo(spec) },
                        contentDescription = "查看${title}说明",
                    )
                    Spacer(modifier = Modifier.width(ModLabSpacing.ExtraSmall))
                }
                Icon(
                    imageVector = ModLabIcons.KeyboardArrowRight,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.titleMedium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun SettingsResetConfirmDialog(onConfirm: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        icon = {
            ModLabTonalIconBadge(
                icon = ModLabIcons.RestartAlt,
                tone = ModLabIconTone.ERROR,
            )
        },
        title = {
            Text(
                text = "恢复默认设置？",
                style = MaterialTheme.typography.titleLargeEmphasized,
            )
        },
        text = {
            Text(
                text = "将把外观主题、沙盒角标、公共文件夹共享、隐身与防检测以及引擎偏好恢复为默认值。已安装的沙盒应用与数据不会被删除。",
                style = MaterialTheme.typography.bodyMedium,
            )
        },
        confirmButton = {
            TextButton(onClick = onConfirm) {
                Text(text = "确认恢复", color = MaterialTheme.colorScheme.error)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(text = "取消")
            }
        },
    )
}
