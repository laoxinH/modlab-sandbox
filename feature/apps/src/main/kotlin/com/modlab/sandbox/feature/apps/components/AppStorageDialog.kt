package com.modlab.sandbox.feature.apps.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import com.modlab.sandbox.core.designsystem.components.ModLabErrorFormatter
import com.modlab.sandbox.core.designsystem.icon.ModLabIcons
import com.modlab.sandbox.core.designsystem.theme.ModLabSpacing
import com.modlab.sandbox.core.model.SandboxAppStorageStats
import com.modlab.sandbox.feature.apps.AppStorageDialogState

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun AppStorageDialog(
    state: AppStorageDialogState,
    onClearCache: () -> Unit,
    onRequestClearData: () -> Unit,
    onCancelClearData: () -> Unit,
    onConfirmClearData: () -> Unit,
    onDismiss: () -> Unit,
) {
    val instanceLabel = if (state.app.isClone) "分身 ${state.app.userId}" else "主实例"
    AlertDialog(
        onDismissRequest = { if (!state.isClearingCache && !state.isClearingData) onDismiss() },
        icon = { Icon(imageVector = ModLabIcons.Memory, contentDescription = null) },
        title = {
            Text(
                text = "存储与清理 · ${state.app.displayTitle}",
                style = MaterialTheme.typography.headlineSmallEmphasized,
            )
        },
        text = {
            AppStorageDialogBody(
                state = state,
                instanceLabel = instanceLabel,
                onClearCache = onClearCache,
                onRequestClearData = onRequestClearData,
                onCancelClearData = onCancelClearData,
                onConfirmClearData = onConfirmClearData,
            )
        },
        confirmButton = {
            TextButton(
                onClick = onDismiss,
                enabled = !state.isClearingCache && !state.isClearingData,
            ) {
                Text(text = "完成")
            }
        },
    )
}

@Composable
private fun AppStorageDialogBody(
    state: AppStorageDialogState,
    instanceLabel: String,
    onClearCache: () -> Unit,
    onRequestClearData: () -> Unit,
    onCancelClearData: () -> Unit,
    onConfirmClearData: () -> Unit,
) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(ModLabSpacing.Small),
    ) {
        Text(
            text = "${state.app.packageName} · $instanceLabel",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        when {
            state.isLoading -> LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            state.stats != null -> StorageStatsBreakdownCard(stats = state.stats)
        }
        state.error?.let { err ->
            Text(
                text = ModLabErrorFormatter.toSnackbarMessage(err),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
            )
        }
        if (state.confirmClearData) {
            ClearDataConfirmationBox(
                isClearingData = state.isClearingData,
                onCancel = onCancelClearData,
                onConfirm = onConfirmClearData,
            )
        } else {
            StorageActionRow(
                state = state,
                onClearCache = onClearCache,
                onRequestClearData = onRequestClearData,
            )
        }
    }
}

@Composable
private fun StorageStatsBreakdownCard(stats: SandboxAppStorageStats) {
    Surface(
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(ModLabSpacing.Medium),
            verticalArrangement = Arrangement.spacedBy(ModLabSpacing.ExtraSmall),
        ) {
            StorageStatLine(label = "总空间占用", bytes = stats.totalBytes, emphasized = true)
            StorageStatLine(label = "私有与外部数据", bytes = stats.dataBytes)
            StorageStatLine(label = "可清理缓存", bytes = stats.cacheBytes)
            if (stats.externalBytes > 0L) {
                StorageStatLine(label = "其中外部隔离目录", bytes = stats.externalBytes)
            }
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun StorageStatLine(label: String, bytes: Long, emphasized: Boolean = false) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = label,
            style = if (emphasized) {
                MaterialTheme.typography.titleSmallEmphasized
            } else {
                MaterialTheme.typography.bodySmall
            },
            color = if (emphasized) {
                MaterialTheme.colorScheme.onSurface
            } else {
                MaterialTheme.colorScheme.onSurfaceVariant
            },
        )
        Text(
            text = SafBackupBridge.formatByteSize(bytes),
            style = if (emphasized) {
                MaterialTheme.typography.titleSmallEmphasized
            } else {
                MaterialTheme.typography.labelMedium
            },
            color = if (emphasized) {
                MaterialTheme.colorScheme.primary
            } else {
                MaterialTheme.colorScheme.onSurface
            },
        )
    }
}

@Composable
private fun StorageActionRow(state: AppStorageDialogState, onClearCache: () -> Unit, onRequestClearData: () -> Unit) {
    val canClearCache = !state.isBusy && (state.stats?.cacheBytes ?: 0L) > 0L
    val canClearData = !state.isBusy
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(ModLabSpacing.Small),
    ) {
        FilledTonalButton(
            onClick = onClearCache,
            enabled = canClearCache,
            modifier = Modifier.weight(1f),
        ) {
            if (state.isClearingCache) {
                CircularProgressIndicator(modifier = Modifier.size(ButtonDefaults.IconSize))
            } else {
                Text(text = "清理缓存")
            }
        }
        OutlinedButton(
            onClick = onRequestClearData,
            enabled = canClearData,
            colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error),
            modifier = Modifier.weight(1f),
        ) {
            Text(text = "清除数据")
        }
    }
}

@Composable
private fun ClearDataConfirmationBox(isClearingData: Boolean, onCancel: () -> Unit, onConfirm: () -> Unit) {
    Surface(
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.errorContainer,
        contentColor = MaterialTheme.colorScheme.onErrorContainer,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(ModLabSpacing.Medium),
            verticalArrangement = Arrangement.spacedBy(ModLabSpacing.Small),
        ) {
            Text(
                text = "确认清除该实例的全部数据？",
                style = MaterialTheme.typography.titleSmall,
            )
            Text(
                text = "将先停止该应用并清空其沙盒私有目录与外部数据（登录态、数据库与本地配置将丢失），已安装的 APK 与分身记录会保留。",
                style = MaterialTheme.typography.bodySmall,
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
            ) {
                TextButton(onClick = onCancel, enabled = !isClearingData) {
                    Text(text = "取消", color = MaterialTheme.colorScheme.onErrorContainer)
                }
                Spacer(modifier = Modifier.width(ModLabSpacing.ExtraSmall))
                FilledTonalButton(
                    onClick = onConfirm,
                    enabled = !isClearingData,
                    colors = ButtonDefaults.filledTonalButtonColors(
                        containerColor = MaterialTheme.colorScheme.error,
                        contentColor = MaterialTheme.colorScheme.onError,
                    ),
                ) {
                    if (isClearingData) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(ButtonDefaults.IconSize),
                            color = MaterialTheme.colorScheme.onError,
                        )
                    } else {
                        Text(text = "确认清除")
                    }
                }
            }
        }
    }
}
