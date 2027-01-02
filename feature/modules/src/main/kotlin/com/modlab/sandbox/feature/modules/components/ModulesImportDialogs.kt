package com.modlab.sandbox.feature.modules.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import com.modlab.sandbox.core.designsystem.components.ModLabIconTone
import com.modlab.sandbox.core.designsystem.components.ModLabTonePill
import com.modlab.sandbox.core.designsystem.icon.ModLabIcons
import com.modlab.sandbox.core.designsystem.theme.ModLabSpacing
import com.modlab.sandbox.core.model.XposedModule
import com.modlab.sandbox.engine.api.LocalModuleApkPreview
import com.modlab.sandbox.engine.api.ModuleVersionChangeKind
import com.modlab.sandbox.feature.modules.LocalModuleImportPromptKind
import com.modlab.sandbox.feature.modules.ModuleImportErrorState
import com.modlab.sandbox.feature.modules.PendingLocalModuleImportState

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
internal fun PendingLocalModuleImportDialog(
    state: PendingLocalModuleImportState,
    onOpenCompat: () -> Unit,
    onConfirmImport: () -> Unit,
    onDismiss: () -> Unit,
) {
    val preview = state.preview
    val (title, body, confirmLabel, dismissLabel) = resolvePromptCopy(state)
    val onConfirmAction = when (state.kind) {
        LocalModuleImportPromptKind.HOST_DIRECT_DUPLICATE,
        LocalModuleImportPromptKind.HOST_SAME_UID_SAME_VERSION,
        -> onOpenCompat

        LocalModuleImportPromptKind.HOST_SAME_UID_UPDATE,
        LocalModuleImportPromptKind.LOCAL_UPDATE,
        -> onConfirmImport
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
        title = { Text(text = title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(ModLabSpacing.Small)) {
                if (preview.existingModule != null) {
                    ModuleVersionComparisonRow(
                        preview = preview,
                        sameVersionLabel = if (state.kind == LocalModuleImportPromptKind.LOCAL_UPDATE) {
                            "同版本覆盖"
                        } else {
                            "同版本"
                        },
                    )
                }
                Text(text = body, style = MaterialTheme.typography.bodyMedium)
                if (state.kind == LocalModuleImportPromptKind.HOST_DIRECT_DUPLICATE) {
                    TextButton(onClick = onConfirmImport) {
                        Text(text = "仍以本地文件导入")
                    }
                }
            }
        },
        confirmButton = {
            Button(onClick = onConfirmAction) {
                Text(text = confirmLabel)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(text = dismissLabel)
            }
        },
    )
}

@Composable
private fun ModuleVersionComparisonRow(preview: LocalModuleApkPreview, sameVersionLabel: String) {
    val existing = preview.existingModule ?: return
    val (badgeLabel, badgeTone) = when (preview.versionChangeKind) {
        ModuleVersionChangeKind.UPGRADE -> "升级" to ModLabIconTone.PRIMARY
        ModuleVersionChangeKind.DOWNGRADE -> "降级" to ModLabIconTone.ERROR
        ModuleVersionChangeKind.SAME_VERSION -> sameVersionLabel to ModLabIconTone.NEUTRAL
        ModuleVersionChangeKind.UNKNOWN -> null to ModLabIconTone.NEUTRAL
    }
    val versionText = if (preview.versionChangeKind == ModuleVersionChangeKind.SAME_VERSION) {
        "v${preview.candidate.versionName}"
    } else {
        "v${existing.versionName} → v${preview.candidate.versionName}"
    }
    Row(
        horizontalArrangement = Arrangement.spacedBy(ModLabSpacing.Small),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (badgeLabel != null) {
            ModLabTonePill(text = badgeLabel, tone = badgeTone)
        }
        Text(
            text = versionText,
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

private data class ImportPromptCopy(
    val title: String,
    val body: String,
    val confirmLabel: String,
    val dismissLabel: String,
)

private fun resolvePromptCopy(state: PendingLocalModuleImportState): ImportPromptCopy {
    val name = state.preview.candidate.name
    return when (state.kind) {
        LocalModuleImportPromptKind.HOST_DIRECT_DUPLICATE -> ImportPromptCopy(
            title = "本机已安装该模块",
            body = "模块「$name」已在本机安装并被自动识别，默认通过本机直连即可生效，无需重复导入。" +
                "\n\n如果你是因为该模块在沙盒内提示未授权或配置不同步，建议直接开启「沙盒同 UID 托管」兼容模式。",
            confirmLabel = "前往开启托管",
            dismissLabel = "取消",
        )

        LocalModuleImportPromptKind.HOST_SAME_UID_SAME_VERSION -> ImportPromptCopy(
            title = "模块已在沙盒托管中",
            body = "模块「$name」当前已在沙盒同 UID 托管中，且版本号一致，无需重复导入。",
            confirmLabel = "打开兼容设置",
            dismissLabel = "知道了",
        )

        LocalModuleImportPromptKind.HOST_SAME_UID_UPDATE -> ImportPromptCopy(
            title = "更新并切换为本地托管",
            body = "将「$name」转为本地导入模块并同步更新沙盒内的托管副本，原有启用状态、配置与作用范围都会完整保留。",
            confirmLabel = "确认更新",
            dismissLabel = "取消",
        )

        LocalModuleImportPromptKind.LOCAL_UPDATE -> ImportPromptCopy(
            title = "更新本地模块",
            body = "确定更新本地模块「$name」吗？原有启用状态、配置与作用范围都会完整保留；" +
                "若该模块正在沙盒内托管，将自动同步更新托管副本。",
            confirmLabel = "确认更新",
            dismissLabel = "取消",
        )
    }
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
