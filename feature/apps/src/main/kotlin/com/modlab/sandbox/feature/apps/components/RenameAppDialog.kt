package com.modlab.sandbox.feature.apps.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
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
import com.modlab.sandbox.core.designsystem.icon.ModLabIcons
import com.modlab.sandbox.core.designsystem.theme.ModLabSpacing
import com.modlab.sandbox.core.model.VirtualApp

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun RenameAppDialog(app: VirtualApp, onConfirm: (String?) -> Unit, onDismiss: () -> Unit) {
    var aliasInput by remember(app.instanceKey, app.displayAlias) {
        mutableStateOf(app.displayAlias.orEmpty())
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        icon = {
            Icon(
                imageVector = ModLabIcons.Edit,
                contentDescription = null,
            )
        },
        title = {
            Text(
                text = "自定义显示名称",
                style = MaterialTheme.typography.headlineSmallEmphasized,
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(ModLabSpacing.Small)) {
                Text(
                    text = "原始名称：${app.label}（${app.packageName}）\n留空将恢复默认显示名称，并在列表、启动页、快捷方式及后台卡片同步生效。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                OutlinedTextField(
                    value = aliasInput,
                    onValueChange = { aliasInput = it.take(MAX_ALIAS_LENGTH) },
                    label = { Text(text = "自定义名称（留空恢复默认）") },
                    placeholder = { Text(text = app.label) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = {
            TextButton(onClick = { onConfirm(aliasInput.trim().ifBlank { null }) }) {
                Text(text = "保存")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(text = "取消")
            }
        },
    )
}

private const val MAX_ALIAS_LENGTH = 32
