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
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import com.modlab.sandbox.core.designsystem.components.ModLabSegmentedListItem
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
            StealthModeSelector(
                selectedMode = state.mode,
                onSelectMode = onSelectMode,
            )
            if (state.mode == AppStealthMode.FOLLOW_GLOBAL) {
                GlobalStealthSummaryCard(globalPolicy = state.globalPolicy)
            } else {
                CustomStealthSwitchesGroup(
                    policy = state.customPolicy,
                    onUpdatePolicy = onUpdatePolicy,
                )
            }
            StealthRestartNotice()
            Spacer(modifier = Modifier.height(ModLabSpacing.Medium))
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun StealthSheetHeader(title: String, packageName: String) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(ModLabSpacing.Small),
    ) {
        Icon(
            imageVector = ModLabIcons.Shield,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.primary,
        )
        Column {
            Text(
                text = "隐身策略 · $title",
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

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun StealthModeSelector(selectedMode: AppStealthMode, onSelectMode: (AppStealthMode) -> Unit) {
    val modes = listOf(
        AppStealthMode.FOLLOW_GLOBAL to "跟随全局",
        AppStealthMode.CUSTOM to "独立配置",
    )
    SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
        modes.forEachIndexed { index, (mode, label) ->
            SegmentedButton(
                selected = selectedMode == mode,
                onClick = { onSelectMode(mode) },
                shape = SegmentedButtonDefaults.itemShape(index = index, count = modes.size),
            ) {
                Text(text = label, maxLines = 1)
            }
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
                text = if (globalPolicy.enabled) "当前继承全局：隐身模式已开启" else "当前继承全局：隐身模式未开启",
                style = MaterialTheme.typography.titleSmall,
            )
            Text(
                text = "可在「设置」页调整全局策略，或切换上方「独立配置」为该应用单独定制隐身开关。",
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
) {
    val rows = listOf(
        StealthToggleSpec(
            title = "启用该应用独立隐身模式",
            supporting = "总开关；关闭后仅保留按需懒加载 Xposed 策略",
            checked = policy.enabled,
            enabled = true,
            onToggle = { checked -> onUpdatePolicy { it.copy(enabled = checked) } },
        ),
        StealthToggleSpec(
            title = "隐藏 /proc/maps 与挂载信息",
            supporting = "虚拟化 maps / smaps / mountinfo，过滤宿主与 Hook 库痕迹",
            checked = policy.hideProcMapsAndMountInfo,
            enabled = policy.enabled,
            onToggle = { checked -> onUpdatePolicy { it.copy(hideProcMapsAndMountInfo = checked) } },
        ),
        StealthToggleSpec(
            title = "伪造原包证书签名",
            supporting = "在 PackageManagerProxy 返回原 APK 签名摘要",
            checked = policy.spoofOriginalSignature,
            enabled = policy.enabled,
            onToggle = { checked -> onUpdatePolicy { it.copy(spoofOriginalSignature = checked) } },
        ),
        StealthToggleSpec(
            title = "隐藏宿主与 Xposed 包名",
            supporting = "过滤已安装列表中的 ModLab 宿主与模块包名",
            checked = policy.hideHostAndXposedPackages,
            enabled = policy.enabled,
            onToggle = { checked -> onUpdatePolicy { it.copy(hideHostAndXposedPackages = checked) } },
        ),
        StealthToggleSpec(
            title = "伪装进程名与代码路径",
            supporting = "prctl(PR_SET_NAME) 与虚拟 /data/app 代码路径视图",
            checked = policy.spoofProcessAndCodePath,
            enabled = policy.enabled,
            onToggle = { checked -> onUpdatePolicy { it.copy(spoofProcessAndCodePath = checked) } },
        ),
        StealthToggleSpec(
            title = "拦截裸 ARM64 系统调用（实验性）",
            supporting = "仅建议对加固应用单独开启；通过 seccomp-bpf 拦截绕过 libc 的 svc #0 路径与 /proc 检测",
            checked = policy.interceptRawSyscall,
            enabled = policy.enabled,
            onToggle = { checked -> onUpdatePolicy { it.copy(interceptRawSyscall = checked) } },
        ),
        StealthToggleSpec(
            title = "按需懒加载 Xposed 运行时",
            supporting = "无命中模块时跳过加载 LSPlant / ShadowHook 原生库",
            checked = policy.lazyLoadXposedRuntime,
            enabled = true,
            onToggle = { checked -> onUpdatePolicy { it.copy(lazyLoadXposedRuntime = checked) } },
        ),
    )
    Column(verticalArrangement = Arrangement.spacedBy(ListItemDefaults.SegmentedGap)) {
        rows.forEachIndexed { index, spec ->
            ModLabSegmentedListItem(
                index = index,
                count = rows.size,
                enabled = spec.enabled,
                onClick = { spec.onToggle(!spec.checked) },
                supportingContent = { Text(text = spec.supporting) },
                trailingContent = {
                    Switch(
                        checked = spec.checked,
                        onCheckedChange = spec.onToggle,
                        enabled = spec.enabled,
                    )
                },
            ) {
                Text(text = spec.title)
            }
        }
    }
}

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
            text = "策略变更会自动保存；若目标应用当前正在运行，请强停并重启后生效。",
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
    val onToggle: (Boolean) -> Unit,
)
