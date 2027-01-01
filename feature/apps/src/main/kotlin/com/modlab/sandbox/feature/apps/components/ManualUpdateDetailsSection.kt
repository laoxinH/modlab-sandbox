package com.modlab.sandbox.feature.apps.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.text.style.TextOverflow
import com.modlab.sandbox.core.designsystem.components.ModLabIconTone
import com.modlab.sandbox.core.designsystem.components.ModLabTonePill
import com.modlab.sandbox.core.designsystem.icon.ModLabIcons
import com.modlab.sandbox.core.designsystem.motion.LocalModLabReducedMotion
import com.modlab.sandbox.core.designsystem.motion.ModLabMotion
import com.modlab.sandbox.core.designsystem.theme.ModLabSpacing
import com.modlab.sandbox.core.model.ApkSignatureStatus
import com.modlab.sandbox.feature.apps.ManualUpdateChangeKind
import com.modlab.sandbox.feature.apps.ManualUpdateSource
import com.modlab.sandbox.feature.apps.PendingManualUpdateState
import java.io.File

@Composable
internal fun ManualUpdateChangePill(changeKind: ManualUpdateChangeKind, modifier: Modifier = Modifier) {
    val (label, tone) = when (changeKind) {
        ManualUpdateChangeKind.UPGRADE -> "升级" to ModLabIconTone.PRIMARY
        ManualUpdateChangeKind.SAME_VERSION -> "同版本覆盖" to ModLabIconTone.SECONDARY
        ManualUpdateChangeKind.DOWNGRADE -> "降级" to ModLabIconTone.ERROR
    }
    ModLabTonePill(text = label, tone = tone, modifier = modifier)
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun ManualUpdateDetailsSection(state: PendingManualUpdateState, modifier: Modifier = Modifier) {
    var expanded by rememberSaveable(state.packageName, state.targetVersionCode) { mutableStateOf(false) }
    val chevronRotation by ModLabMotion.animateChevronRotationAsState(
        expanded = expanded,
        label = "ManualUpdateDetailsChevron",
    )
    val motionScheme = MaterialTheme.motionScheme
    val reducedMotion = LocalModLabReducedMotion.current

    Surface(
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceContainerLowest,
        modifier = modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Surface(
                onClick = { expanded = !expanded },
                color = MaterialTheme.colorScheme.surfaceContainerLowest,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(
                            horizontal = ModLabSpacing.Medium,
                            vertical =
                            ModLabSpacing.Small + ModLabSpacing.ExtraSmall,
                        ),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = if (expanded) "收起详细信息" else "查看详细信息",
                        style = MaterialTheme.typography.titleSmallEmphasized,
                        color = MaterialTheme.colorScheme.primary,
                    )
                    Icon(
                        imageVector = ModLabIcons.ExpandMore,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.rotate(chevronRotation),
                    )
                }
            }
            AnimatedVisibility(
                visible = expanded,
                enter = ModLabMotion.expandSection(motionScheme, reducedMotion),
                exit = ModLabMotion.collapseSection(motionScheme, reducedMotion),
            ) {
                ManualUpdateDetailsBody(state = state)
            }
        }
    }
}

@Composable
private fun ManualUpdateDetailsBody(state: PendingManualUpdateState) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = ModLabSpacing.Medium)
            .padding(bottom = ModLabSpacing.Medium),
        verticalArrangement = Arrangement.spacedBy(ModLabSpacing.Small),
    ) {
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        ManualUpdateDetailRow(label = "应用包名", value = state.packageName)
        ManualUpdateDetailRow(label = "更新来源", value = formatUpdateSource(state.source))
        ManualUpdateDetailRow(label = "当前版本", value = formatCurrentVersions(state))
        ManualUpdateDetailRow(
            label = "目标版本",
            value = "v${state.targetVersionName} (${state.targetVersionCode})",
        )
        ManualUpdateDetailRow(label = "签名校验", value = formatSignatureStatus(state.signatureStatus))
        ManualUpdateDetailRow(label = "更新范围", value = formatUpdateScope(state))
    }
}

@Composable
private fun ManualUpdateDetailRow(label: String, value: String) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(ModLabSpacing.Medium),
        verticalAlignment = Alignment.Top,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.fillMaxWidth(DETAIL_LABEL_FRACTION),
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
    }
}

private fun formatUpdateSource(source: ManualUpdateSource): String = when (source) {
    is ManualUpdateSource.HostPackage -> "本机已安装应用"
    is ManualUpdateSource.ApkFile -> "本地 APK 文件（${File(source.apkPath).name}）"
}

private fun formatCurrentVersions(state: PendingManualUpdateState): String {
    val distinct = state.instances
        .map { "v${it.versionName} (${it.versionCode})" }
        .distinct()
    return distinct.joinToString(separator = " / ")
}

private fun formatSignatureStatus(status: ApkSignatureStatus?): String = when (status) {
    ApkSignatureStatus.MATCHED -> "签名一致"
    ApkSignatureStatus.MISMATCHED -> "签名不一致"
    ApkSignatureStatus.UNKNOWN -> "无法验证签名"
    ApkSignatureStatus.NOT_APPLICABLE -> "无须校验"
    null -> "本机已安装应用（同步本机安装包）"
}

private fun formatUpdateScope(state: PendingManualUpdateState): String = if (state.isMultiInstance) {
    "已选 ${state.selectedUserIds.size} / ${state.instances.size} 个实例"
} else {
    val instance = state.instances.first()
    if (instance.isClone) "分身 #${instance.userId} (u${instance.userId})" else "主应用 (u0)"
}

private const val DETAIL_LABEL_FRACTION = 0.28f
