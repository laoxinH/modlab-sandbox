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
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import com.modlab.sandbox.core.designsystem.components.ModLabExpressiveSwitch
import com.modlab.sandbox.core.designsystem.components.ModLabInfoIconButton
import com.modlab.sandbox.core.designsystem.components.ModLabOptionInfoDialog
import com.modlab.sandbox.core.designsystem.components.ModLabOptionInfoSpec
import com.modlab.sandbox.core.designsystem.components.ModLabStealthOptionSpecs
import com.modlab.sandbox.core.designsystem.icon.ModLabIcons
import com.modlab.sandbox.core.designsystem.theme.ModLabSpacing
import com.modlab.sandbox.core.model.ModuleSource
import com.modlab.sandbox.core.model.XposedModule

/**
 * Per-module compatibility options sheet with plain-language guidance and structured `?` info dialogs.
 */
@Suppress("LongParameterList")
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
    onRemoveLocalModule: () -> Unit = {},
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var activeInfoSpec by remember { mutableStateOf<ModLabOptionInfoSpec?>(null) }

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
                    text = "以下开关仅对当前模块独立生效，不影响其他模块与沙盒应用的隐身与防检测设置。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            if (module.isLegacyApi) {
                LegacyCompatGuidanceBanner(
                    onShowInfo = { activeInfoSpec = ModLabStealthOptionSpecs.moduleLegacyApiCompat },
                )
            }

            CompatToggleCard(
                title = "沙盒同 UID 托管",
                description = "将模块管理页放进沙盒内以相同身份运行，解决部分模块提示未授权或同步失败；关闭后自动清理沙盒副本并恢复本机直连。",
                checked = module.isSandboxSameUidHosted,
                enabled = !isBusy,
                infoSpec = ModLabStealthOptionSpecs.moduleSameUidHosting,
                onShowInfo = { activeInfoSpec = it },
                onCheckedChange = onToggleSameUidHosting,
            )

            if (module.isSandboxSameUidHosted) {
                CompatNoticeBanner(
                    text = "已开启托管：此模块在沙盒内的配置与本机桌面原版相互独立，请直接从模块卡片点击「管理页」修改设置。",
                    emphasized = true,
                )
            } else if (module.source == ModuleSource.HOST_INSTALLED && module.hasCustomContentProvider) {
                CompatNoticeBanner(
                    text = "该模块自带跨应用配置同步组件；如在沙盒应用内遇到未授权或配置不同步，可按需开启上方「沙盒同 UID 托管」。",
                    emphasized = false,
                )
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

            CompatToggleCard(
                title = "完整框架能力兼容",
                description = "仅用于误把无 Root 沙盒当成受限环境而拒绝同步设置的模块（默认关闭）。",
                checked = module.advertiseSystemCapCompat,
                enabled = !isBusy,
                infoSpec = ModLabStealthOptionSpecs.moduleSystemCapCompat,
                onShowInfo = { activeInfoSpec = it },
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
            if (module.source == ModuleSource.LOCAL_IMPORTED) {
                Spacer(modifier = Modifier.height(ModLabSpacing.ExtraSmall))
                OutlinedButton(
                    onClick = onRemoveLocalModule,
                    enabled = !isBusy,
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Icon(
                        imageVector = ModLabIcons.Delete,
                        contentDescription = null,
                        modifier = Modifier.size(ModLabSpacing.Large),
                    )
                    Text(
                        text = "移除本地模块",
                        modifier = Modifier.padding(start = ModLabSpacing.Small),
                    )
                }
            }
        }
    }

    activeInfoSpec?.let { spec ->
        ModLabOptionInfoDialog(spec = spec, onDismiss = { activeInfoSpec = null })
    }
}

@Suppress("LongParameterList")
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun CompatToggleCard(
    title: String,
    description: String,
    checked: Boolean,
    enabled: Boolean,
    infoSpec: ModLabOptionInfoSpec,
    onShowInfo: (ModLabOptionInfoSpec) -> Unit,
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
            horizontalArrangement = Arrangement.spacedBy(ModLabSpacing.Small),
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
            ModLabInfoIconButton(
                onClick = { onShowInfo(infoSpec) },
                contentDescription = "查看${title}说明",
            )
            ModLabExpressiveSwitch(
                checked = checked,
                onCheckedChange = onCheckedChange,
                enabled = enabled,
            )
        }
    }
}

@Composable
private fun LegacyCompatGuidanceBanner(onShowInfo: () -> Unit) {
    Surface(
        shape = MaterialTheme.shapes.small,
        color = MaterialTheme.colorScheme.tertiaryContainer,
        contentColor = MaterialTheme.colorScheme.onTertiaryContainer,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(ModLabSpacing.Medium),
            horizontalArrangement = Arrangement.spacedBy(ModLabSpacing.Small),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "旧版 API 82–93 模块：请先在「作用域」手动勾选目标沙盒应用；如带配置页并依赖配置读取，可按需开启下方「沙盒同 UID 托管」。",
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.weight(1f),
            )
            ModLabInfoIconButton(
                onClick = onShowInfo,
                contentDescription = "查看旧版 Xposed 模块兼容说明",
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
