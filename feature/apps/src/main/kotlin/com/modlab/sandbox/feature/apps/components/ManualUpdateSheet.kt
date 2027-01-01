package com.modlab.sandbox.feature.apps.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.modlab.sandbox.core.designsystem.components.ModLabIconTone
import com.modlab.sandbox.core.designsystem.components.ModLabSegmentedListItem
import com.modlab.sandbox.core.designsystem.components.ModLabTonePill
import com.modlab.sandbox.core.designsystem.icon.ModLabIcons
import com.modlab.sandbox.core.designsystem.theme.ModLabSpacing
import com.modlab.sandbox.core.model.IconBadgePolicy
import com.modlab.sandbox.core.model.VirtualApp
import com.modlab.sandbox.feature.apps.ManualUpdateChangeKind
import com.modlab.sandbox.feature.apps.PendingManualUpdateState

/**
 * Confirmation and multi-instance target selector sheet shown when manually importing (via SAF APK
 * or Host App Picker) a package that already exists in the sandbox.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun ManualUpdateSheet(
    state: PendingManualUpdateState,
    iconBadgePolicy: IconBadgePolicy,
    onToggleTarget: (Int) -> Unit,
    onToggleAll: (Boolean) -> Unit,
    onConfirm: () -> Unit,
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
                .navigationBarsPadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = ModLabSpacing.Medium)
                .padding(bottom = ModLabSpacing.Large),
            verticalArrangement = Arrangement.spacedBy(ModLabSpacing.Medium),
        ) {
            ManualUpdateHeader(state = state, iconBadgePolicy = iconBadgePolicy)
            ManualUpdateWarnings(state = state)
            if (state.isMultiInstance) {
                MultiInstanceTargetSelector(
                    state = state,
                    onToggleTarget = onToggleTarget,
                    onToggleAll = onToggleAll,
                )
            } else {
                val instance = state.instances.first()
                SingleInstanceUpdateSummary(
                    instance = instance,
                    targetVersionName = state.targetVersionName,
                    changeKind = state.changeKindFor(instance),
                )
            }
            ManualUpdateDetailsSection(state = state)
            ManualUpdateActionRow(
                state = state,
                onCancel = onDismiss,
                onConfirm = onConfirm,
            )
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun ManualUpdateHeader(state: PendingManualUpdateState, iconBadgePolicy: IconBadgePolicy) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(ModLabSpacing.Medium),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        VirtualAppIcon(app = state.instances.first(), iconBadgePolicy = iconBadgePolicy)
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(ModLabSpacing.ExtraSmall),
        ) {
            Text(
                text = if (state.isMultiInstance) "选择要更新的沙盒分身" else "确认更新沙盒应用",
                style = MaterialTheme.typography.titleLargeEmphasized,
            )
            Text(
                text = "${state.label} · 目标版本 v${state.targetVersionName}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun ManualUpdateWarnings(state: PendingManualUpdateState) {
    Surface(
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.secondaryContainer,
        contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Text(
            text = "仅停止并更新所选实例的安装包与原生库，完整保留所有沙盒实例的私有数据，不影响未勾选的分身。",
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.padding(ModLabSpacing.Medium),
        )
    }
    if (state.isDowngrade) {
        ManualUpdateAlertPill(text = "目标版本低于当前已安装版本，降级可能导致应用数据不兼容")
    }
    if (state.isSignatureMismatched) {
        ManualUpdateAlertPill(text = "新安装包签名与沙盒内原版本不一致，请确认来源可信")
    }
}

@Composable
private fun ManualUpdateAlertPill(text: String) {
    Surface(
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.errorContainer,
        contentColor = MaterialTheme.colorScheme.onErrorContainer,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier.padding(ModLabSpacing.Medium),
            horizontalArrangement = Arrangement.spacedBy(ModLabSpacing.Small),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = ModLabIcons.Warning,
                contentDescription = null,
                modifier = Modifier.size(18.dp),
            )
            Text(text = text, style = MaterialTheme.typography.bodySmall)
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SingleInstanceUpdateSummary(
    instance: VirtualApp,
    targetVersionName: String,
    changeKind: ManualUpdateChangeKind,
) {
    Surface(
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceContainerLowest,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(ModLabSpacing.Medium),
            verticalArrangement = Arrangement.spacedBy(ModLabSpacing.Small),
        ) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(ModLabSpacing.Small),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = formatInstanceLabel(instance),
                    style = MaterialTheme.typography.titleMedium,
                )
                ModLabTonePill(text = "u${instance.userId}", tone = ModLabIconTone.NEUTRAL)
            }
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(ModLabSpacing.Small),
                verticalArrangement = Arrangement.spacedBy(ModLabSpacing.ExtraSmall),
            ) {
                ManualUpdateChangePill(changeKind = changeKind)
                Text(
                    text = "v${instance.versionName} → v$targetVersionName",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.align(Alignment.CenterVertically),
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class, ExperimentalLayoutApi::class)
@Composable
private fun MultiInstanceTargetSelector(
    state: PendingManualUpdateState,
    onToggleTarget: (Int) -> Unit,
    onToggleAll: (Boolean) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(ModLabSpacing.Small)) {
        Surface(
            onClick = { onToggleAll(!state.allSelected) },
            enabled = !state.isUpdating,
            shape = MaterialTheme.shapes.large,
            color = MaterialTheme.colorScheme.primaryContainer,
            contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Row(
                modifier = Modifier.padding(horizontal = ModLabSpacing.Small, vertical = ModLabSpacing.ExtraSmall),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(ModLabSpacing.Small),
            ) {
                Checkbox(
                    checked = state.allSelected,
                    onCheckedChange = onToggleAll,
                    enabled = !state.isUpdating,
                )
                Text(
                    text = "同步更新全部分身（保留各自独立数据）",
                    style = MaterialTheme.typography.titleSmallEmphasized,
                )
            }
        }
        Column(verticalArrangement = Arrangement.spacedBy(ListItemDefaults.SegmentedGap)) {
            state.instances.forEachIndexed { index, instance ->
                val checked = instance.userId in state.selectedUserIds
                ModLabSegmentedListItem(
                    index = index,
                    count = state.instances.size,
                    enabled = !state.isUpdating,
                    onClick = { onToggleTarget(instance.userId) },
                    leadingContent = {
                        Checkbox(
                            checked = checked,
                            onCheckedChange = { onToggleTarget(instance.userId) },
                            enabled = !state.isUpdating,
                        )
                    },
                    supportingContent = {
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(ModLabSpacing.Small),
                            verticalArrangement = Arrangement.spacedBy(ModLabSpacing.ExtraSmall),
                        ) {
                            ManualUpdateChangePill(changeKind = state.changeKindFor(instance))
                            Text(
                                text = "v${instance.versionName} → v${state.targetVersionName}",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.align(Alignment.CenterVertically),
                            )
                        }
                    },
                    trailingContent = {
                        ModLabTonePill(
                            text = if (instance.isClone) "分身 #${instance.userId}" else "主应用",
                            tone = if (checked) ModLabIconTone.PRIMARY else ModLabIconTone.NEUTRAL,
                        )
                    },
                ) {
                    Text(
                        text = formatInstanceLabel(instance),
                        style = MaterialTheme.typography.titleMedium,
                    )
                }
            }
        }
    }
}

@Composable
private fun ManualUpdateActionRow(state: PendingManualUpdateState, onCancel: () -> Unit, onConfirm: () -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(ModLabSpacing.Small),
    ) {
        OutlinedButton(
            onClick = onCancel,
            enabled = !state.isUpdating,
            modifier = Modifier.weight(1f),
        ) {
            Text(text = "取消")
        }
        Button(
            onClick = onConfirm,
            enabled = !state.isUpdating && state.selectedUserIds.isNotEmpty(),
            modifier = Modifier.weight(1f),
        ) {
            if (state.isUpdating) {
                CircularProgressIndicator(
                    modifier = Modifier.size(18.dp),
                    strokeWidth = 2.dp,
                    color = MaterialTheme.colorScheme.onPrimary,
                )
            } else {
                val label = if (state.isMultiInstance) {
                    "更新所选 (${state.selectedUserIds.size})"
                } else {
                    "立即更新"
                }
                Text(text = label)
            }
        }
    }
}

private fun formatInstanceLabel(app: VirtualApp): String = when {
    !app.displayAlias.isNullOrBlank() -> app.displayAlias!!
    app.isClone -> "${app.label}（分身 #${app.userId}）"
    else -> "${app.label}（主应用）"
}
