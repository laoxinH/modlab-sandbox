package com.modlab.sandbox.feature.apps.components

import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import com.modlab.sandbox.core.designsystem.icon.ModLabIcons
import com.modlab.sandbox.feature.apps.PendingModuleRedirectState

@Composable
internal fun AppsModuleRedirectDialog(
    state: PendingModuleRedirectState,
    onGoToModules: () -> Unit,
    onDismiss: () -> Unit,
) {
    val body = if (state.alreadyRecognizedInModules) {
        "「${state.label}」已在「模块」页中识别，无需作为普通沙盒应用导入。" +
            "\n\n如需让模块管理页在沙盒内以相同身份运行，请前往「模块」页打开该模块的「兼容」选项，开启「沙盒同 UID 托管」。"
    } else {
        "检测到「${state.label}」是一个 Xposed 模块安装包，无需作为普通沙盒应用导入。" +
            "\n\n请前往「模块」页点击右下角「导入本地模块」进行导入和配置作用范围。"
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        icon = {
            Icon(
                imageVector = ModLabIcons.Extension,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
            )
        },
        title = { Text(text = "检测到这是 Xposed 模块") },
        text = { Text(text = body, style = MaterialTheme.typography.bodyMedium) },
        confirmButton = {
            Button(onClick = onGoToModules) {
                Text(text = "前往模块页")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(text = "知道了")
            }
        },
    )
}
