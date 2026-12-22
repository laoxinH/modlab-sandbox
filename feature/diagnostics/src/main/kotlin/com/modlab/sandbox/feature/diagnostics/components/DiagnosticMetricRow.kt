package com.modlab.sandbox.feature.diagnostics.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import com.modlab.sandbox.core.designsystem.components.ModLabIconTone
import com.modlab.sandbox.core.designsystem.components.ModLabSegmentedListItem
import com.modlab.sandbox.core.designsystem.components.ModLabTonalIconBadge
import com.modlab.sandbox.core.designsystem.icon.ModLabIcons
import com.modlab.sandbox.core.designsystem.theme.ModLabSpacing
import com.modlab.sandbox.feature.diagnostics.DiagnosticMetricId
import com.modlab.sandbox.feature.diagnostics.DiagnosticMetricItem
import com.modlab.sandbox.feature.diagnostics.DiagnosticStatus

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun DiagnosticMetricRow(
    metric: DiagnosticMetricItem,
    index: Int,
    count: Int,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val iconTone = when (metric.status) {
        DiagnosticStatus.HEALTHY -> ModLabIconTone.PRIMARY
        DiagnosticStatus.STANDBY -> ModLabIconTone.NEUTRAL
        DiagnosticStatus.DEGRADED -> ModLabIconTone.ERROR
    }

    ModLabSegmentedListItem(
        index = index,
        count = count,
        onClick = onClick,
        modifier = modifier,
        leadingContent = {
            ModLabTonalIconBadge(
                icon = metric.id.toIcon(),
                tone = iconTone,
            )
        },
        supportingContent = {
            Text(
                text = metric.supportingText,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        },
        trailingContent = {
            MetricStatusPill(
                label = metric.valueLabel,
                status = metric.status,
            )
        },
    ) {
        Text(
            text = metric.title,
            style = MaterialTheme.typography.titleMedium,
        )
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun MetricStatusPill(label: String, status: DiagnosticStatus) {
    val pillContainer by animateColorAsState(
        targetValue = when (status) {
            DiagnosticStatus.HEALTHY -> MaterialTheme.colorScheme.secondaryContainer
            DiagnosticStatus.STANDBY -> MaterialTheme.colorScheme.surfaceContainerHighest
            DiagnosticStatus.DEGRADED -> MaterialTheme.colorScheme.errorContainer
        },
        animationSpec = MaterialTheme.motionScheme.fastEffectsSpec(),
        label = "MetricPillContainer",
    )
    val pillContent by animateColorAsState(
        targetValue = when (status) {
            DiagnosticStatus.HEALTHY -> MaterialTheme.colorScheme.onSecondaryContainer
            DiagnosticStatus.STANDBY -> MaterialTheme.colorScheme.onSurfaceVariant
            DiagnosticStatus.DEGRADED -> MaterialTheme.colorScheme.onErrorContainer
        },
        animationSpec = MaterialTheme.motionScheme.fastEffectsSpec(),
        label = "MetricPillContent",
    )

    Surface(
        shape = MaterialTheme.shapes.extraLarge,
        color = pillContainer,
        contentColor = pillContent,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            maxLines = 1,
            modifier = Modifier.padding(
                horizontal = ModLabSpacing.Small,
                vertical = ModLabSpacing.ExtraSmall,
            ),
        )
    }
}

@Composable
private fun DiagnosticMetricId.toIcon(): ImageVector = when (this) {
    DiagnosticMetricId.HIDDEN_API -> ModLabIcons.Security
    DiagnosticMetricId.NATIVE_IO -> ModLabIcons.FolderCopy
    DiagnosticMetricId.XPOSED -> ModLabIcons.Code
    DiagnosticMetricId.PAGE_SIZE_16KB -> ModLabIcons.Memory
    DiagnosticMetricId.BINDER_PROXIES -> ModLabIcons.Hub
    DiagnosticMetricId.PROCESS_SLOTS -> ModLabIcons.ViewModule
}
