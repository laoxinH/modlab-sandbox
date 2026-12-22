package com.modlab.sandbox.feature.modules.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import com.modlab.sandbox.core.designsystem.icon.ModLabIcons
import com.modlab.sandbox.core.designsystem.theme.ModLabSpacing
import com.modlab.sandbox.core.model.ModuleSource
import com.modlab.sandbox.core.model.XposedModule

/**
 * Per-module compatibility options sheet keeping main module cards uncluttered on 360dp / 1.3x+ font.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun ModuleCompatBottomSheet(
    module: XposedModule,
    isInstalledInSandbox: Boolean,
    isBusy: Boolean,
    onToggleSameUidHosting: (Boolean) -> Unit,
    onToggleSystemCapCompat: (Boolean) -> Unit,
    onRemoveStaleSandboxCopy: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        modifier = modifier,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = ModLabSpacing.Large)
                .padding(bottom = ModLabSpacing.Large),
            verticalArrangement = Arrangement.spacedBy(ModLabSpacing.Medium),
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(ModLabSpacing.ExtraSmall)) {
                Text(
                    text = "兼容选项 · ${module.name}",
                    style = MaterialTheme.typography.titleLargeEmphasized,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = "以下开关仅对当前模块独立生效，不影响其他模块与目标应用的隐身策略。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            CompatToggleCard(
                title = "沙盒同 UID 托管（兼容模式）",
                description = "在沙盒内以与目标应用相同的 UID 运行模块管理页与 Provider，解决跨进程 UID 鉴权拒绝；关闭后自动清理沙盒副本并恢复宿主机直连。",
                checked = module.isSandboxSameUidHosted,
                enabled = !isBusy,
                onCheckedChange = onToggleSameUidHosting,
            )

            if (module.isSandboxSameUidHosted) {
                CompatNoticeBanner(
                    text = "此模式下配置与桌面原版相互独立，请直接从本模块卡片点击「管理页」进行配置。",
                    emphasized = true,
                )
            } else if (module.source == ModuleSource.HOST_INSTALLED && module.hasCustomContentProvider) {
                CompatNoticeBanner(
                    text = "检测到该模块声明了自定义 ContentProvider，如目标应用内遇到跨进程鉴权异常，可按需开启上方「沙盒同 UID 托管」。",
                    emphasized = false,
                )
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

            CompatToggleCard(
                title = "兼容完整框架能力（PROP_CAP_SYSTEM）",
                description = "仅用于误将免 Root 远程配置识别为重打包模式而拒绝同步的 API 102 模块（默认关闭）。",
                checked = module.advertiseSystemCapCompat,
                enabled = !isBusy,
                onCheckedChange = onToggleSystemCapCompat,
            )

            if (isInstalledInSandbox && !module.isSandboxSameUidHosted) {
                Spacer(modifier = Modifier.height(ModLabSpacing.ExtraSmall))
                OutlinedButton(
                    onClick = onRemoveStaleSandboxCopy,
                    enabled = !isBusy,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Icon(
                        imageVector = ModLabIcons.Delete,
                        contentDescription = null,
                        modifier = Modifier.size(ModLabSpacing.Large),
                    )
                    Text(
                        text = "清理残留沙盒副本",
                        modifier = Modifier.padding(start = ModLabSpacing.Small),
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun CompatToggleCard(
    title: String,
    description: String,
    checked: Boolean,
    enabled: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Surface(
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(ModLabSpacing.Medium),
            horizontalArrangement = Arrangement.spacedBy(ModLabSpacing.Medium),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(ModLabSpacing.ExtraSmall),
            ) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleSmallEmphasized,
                )
                Text(
                    text = description,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Switch(
                checked = checked,
                onCheckedChange = onCheckedChange,
                enabled = enabled,
            )
        }
    }
}

@Composable
private fun CompatNoticeBanner(text: String, emphasized: Boolean) {
    val container = if (emphasized) {
        MaterialTheme.colorScheme.primaryContainer
    } else {
        MaterialTheme.colorScheme.secondaryContainer
    }
    val content = if (emphasized) {
        MaterialTheme.colorScheme.onPrimaryContainer
    } else {
        MaterialTheme.colorScheme.onSecondaryContainer
    }
    Surface(
        shape = MaterialTheme.shapes.small,
        color = container,
        contentColor = content,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(ModLabSpacing.Medium),
            horizontalArrangement = Arrangement.spacedBy(ModLabSpacing.Small),
            verticalAlignment = Alignment.Top,
        ) {
            Icon(
                imageVector = ModLabIcons.Info,
                contentDescription = null,
                modifier = Modifier.size(ModLabSpacing.Large),
            )
            Text(
                text = text,
                style = MaterialTheme.typography.bodySmall,
            )
        }
    }
}
