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
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FloatingToolbarDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.modlab.sandbox.core.designsystem.components.ModLabCollapsingTopAppBar
import com.modlab.sandbox.core.designsystem.components.ModLabErrorBanner
import com.modlab.sandbox.core.designsystem.components.ModLabSectionHeader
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
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun DiagnosticsScreen(
    uiState: DiagnosticsUiState,
    snackbarHostState: SnackbarHostState,
    onEvent: (DiagnosticsUiEvent) -> Unit,
    modifier: Modifier = Modifier,
    onViewCrashLog: () -> Unit = {},
) {
    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    val tabs = DiagnosticsTab.entries
    val pagerState = rememberPagerState(
        initialPage = uiState.selectedTab.ordinal,
        pageCount = { tabs.size },
    )
    val coroutineScope = rememberCoroutineScope()

    LaunchedEffect(uiState.selectedTab) {
        val target = uiState.selectedTab.ordinal
        if (pagerState.currentPage != target && !pagerState.isScrollInProgress) {
            pagerState.animateScrollToPage(target)
        }
    }
    LaunchedEffect(pagerState.settledPage) {
        val settledTab = tabs[pagerState.settledPage]
        if (settledTab != uiState.selectedTab) {
            onEvent(DiagnosticsUiEvent.SelectTab(settledTab))
        }
    }

    Scaffold(
        modifier = modifier
            .fillMaxSize()
            .nestedScroll(scrollBehavior.nestedScrollConnection),
        containerColor = MaterialTheme.colorScheme.surfaceContainer,
        topBar = {
            ModLabCollapsingTopAppBar(
                title = "诊断中心",
                subtitle = "引擎健康、运行进程与模块日志",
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
            DiagnosticsPrimaryTabs(
                selectedIndex = pagerState.currentPage,
                activeSlotCount = uiState.activeManagedSlots.size,
                logCount = uiState.xposedLogs.size,
                onSelectIndex = { index ->
                    onEvent(DiagnosticsUiEvent.SelectTab(tabs[index]))
                    coroutineScope.launch { pagerState.animateScrollToPage(index) }
                },
            )
            HorizontalPager(
                state = pagerState,
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
            ) { page ->
                when (tabs[page]) {
                    DiagnosticsTab.HEALTH -> DiagnosticsHealthTab(
                        uiState = uiState,
                        onEvent = onEvent,
                        onViewCrashLog = onViewCrashLog,
                    )

                    DiagnosticsTab.PROCESS_SLOTS -> ProcessSlotsTabContent(
                        uiState = uiState,
                        onEvent = onEvent,
                    )

                    DiagnosticsTab.XPOSED_LOGS -> XposedLogTabContent(
                        uiState = uiState,
                        onEvent = onEvent,
                    )
                }
            }
        }
    }
}

@Composable
private fun DiagnosticsCrashLogAction(onClick: () -> Unit) {
    TextButton(
        onClick = onClick,
        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
        modifier = Modifier.padding(end = ModLabSpacing.ExtraSmall),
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
private fun DiagnosticsPrimaryTabs(
    selectedIndex: Int,
    activeSlotCount: Int,
    logCount: Int,
    onSelectIndex: (Int) -> Unit,
) {
    val tabs = DiagnosticsTab.entries
    PrimaryTabRow(
        selectedTabIndex = selectedIndex,
        containerColor = MaterialTheme.colorScheme.surfaceContainer,
    ) {
        tabs.forEachIndexed { index, tab ->
            val label = when (tab) {
                DiagnosticsTab.HEALTH -> "健康概览"
                DiagnosticsTab.PROCESS_SLOTS -> if (activeSlotCount > 0) "运行进程 ($activeSlotCount)" else "运行进程"
                DiagnosticsTab.XPOSED_LOGS -> if (logCount > 0) "模块日志 ($logCount)" else "模块日志"
            }
            Tab(
                selected = selectedIndex == index,
                onClick = { onSelectIndex(index) },
                text = {
                    Text(
                        text = label,
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Ellipsis,
                    )
                },
            )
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
            top = ModLabSpacing.Medium,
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
        ModLabSectionHeader(title = "核心运行指标 (${metrics.size})")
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
