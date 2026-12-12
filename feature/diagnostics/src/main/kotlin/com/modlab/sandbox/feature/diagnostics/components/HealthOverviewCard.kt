package com.modlab.sandbox.feature.diagnostics.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.HealthAndSafety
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
import com.modlab.sandbox.core.designsystem.theme.ModLabSpacing
import com.modlab.sandbox.feature.diagnostics.DiagnosticsUiState

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun HealthOverviewCard(uiState: DiagnosticsUiState, modifier: Modifier = Modifier) {
    val containerColor by animateColorAsState(
        targetValue = if (uiState.isOverallHealthy) {
            MaterialTheme.colorScheme.primaryContainer
        } else {
            MaterialTheme.colorScheme.errorContainer
        },
        animationSpec = MaterialTheme.motionScheme.defaultEffectsSpec(),
        label = "HealthOverviewContainerColor",
    )
    val contentColor by animateColorAsState(
        targetValue = if (uiState.isOverallHealthy) {
            MaterialTheme.colorScheme.onPrimaryContainer
        } else {
            MaterialTheme.colorScheme.onErrorContainer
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
                imageVector = if (uiState.isOverallHealthy) {
                    Icons.Rounded.HealthAndSafety
                } else {
                    Icons.Rounded.WarningAmber
                },
                contentDescription = null,
            )
            Column(verticalArrangement = Arrangement.spacedBy(ModLabSpacing.ExtraSmall)) {
                Text(
                    text = if (uiState.isOverallHealthy) "引擎运行健康" else "引擎处于降级状态",
                    style = MaterialTheme.typography.titleLargeEmphasized,
                )
                Text(
                    text = "核心子系统就绪 ${uiState.readySubsystemCount} / ${uiState.totalSubsystemCount}",
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
        }
        OverviewStatusBadge(isHealthy = uiState.isOverallHealthy)
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun OverviewStatusBadge(isHealthy: Boolean) {
    Surface(
        shape = if (isHealthy) MaterialTheme.shapes.extraLarge else MaterialTheme.shapes.small,
        color = if (isHealthy) {
            MaterialTheme.colorScheme.primary
        } else {
            MaterialTheme.colorScheme.error
        },
        contentColor = if (isHealthy) {
            MaterialTheme.colorScheme.onPrimary
        } else {
            MaterialTheme.colorScheme.onError
        },
    ) {
        Text(
            text = if (isHealthy) "HEALTHY" else "DEGRADED",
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

private const val SURFACE_CHIP_ALPHA = 0.72f
