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
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FloatingToolbarDefaults
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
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
import com.modlab.sandbox.core.designsystem.components.ModLabErrorBanner
import com.modlab.sandbox.core.designsystem.components.ModLabTopAppBar
import com.modlab.sandbox.core.designsystem.theme.ModLabSpacing
import com.modlab.sandbox.core.designsystem.theme.ModLabTheme
import com.modlab.sandbox.engine.api.EngineHealthSnapshot
import com.modlab.sandbox.feature.diagnostics.components.DiagnosticJsonPreviewCard
import com.modlab.sandbox.feature.diagnostics.components.DiagnosticMetricRow
import com.modlab.sandbox.feature.diagnostics.components.DiagnosticsFloatingActionBar
import com.modlab.sandbox.feature.diagnostics.components.HealthOverviewCard

@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun DiagnosticsScreen(
    uiState: DiagnosticsUiState,
    snackbarHostState: SnackbarHostState,
    onEvent: (DiagnosticsUiEvent) -> Unit,
    modifier: Modifier = Modifier,
) {
    val scrollBehavior = TopAppBarDefaults.pinnedScrollBehavior()

    Scaffold(
        modifier = modifier
            .fillMaxSize()
            .nestedScroll(scrollBehavior.nestedScrollConnection),
        topBar = {
            ModLabTopAppBar(
                title = "诊断中心",
                subtitle = "引擎健康监测与诊断报告",
                scrollBehavior = scrollBehavior,
            )
        },
        snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
        ) {
            DiagnosticsContentList(
                uiState = uiState,
                onEvent = onEvent,
            )
            DiagnosticsFloatingActionBar(
                isExporting = uiState.isExporting,
                onEvent = onEvent,
                modifier = Modifier.align(Alignment.BottomCenter),
            )
        }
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
                onMetricClick = { onEvent(DiagnosticsUiEvent.ExportDiagnosticJson) },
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
private fun DiagnosticsMetricsGroup(metrics: List<DiagnosticMetricItem>, onMetricClick: () -> Unit) {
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
                    onClick = onMetricClick,
                )
            }
        }
    }
}

@Preview(showBackground = true)
@Composable
private fun DiagnosticsScreenHealthyPreview() {
    val snapshot = EngineHealthSnapshot(
        isHiddenApiExempted = true,
        isNativeIoReady = true,
        isXposedReady = true,
        isPageSize16KbAligned = true,
        activeBinderProxyCount = 15,
        activeSlotCount = 2,
    )
    val state = snapshot.toDiagnosticsUiState().copy(
        exportedJson = """{"isHiddenApiExempted":true,"activeBinderProxyCount":15,"activeSlotCount":2}""",
    )
    ModLabTheme(darkTheme = false, dynamicColor = false) {
        DiagnosticsScreen(
            uiState = state,
            snackbarHostState = remember { SnackbarHostState() },
            onEvent = {},
        )
    }
}

@Preview(showBackground = true)
@Composable
private fun DiagnosticsScreenDegradedPreview() {
    val snapshot = EngineHealthSnapshot(
        isHiddenApiExempted = true,
        isNativeIoReady = false,
        isXposedReady = false,
        isPageSize16KbAligned = true,
        activeBinderProxyCount = 0,
        activeSlotCount = 16,
    )
    ModLabTheme(darkTheme = true, dynamicColor = false) {
        DiagnosticsScreen(
            uiState = snapshot.toDiagnosticsUiState(),
            snackbarHostState = remember { SnackbarHostState() },
            onEvent = {},
        )
    }
}
