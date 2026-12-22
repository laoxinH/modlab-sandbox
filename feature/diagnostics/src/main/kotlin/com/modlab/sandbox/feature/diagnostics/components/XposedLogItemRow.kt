package com.modlab.sandbox.feature.diagnostics.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import com.modlab.sandbox.core.designsystem.icon.ModLabIcons
import com.modlab.sandbox.core.designsystem.theme.ModLabSpacing
import com.modlab.sandbox.core.model.XposedLogEntry
import com.modlab.sandbox.core.model.XposedLogLevel
import com.modlab.sandbox.feature.diagnostics.formatLogTimestamp
import com.modlab.sandbox.feature.diagnostics.shortPackageLabel

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun XposedLogItemRow(
    entry: XposedLogEntry,
    isExpanded: Boolean,
    onToggleExpand: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Card(
        onClick = onToggleExpand,
        modifier = modifier
            .fillMaxWidth()
            .animateContentSize(animationSpec = MaterialTheme.motionScheme.defaultSpatialSpec()),
        shape = if (isExpanded) MaterialTheme.shapes.large else MaterialTheme.shapes.medium,
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerLowest,
            contentColor = MaterialTheme.colorScheme.onSurface,
        ),
    ) {
        Column(
            modifier = Modifier.padding(ModLabSpacing.Medium),
            verticalArrangement = Arrangement.spacedBy(ModLabSpacing.Small),
        ) {
            LogItemHeader(entry = entry, isExpanded = isExpanded)
            val prefix = entry.tag.takeIf { it.isNotBlank() }?.let { "[$it] " }.orEmpty()
            Text(
                text = "$prefix${entry.message}",
                style = MaterialTheme.typography.bodyMedium,
                maxLines = if (isExpanded) Int.MAX_VALUE else COLLAPSED_MESSAGE_MAX_LINES,
                overflow = TextOverflow.Ellipsis,
            )
            LogItemExpandedDetails(entry = entry, isExpanded = isExpanded)
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun LogItemHeader(entry: XposedLogEntry, isExpanded: Boolean) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(ModLabSpacing.Small),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val (pillBg, pillFg) = entry.level.semanticColors()
        Surface(shape = MaterialTheme.shapes.extraSmall, color = pillBg, contentColor = pillFg) {
            Text(
                text = entry.level.shortLabel,
                style = MaterialTheme.typography.labelSmallEmphasized,
                modifier = Modifier.padding(horizontal = ModLabSpacing.Small, vertical = ModLabSpacing.ExtraSmall),
            )
        }
        Text(
            text = formatLogTimestamp(entry.timestampMs),
            style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            text = formatPackageBadge(entry),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.primary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        if (!entry.stackTrace.isNullOrBlank() || isExpanded) {
            Icon(
                imageVector = if (isExpanded) ModLabIcons.ExpandLess else ModLabIcons.ExpandMore,
                contentDescription = if (isExpanded) "收起日志详情" else "展开日志详情",
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun LogItemExpandedDetails(entry: XposedLogEntry, isExpanded: Boolean) {
    AnimatedVisibility(
        visible = isExpanded,
        enter = expandVertically(MaterialTheme.motionScheme.defaultSpatialSpec()) +
            fadeIn(MaterialTheme.motionScheme.defaultEffectsSpec()),
        exit = shrinkVertically(MaterialTheme.motionScheme.defaultSpatialSpec()) +
            fadeOut(MaterialTheme.motionScheme.defaultEffectsSpec()),
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(ModLabSpacing.Small)) {
            val slotInfo = if (entry.slotIndex >= 0) "P${entry.slotIndex}" else "本机"
            Text(
                text = "模块：${entry.modulePackage}\n沙盒应用：${entry.targetPackage} (分身 ${entry.userId}, $slotInfo)",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            entry.stackTrace?.takeIf { it.isNotBlank() }?.let { trace ->
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = MaterialTheme.shapes.small,
                    color = MaterialTheme.colorScheme.surfaceContainerHighest,
                ) {
                    SelectionContainer {
                        Text(
                            text = trace,
                            style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                            modifier = Modifier
                                .horizontalScroll(rememberScrollState())
                                .padding(ModLabSpacing.Small),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun XposedLogLevel.semanticColors(): Pair<Color, Color> = when (this) {
    XposedLogLevel.VERBOSE,
    XposedLogLevel.DEBUG,
    -> MaterialTheme.colorScheme.surfaceContainerHighest to MaterialTheme.colorScheme.onSurfaceVariant

    XposedLogLevel.INFO -> MaterialTheme.colorScheme.primaryContainer to MaterialTheme.colorScheme.onPrimaryContainer

    XposedLogLevel.WARN -> MaterialTheme.colorScheme.tertiaryContainer to MaterialTheme.colorScheme.onTertiaryContainer

    XposedLogLevel.ERROR -> MaterialTheme.colorScheme.errorContainer to MaterialTheme.colorScheme.onErrorContainer
}

private fun formatPackageBadge(entry: XposedLogEntry): String {
    val moduleLabel = shortPackageLabel(entry.modulePackage)
    val targetLabel = entry.targetPackage.takeIf { it.isNotBlank() }?.let(::shortPackageLabel)
    val slotSuffix = if (entry.slotIndex >= 0) " · P${entry.slotIndex}" else ""
    return if (targetLabel != null) "$moduleLabel → $targetLabel$slotSuffix" else "$moduleLabel$slotSuffix"
}

private const val COLLAPSED_MESSAGE_MAX_LINES = 3
