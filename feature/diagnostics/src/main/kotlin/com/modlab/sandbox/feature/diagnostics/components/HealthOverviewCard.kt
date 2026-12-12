package com.modlab.sandbox.feature.diagnostics.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.HealthAndSafety
import androidx.compose.material.icons.rounded.HourglassEmpty
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import com.modlab.sandbox.core.designsystem.theme.ModLabSpacing
import com.modlab.sandbox.feature.diagnostics.DiagnosticStatus
import com.modlab.sandbox.feature.diagnostics.DiagnosticsUiState

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun HealthOverviewCard(uiState: DiagnosticsUiState, modifier: Modifier = Modifier) {
    val containerColor by animateColorAsState(
        targetValue = when (uiState.overallStatus) {
            DiagnosticStatus.HEALTHY -> MaterialTheme.colorScheme.primaryContainer
            DiagnosticStatus.STANDBY -> MaterialTheme.colorScheme.secondaryContainer
            DiagnosticStatus.DEGRADED -> MaterialTheme.colorScheme.errorContainer
        },
        animationSpec = MaterialTheme.motionScheme.defaultEffectsSpec(),
        label = "HealthOverviewContainerColor",
    )
    val contentColor by animateColorAsState(
        targetValue = when (uiState.overallStatus) {
            DiagnosticStatus.HEALTHY -> MaterialTheme.colorScheme.onPrimaryContainer
            DiagnosticStatus.STANDBY -> MaterialTheme.colorScheme.onSecondaryContainer
            DiagnosticStatus.DEGRADED -> MaterialTheme.colorScheme.onErrorContainer
        },
        animationSpec = MaterialTheme.motionScheme.defaultEffectsSpec(),
        label = "HealthOverviewContentColor",
    )

    Card(
        modifier = modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        colors = CardDefaults.cardColors(
            containerColor = containerColor,
            contentColor = contentColor,
        ),
    ) {
        Column(
            modifier = Modifier.padding(ModLabSpacing.Large),
            verticalArrangement = Arrangement.spacedBy(ModLabSpacing.Medium),
        ) {
            OverviewHeaderRow(uiState = uiState)
            OverviewSummaryCounters(uiState = uiState)
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun OverviewHeaderRow(uiState: DiagnosticsUiState) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            horizontalArrangement = Arrangement.spacedBy(ModLabSpacing.Small),
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.weight(1f),
        ) {
            Icon(
                imageVector = uiState.overallStatus.toHeaderIcon(),
                contentDescription = null,
            )
            Column(verticalArrangement = Arrangement.spacedBy(ModLabSpacing.ExtraSmall)) {
                Text(
                    text = uiState.overallStatus.toHeaderTitle(),
                    style = MaterialTheme.typography.titleLargeEmphasized,
                )
                Text(
                    text = uiState.toHeaderSubtitle(),
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
        }
        OverviewStatusBadge(status = uiState.overallStatus)
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun OverviewStatusBadge(status: DiagnosticStatus) {
    val badgeShape = when (status) {
        DiagnosticStatus.HEALTHY -> MaterialTheme.shapes.extraLarge
        DiagnosticStatus.STANDBY -> MaterialTheme.shapes.medium
        DiagnosticStatus.DEGRADED -> MaterialTheme.shapes.small
    }
    val badgeColor = when (status) {
        DiagnosticStatus.HEALTHY -> MaterialTheme.colorScheme.primary
        DiagnosticStatus.STANDBY -> MaterialTheme.colorScheme.secondary
        DiagnosticStatus.DEGRADED -> MaterialTheme.colorScheme.error
    }
    val badgeContentColor = when (status) {
        DiagnosticStatus.HEALTHY -> MaterialTheme.colorScheme.onPrimary
        DiagnosticStatus.STANDBY -> MaterialTheme.colorScheme.onSecondary
        DiagnosticStatus.DEGRADED -> MaterialTheme.colorScheme.onError
    }
    Surface(
        shape = badgeShape,
        color = badgeColor,
        contentColor = badgeContentColor,
    ) {
        Text(
            text = status.name,
            style = MaterialTheme.typography.labelLargeEmphasized,
            modifier = Modifier.padding(
                horizontal = ModLabSpacing.Medium,
                vertical = ModLabSpacing.ExtraSmall,
            ),
        )
    }
}

@Composable
private fun OverviewSummaryCounters(uiState: DiagnosticsUiState) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(ModLabSpacing.Small),
    ) {
        SummaryChip(
            label = "Binder 代理",
            value = "${uiState.health.activeBinderProxyCount}",
            modifier = Modifier.weight(1f),
        )
        SummaryChip(
            label = "活跃进程槽",
            value = "${uiState.health.activeSlotCount} / ${DiagnosticsUiState.MAX_PROCESS_SLOTS}",
            modifier = Modifier.weight(1f),
        )
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun SummaryChip(label: String, value: String, modifier: Modifier = Modifier) {
    Surface(
        modifier = modifier,
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surface.copy(alpha = SURFACE_CHIP_ALPHA),
        contentColor = MaterialTheme.colorScheme.onSurface,
    ) {
        Column(
            modifier = Modifier.padding(ModLabSpacing.Medium),
            verticalArrangement = Arrangement.spacedBy(ModLabSpacing.ExtraSmall),
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                text = value,
                style = MaterialTheme.typography.titleMediumEmphasized,
            )
        }
    }
}

private fun DiagnosticStatus.toHeaderIcon(): ImageVector = when (this) {
    DiagnosticStatus.HEALTHY -> Icons.Rounded.HealthAndSafety
    DiagnosticStatus.STANDBY -> Icons.Rounded.HourglassEmpty
    DiagnosticStatus.DEGRADED -> Icons.Rounded.WarningAmber
}

private fun DiagnosticStatus.toHeaderTitle(): String = when (this) {
    DiagnosticStatus.HEALTHY -> "引擎运行健康"
    DiagnosticStatus.STANDBY -> "引擎待命中"
    DiagnosticStatus.DEGRADED -> "引擎处于降级状态"
}

private fun DiagnosticsUiState.toHeaderSubtitle(): String = when (overallStatus) {
    DiagnosticStatus.STANDBY -> "引擎待命中 · 启动任意沙盒应用后上报客体运行时状态"

    DiagnosticStatus.HEALTHY, DiagnosticStatus.DEGRADED ->
        "核心子系统就绪 $readySubsystemCount / $totalSubsystemCount"
}

private const val SURFACE_CHIP_ALPHA = 0.72f
