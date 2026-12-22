package com.modlab.sandbox.onboarding

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import com.modlab.sandbox.core.designsystem.components.ModLabIconTone
import com.modlab.sandbox.core.designsystem.components.ModLabTonalIconBadge
import com.modlab.sandbox.core.designsystem.components.ModLabTonePill
import com.modlab.sandbox.core.designsystem.icon.ModLabIcons
import com.modlab.sandbox.core.designsystem.theme.ModLabSpacing

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun PermissionsStepContent(
    notificationsGranted: Boolean,
    storageGranted: Boolean,
    onRequestNotifications: () -> Unit,
    onRequestStorage: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(ModLabSpacing.Medium),
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(ModLabSpacing.ExtraSmall)) {
            Text(
                text = "推荐权限与存储配置",
                style = MaterialTheme.typography.headlineSmallEmphasized,
            )
            Text(
                text = "以下权限均为可选，随时可在系统设置或 ModLab 设置页调整，跳过不影响立即使用。",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Column(verticalArrangement = Arrangement.spacedBy(ListItemDefaults.SegmentedGap)) {
            PermissionGuideCard(
                index = 0,
                count = PERMISSION_CARD_COUNT,
                icon = ModLabIcons.Info,
                tone = ModLabIconTone.PRIMARY,
                title = "通知权限",
                tag = "推荐开启",
                description = "用于展示沙盒应用运行状态、后台进程保活提示，以及备份/恢复与更新进度通知。",
                granted = notificationsGranted,
                onRequest = onRequestNotifications,
            )
            PermissionGuideCard(
                index = 1,
                count = PERMISSION_CARD_COUNT,
                icon = ModLabIcons.FolderCopy,
                tone = ModLabIconTone.SECONDARY,
                title = "所有文件访问权限",
                tag = "可选 · 可跳过",
                description = "授权后自动为沙盒应用开启本机下载、相册、图片与文档目录共享；跳过仍可正常使用独立私有空间。",
                granted = storageGranted,
                onRequest = onRequestStorage,
            )
        }
        Surface(
            shape = MaterialTheme.shapes.large,
            color = MaterialTheme.colorScheme.secondaryContainer,
            contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text(
                text = "已为你默认开启推荐的「隐身与防检测」与「无模块时跳过 Xposed 加载」，" +
                    "后续可在「设置」或单个应用的菜单中随时微调。",
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.padding(ModLabSpacing.Medium),
            )
        }
        Spacer(modifier = Modifier.height(ModLabSpacing.Small))
    }
}

@Suppress("LongParameterList")
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun PermissionGuideCard(
    index: Int,
    count: Int,
    icon: ImageVector,
    tone: ModLabIconTone,
    title: String,
    tag: String,
    description: String,
    granted: Boolean,
    onRequest: () -> Unit,
) {
    val shape = ListItemDefaults.segmentedShapes(index = index, count = count).shape
    Surface(
        shape = shape,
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
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(ModLabSpacing.Medium),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                ModLabTonalIconBadge(icon = icon, tone = tone)
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(ModLabSpacing.ExtraSmall),
                ) {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(ModLabSpacing.Small),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(text = title, style = MaterialTheme.typography.titleMedium)
                        ModLabTonePill(
                            text = if (granted) "已授权" else tag,
                            tone = if (granted) ModLabIconTone.PRIMARY else tone,
                        )
                    }
                    Text(
                        text = description,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            if (!granted) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                ) {
                    FilledTonalButton(onClick = onRequest) {
                        Text(text = "前往授权")
                    }
                }
            }
        }
    }
}

private const val PERMISSION_CARD_COUNT = 2
