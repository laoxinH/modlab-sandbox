package com.modlab.sandbox.feature.apps.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Restore
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import com.modlab.sandbox.core.designsystem.theme.ModLabSpacing
import com.modlab.sandbox.core.model.VirtualApp
import com.modlab.sandbox.feature.apps.BackupProgressState

@Composable
internal fun CreateCloneDialog(sourceApp: VirtualApp, onConfirm: (String?) -> Unit, onDismiss: () -> Unit) {
    var alias by remember(sourceApp.instanceKey) { mutableStateOf("") }

    AlertDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(imageVector = Icons.Rounded.ContentCopy, contentDescription = null) },
        title = { Text(text = "创建应用分身") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(ModLabSpacing.Small)) {
                Text(
                    text = "将为「${sourceApp.label}」创建独立数据与进程槽位的新分身，并通过硬链接复用只读 APK 与原生库（几乎零额外空间占用）。",
                    style = MaterialTheme.typography.bodyMedium,
                )
                OutlinedTextField(
                    value = alias,
                    onValueChange = { alias = it },
                    label = { Text(text = "分身别名（可选）") },
                    placeholder = { Text(text = "例如：工作号 / 小号") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = {
            Button(onClick = { onConfirm(alias.trim().ifBlank { null }) }) {
                Text(text = "创建分身")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(text = "取消")
            }
        },
    )
}

@Composable
internal fun RestoreBackupConfirmDialog(app: VirtualApp, onConfirm: () -> Unit, onDismiss: () -> Unit) {
    val instanceTitle = if (app.isClone) {
        "${app.label}（${app.displayAlias ?: "分身 ${app.userId}"}）"
    } else {
        app.label
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(imageVector = Icons.Rounded.Restore, contentDescription = null) },
        title = { Text(text = "恢复沙盒数据") },
        text = {
            Text(
                text = """
                    即将为「$instanceTitle」选择 .zip 备份包并覆盖当前沙盒数据目录。

                    • 恢复前将自动强行停止该实例。
                    • 系统会校验包名一致性并拦截异常路径。
                    • 注意：依赖 AndroidKeyStore 硬件密钥加密的登录态在恢复或换机后可能需要重新登录。
                """.trimIndent(),
                style = MaterialTheme.typography.bodyMedium,
            )
        },
        confirmButton = {
            Button(onClick = onConfirm) {
                Text(text = "选择备份包")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(text = "取消")
            }
        },
    )
}

@Composable
internal fun BackupProgressDialog(state: BackupProgressState) {
    val title = if (state.isRestore) "正在恢复沙盒数据" else "正在导出沙盒备份"
    AlertDialog(
        onDismissRequest = {},
        title = { Text(text = title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(ModLabSpacing.Medium)) {
                Text(
                    text = "${state.app.label}（user ${state.app.userId}）",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                LinearProgressIndicator(
                    progress = { state.progress.coerceIn(0f, 1f) },
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = {},
    )
}
