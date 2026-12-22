package com.modlab.sandbox.feature.settings.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import com.modlab.sandbox.core.designsystem.components.ModLabIconTone
import com.modlab.sandbox.core.designsystem.components.ModLabTonalIconBadge
import com.modlab.sandbox.core.designsystem.icon.ModLabIcons
import com.modlab.sandbox.core.designsystem.theme.ModLabSpacing
import com.modlab.sandbox.engine.api.EngineHealthSnapshot
import com.modlab.sandbox.feature.settings.SettingsUiState

/**
 * Group 5: Diagnostics & About (Brand Hero Card + live Diagnostics entry + Runtime/Licenses sheet entry).
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun RuntimeAboutSection(
    engineHealth: EngineHealthSnapshot?,
    onNavigateToDiagnostics: () -> Unit,
    onOpenRuntimeAboutSheet: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val healthTone = resolveHealthDotTone(engineHealth)
    val healthSummary = formatHealthSummary(engineHealth)

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(ModLabSpacing.Small),
    ) {
        SettingsSectionHeader(title = "诊断与关于")
        ModLabBrandHeroCard()
        Column(verticalArrangement = Arrangement.spacedBy(ListItemDefaults.SegmentedGap)) {
            SettingsNavigationRow(
                title = "引擎诊断中心",
                supportingText = healthSummary,
                icon = ModLabIcons.HealthAndSafety,
                iconTone = ModLabIconTone.NEUTRAL,
                index = 0,
                count = ABOUT_ACTION_ROW_COUNT,
                onClick = onNavigateToDiagnostics,
                leadingBadge = {
                    DiagnosticsStatusIconBadge(dotColor = healthTone)
                },
            )
            SettingsNavigationRow(
                title = "运行环境与开源致谢",
                supportingText = "查看架构规格、核心技术栈、开源协议与能力边界",
                icon = ModLabIcons.Info,
                iconTone = ModLabIconTone.NEUTRAL,
                index = 1,
                count = ABOUT_ACTION_ROW_COUNT,
                onClick = onOpenRuntimeAboutSheet,
            )
        }
    }
}

@Composable
private fun DiagnosticsStatusIconBadge(dotColor: Color) {
    Box(modifier = Modifier.size(40.dp)) {
        ModLabTonalIconBadge(
            icon = ModLabIcons.HealthAndSafety,
            tone = ModLabIconTone.NEUTRAL,
        )
        Box(
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .size(12.dp)
                .clip(CircleShape)
                .background(dotColor)
                .border(2.dp, MaterialTheme.colorScheme.surfaceContainerLowest, CircleShape),
        )
    }
}

@Composable
private fun resolveHealthDotTone(health: EngineHealthSnapshot?): Color = when {
    health == null -> MaterialTheme.colorScheme.secondary
    !health.isPageSize16KbAligned -> MaterialTheme.colorScheme.error
    health.isGuestIdle() -> MaterialTheme.colorScheme.secondary
    health.isAllCoreReady() -> MaterialTheme.colorScheme.primary
    else -> MaterialTheme.colorScheme.error
}

private fun formatHealthSummary(health: EngineHealthSnapshot?): String {
    if (health == null) {
        return "查看引擎健康状态、运行进程与崩溃日志"
    }
    val statusText = when {
        !health.isPageSize16KbAligned -> "存在异常项"
        health.isGuestIdle() -> "引擎待命中"
        health.isAllCoreReady() -> "运行正常"
        else -> "存在未就绪项"
    }
    return "$statusText · 运行进程 ${health.activeSlotCount}/${SettingsUiState.MAX_PROCESS_SLOTS}"
}

private fun EngineHealthSnapshot.isGuestIdle(): Boolean = activeSlotCount == 0 &&
    !isHiddenApiExempted &&
    !isNativeIoReady &&
    !isXposedReady &&
    activeBinderProxyCount == 0

private fun EngineHealthSnapshot.isAllCoreReady(): Boolean = isHiddenApiExempted &&
    isNativeIoReady &&
    (isXposedReady || xposedLazySkipped) &&
    isPageSize16KbAligned

private const val ABOUT_ACTION_ROW_COUNT = 2
