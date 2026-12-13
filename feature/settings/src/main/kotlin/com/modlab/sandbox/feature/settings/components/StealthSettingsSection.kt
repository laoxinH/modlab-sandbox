package com.modlab.sandbox.feature.settings.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import com.modlab.sandbox.core.designsystem.components.ModLabSegmentedListItem
import com.modlab.sandbox.core.designsystem.icon.ModLabIcons
import com.modlab.sandbox.core.designsystem.theme.ModLabSpacing
import com.modlab.sandbox.core.model.StealthPolicy
import com.modlab.sandbox.feature.settings.SettingsUiEvent

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun StealthSettingsSection(
    stealthPolicy: StealthPolicy,
    isUpdating: Boolean,
    onEvent: (SettingsUiEvent) -> Unit,
    modifier: Modifier = Modifier,
) {
    val onPolicyChange: (StealthPolicy) -> Unit = { updated ->
        onEvent(SettingsUiEvent.UpdateStealthPolicy(updated))
    }
    val primaryRows = buildPrimaryStealthRows(stealthPolicy, onPolicyChange)
    val mitigationRows = buildMitigationRows(stealthPolicy, onPolicyChange)

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(ModLabSpacing.Small),
    ) {
        SettingsSectionHeader(title = "隐蔽与反检测")
        StealthToggleGroup(
            rows = primaryRows,
            enabled = !isUpdating,
        )
        AnimatedVisibility(
            visible = stealthPolicy.enabled,
            enter = expandVertically(MaterialTheme.motionScheme.defaultSpatialSpec()) +
                fadeIn(MaterialTheme.motionScheme.defaultEffectsSpec()),
            exit = shrinkVertically(MaterialTheme.motionScheme.defaultSpatialSpec()) +
                fadeOut(MaterialTheme.motionScheme.defaultEffectsSpec()),
        ) {
            StealthToggleGroup(
                rows = mitigationRows,
                enabled = !isUpdating,
            )
        }
        Text(
            text = "隐蔽策略默认关闭；开启或调整后需重启对应沙盒应用生效，关闭总开关时对主容器零侵入。",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = ModLabSpacing.ExtraSmall),
        )
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun StealthToggleGroup(rows: List<StealthToggleRowModel>, enabled: Boolean) {
    Column(verticalArrangement = Arrangement.spacedBy(ListItemDefaults.SegmentedGap)) {
        rows.forEachIndexed { index, row ->
            StealthToggleRow(
                row = row,
                index = index,
                count = rows.size,
                enabled = enabled,
            )
        }
    }
}

@Composable
private fun StealthToggleRow(row: StealthToggleRowModel, index: Int, count: Int, enabled: Boolean) {
    ModLabSegmentedListItem(
        index = index,
        count = count,
        onClick = { row.onToggle(!row.checked) },
        enabled = enabled,
        leadingContent = {
            Icon(
                imageVector = row.icon,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
            )
        },
        supportingContent = {
            Text(
                text = row.supportingText,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        },
        trailingContent = {
            ExpressiveToggleControl(
                checked = row.checked,
                onCheckedChange = row.onToggle,
                enabled = enabled,
            )
        },
    ) {
        Text(
            text = row.title,
            style = MaterialTheme.typography.titleMedium,
        )
    }
}

private data class StealthToggleRowModel(
    val title: String,
    val supportingText: String,
    val icon: ImageVector,
    val checked: Boolean,
    val onToggle: (Boolean) -> Unit,
)

@Composable
private fun buildPrimaryStealthRows(
    policy: StealthPolicy,
    onPolicyChange: (StealthPolicy) -> Unit,
): List<StealthToggleRowModel> = listOf(
    StealthToggleRowModel(
        title = "隐蔽与反检测（实验性）",
        supportingText = "默认关闭；开启后重启对应沙盒应用生效，关闭时对主容器零侵入",
        icon = ModLabIcons.Shield,
        checked = policy.enabled,
        onToggle = { onPolicyChange(policy.copy(enabled = it)) },
    ),
    StealthToggleRowModel(
        title = "无模块时按需跳过 Xposed 引擎",
        supportingText = "未命中任何模块时不加载 libmodlab_xposed.so / libshadowhook.so，零内存痕迹",
        icon = ModLabIcons.Bolt,
        checked = policy.lazyLoadXposedRuntime,
        onToggle = { onPolicyChange(policy.copy(lazyLoadXposedRuntime = it)) },
    ),
)

@Composable
private fun buildMitigationRows(
    policy: StealthPolicy,
    onPolicyChange: (StealthPolicy) -> Unit,
): List<StealthToggleRowModel> = listOf(
    StealthToggleRowModel(
        title = "隐藏 /proc/self/maps 与挂载点",
        supportingText = "虚拟化 /proc 内存映射并反向脱敏 fd 路径",
        icon = ModLabIcons.VisibilityOff,
        checked = policy.hideProcMapsAndMountInfo,
        onToggle = { onPolicyChange(policy.copy(hideProcMapsAndMountInfo = it)) },
    ),
    StealthToggleRowModel(
        title = "还原原包 APK 签名证书",
        supportingText = "兼容 Android 15+ SigningInfo 与 hasSigningCertificate",
        icon = ModLabIcons.VerifiedUser,
        checked = policy.spoofOriginalSignature,
        onToggle = { onPolicyChange(policy.copy(spoofOriginalSignature = it)) },
    ),
    StealthToggleRowModel(
        title = "隐藏宿主与 Xposed 模块包名",
        supportingText = "过滤 PackageManager 列表并伪装安装来源",
        icon = ModLabIcons.PrivacyTip,
        checked = policy.hideHostAndXposedPackages,
        onToggle = { onPolicyChange(policy.copy(hideHostAndXposedPackages = it)) },
    ),
    StealthToggleRowModel(
        title = "伪装进程名与 APK 代码路径（谨慎）",
        supportingText = "通过 prctl 与虚拟 /data/app 映射，若个别应用异常可单独关闭",
        icon = ModLabIcons.Memory,
        checked = policy.spoofProcessAndCodePath,
        onToggle = { onPolicyChange(policy.copy(spoofProcessAndCodePath = it)) },
    ),
    StealthToggleRowModel(
        title = "拦截裸 ARM64 系统调用（实验性）",
        supportingText = "仅建议在应用页对加固应用单独开启；拦截绕过 libc 的 svc #0 路径与 /proc 检测",
        icon = ModLabIcons.Terminal,
        checked = policy.interceptRawSyscall,
        onToggle = { onPolicyChange(policy.copy(interceptRawSyscall = it)) },
    ),
)
