package com.modlab.sandbox.feature.apps.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateIntAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Android
import androidx.compose.material.icons.rounded.Backup
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Restore
import androidx.compose.material.icons.rounded.Stop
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
import androidx.compose.ui.text.style.TextOverflow
import com.modlab.sandbox.core.designsystem.components.ModLabSegmentedListItem
import com.modlab.sandbox.core.designsystem.theme.ModLabSpacing
import com.modlab.sandbox.core.model.VirtualApp

private const val RUNNING_AVATAR_CORNER_PERCENT = 50
private const val STOPPED_AVATAR_CORNER_PERCENT = 28

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun AppListItem(
    app: VirtualApp,
    index: Int,
    count: Int,
    isBusy: Boolean,
    onLaunch: () -> Unit,
    onForceStop: () -> Unit,
    onCreateClone: () -> Unit,
    onExportBackup: () -> Unit,
    onRestoreBackup: () -> Unit,
    onUninstall: () -> Unit,
    modifier: Modifier = Modifier,
) {
    ModLabSegmentedListItem(
        index = index,
        count = count,
        onClick = { if (!isBusy) onLaunch() },
        enabled = !isBusy,
        modifier = modifier,
        leadingContent = { AppAvatarBadge(isRunning = app.isRunning) },
        overlineContent = {
            Row(
                horizontalArrangement = Arrangement.spacedBy(ModLabSpacing.ExtraSmall),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                AppRunningBadge(isRunning = app.isRunning)
                if (app.isClone) {
                    AppCloneBadge(label = app.displayAlias ?: "分身 ${app.userId}")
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
                onCreateClone = onCreateClone,
                onExportBackup = onExportBackup,
                onRestoreBackup = onRestoreBackup,
                onUninstall = onUninstall,
            )
        },
    ) {
        Text(
            text = app.label,
            style = MaterialTheme.typography.titleMediumEmphasized,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun AppAvatarBadge(isRunning: Boolean) {
    val cornerPercent by animateIntAsState(
        targetValue = if (isRunning) RUNNING_AVATAR_CORNER_PERCENT else STOPPED_AVATAR_CORNER_PERCENT,
        animationSpec = MaterialTheme.motionScheme.fastSpatialSpec(),
        label = "app_avatar_shape",
    )
    val containerColor by animateColorAsState(
        targetValue = if (isRunning) {
            MaterialTheme.colorScheme.primaryContainer
        } else {
            MaterialTheme.colorScheme.surfaceContainerHighest
        },
        animationSpec = MaterialTheme.motionScheme.fastEffectsSpec(),
        label = "app_avatar_bg",
    )
    val contentColor by animateColorAsState(
        targetValue = if (isRunning) {
            MaterialTheme.colorScheme.onPrimaryContainer
        } else {
            MaterialTheme.colorScheme.onSurfaceVariant
        },
        animationSpec = MaterialTheme.motionScheme.fastEffectsSpec(),
        label = "app_avatar_fg",
    )
    Surface(
        shape = RoundedCornerShape(percent = cornerPercent),
        color = containerColor,
        contentColor = contentColor,
    ) {
        Icon(
            imageVector = Icons.Rounded.Android,
            contentDescription = null,
            modifier = Modifier.padding(ModLabSpacing.Small),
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
    onCreateClone: () -> Unit,
    onExportBackup: () -> Unit,
    onRestoreBackup: () -> Unit,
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
                            imageVector = if (isRunning) Icons.Rounded.Stop else Icons.Rounded.PlayArrow,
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
                        imageVector = Icons.Rounded.ExpandMore,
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
            onCreateClone = onCreateClone,
            onExportBackup = onExportBackup,
            onRestoreBackup = onRestoreBackup,
            onUninstall = onUninstall,
        )
    }
}

@Composable
private fun AppOverflowMenu(
    expanded: Boolean,
    isRunning: Boolean,
    onDismiss: () -> Unit,
    onLaunch: () -> Unit,
    onForceStop: () -> Unit,
    onCreateClone: () -> Unit,
    onExportBackup: () -> Unit,
    onRestoreBackup: () -> Unit,
    onUninstall: () -> Unit,
) {
    DropdownMenu(expanded = expanded, onDismissRequest = onDismiss) {
        DropdownMenuItem(
            text = { Text(text = "启动沙盒实例") },
            leadingIcon = { Icon(imageVector = Icons.Rounded.PlayArrow, contentDescription = null) },
            onClick = {
                onDismiss()
                onLaunch()
            },
        )
        DropdownMenuItem(
            text = { Text(text = "强行停止") },
            enabled = isRunning,
            leadingIcon = { Icon(imageVector = Icons.Rounded.Stop, contentDescription = null) },
            onClick = {
                onDismiss()
                onForceStop()
            },
        )
        DropdownMenuItem(
            text = { Text(text = "创建分身") },
            leadingIcon = { Icon(imageVector = Icons.Rounded.ContentCopy, contentDescription = null) },
            onClick = {
                onDismiss()
                onCreateClone()
            },
        )
        DropdownMenuItem(
            text = { Text(text = "备份应用数据...") },
            leadingIcon = { Icon(imageVector = Icons.Rounded.Backup, contentDescription = null) },
            onClick = {
                onDismiss()
                onExportBackup()
            },
        )
        DropdownMenuItem(
            text = { Text(text = "恢复应用数据...") },
            leadingIcon = { Icon(imageVector = Icons.Rounded.Restore, contentDescription = null) },
            onClick = {
                onDismiss()
                onRestoreBackup()
            },
        )
        DropdownMenuItem(
            text = { Text(text = "从沙盒卸载", color = MaterialTheme.colorScheme.error) },
            leadingIcon = {
                Icon(
                    imageVector = Icons.Rounded.DeleteOutline,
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
