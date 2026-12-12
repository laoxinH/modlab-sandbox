package com.modlab.sandbox.feature.settings.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.Android
import androidx.compose.material.icons.rounded.Code
import androidx.compose.material.icons.rounded.FolderCopy
import androidx.compose.material.icons.rounded.HealthAndSafety
import androidx.compose.material.icons.rounded.Memory
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import com.modlab.sandbox.core.designsystem.components.ModLabSegmentedListItem
import com.modlab.sandbox.core.designsystem.theme.ModLabSpacing
import com.modlab.sandbox.engine.api.EngineHealthSnapshot
import com.modlab.sandbox.feature.settings.RuntimeEnvironmentSpec
import com.modlab.sandbox.feature.settings.RuntimeSpecId
import com.modlab.sandbox.feature.settings.SettingsUiState

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun RuntimeAboutSection(
    runtimeSpecs: List<RuntimeEnvironmentSpec>,
    engineHealth: EngineHealthSnapshot?,
    onNavigateToDiagnostics: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val resolvedSpecs = if (engineHealth != null) {
        runtimeSpecs.map { spec ->
            if (spec.id == RuntimeSpecId.NATIVE_IO_BACKEND) {
                SettingsUiState.nativeIoBackendSpec(engineHealth.nativeIoBackend)
            } else {
                spec
            }
        }
    } else {
        runtimeSpecs
    }
    val totalCount = resolvedSpecs.size + 1

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(ModLabSpacing.Small),
    ) {
        SettingsSectionHeader(title = "关于与运行环境")
        Column(verticalArrangement = Arrangement.spacedBy(ListItemDefaults.SegmentedGap)) {
            resolvedSpecs.forEachIndexed { index, spec ->
                RuntimeSpecRow(
                    spec = spec,
                    index = index,
                    count = totalCount,
                )
            }
            DiagnosticsShortcutRow(
                index = resolvedSpecs.size,
                count = totalCount,
                engineHealth = engineHealth,
                onNavigateToDiagnostics = onNavigateToDiagnostics,
            )
        }
    }
}

@Composable
private fun RuntimeSpecRow(spec: RuntimeEnvironmentSpec, index: Int, count: Int) {
    ModLabSegmentedListItem(
        index = index,
        count = count,
        onClick = {},
        leadingContent = {
            Icon(
                imageVector = spec.id.toIcon(),
                contentDescription = null,
                tint = MaterialTheme.colorScheme.secondary,
            )
        },
        supportingContent = {
            Text(
                text = spec.detail,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        },
        trailingContent = {
            Surface(
                shape = MaterialTheme.shapes.small,
                color = MaterialTheme.colorScheme.secondaryContainer,
                contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
            ) {
                Text(
                    text = spec.value,
                    style = MaterialTheme.typography.labelMedium,
                    modifier = Modifier.padding(
                        horizontal = ModLabSpacing.Small,
                        vertical = ModLabSpacing.ExtraSmall,
                    ),
                )
            }
        },
    ) {
        Text(
            text = spec.title,
            style = MaterialTheme.typography.titleMedium,
        )
    }
}

@Composable
private fun DiagnosticsShortcutRow(
    index: Int,
    count: Int,
    engineHealth: EngineHealthSnapshot?,
    onNavigateToDiagnostics: () -> Unit,
) {
    val summary = formatHealthSummary(engineHealth)
    ModLabSegmentedListItem(
        index = index,
        count = count,
        onClick = onNavigateToDiagnostics,
        leadingContent = {
            Icon(
                imageVector = Icons.Rounded.HealthAndSafety,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
            )
        },
        supportingContent = {
            Text(
                text = summary,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        },
        trailingContent = {
            Icon(
                imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                contentDescription = "进入诊断中心",
            )
        },
    ) {
        Text(
            text = "引擎诊断中心",
            style = MaterialTheme.typography.titleMedium,
        )
    }
}

private fun formatHealthSummary(health: EngineHealthSnapshot?): String {
    if (health == null) {
        return "查看引擎健康状态、进程槽位与导出诊断 JSON"
    }
    val xposedEffectiveReady = health.isXposedReady || health.xposedLazySkipped
    val allReady = health.isHiddenApiExempted &&
        health.isNativeIoReady &&
        xposedEffectiveReady &&
        health.isPageSize16KbAligned
    val statusText = if (allReady) "引擎运行健康" else "存在未就绪子系统"
    return "$statusText · 活跃进程槽 ${health.activeSlotCount}/${SettingsUiState.MAX_PROCESS_SLOTS}"
}

private fun RuntimeSpecId.toIcon(): ImageVector = when (this) {
    RuntimeSpecId.ANDROID_BASELINE -> Icons.Rounded.Android
    RuntimeSpecId.ABI_PAGE_SIZE -> Icons.Rounded.Memory
    RuntimeSpecId.XPOSED_RUNTIME -> Icons.Rounded.Code
    RuntimeSpecId.NATIVE_IO_BACKEND -> Icons.Rounded.FolderCopy
}
