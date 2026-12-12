package com.modlab.sandbox.feature.apps.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.PhoneAndroid
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import com.modlab.sandbox.core.designsystem.components.ModLabSegmentedListItem
import com.modlab.sandbox.core.designsystem.theme.ModLabSpacing

@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun ImportSourceSheet(
    onSelectHostInstalledApps: () -> Unit,
    onSelectLocalApkFile: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        modifier = modifier,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = ModLabSpacing.Medium)
                .padding(bottom = ModLabSpacing.Large),
            verticalArrangement = Arrangement.spacedBy(ListItemDefaults.SegmentedGap),
        ) {
            Text(
                text = "选择导入来源",
                style = MaterialTheme.typography.titleLargeEmphasized,
                modifier = Modifier.padding(bottom = ModLabSpacing.Small),
            )
            ImportSourceOptionRow(
                index = 0,
                count = 2,
                icon = Icons.Rounded.PhoneAndroid,
                overline = "推荐 · 支持 Split APK",
                title = "从已安装应用导入",
                subtitle = "直接克隆本机已安装应用及其全套 Split APK 到隔离沙盒",
                highlighted = true,
                onClick = onSelectHostInstalledApps,
            )
            ImportSourceOptionRow(
                index = 1,
                count = 2,
                icon = Icons.Rounded.FolderOpen,
                overline = "系统文件选择器",
                title = "从本地 APK 文件导入（SAF）",
                subtitle = "通过文件选择器导入本地 arm64-v8a APK 安装包",
                highlighted = false,
                onClick = onSelectLocalApkFile,
            )
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun ImportSourceOptionRow(
    index: Int,
    count: Int,
    icon: ImageVector,
    overline: String,
    title: String,
    subtitle: String,
    highlighted: Boolean,
    onClick: () -> Unit,
) {
    ModLabSegmentedListItem(
        index = index,
        count = count,
        onClick = onClick,
        leadingContent = {
            Surface(
                shape = MaterialTheme.shapes.medium,
                color = if (highlighted) {
                    MaterialTheme.colorScheme.primaryContainer
                } else {
                    MaterialTheme.colorScheme.surfaceContainerHighest
                },
                contentColor = if (highlighted) {
                    MaterialTheme.colorScheme.onPrimaryContainer
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                },
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    modifier = Modifier.padding(ModLabSpacing.Small),
                )
            }
        },
        overlineContent = {
            Text(
                text = overline,
                style = MaterialTheme.typography.labelSmall,
                color = if (highlighted) {
                    MaterialTheme.colorScheme.primary
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                },
            )
        },
        supportingContent = {
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        },
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.titleMediumEmphasized,
        )
    }
}
