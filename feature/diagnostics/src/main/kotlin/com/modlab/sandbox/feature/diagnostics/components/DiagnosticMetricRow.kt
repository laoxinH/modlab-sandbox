package com.modlab.sandbox.feature.diagnostics.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Code
import androidx.compose.material.icons.rounded.FolderCopy
import androidx.compose.material.icons.rounded.Hub
import androidx.compose.material.icons.rounded.Memory
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material.icons.rounded.ViewModule
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import com.modlab.sandbox.core.designsystem.components.ModLabSegmentedListItem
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
    val iconTint by animateColorAsState(
        targetValue = when (metric.status) {
            DiagnosticStatus.HEALTHY -> MaterialTheme.colorScheme.primary
            DiagnosticStatus.STANDBY -> MaterialTheme.colorScheme.onSurfaceVariant
            DiagnosticStatus.DEGRADED -> MaterialTheme.colorScheme.error
        },
        animationSpec = MaterialTheme.motionScheme.fastEffectsSpec(),
        label = "MetricIconTint",
    )

    ModLabSegmentedListItem(
        index = index,
        count = count,
        onClick = onClick,
        modifier = modifier,
        leadingContent = {
            Icon(
                imageVector = metric.id.toIcon(),
                contentDescription = null,
                tint = iconTint,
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
    val pillShape = when (status) {
        DiagnosticStatus.HEALTHY -> MaterialTheme.shapes.extraLarge
        DiagnosticStatus.STANDBY -> MaterialTheme.shapes.medium
        DiagnosticStatus.DEGRADED -> MaterialTheme.shapes.extraSmall
    }

    Surface(
        shape = pillShape,
        color = pillContainer,
        contentColor = pillContent,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelLargeEmphasized,
            modifier = Modifier.padding(
                horizontal = ModLabSpacing.Small,
                vertical = ModLabSpacing.ExtraSmall,
            ),
        )
    }
}

private fun DiagnosticMetricId.toIcon(): ImageVector = when (this) {
    DiagnosticMetricId.HIDDEN_API -> Icons.Rounded.Security
    DiagnosticMetricId.NATIVE_IO -> Icons.Rounded.FolderCopy
    DiagnosticMetricId.XPOSED -> Icons.Rounded.Code
    DiagnosticMetricId.PAGE_SIZE_16KB -> Icons.Rounded.Memory
    DiagnosticMetricId.BINDER_PROXIES -> Icons.Rounded.Hub
    DiagnosticMetricId.PROCESS_SLOTS -> Icons.Rounded.ViewModule
}
