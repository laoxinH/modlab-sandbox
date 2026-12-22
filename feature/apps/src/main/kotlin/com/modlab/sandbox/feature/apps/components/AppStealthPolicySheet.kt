package com.modlab.sandbox.feature.apps.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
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
import com.modlab.sandbox.core.designsystem.components.ModLabIconTone
import com.modlab.sandbox.core.designsystem.components.ModLabInfoIconButton
import com.modlab.sandbox.core.designsystem.components.ModLabOptionInfoDialog
import com.modlab.sandbox.core.designsystem.components.ModLabOptionInfoSpec
import com.modlab.sandbox.core.designsystem.components.ModLabSegmentedListItem
import com.modlab.sandbox.core.designsystem.components.ModLabSingleChoiceSegmentedRow
import com.modlab.sandbox.core.designsystem.components.ModLabStealthOptionSpecs
import com.modlab.sandbox.core.designsystem.components.ModLabTonalIconBadge
import com.modlab.sandbox.core.designsystem.components.ModLabTonePill
import com.modlab.sandbox.core.designsystem.icon.ModLabIcons
import com.modlab.sandbox.core.designsystem.theme.ModLabSpacing
import com.modlab.sandbox.core.model.AppStealthMode
import com.modlab.sandbox.core.model.StealthPolicy
import com.modlab.sandbox.feature.apps.AppStealthSheetState

