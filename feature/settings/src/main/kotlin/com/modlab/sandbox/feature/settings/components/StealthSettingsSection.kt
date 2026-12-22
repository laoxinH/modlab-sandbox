package com.modlab.sandbox.feature.settings.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import com.modlab.sandbox.core.designsystem.components.ModLabIconTone
import com.modlab.sandbox.core.designsystem.components.ModLabOptionInfoSpec
import com.modlab.sandbox.core.designsystem.components.ModLabStealthOptionSpecs
import com.modlab.sandbox.core.designsystem.icon.ModLabIcons
import com.modlab.sandbox.core.designsystem.theme.ModLabSpacing
import com.modlab.sandbox.core.model.StealthPolicy
import com.modlab.sandbox.feature.settings.SettingsUiEvent

/**
 * Group 3: Stealth & Anti-Detection (master switch, lazy Xposed toggle, and sub-policy BottomSheet entry).
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun StealthSettingsSection(
    stealthPolicy: StealthPolicy,
    isUpdating: Boolean,
    onEvent: (SettingsUiEvent) -> Unit,
    onOpenMitigationsSheet: () -> Unit,
    onShowInfo: (ModLabOptionInfoSpec) -> Unit,
    modifier: Modifier = Modifier,
) {
    val onPolicyChange: (StealthPolicy) -> Unit = { updated ->
        onEvent(SettingsUiEvent.UpdateStealthPolicy(updated))
    }
    val activeSubCount = countEnabledSubMitigations(stealthPolicy)
    val detailSummary = if (stealthPolicy.enabled) {
        "已开启 $activeSubCount / $SUB_MITIGATION_TOTAL 项 · 点击调整细项"
    } else {
        "总开关未开启（已预设 $activeSubCount / $SUB_MITIGATION_TOTAL 项）· 点击查看"
    }

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(ModLabSpacing.Small),
    ) {
        SettingsSectionHeader(title = "隐身与防检测")
        Column(verticalArrangement = Arrangement.spacedBy(ListItemDefaults.SegmentedGap)) {
            SettingsSwitchRow(
                model = SettingsSwitchRowModel(
                    title = "全局隐身与防检测",
                    supportingText = "隐藏沙盒环境与模块痕迹，减少应用误判双开",
                    icon = ModLabIcons.Shield,
                    iconTone = ModLabIconTone.TERTIARY,
                    checked = stealthPolicy.enabled,
                    enabled = !isUpdating,
                    infoSpec = ModLabStealthOptionSpecs.globalStealth,
                    onToggle = { onPolicyChange(stealthPolicy.copy(enabled = it)) },
                ),
                index = 0,
                count = STEALTH_PRIMARY_ROW_COUNT,
                onShowInfo = onShowInfo,
            )
            SettingsSwitchRow(
                model = SettingsSwitchRowModel(
                    title = "无模块时跳过 Xposed 加载",
                    supportingText = "未启用模块的应用按纯净容器启动，更快且无痕迹",
                    icon = ModLabIcons.Bolt,
                    iconTone = ModLabIconTone.TERTIARY,
                    checked = stealthPolicy.lazyLoadXposedRuntime,
                    enabled = !isUpdating,
                    infoSpec = ModLabStealthOptionSpecs.lazyLoadXposed,
                    onToggle = { onPolicyChange(stealthPolicy.copy(lazyLoadXposedRuntime = it)) },
                ),
                index = 1,
                count = STEALTH_PRIMARY_ROW_COUNT,
                onShowInfo = onShowInfo,
            )
            SettingsNavigationRow(
                title = "细项防护策略",
                supportingText = detailSummary,
                icon = ModLabIcons.Tune,
                iconTone = ModLabIconTone.TERTIARY,
                index = 2,
                count = STEALTH_PRIMARY_ROW_COUNT,
                enabled = !isUpdating,
                onClick = onOpenMitigationsSheet,
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun StealthMitigationsSheet(
    stealthPolicy: StealthPolicy,
    isUpdating: Boolean,
    onEvent: (SettingsUiEvent) -> Unit,
    onShowInfo: (ModLabOptionInfoSpec) -> Unit,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val onPolicyChange: (StealthPolicy) -> Unit = { updated ->
        onEvent(SettingsUiEvent.UpdateStealthPolicy(updated))
    }
    val subRows = buildStealthSubRows(
        policy = stealthPolicy,
        enabled = !isUpdating && stealthPolicy.enabled,
        onPolicyChange = onPolicyChange,
    )

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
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
                    text = "细项防护策略",
                    style = MaterialTheme.typography.titleLargeEmphasized,
                )
                Text(
                    text = "可按需微调每一项隐身能力；修改后需重启对应沙盒应用生效。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (!stealthPolicy.enabled) {
                Surface(
                    shape = MaterialTheme.shapes.medium,
                    color = MaterialTheme.colorScheme.secondaryContainer,
                    contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        text = "全局隐身总开关当前未开启，开启总开关后下方细项将自动生效；你也可以在「沙盒应用」页为单个应用独立开启。",
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.padding(ModLabSpacing.Medium),
                    )
                }
            }
            Column(verticalArrangement = Arrangement.spacedBy(ListItemDefaults.SegmentedGap)) {
                subRows.forEachIndexed { index, row ->
                    SettingsSwitchRow(
                        model = row,
                        index = index,
                        count = subRows.size,
                        onShowInfo = onShowInfo,
                    )
                }
            }
        }
    }
}

internal fun countEnabledSubMitigations(policy: StealthPolicy): Int = listOf(
    policy.hideProcMapsAndMountInfo,
    policy.spoofOriginalSignature,
    policy.hideHostAndXposedPackages,
    policy.spoofProcessAndCodePath,
    policy.interceptRawSyscall,
).count { it }

@Composable
private fun buildStealthSubRows(
    policy: StealthPolicy,
    enabled: Boolean,
    onPolicyChange: (StealthPolicy) -> Unit,
): List<SettingsSwitchRowModel> = listOf(
    SettingsSwitchRowModel(
        title = "隐藏内存与挂载痕迹",
        supportingText = "过滤沙盒路径与框架在系统信息中的可见记录",
        icon = ModLabIcons.VisibilityOff,
        iconTone = ModLabIconTone.TERTIARY,
        checked = policy.hideProcMapsAndMountInfo,
        enabled = enabled,
        infoSpec = ModLabStealthOptionSpecs.hideProcMaps,
        onToggle = { onPolicyChange(policy.copy(hideProcMapsAndMountInfo = it)) },
    ),
    SettingsSwitchRowModel(
        title = "还原原包应用签名",
        supportingText = "让沙盒应用校验到原本正版安装包的签名证书",
        icon = ModLabIcons.VerifiedUser,
        iconTone = ModLabIconTone.TERTIARY,
        checked = policy.spoofOriginalSignature,
        enabled = enabled,
        infoSpec = ModLabStealthOptionSpecs.spoofSignature,
        onToggle = { onPolicyChange(policy.copy(spoofOriginalSignature = it)) },
    ),
    SettingsSwitchRowModel(
        title = "隐藏 ModLab 与模块列表",
        supportingText = "防止沙盒应用读取到 ModLab 及已装模块",
        icon = ModLabIcons.PrivacyTip,
        iconTone = ModLabIconTone.TERTIARY,
        checked = policy.hideHostAndXposedPackages,
        enabled = enabled,
        infoSpec = ModLabStealthOptionSpecs.hideHostAndModules,
        onToggle = { onPolicyChange(policy.copy(hideHostAndXposedPackages = it)) },
    ),
    SettingsSwitchRowModel(
        title = "伪装进程名与安装路径",
        supportingText = "让进程名和安装目录与原生安装保持一致",
        icon = ModLabIcons.Memory,
        iconTone = ModLabIconTone.TERTIARY,
        checked = policy.spoofProcessAndCodePath,
        enabled = enabled,
        warningTag = "谨慎",
        warningTone = ModLabIconTone.TERTIARY,
        infoSpec = ModLabStealthOptionSpecs.spoofProcessAndCodePath,
        onToggle = { onPolicyChange(policy.copy(spoofProcessAndCodePath = it)) },
    ),
    SettingsSwitchRowModel(
        title = "拦截底层系统调用",
        supportingText = "应对高强度加固探测，建议仅对个别应用单独开启",
        icon = ModLabIcons.Terminal,
        iconTone = ModLabIconTone.ERROR,
        checked = policy.interceptRawSyscall,
        enabled = enabled,
        warningTag = "实验性",
        warningTone = ModLabIconTone.ERROR,
        infoSpec = ModLabStealthOptionSpecs.interceptRawSyscall,
        onToggle = { onPolicyChange(policy.copy(interceptRawSyscall = it)) },
    ),
)

private const val STEALTH_PRIMARY_ROW_COUNT = 3
private const val SUB_MITIGATION_TOTAL = 5
