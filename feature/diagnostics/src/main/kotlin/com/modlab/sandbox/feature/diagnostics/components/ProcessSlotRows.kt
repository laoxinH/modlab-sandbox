package com.modlab.sandbox.feature.diagnostics.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import com.modlab.sandbox.core.designsystem.components.ModLabSegmentedListItem
import com.modlab.sandbox.core.designsystem.icon.ModLabIcons
import com.modlab.sandbox.core.designsystem.theme.ModLabSpacing
import com.modlab.sandbox.core.model.ManagedProcessSlot
import com.modlab.sandbox.core.model.ProcessSlotStatus
import com.modlab.sandbox.core.model.VirtualApp
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun ActiveProcessSlotRow(
    slot: ManagedProcessSlot,
    index: Int,
    count: Int,
    isStopping: Boolean,
    onStop: () -> Unit,
) {
    val userTag = if (slot.userId > VirtualApp.DEFAULT_USER_ID) " · 分身 ${slot.userId}" else ""
    val pidText = slot.pid?.let { "PID $it" } ?: "PID 分配中"
    val startedText = slot.startedAtMs?.let { " · ${formatSlotTime(it)}" }.orEmpty()
    val statusText = when (slot.status) {
        ProcessSlotStatus.RUNNING -> "运行中"
        ProcessSlotStatus.STARTING -> "启动中"
        ProcessSlotStatus.STOPPING -> "停止中"
        ProcessSlotStatus.IDLE -> "空闲"
    }
    ModLabSegmentedListItem(
        index = index,
        count = count,
        onClick = {},
        leadingContent = {
            Surface(
                shape = MaterialTheme.shapes.small,
                color = MaterialTheme.colorScheme.primaryContainer,
                contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
            ) {
                Text(
                    text = slot.slotTag,
                    style = MaterialTheme.typography.labelLargeEmphasized,
                    modifier = Modifier.padding(
                        horizontal = ModLabSpacing.Small,
                        vertical = ModLabSpacing.ExtraSmall,
                    ),
                )
            }
        },
        supportingContent = {
            Column(verticalArrangement = Arrangement.spacedBy(ModLabSpacing.ExtraSmall)) {
                Text(
                    text = slot.processName ?: slot.packageName.orEmpty(),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = "$statusText · $pidText$startedText",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
        trailingContent = {
            FilledTonalButton(
                onClick = onStop,
                enabled = !isStopping,
                colors = ButtonDefaults.filledTonalButtonColors(
                    containerColor = MaterialTheme.colorScheme.errorContainer,
                    contentColor = MaterialTheme.colorScheme.onErrorContainer,
                ),
            ) {
                Icon(
                    imageVector = ModLabIcons.Stop,
                    contentDescription = null,
                    modifier = Modifier.size(ButtonDefaults.IconSize),
                )
                Spacer(modifier = Modifier.size(ButtonDefaults.IconSpacing))
                Text(text = if (isStopping) "停止中" else "终止")
            }
        },
    ) {
        Text(
            text = "${slot.displayName}$userTag",
            style = MaterialTheme.typography.titleMedium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@OptIn(ExperimentalLayoutApi::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun IdleSlotsOverviewCard(idleSlots: List<ManagedProcessSlot>) {
    Column(verticalArrangement = Arrangement.spacedBy(ModLabSpacing.Small)) {
        Text(
            text = "空闲槽位 (${idleSlots.size})",
            style = MaterialTheme.typography.titleMediumEmphasized,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = ModLabSpacing.ExtraSmall),
        )
        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = MaterialTheme.shapes.large,
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
        ) {
            FlowRow(
                modifier = Modifier.padding(ModLabSpacing.Medium),
                horizontalArrangement = Arrangement.spacedBy(ModLabSpacing.Small),
                verticalArrangement = Arrangement.spacedBy(ModLabSpacing.Small),
            ) {
                idleSlots.forEach { slot ->
                    Surface(
                        shape = MaterialTheme.shapes.small,
                        color = MaterialTheme.colorScheme.surfaceContainerHighest,
                        contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                    ) {
                        Text(
                            text = slot.slotTag,
                            style = MaterialTheme.typography.labelMedium,
                            modifier = Modifier.padding(
                                horizontal = ModLabSpacing.Small,
                                vertical = ModLabSpacing.ExtraSmall,
                            ),
                        )
                    }
                }
            }
        }
    }
}

private fun formatSlotTime(timestampMs: Long): String =
    SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date(timestampMs))
