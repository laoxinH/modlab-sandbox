package com.modlab.sandbox.feature.diagnostics.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import com.modlab.sandbox.core.designsystem.icon.ModLabIcons
import com.modlab.sandbox.core.designsystem.theme.ModLabSpacing
import com.modlab.sandbox.core.model.ManagedProcessSlot
import com.modlab.sandbox.feature.diagnostics.DiagnosticsUiEvent
import com.modlab.sandbox.feature.diagnostics.DiagnosticsUiState

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun ProcessSlotsTabContent(
    uiState: DiagnosticsUiState,
    onEvent: (DiagnosticsUiEvent) -> Unit,
    modifier: Modifier = Modifier,
) {
    val activeSlots = uiState.activeManagedSlots
    val idleSlots = uiState.idleManagedSlots
    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(
            horizontal = ModLabSpacing.Medium,
            vertical = ModLabSpacing.Small,
        ),
        verticalArrangement = Arrangement.spacedBy(ModLabSpacing.Medium),
    ) {
        item(key = "slot_summary") {
            ProcessSlotSummaryCard(
                activeCount = activeSlots.size,
                totalCount = uiState.processSlots.size.coerceAtLeast(DiagnosticsUiState.MAX_PROCESS_SLOTS),
                isStoppingAll = uiState.isStoppingAllSlots,
                onStopAll = { onEvent(DiagnosticsUiEvent.StopAllActiveSlots) },
            )
        }
        item(key = "active_slots_section") {
            ActiveSlotsSection(
                activeSlots = activeSlots,
                stoppingSlotIndices = uiState.stoppingSlotIndices,
                onStopSlot = { slotIndex -> onEvent(DiagnosticsUiEvent.StopSlot(slotIndex)) },
            )
        }
        item(key = "idle_slots_section") {
            IdleSlotsOverviewCard(idleSlots = idleSlots)
        }
        item(key = "slots_bottom_spacer") {
            Spacer(modifier = Modifier.height(ModLabSpacing.Large))
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun ProcessSlotSummaryCard(activeCount: Int, totalCount: Int, isStoppingAll: Boolean, onStopAll: () -> Unit) {
    val containerColor = if (activeCount > 0) {
        MaterialTheme.colorScheme.primaryContainer
    } else {
        MaterialTheme.colorScheme.secondaryContainer
    }
    val contentColor = if (activeCount > 0) {
        MaterialTheme.colorScheme.onPrimaryContainer
    } else {
        MaterialTheme.colorScheme.onSecondaryContainer
    }
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.extraLarge,
        colors = CardDefaults.cardColors(containerColor = containerColor, contentColor = contentColor),
    ) {
        Column(
            modifier = Modifier.padding(ModLabSpacing.Large),
            verticalArrangement = Arrangement.spacedBy(ModLabSpacing.Medium),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(ModLabSpacing.ExtraSmall)) {
                    Text(
                        text = "$activeCount / $totalCount 活跃进程槽",
                        style = MaterialTheme.typography.headlineSmallEmphasized,
                    )
                    Text(
                        text = if (activeCount > 0) {
                            "支持单槽精准强停或一键释放全部运行中应用"
                        } else {
                            "全部 16 个客体槽位空闲待命"
                        },
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
                Icon(imageVector = ModLabIcons.Memory, contentDescription = null)
            }
            FilledTonalButton(
                onClick = onStopAll,
                enabled = activeCount > 0 && !isStoppingAll,
                modifier = Modifier.fillMaxWidth(),
                colors = ButtonDefaults.filledTonalButtonColors(
                    containerColor = MaterialTheme.colorScheme.errorContainer,
                    contentColor = MaterialTheme.colorScheme.onErrorContainer,
                ),
            ) {
                Icon(
                    imageVector = ModLabIcons.PowerSettingsNew,
                    contentDescription = null,
                    modifier = Modifier.size(ButtonDefaults.IconSize),
                )
                Spacer(modifier = Modifier.size(ButtonDefaults.IconSpacing))
                Text(text = if (isStoppingAll) "正在停止全部应用..." else "停止全部运行中应用")
            }
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun ActiveSlotsSection(
    activeSlots: List<ManagedProcessSlot>,
    stoppingSlotIndices: Set<Int>,
    onStopSlot: (Int) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(ModLabSpacing.Small)) {
        Text(
            text = "运行中槽位 (${activeSlots.size})",
            style = MaterialTheme.typography.titleMediumEmphasized,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.padding(horizontal = ModLabSpacing.ExtraSmall),
        )
        if (activeSlots.isEmpty()) {
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = MaterialTheme.shapes.large,
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
            ) {
                Text(
                    text = "暂无活跃槽位，从「应用」页启动任意沙盒应用后将在此实时显示进程、PID 与耗时。",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(ModLabSpacing.Medium),
                )
            }
        } else {
            Column(verticalArrangement = Arrangement.spacedBy(ListItemDefaults.SegmentedGap)) {
                activeSlots.forEachIndexed { index, slot ->
                    ActiveProcessSlotRow(
                        slot = slot,
                        index = index,
                        count = activeSlots.size,
                        isStopping = slot.slotIndex in stoppingSlotIndices,
                        onStop = { onStopSlot(slot.slotIndex) },
                    )
                }
            }
        }
    }
}
