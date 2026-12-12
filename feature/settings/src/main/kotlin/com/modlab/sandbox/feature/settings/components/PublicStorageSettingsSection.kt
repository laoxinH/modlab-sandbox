package com.modlab.sandbox.feature.settings.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.FolderShared
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.PhotoLibrary
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import com.modlab.sandbox.core.data.preferences.UserPreferences
import com.modlab.sandbox.core.designsystem.components.ModLabSegmentedListItem
import com.modlab.sandbox.core.designsystem.theme.ModLabSpacing
import com.modlab.sandbox.core.model.SharedPublicDirectory
import com.modlab.sandbox.feature.settings.SettingsUiEvent

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun PublicStorageSettingsSection(
    preferences: UserPreferences,
    hasAllFilesAccess: Boolean,
    isUpdating: Boolean,
    onEvent: (SettingsUiEvent) -> Unit,
    onRequestStoragePermission: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val directories = SharedPublicDirectory.entries
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(ModLabSpacing.Small),
    ) {
        SettingsSectionHeader(title = "共享公共存储目录")
        if (!hasAllFilesAccess) {
            StoragePermissionNoticeCard(
                anyDirectoryEnabled = preferences.sharedPublicDirectories.isNotEmpty(),
                onRequestPermission = onRequestStoragePermission,
            )
        }
        Column(verticalArrangement = Arrangement.spacedBy(ListItemDefaults.SegmentedGap)) {
            directories.forEachIndexed { index, directory ->
                val checked = directory in preferences.sharedPublicDirectories
                PublicDirectoryRow(
                    directory = directory,
                    checked = checked,
                    index = index,
                    count = directories.size,
                    enabled = !isUpdating,
                    onToggle = { enabled ->
                        onEvent(SettingsUiEvent.SetSharedPublicDirectoryEnabled(directory, enabled))
                    },
                )
            }
        }
        Text(
            text = "开启后重启对应沙盒应用即可生效；私有应用数据（/data/data 与 Android/data）始终保持严格隔离。",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = ModLabSpacing.ExtraSmall),
        )
    }
}

@Composable
private fun StoragePermissionNoticeCard(anyDirectoryEnabled: Boolean, onRequestPermission: () -> Unit) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.secondaryContainer,
            contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
        ),
        shape = MaterialTheme.shapes.large,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(ModLabSpacing.Medium),
            horizontalArrangement = Arrangement.spacedBy(ModLabSpacing.Medium),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(imageVector = Icons.Rounded.FolderShared, contentDescription = null)
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(ModLabSpacing.ExtraSmall),
            ) {
                Text(
                    text = if (anyDirectoryEnabled) "未授予所有文件访问权限" else "共享公共目录需授予存储权限",
                    style = MaterialTheme.typography.titleSmall,
                )
                Text(
                    text = "拒绝权限不会影响开关保存或导致崩溃，但客体可能无法直接写入宿主机公共目录。",
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            FilledTonalButton(onClick = onRequestPermission) {
                Text(text = "前往授权")
            }
        }
    }
}

@Composable
private fun PublicDirectoryRow(
    directory: SharedPublicDirectory,
    checked: Boolean,
    index: Int,
    count: Int,
    enabled: Boolean,
    onToggle: (Boolean) -> Unit,
) {
    ModLabSegmentedListItem(
        index = index,
        count = count,
        onClick = { onToggle(!checked) },
        enabled = enabled,
        leadingContent = {
            Icon(
                imageVector = directory.toIcon(),
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
            )
        },
        supportingContent = {
            Text(
                text = "/sdcard/${directory.relativePath}（含 /storage/emulated/0/${directory.relativePath}）",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        },
        trailingContent = {
            ExpressiveToggleControl(
                checked = checked,
                onCheckedChange = onToggle,
                enabled = enabled,
            )
        },
    ) {
        Text(
            text = directory.displayName,
            style = MaterialTheme.typography.titleMedium,
        )
    }
}

private fun SharedPublicDirectory.toIcon(): ImageVector = when (this) {
    SharedPublicDirectory.DOWNLOAD -> Icons.Rounded.Download
    SharedPublicDirectory.DCIM -> Icons.Rounded.PhotoLibrary
    SharedPublicDirectory.PICTURES -> Icons.Rounded.Image
    SharedPublicDirectory.DOCUMENTS -> Icons.Rounded.Description
}