@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun AppStealthPolicySheet(
    state: AppStealthSheetState,
    onSelectMode: (AppStealthMode) -> Unit,
    onUpdatePolicy: ((StealthPolicy) -> StealthPolicy) -> Unit,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var activeInfoSpec by remember { mutableStateOf<ModLabOptionInfoSpec?>(null) }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = ModLabSpacing.Large, vertical = ModLabSpacing.Small),
            verticalArrangement = Arrangement.spacedBy(ModLabSpacing.Medium),
        ) {
            StealthSheetHeader(
                title = state.app.displayTitle,
                packageName = state.app.packageName,
            )
            ModLabSingleChoiceSegmentedRow(
                items = listOf(AppStealthMode.FOLLOW_GLOBAL, AppStealthMode.CUSTOM),
                selectedItem = state.mode,
                labelProvider = { mode ->
                    if (mode == AppStealthMode.FOLLOW_GLOBAL) "跟随全局" else "独立配置"
                },
                onSelect = onSelectMode,
            )
            if (state.mode == AppStealthMode.FOLLOW_GLOBAL) {
                GlobalStealthSummaryCard(globalPolicy = state.globalPolicy)
            } else {
                CustomStealthSwitchesGroup(
                    policy = state.customPolicy,
                    onUpdatePolicy = onUpdatePolicy,
                    onShowInfo = { activeInfoSpec = it },
                )
            }
            StealthRestartNotice()
            Spacer(modifier = Modifier.height(ModLabSpacing.Medium))
        }
    }

    activeInfoSpec?.let { spec ->
        ModLabOptionInfoDialog(spec = spec, onDismiss = { activeInfoSpec = null })
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun StealthSheetHeader(title: String, packageName: String) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(ModLabSpacing.Medium),
    ) {
        ModLabTonalIconBadge(
            icon = ModLabIcons.Shield,
            tone = ModLabIconTone.TERTIARY,
        )
        Column {
            Text(
                text = "隐身与防检测 · $title",
                style = MaterialTheme.typography.titleLargeEmphasized,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = packageName,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun GlobalStealthSummaryCard(globalPolicy: StealthPolicy) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
    ) {
        Column(
            modifier = Modifier.padding(ModLabSpacing.Medium),
            verticalArrangement = Arrangement.spacedBy(ModLabSpacing.ExtraSmall),
        ) {
            Text(
                text = if (globalPolicy.enabled) "当前跟随全局：隐身与防检测已开启" else "当前跟随全局：隐身与防检测未开启",
                style = MaterialTheme.typography.titleSmall,
            )
            Text(
                text = "可在「设置」页调整全局策略，或切换上方「独立配置」为该沙盒应用单独定制防护开关。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun CustomStealthSwitchesGroup(
    policy: StealthPolicy,
    onUpdatePolicy: ((StealthPolicy) -> StealthPolicy) -> Unit,
    onShowInfo: (ModLabOptionInfoSpec) -> Unit,
) {
    val rows = buildAppStealthRows(policy, onUpdatePolicy)
    Column(verticalArrangement = Arrangement.spacedBy(ListItemDefaults.SegmentedGap)) {
        rows.forEachIndexed { index, spec ->
            ModLabSegmentedListItem(
                index = index,
                count = rows.size,
                enabled = spec.enabled,
                containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                onClick = { spec.onToggle(!spec.checked) },
                supportingContent = {
                    Text(
                        text = spec.supporting,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                },
                trailingContent = {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(ModLabSpacing.ExtraSmall),
                    ) {
                        ModLabInfoIconButton(
                            onClick = { onShowInfo(spec.infoSpec) },
                            contentDescription = "查看${spec.title}说明",
                        )
                        ModLabExpressiveSwitch(
                            checked = spec.checked,
                            onCheckedChange = spec.onToggle,
                            enabled = spec.enabled,
                        )
                    }
                },
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(ModLabSpacing.Small),
                ) {
                    Text(
                        text = spec.title,
                        style = MaterialTheme.typography.titleMedium,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    spec.warningTag?.let { tag ->
                        ModLabTonePill(text = tag, tone = spec.warningTone)
                    }
                }
            }
        }
    }
}

private fun buildAppStealthRows(
    policy: StealthPolicy,
    onUpdatePolicy: ((StealthPolicy) -> StealthPolicy) -> Unit,
): List<StealthToggleSpec> = buildCoreAppStealthRows(policy, onUpdatePolicy) +
    buildAdvancedAppStealthRows(policy, onUpdatePolicy)

private fun buildCoreAppStealthRows(
    policy: StealthPolicy,
    onUpdatePolicy: ((StealthPolicy) -> StealthPolicy) -> Unit,
): List<StealthToggleSpec> = listOf(
    StealthToggleSpec(
        title = "开启独立隐身与防检测",
        supporting = "总开关；关闭后仅保留按需跳过 Xposed 设置",
        checked = policy.enabled,
        enabled = true,
        infoSpec = ModLabStealthOptionSpecs.globalStealth,
        onToggle = { checked -> onUpdatePolicy { it.copy(enabled = checked) } },
    ),
    StealthToggleSpec(
        title = "隐藏内存与挂载痕迹",
        supporting = "过滤沙盒路径与框架在系统信息中的可见记录",
        checked = policy.hideProcMapsAndMountInfo,
        enabled = policy.enabled,
        infoSpec = ModLabStealthOptionSpecs.hideProcMaps,
        onToggle = { checked -> onUpdatePolicy { it.copy(hideProcMapsAndMountInfo = checked) } },
    ),
    StealthToggleSpec(
        title = "还原原包应用签名",
        supporting = "让该沙盒应用校验到原本正版安装包的签名证书",
        checked = policy.spoofOriginalSignature,
        enabled = policy.enabled,
        infoSpec = ModLabStealthOptionSpecs.spoofSignature,
        onToggle = { checked -> onUpdatePolicy { it.copy(spoofOriginalSignature = checked) } },
    ),
    StealthToggleSpec(
        title = "隐藏 ModLab 与模块列表",
        supporting = "防止该应用读取到 ModLab 及已装模块",
        checked = policy.hideHostAndXposedPackages,
        enabled = policy.enabled,
        infoSpec = ModLabStealthOptionSpecs.hideHostAndModules,
        onToggle = { checked -> onUpdatePolicy { it.copy(hideHostAndXposedPackages = checked) } },
    ),
)

private fun buildAdvancedAppStealthRows(
    policy: StealthPolicy,
    onUpdatePolicy: ((StealthPolicy) -> StealthPolicy) -> Unit,
): List<StealthToggleSpec> = listOf(
    StealthToggleSpec(
        title = "伪装进程名与安装路径",
        supporting = "让进程名和安装目录与原生安装保持一致",
        checked = policy.spoofProcessAndCodePath,
        enabled = policy.enabled,
        warningTag = "谨慎",
        warningTone = ModLabIconTone.TERTIARY,
        infoSpec = ModLabStealthOptionSpecs.spoofProcessAndCodePath,
        onToggle = { checked -> onUpdatePolicy { it.copy(spoofProcessAndCodePath = checked) } },
    ),
    StealthToggleSpec(
        title = "拦截底层系统调用",
        supporting = "应对高强度加固探测，仅建议对加固应用开启",
        checked = policy.interceptRawSyscall,
        enabled = policy.enabled,
        warningTag = "实验性",
        warningTone = ModLabIconTone.ERROR,
        infoSpec = ModLabStealthOptionSpecs.interceptRawSyscall,
        onToggle = { checked -> onUpdatePolicy { it.copy(interceptRawSyscall = checked) } },
    ),
    StealthToggleSpec(
        title = "无模块时跳过 Xposed 加载",
        supporting = "未启用模块时以纯净容器启动，更快且无痕迹",
        checked = policy.lazyLoadXposedRuntime,
        enabled = true,
        infoSpec = ModLabStealthOptionSpecs.lazyLoadXposed,
        onToggle = { checked -> onUpdatePolicy { it.copy(lazyLoadXposedRuntime = checked) } },
    ),
)

@Composable
private fun StealthRestartNotice() {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(ModLabSpacing.Small),
    ) {
        Icon(
            imageVector = ModLabIcons.Info,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            text = "设置会自动保存；若该沙盒应用正在运行，请强停并重启后生效。",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

private data class StealthToggleSpec(
    val title: String,
    val supporting: String,
    val checked: Boolean,
    val enabled: Boolean,
    val infoSpec: ModLabOptionInfoSpec,
    val warningTag: String? = null,
    val warningTone: ModLabIconTone = ModLabIconTone.TERTIARY,
    val onToggle: (Boolean) -> Unit,
)
