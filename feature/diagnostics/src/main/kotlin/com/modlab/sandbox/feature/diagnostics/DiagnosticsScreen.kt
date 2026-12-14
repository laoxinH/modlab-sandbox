package com.modlab.sandbox.feature.diagnostics

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FloatingToolbarDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.modlab.sandbox.core.designsystem.components.ModLabErrorBanner
import com.modlab.sandbox.core.designsystem.components.ModLabTopAppBar
import com.modlab.sandbox.core.designsystem.icon.ModLabIcons
import com.modlab.sandbox.core.designsystem.theme.ModLabSpacing
import com.modlab.sandbox.core.designsystem.theme.ModLabTheme
import com.modlab.sandbox.engine.api.EngineHealthSnapshot
import com.modlab.sandbox.feature.diagnostics.components.DiagnosticJsonPreviewCard
import com.modlab.sandbox.feature.diagnostics.components.DiagnosticMetricRow
import com.modlab.sandbox.feature.diagnostics.components.DiagnosticsFloatingActionBar
import com.modlab.sandbox.feature.diagnostics.components.HealthOverviewCard
import com.modlab.sandbox.feature.diagnostics.components.ProcessSlotsTabContent
import com.modlab.sandbox.feature.diagnostics.components.XposedLogTabContent

@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun DiagnosticsScreen(
    uiState: DiagnosticsUiState,
    snackbarHostState: SnackbarHostState,
    onEvent: (DiagnosticsUiEvent) -> Unit,
    modifier: Modifier = Modifier,
    onViewCrashLog: () -> Unit = {},
) {
    val scrollBehavior = TopAppBarDefaults.pinnedScrollBehavior()

    Scaffold(
        modifier = modifier
            .fillMaxSize()
            .nestedScroll(scrollBehavior.nestedScrollConnection),
        topBar = {
            ModLabTopAppBar(
                title = "诊断中心",
                subtitle = "引擎健康、进程槽与模块日志",
                actions = { DiagnosticsCrashLogAction(onClick = onViewCrashLog) },
                scrollBehavior = scrollBehavior,
            )
        },
        snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
        ) {
            DiagnosticsTabSwitcher(
                selectedTab = uiState.selectedTab,
                activeSlotCount = uiState.activeManagedSlots.size,
                logCount = uiState.xposedLogs.size,
                onSelectTab = { onEvent(DiagnosticsUiEvent.SelectTab(it)) },
            )
            when (uiState.selectedTab) {
                DiagnosticsTab.HEALTH -> DiagnosticsHealthTab(
                    uiState = uiState,
                    onEvent = onEvent,
                    onViewCrashLog = onViewCrashLog,
                    modifier = Modifier.weight(1f),
                )

                DiagnosticsTab.PROCESS_SLOTS -> ProcessSlotsTabContent(
                    uiState = uiState,
                    onEvent = onEvent,
                    modifier = Modifier.weight(1f),
                )

                DiagnosticsTab.XPOSED_LOGS -> XposedLogTabContent(
                    uiState = uiState,
                    onEvent = onEvent,
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }
}

@Composable
private fun DiagnosticsCrashLogAction(onClick: () -> Unit) {
    FilledTonalButton(
        onClick = onClick,
        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
        modifier = Modifier.padding(end = ModLabSpacing.Small),
    ) {
        Icon(
            imageVector = ModLabIcons.BugReport,
            contentDescription = null,
            modifier = Modifier.size(18.dp),
        )
        Spacer(modifier = Modifier.width(ModLabSpacing.ExtraSmall))
        Text(text = "崩溃日志", maxLines = 1)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DiagnosticsTabSwitcher(
    selectedTab: DiagnosticsTab,
    activeSlotCount: Int,
    logCount: Int,
    onSelectTab: (DiagnosticsTab) -> Unit,
) {
    val tabs = DiagnosticsTab.entries
    SingleChoiceSegmentedButtonRow(
        modifier = Modifier
            .fillMaxWidth()
            .padding(
                horizontal = ModLabSpacing.Medium,
                vertical = ModLabSpacing.Small,
            ),
    ) {
        tabs.forEachIndexed { index, tab ->
            val selected = selectedTab == tab
            val icon = when (tab) {
                DiagnosticsTab.HEALTH -> ModLabIcons.HealthAndSafety
                DiagnosticsTab.PROCESS_SLOTS -> ModLabIcons.Memory
                DiagnosticsTab.XPOSED_LOGS -> ModLabIcons.Terminal
            }
            val label = when (tab) {
                DiagnosticsTab.HEALTH -> "健康"
                DiagnosticsTab.PROCESS_SLOTS -> "进程槽 ($activeSlotCount)"
                DiagnosticsTab.XPOSED_LOGS -> "日志 ($logCount)"
            }
            SegmentedButton(
                selected = selected,
                onClick = { onSelectTab(tab) },
                shape = SegmentedButtonDefaults.itemShape(index = index, count = tabs.size),
                icon = {
                    SegmentedButtonDefaults.Icon(active = selected) {
                        Icon(imageVector = icon, contentDescription = null)
                    }
                },
            ) {
                Text(text = label, maxLines = 1)
            }
        }
    }
}

@Composable
private fun DiagnosticsHealthTab(
    uiState: DiagnosticsUiState,
    onEvent: (DiagnosticsUiEvent) -> Unit,
    onViewCrashLog: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Box(modifier = modifier.fillMaxSize()) {
        DiagnosticsContentList(
            uiState = uiState,
            onEvent = onEvent,
        )
        DiagnosticsFloatingActionBar(
            isExporting = uiState.isExporting,
            onEvent = onEvent,
            onViewCrashLog = onViewCrashLog,
            modifier = Modifier.align(Alignment.BottomCenter),
        )
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun DiagnosticsContentList(uiState: DiagnosticsUiState, onEvent: (DiagnosticsUiEvent) -> Unit) {
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(
            start = ModLabSpacing.Medium,
            top = ModLabSpacing.Small,
            end = ModLabSpacing.Medium,
            bottom = FloatingToolbarDefaults.ContainerSize +
                FloatingToolbarDefaults.ScreenOffset +
                ModLabSpacing.Large,
        ),
        verticalArrangement = Arrangement.spacedBy(ModLabSpacing.Medium),
    ) {
        item(key = "health_header") {
            Column {
                AnimatedVisibility(
                    visible = uiState.bannerError != null,
                    enter = expandVertically(MaterialTheme.motionScheme.defaultSpatialSpec()) +
                        fadeIn(MaterialTheme.motionScheme.defaultEffectsSpec()),
                    exit = shrinkVertically(MaterialTheme.motionScheme.defaultSpatialSpec()) +
                        fadeOut(MaterialTheme.motionScheme.defaultEffectsSpec()),
                ) {
                    uiState.bannerError?.let { error ->
                        ModLabErrorBanner(
                            error = error,
                            onDismiss = { onEvent(DiagnosticsUiEvent.DismissErrorBanner) },
                            modifier = Modifier.padding(bottom = ModLabSpacing.Medium),
                        )
                    }
                }
                HealthOverviewCard(uiState = uiState)
            }
        }
        item(key = "metrics_section") {
            DiagnosticsMetricsGroup(
                metrics = uiState.metrics,
                onMetricClick = { metric ->
                    if (metric.id == DiagnosticMetricId.PROCESS_SLOTS) {
                        onEvent(DiagnosticsUiEvent.SelectTab(DiagnosticsTab.PROCESS_SLOTS))
                    } else {
                        onEvent(DiagnosticsUiEvent.ExportDiagnosticJson)
                    }
                },
            )
        }
        item(key = "json_preview") {
            DiagnosticJsonPreviewCard(
                uiState = uiState,
                onEvent = onEvent,
            )
        }
        item(key = "bottom_spacer") {
            Spacer(modifier = Modifier.height(ModLabSpacing.Medium))
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun DiagnosticsMetricsGroup(
    metrics: List<DiagnosticMetricItem>,
    onMetricClick: (DiagnosticMetricItem) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(ModLabSpacing.Small)) {
        Text(
            text = "核心健康指标 (${metrics.size})",
            style = MaterialTheme.typography.titleMediumEmphasized,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.padding(horizontal = ModLabSpacing.ExtraSmall),
        )
        Column(verticalArrangement = Arrangement.spacedBy(ListItemDefaults.SegmentedGap)) {
            metrics.forEachIndexed { index, metric ->
                DiagnosticMetricRow(
                    metric = metric,
                    index = index,
                    count = metrics.size,
                    onClick = { onMetricClick(metric) },
                )
            }
        }
    }
}

@Preview(showBackground = true)
@Composable
private fun DiagnosticsScreenHealthyPreview() {
    val state = EngineHealthSnapshot(
        isHiddenApiExempted = true,
        isNativeIoReady = true,
        isXposedReady = true,
        isPageSize16KbAligned = true,
        activeBinderProxyCount = 15,
        activeSlotCount = 2,
    ).toDiagnosticsUiState()
    ModLabTheme(darkTheme = false, dynamicColor = false) {
        DiagnosticsScreen(
            uiState = state,
            snackbarHostState = remember { SnackbarHostState() },
            onEvent = {},
        )
    }
}
