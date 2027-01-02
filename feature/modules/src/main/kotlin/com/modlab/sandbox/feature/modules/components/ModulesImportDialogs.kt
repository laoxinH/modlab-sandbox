package com.modlab.sandbox.feature.modules.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import com.modlab.sandbox.core.designsystem.icon.ModLabIcons
import com.modlab.sandbox.core.designsystem.theme.ModLabSpacing
import com.modlab.sandbox.core.model.XposedModule
import com.modlab.sandbox.feature.modules.DuplicateHostModuleImportState
import com.modlab.sandbox.feature.modules.ModuleImportErrorState

@Composable
internal fun RemoveLocalModuleDialog(module: XposedModule, onConfirm: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        icon = {
            Icon(
                imageVector = ModLabIcons.Delete,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.error,
            )
        },
        title = { Text(text = "移除本地模块") },
        text = {
            Text(
                text = "确定要移除「${module.name}」吗？\n\n将删除该本地导入模块、清除其全部作用范围配置，并同步清理其在沙盒内的托管副本（不影响本机应用）。",
                style = MaterialTheme.typography.bodyMedium,
            )
        },
        confirmButton = {
            Button(
                onClick = onConfirm,
                colors = ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.error,
                    contentColor = MaterialTheme.colorScheme.onError,
                ),
            ) {
                Text(text = "确认移除")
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
internal fun DuplicateHostModuleImportDialog(
    state: DuplicateHostModuleImportState,
    onOpenCompat: () -> Unit,
    onForceImport: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        icon = {
            Icon(
                imageVector = ModLabIcons.Extension,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
            )
        },
        title = { Text(text = "本机已安装该模块") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(ModLabSpacing.Small)) {
                Text(
                    text = "模块「${state.candidate.name}」已在本机安装并被自动识别，默认通过本机直连即可生效，无需重复导入。" +
                        "\n\n如果你是因为该模块在沙盒内提示未授权或配置不同步，建议直接开启「沙盒同 UID 托管」兼容模式。",
                    style = MaterialTheme.typography.bodyMedium,
                )
                TextButton(onClick = onForceImport) {
                    Text(text = "仍以本地文件导入")
                }
            }
        },
        confirmButton = {
            Button(onClick = onOpenCompat) {
                Text(text = "前往开启托管")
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
internal fun ModuleImportErrorDialog(state: ModuleImportErrorState, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        icon = {
            Icon(
                imageVector = ModLabIcons.Info,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
            )
        },
        title = { Text(text = state.title) },
        text = {
            Text(
                text = state.message,
                style = MaterialTheme.typography.bodyMedium,
            )
        },
        confirmButton = {
            Button(onClick = onDismiss) {
                Text(text = "知道了")
            }
        },
    )
}
