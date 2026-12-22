package com.modlab.sandbox.feature.settings.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import com.modlab.sandbox.core.designsystem.components.ModLabIconTone
import com.modlab.sandbox.core.designsystem.components.ModLabSegmentedListItem
import com.modlab.sandbox.core.designsystem.components.ModLabTonalIconBadge
import com.modlab.sandbox.core.designsystem.icon.ModLabIcons
import com.modlab.sandbox.core.designsystem.theme.ModLabSpacing
import com.modlab.sandbox.core.model.ModLabVersion
import com.modlab.sandbox.engine.api.EngineHealthSnapshot
import com.modlab.sandbox.feature.settings.SettingsUiState
import com.modlab.sandbox.feature.settings.update.GitHubReleaseUpdateChecker

/**
 * Group 5: Diagnostics & About (Brand Hero Card + Diagnostics + Check Updates + GitHub Repo + Terms + Licenses).
 */
@Suppress("LongParameterList")
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun RuntimeAboutSection(
    engineHealth: EngineHealthSnapshot?,
    isCheckingUpdate: Boolean,
    onNavigateToDiagnostics: () -> Unit,
    onCheckForUpdates: () -> Unit,
    onOpenRepoUrl: (String) -> Unit,
    onCopyRepoUrl: (String) -> Unit,
    onOpenTermsSheet: () -> Unit,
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
                leadingBadge = { DiagnosticsStatusIconBadge(dotColor = healthTone) },
            )
            CheckUpdateRow(
                isChecking = isCheckingUpdate,
                index = 1,
                count = ABOUT_ACTION_ROW_COUNT,
                onClick = onCheckForUpdates,
            )
            GitHubRepoRow(
                index = 2,
                count = ABOUT_ACTION_ROW_COUNT,
                onOpen = { onOpenRepoUrl(GitHubReleaseUpdateChecker.GITHUB_REPO_URL) },
                onCopy = { onCopyRepoUrl(GitHubReleaseUpdateChecker.GITHUB_REPO_URL) },
            )
            SettingsNavigationRow(
                title = "用户条款与隐私说明",
                supportingText = "随时查阅开源定位、本地隐私承诺与无 Root 能力边界",
                icon = ModLabIcons.Shield,
                iconTone = ModLabIconTone.NEUTRAL,
                index = 3,
                count = ABOUT_ACTION_ROW_COUNT,
                onClick = onOpenTermsSheet,
            )
            SettingsNavigationRow(
                title = "运行环境与开源致谢",
                supportingText = "查看架构规格、核心技术栈与开源协议",
                icon = ModLabIcons.Info,
                iconTone = ModLabIconTone.NEUTRAL,
                index = 4,
                count = ABOUT_ACTION_ROW_COUNT,
                onClick = onOpenRuntimeAboutSheet,
            )
        }
    }
}

@Composable
private fun CheckUpdateRow(isChecking: Boolean, index: Int, count: Int, onClick: () -> Unit) {
    ModLabSegmentedListItem(
        index = index,
        count = count,
        onClick = onClick,
        enabled = !isChecking,
        leadingContent = {
            ModLabTonalIconBadge(icon = ModLabIcons.Download, tone = ModLabIconTone.PRIMARY)
        },
        supportingContent = {
            Text(
                text = if (isChecking) {
                    "正在向 GitHub Releases 查询最新版本…"
                } else {
                    "当前版本 v${ModLabVersion.VERSION_NAME} · 点击检查 GitHub 新版本"
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        },
        trailingContent = {
            if (isChecking) {
                CircularProgressIndicator(
                    modifier = Modifier.size(20.dp),
                    strokeWidth = 2.dp,
                )
            } else {
                Icon(
                    imageVector = ModLabIcons.KeyboardArrowRight,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
    ) {
        Text(text = "检查更新", style = MaterialTheme.typography.titleMedium)
    }
}

@Composable
private fun GitHubRepoRow(index: Int, count: Int, onOpen: () -> Unit, onCopy: () -> Unit) {
    ModLabSegmentedListItem(
        index = index,
        count = count,
        onClick = onOpen,
        leadingContent = {
            ModLabTonalIconBadge(icon = ModLabIcons.Code, tone = ModLabIconTone.NEUTRAL)
        },
        supportingContent = {
            Text(
                text = GitHubReleaseUpdateChecker.GITHUB_REPO_URL,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        },
        trailingContent = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onCopy) {
                    Icon(
                        imageVector = ModLabIcons.ContentCopy,
                        contentDescription = "复制 GitHub 仓库地址",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Icon(
                    imageVector = ModLabIcons.OpenInNew,
                    contentDescription = "在浏览器打开 GitHub 仓库",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
    ) {
        Text(text = "GitHub 开源仓库", style = MaterialTheme.typography.titleMedium)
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

private const val ABOUT_ACTION_ROW_COUNT = 5
