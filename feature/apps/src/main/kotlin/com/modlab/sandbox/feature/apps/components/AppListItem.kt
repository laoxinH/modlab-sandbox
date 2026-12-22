package com.modlab.sandbox.feature.apps.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SplitButtonDefaults
import androidx.compose.material3.SplitButtonLayout
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.modlab.sandbox.core.designsystem.components.ModLabSegmentedListItem
import com.modlab.sandbox.core.designsystem.icon.ModLabIcons
import com.modlab.sandbox.core.designsystem.theme.ModLabSpacing
import com.modlab.sandbox.core.model.IconBadgePolicy
import com.modlab.sandbox.core.model.VirtualApp

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun AppListItem(
    app: VirtualApp,
    iconBadgePolicy: IconBadgePolicy,
    index: Int,
    count: Int,
    isBusy: Boolean,
    onLaunch: () -> Unit,
    onForceStop: () -> Unit,
    onRename: () -> Unit,
    onCreateClone: () -> Unit,
    onPinShortcut: () -> Unit,
    onExportBackup: () -> Unit,
    onRestoreBackup: () -> Unit,
    onUninstall: () -> Unit,
    modifier: Modifier = Modifier,
    isXposedModule: Boolean = false,
    hasCustomStealth: Boolean = false,
    onManageStorage: () -> Unit = {},
    onConfigureStealth: () -> Unit = {},
    onExportLaunchLog: () -> Unit = {},
) {
    ModLabSegmentedListItem(
        index = index,
        count = count,
        onClick = { if (!isBusy) onLaunch() },
        enabled = !isBusy,
        modifier = modifier,
        leadingContent = { VirtualAppIcon(app = app, iconBadgePolicy = iconBadgePolicy) },
        overlineContent = {
            Row(
                horizontalArrangement = Arrangement.spacedBy(ModLabSpacing.ExtraSmall),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                AppRunningBadge(isRunning = app.isRunning)
                if (isXposedModule) {
                    AppCloneBadge(label = "模块")
                }
                if (app.isClone) {
                    AppCloneBadge(label = "分身 ${app.userId}")
                }
                if (hasCustomStealth) {
                    AppCloneBadge(label = "独立隐身")
                }
            }
        },
        supportingContent = {
            Text(
                text = "${app.packageName} · v${app.versionName}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        },
        trailingContent = {
            AppActionSplitButton(
                isRunning = app.isRunning,
                isBusy = isBusy,
                onLaunch = onLaunch,
                onForceStop = onForceStop,
                onRename = onRename,
                onCreateClone = onCreateClone,
                onPinShortcut = onPinShortcut,
                onExportBackup = onExportBackup,
                onRestoreBackup = onRestoreBackup,
                onManageStorage = onManageStorage,
                onConfigureStealth = onConfigureStealth,
                onExportLaunchLog = onExportLaunchLog,
                onUninstall = onUninstall,
            )
        },
    ) {
        Text(
            text = app.displayTitle,
            style = MaterialTheme.typography.titleMediumEmphasized,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun AppRunningBadge(isRunning: Boolean) {
    val containerColor by animateColorAsState(
        targetValue = if (isRunning) {
            MaterialTheme.colorScheme.tertiaryContainer
        } else {
            MaterialTheme.colorScheme.surfaceContainerHigh
        },
        animationSpec = MaterialTheme.motionScheme.fastEffectsSpec(),
        label = "app_status_bg",
    )
    val contentColor by animateColorAsState(
        targetValue = if (isRunning) {
            MaterialTheme.colorScheme.onTertiaryContainer
        } else {
            MaterialTheme.colorScheme.onSurfaceVariant
        },
        animationSpec = MaterialTheme.motionScheme.fastEffectsSpec(),
        label = "app_status_fg",
    )
    Surface(
        shape = MaterialTheme.shapes.extraSmall,
        color = containerColor,
        contentColor = contentColor,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = ModLabSpacing.Small, vertical = ModLabSpacing.ExtraSmall),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(ModLabSpacing.ExtraSmall),
        ) {
            if (isRunning) {
                Box(
                    modifier = Modifier
                        .size(6.dp)
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.primary),
                )
            }
            Text(
                text = if (isRunning) "运行中" else "已停止",
                style = MaterialTheme.typography.labelSmall,
            )
        }
    }
}

@Composable
private fun AppCloneBadge(label: String) {
    Surface(
        shape = MaterialTheme.shapes.extraSmall,
        color = MaterialTheme.colorScheme.secondaryContainer,
        contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            modifier = Modifier.padding(horizontal = ModLabSpacing.Small, vertical = ModLabSpacing.ExtraSmall),
        )
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun AppActionSplitButton(
    isRunning: Boolean,
    isBusy: Boolean,
    onLaunch: () -> Unit,
    onForceStop: () -> Unit,
    onRename: () -> Unit,
    onCreateClone: () -> Unit,
    onPinShortcut: () -> Unit,
    onExportBackup: () -> Unit,
    onRestoreBackup: () -> Unit,
    onManageStorage: () -> Unit,
    onConfigureStealth: () -> Unit,
    onExportLaunchLog: () -> Unit,
    onUninstall: () -> Unit,
) {
    var menuExpanded by remember { mutableStateOf(false) }

    Box {
        SplitButtonLayout(
            leadingButton = {
                SplitButtonDefaults.TonalLeadingButton(
                    onClick = { if (isRunning) onForceStop() else onLaunch() },
                    enabled = !isBusy,
                ) {
                    if (isBusy) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(ButtonDefaults.IconSize),
                        )
                    } else {
                        Icon(
                            imageVector = if (isRunning) ModLabIcons.Stop else ModLabIcons.PlayArrow,
                            contentDescription = null,
                            modifier = Modifier.size(ButtonDefaults.IconSize),
                        )
                        Spacer(modifier = Modifier.width(ButtonDefaults.IconSpacing))
                        Text(
                            text = if (isRunning) "强停" else "启动",
                            style = MaterialTheme.typography.labelLargeEmphasized,
                        )
                    }
                }
            },
            trailingButton = {
                SplitButtonDefaults.TonalTrailingButton(
                    checked = menuExpanded,
                    onCheckedChange = { menuExpanded = it },
                    enabled = !isBusy,
                ) {
                    Icon(
                        imageVector = ModLabIcons.ExpandMore,
                        contentDescription = "更多应用操作",
                    )
                }
            },
        )
        AppOverflowMenu(
            expanded = menuExpanded,
            isRunning = isRunning,
            onDismiss = { menuExpanded = false },
            onLaunch = onLaunch,
            onForceStop = onForceStop,
            onRename = onRename,
            onCreateClone = onCreateClone,
            onPinShortcut = onPinShortcut,
            onExportBackup = onExportBackup,
            onRestoreBackup = onRestoreBackup,
            onManageStorage = onManageStorage,
            onConfigureStealth = onConfigureStealth,
            onExportLaunchLog = onExportLaunchLog,
            onUninstall = onUninstall,
        )
    }
}

@Composable
internal fun AppOverflowMenu(
    expanded: Boolean,
    isRunning: Boolean,
    onDismiss: () -> Unit,
    onLaunch: () -> Unit,
    onForceStop: () -> Unit,
    onRename: () -> Unit,
    onCreateClone: () -> Unit,
    onPinShortcut: () -> Unit,
    onExportBackup: () -> Unit,
    onRestoreBackup: () -> Unit,
    onManageStorage: () -> Unit,
    onConfigureStealth: () -> Unit,
    onExportLaunchLog: () -> Unit,
    onUninstall: () -> Unit,
) {
    DropdownMenu(expanded = expanded, onDismissRequest = onDismiss) {
        DropdownMenuItem(
            text = { Text(text = "启动沙盒应用") },
            leadingIcon = { Icon(imageVector = ModLabIcons.PlayArrow, contentDescription = null) },
            onClick = {
                onDismiss()
                onLaunch()
            },
        )
        DropdownMenuItem(
            text = { Text(text = "强行停止") },
            enabled = isRunning,
            leadingIcon = { Icon(imageVector = ModLabIcons.Stop, contentDescription = null) },
            onClick = {
                onDismiss()
                onForceStop()
            },
        )
        DropdownMenuItem(
            text = { Text(text = "重命名") },
            leadingIcon = { Icon(imageVector = ModLabIcons.Edit, contentDescription = null) },
            onClick = {
                onDismiss()
                onRename()
            },
        )
        DropdownMenuItem(
            text = { Text(text = "创建分身") },
            leadingIcon = { Icon(imageVector = ModLabIcons.ContentCopy, contentDescription = null) },
            onClick = {
                onDismiss()
                onCreateClone()
            },
        )
        DropdownMenuItem(
            text = { Text(text = "添加到桌面") },
            leadingIcon = { Icon(imageVector = ModLabIcons.AddToHomeScreen, contentDescription = null) },
            onClick = {
                onDismiss()
                onPinShortcut()
            },
        )
        DropdownMenuItem(
            text = { Text(text = "备份应用数据...") },
            leadingIcon = { Icon(imageVector = ModLabIcons.Backup, contentDescription = null) },
            onClick = {
                onDismiss()
                onExportBackup()
            },
        )
        DropdownMenuItem(
            text = { Text(text = "恢复应用数据...") },
            leadingIcon = { Icon(imageVector = ModLabIcons.Restore, contentDescription = null) },
            onClick = {
                onDismiss()
                onRestoreBackup()
            },
        )
        DropdownMenuItem(
            text = { Text(text = "隐身与防检测") },
            leadingIcon = { Icon(imageVector = ModLabIcons.Shield, contentDescription = null) },
            onClick = {
                onDismiss()
                onConfigureStealth()
            },
        )
        DropdownMenuItem(
            text = { Text(text = "查看崩溃日志") },
            leadingIcon = { Icon(imageVector = ModLabIcons.BugReport, contentDescription = null) },
            onClick = {
                onDismiss()
                onExportLaunchLog()
            },
        )
        DropdownMenuItem(
            text = { Text(text = "存储与清理") },
            leadingIcon = { Icon(imageVector = ModLabIcons.Memory, contentDescription = null) },
            onClick = {
                onDismiss()
                onManageStorage()
            },
        )
        DropdownMenuItem(
            text = { Text(text = "从沙盒卸载", color = MaterialTheme.colorScheme.error) },
            leadingIcon = {
                Icon(
                    imageVector = ModLabIcons.DeleteOutline,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.error,
                )
            },
            onClick = {
                onDismiss()
                onUninstall()
            },
        )
    }
}
