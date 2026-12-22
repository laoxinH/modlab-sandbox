package com.modlab.sandbox.feature.settings.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import com.modlab.sandbox.core.data.preferences.UserPreferences
import com.modlab.sandbox.core.designsystem.components.ModLabExpressiveSwitch
import com.modlab.sandbox.core.designsystem.components.ModLabIconTone
import com.modlab.sandbox.core.designsystem.components.ModLabOptionInfoSpec
import com.modlab.sandbox.core.designsystem.components.ModLabSegmentedListItem
import com.modlab.sandbox.core.designsystem.components.ModLabStealthOptionSpecs
import com.modlab.sandbox.core.designsystem.components.ModLabTonalIconBadge
import com.modlab.sandbox.core.designsystem.icon.ModLabIcons
import com.modlab.sandbox.core.designsystem.theme.ModLabSpacing
import com.modlab.sandbox.core.model.SharedPublicDirectory
import com.modlab.sandbox.feature.settings.SettingsUiEvent

/**
 * Group 2: Storage & File Sharing (compact summary row that opens a structured BottomSheet).
 */
@Composable
internal fun PublicStorageSettingsSection(
    preferences: UserPreferences,
    hasAllFilesAccess: Boolean,
    isUpdating: Boolean,
    onOpenSheet: () -> Unit,
    onShowInfo: (ModLabOptionInfoSpec) -> Unit,
    modifier: Modifier = Modifier,
) {
    val count = preferences.sharedPublicDirectories.size
    val summary = when {
        count == 0 -> "未开启 · 点击配置要与本机互通的文件夹"
        hasAllFilesAccess -> "已共享 $count 个文件夹 · 权限已授予"
        else -> "已共享 $count 个文件夹 · 待授予存储权限"
    }
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(ModLabSpacing.Small),
    ) {
        SettingsSectionHeader(title = "存储与文件共享")
        SettingsNavigationRow(
            title = "公共文件夹共享",
            supportingText = summary,
            icon = ModLabIcons.FolderShared,
            iconTone = ModLabIconTone.SECONDARY,
            index = 0,
            count = 1,
            enabled = !isUpdating,
            infoSpec = ModLabStealthOptionSpecs.publicStorageSharing,
            onShowInfo = onShowInfo,
            onClick = onOpenSheet,
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun PublicStorageSheet(
    preferences: UserPreferences,
    hasAllFilesAccess: Boolean,
    isUpdating: Boolean,
    onEvent: (SettingsUiEvent) -> Unit,
    onRequestStoragePermission: () -> Unit,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val directories = SharedPublicDirectory.entries
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = ModLabSpacing.Large)
                .padding(bottom = ModLabSpacing.Large),
            verticalArrangement = Arrangement.spacedBy(ModLabSpacing.Medium),
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(ModLabSpacing.ExtraSmall)) {
                Text(
                    text = "公共文件夹共享",
                    style = MaterialTheme.typography.titleLargeEmphasized,
                )
                Text(
                    text = "勾选后，沙盒应用可直接读写对应的本机文件夹；开启后需重启沙盒应用生效。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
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
                text = "隐私提示：每个沙盒应用的账号与私有数据始终严格隔离，不会与本机互通。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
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
            Icon(imageVector = ModLabIcons.FolderShared, contentDescription = null)
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(ModLabSpacing.ExtraSmall),
            ) {
                Text(
                    text = if (anyDirectoryEnabled) "尚未授予文件访问权限" else "共享文件夹需要存储权限",
                    style = MaterialTheme.typography.titleSmall,
                )
                Text(
                    text = "未授权时仍可保存开关，但沙盒应用将无法直接写入本机公共文件夹。",
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            FilledTonalButton(onClick = onRequestPermission) {
                Text(text = "去授权")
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
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        leadingContent = {
            ModLabTonalIconBadge(
                icon = directory.toIcon(),
                tone = ModLabIconTone.SECONDARY,
            )
        },
        supportingContent = {
            Text(
                text = directory.toPlainSubtitle(),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        },
        trailingContent = {
            ModLabExpressiveSwitch(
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

private fun SharedPublicDirectory.toPlainSubtitle(): String = when (this) {
    SharedPublicDirectory.DOWNLOAD -> "本机下载目录（Download）"
    SharedPublicDirectory.DCIM -> "相机与截屏相册（DCIM）"
    SharedPublicDirectory.PICTURES -> "图片保存目录（Pictures）"
    SharedPublicDirectory.DOCUMENTS -> "文档与资料目录（Documents）"
}

@Composable
private fun SharedPublicDirectory.toIcon(): ImageVector = when (this) {
    SharedPublicDirectory.DOWNLOAD -> ModLabIcons.Download
    SharedPublicDirectory.DCIM -> ModLabIcons.PhotoLibrary
    SharedPublicDirectory.PICTURES -> ModLabIcons.Image
    SharedPublicDirectory.DOCUMENTS -> ModLabIcons.Description
}
