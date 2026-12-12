package com.modlab.sandbox.feature.diagnostics

import app.cash.turbine.test
import com.modlab.sandbox.core.designsystem.components.ModLabErrorFormatter
import com.modlab.sandbox.core.error.AppError
import com.modlab.sandbox.core.error.EngineError
import com.modlab.sandbox.core.testing.FakeEngineDiagnosticsProvider
import com.modlab.sandbox.core.testing.TestDispatcherProvider
import com.modlab.sandbox.engine.api.EngineHealthSnapshot
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

@OptIn(ExperimentalCoroutinesApi::class)
class DiagnosticsViewModelTest {
    private val testDispatcher = StandardTestDispatcher()
    private val dispatchers = TestDispatcherProvider(testDispatcher)
    private lateinit var fakeProvider: FakeEngineDiagnosticsProvider

    @BeforeEach
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
        fakeProvider = FakeEngineDiagnosticsProvider()
    }

    @AfterEach
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun `initial state exposes healthy engine metrics and standby process slot when zero slots active`() =
        runTest(testDispatcher) {
            val viewModel = DiagnosticsViewModel(fakeProvider, dispatchers)
            advanceUntilIdle()

            val state = viewModel.uiState.value
            assertTrue(state.isOverallHealthy)
            assertEquals(DiagnosticStatus.HEALTHY, state.overallStatus)
            assertEquals(DiagnosticsUiState.CORE_SUBSYSTEM_COUNT, state.readySubsystemCount)
            assertEquals(6, state.metrics.size)
            assertEquals(DiagnosticStatus.STANDBY, state.metric(DiagnosticMetricId.PROCESS_SLOTS).status)
            assertTrue(
                state.metrics
                    .filterNot { it.id == DiagnosticMetricId.PROCESS_SLOTS }
                    .all { it.status == DiagnosticStatus.HEALTHY },
            )
            assertNull(state.exportedJson)
            assertNull(state.bannerError)
        }

    @Test
    fun `cold start with 16kb aligned and zero slots reports neutral standby`() = runTest(testDispatcher) {
        val standbyProvider = FakeEngineDiagnosticsProvider(
            initialHealth = EngineHealthSnapshot(
                isHiddenApiExempted = false,
                isNativeIoReady = false,
                isXposedReady = false,
                isPageSize16KbAligned = true,
                activeBinderProxyCount = 0,
                activeSlotCount = 0,
            ),
        )
        val viewModel = DiagnosticsViewModel(standbyProvider, dispatchers)
        advanceUntilIdle()

        val state = viewModel.uiState.value
        assertEquals(DiagnosticStatus.STANDBY, state.overallStatus)
        assertFalse(state.isOverallHealthy)
        assertEquals(DiagnosticStatus.HEALTHY, state.metric(DiagnosticMetricId.PAGE_SIZE_16KB).status)
        assertEquals(DiagnosticStatus.STANDBY, state.metric(DiagnosticMetricId.HIDDEN_API).status)
        assertEquals("待启动", state.metric(DiagnosticMetricId.HIDDEN_API).valueLabel)
        assertEquals(DiagnosticStatus.STANDBY, state.metric(DiagnosticMetricId.NATIVE_IO).status)
        assertEquals("待启动", state.metric(DiagnosticMetricId.NATIVE_IO).valueLabel)
        assertEquals(DiagnosticStatus.STANDBY, state.metric(DiagnosticMetricId.XPOSED).status)
        assertEquals("待启动", state.metric(DiagnosticMetricId.XPOSED).valueLabel)
        assertEquals(DiagnosticStatus.STANDBY, state.metric(DiagnosticMetricId.BINDER_PROXIES).status)
        assertEquals("0 个 (待机)", state.metric(DiagnosticMetricId.BINDER_PROXIES).valueLabel)
        assertEquals(DiagnosticStatus.STANDBY, state.metric(DiagnosticMetricId.PROCESS_SLOTS).status)
    }

    @Test
    fun `unaligned 16kb page size reports degraded even when zero guest slots are active`() = runTest(testDispatcher) {
        val unalignedProvider = FakeEngineDiagnosticsProvider(
            initialHealth = EngineHealthSnapshot(
                isHiddenApiExempted = false,
                isNativeIoReady = false,
                isXposedReady = false,
                isPageSize16KbAligned = false,
                activeBinderProxyCount = 0,
                activeSlotCount = 0,
            ),
        )
        val viewModel = DiagnosticsViewModel(unalignedProvider, dispatchers)
        advanceUntilIdle()

        val state = viewModel.uiState.value
        assertEquals(DiagnosticStatus.DEGRADED, state.overallStatus)
        assertEquals(DiagnosticStatus.DEGRADED, state.metric(DiagnosticMetricId.PAGE_SIZE_16KB).status)
        assertEquals("未对齐", state.metric(DiagnosticMetricId.PAGE_SIZE_16KB).valueLabel)
    }

    @Test
    fun `guest launch transitions standby to healthy when all subsystems report ready`() = runTest(testDispatcher) {
        val provider = FakeEngineDiagnosticsProvider(
            initialHealth = EngineHealthSnapshot(
                isHiddenApiExempted = false,
                isNativeIoReady = false,
                isXposedReady = false,
                isPageSize16KbAligned = true,
                activeBinderProxyCount = 0,
                activeSlotCount = 0,
            ),
        )
        val viewModel = DiagnosticsViewModel(provider, dispatchers)
        advanceUntilIdle()
        assertEquals(DiagnosticStatus.STANDBY, viewModel.uiState.value.overallStatus)

        provider.emitHealth(
            EngineHealthSnapshot(
                isHiddenApiExempted = true,
                isNativeIoReady = true,
                isXposedReady = true,
                isPageSize16KbAligned = true,
                activeBinderProxyCount = 15,
                activeSlotCount = 1,
            ),
        )
        advanceUntilIdle()

        val healthy = viewModel.uiState.value
        assertEquals(DiagnosticStatus.HEALTHY, healthy.overallStatus)
        assertTrue(healthy.isOverallHealthy)
        assertTrue(healthy.metrics.all { it.status == DiagnosticStatus.HEALTHY })
        assertEquals("15 个", healthy.metric(DiagnosticMetricId.BINDER_PROXIES).valueLabel)
        assertEquals("1 / 16", healthy.metric(DiagnosticMetricId.PROCESS_SLOTS).valueLabel)
    }

    @Test
    fun `health stream updates reactively reflect degraded subsystems and slot saturation`() = runTest(testDispatcher) {
        val viewModel = DiagnosticsViewModel(fakeProvider, dispatchers)

        viewModel.uiState.test {
            val initial = awaitItem()
            assertEquals(DiagnosticStatus.HEALTHY, initial.overallStatus)

            fakeProvider.emitHealth(
                EngineHealthSnapshot(
                    isHiddenApiExempted = true,
                    isNativeIoReady = false,
                    isXposedReady = false,
                    isPageSize16KbAligned = true,
                    activeBinderProxyCount = 0,
                    activeSlotCount = DiagnosticsUiState.MAX_PROCESS_SLOTS,
                ),
            )

            val degraded = awaitItem()
            assertEquals(DiagnosticStatus.DEGRADED, degraded.overallStatus)
            assertFalse(degraded.isOverallHealthy)
            assertEquals(2, degraded.readySubsystemCount)
            assertEquals(DiagnosticStatus.DEGRADED, degraded.metric(DiagnosticMetricId.NATIVE_IO).status)
            assertEquals("未就绪", degraded.metric(DiagnosticMetricId.NATIVE_IO).valueLabel)
            assertEquals(DiagnosticStatus.DEGRADED, degraded.metric(DiagnosticMetricId.XPOSED).status)
            assertEquals("未就绪", degraded.metric(DiagnosticMetricId.XPOSED).valueLabel)
            assertEquals(DiagnosticStatus.DEGRADED, degraded.metric(DiagnosticMetricId.BINDER_PROXIES).status)
            assertEquals(DiagnosticStatus.DEGRADED, degraded.metric(DiagnosticMetricId.PROCESS_SLOTS).status)
            assertEquals("16 / 16", degraded.metric(DiagnosticMetricId.PROCESS_SLOTS).valueLabel)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `export diagnostic json succeeds and preserves payload across health updates`() = runTest(testDispatcher) {
        val customPayload = """{"engine":"modlab","status":"ok"}"""
        fakeProvider.setCustomDiagnosticJson(customPayload)
        val viewModel = DiagnosticsViewModel(fakeProvider, dispatchers)
        advanceUntilIdle()

        viewModel.onEvent(DiagnosticsUiEvent.ExportDiagnosticJson)
        advanceUntilIdle()

        val exported = viewModel.uiState.value
        assertEquals(customPayload, exported.exportedJson)
        assertFalse(exported.isExporting)
        assertTrue(exported.isJsonPreviewExpanded)
        assertEquals(DiagnosticsViewModel.MSG_EXPORTED, exported.snackbarMessage)
        assertEquals(1, fakeProvider.exportCallCount)

        fakeProvider.updateHealth { it.copy(activeSlotCount = 3) }
        advanceUntilIdle()
        assertEquals(customPayload, viewModel.uiState.value.exportedJson)
        assertEquals(3, viewModel.uiState.value.health.activeSlotCount)
    }

    @Test
    fun `export diagnostic json failure maps ModLabError to banner and formatted snackbar`() = runTest(testDispatcher) {
        val error = EngineError.NativeIo(
            operation = "exportDiagnostics",
            nativeErrorCode = -5,
            code = "ENG_IO_DIAG_001",
            message = "Native IO status probe unavailable",
        )
        fakeProvider.failNextExport(error)
        val viewModel = DiagnosticsViewModel(fakeProvider, dispatchers)
        advanceUntilIdle()

        viewModel.onEvent(DiagnosticsUiEvent.ExportDiagnosticJson)
        advanceUntilIdle()

        val failed = viewModel.uiState.value
        assertFalse(failed.isExporting)
        assertNull(failed.exportedJson)
        assertEquals(error, failed.bannerError)
        assertEquals(ModLabErrorFormatter.toSnackbarMessage(error), failed.snackbarMessage)

        viewModel.onEvent(DiagnosticsUiEvent.DismissErrorBanner)
        viewModel.onEvent(DiagnosticsUiEvent.ConsumeSnackbar)
        assertNull(viewModel.uiState.value.bannerError)
        assertNull(viewModel.uiState.value.snackbarMessage)
    }

    @Test
    fun `copy request auto-exports when empty and reuses cached json on second tap`() = runTest(testDispatcher) {
        val payload = """{"cached":true}"""
        fakeProvider.setCustomDiagnosticJson(payload)
        val viewModel = DiagnosticsViewModel(fakeProvider, dispatchers)
        advanceUntilIdle()

        viewModel.effects.test {
            viewModel.onEvent(DiagnosticsUiEvent.CopyDiagnosticJson)
            advanceUntilIdle()

            assertEquals(DiagnosticsUiEffect.CopyToClipboard(payload), awaitItem())
            assertEquals(1, fakeProvider.exportCallCount)
            assertEquals(DiagnosticsViewModel.MSG_EXPORTED_AND_COPIED, viewModel.uiState.value.snackbarMessage)

            viewModel.onEvent(DiagnosticsUiEvent.CopyDiagnosticJson)
            advanceUntilIdle()

            assertEquals(DiagnosticsUiEffect.CopyToClipboard(payload), awaitItem())
            assertEquals(1, fakeProvider.exportCallCount)
            assertEquals(DiagnosticsViewModel.MSG_COPIED, viewModel.uiState.value.snackbarMessage)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `share request exports json and emits ShareDiagnosticJson effect`() = runTest(testDispatcher) {
        val payload = """{"share":"ready"}"""
        fakeProvider.setCustomDiagnosticJson(payload)
        val viewModel = DiagnosticsViewModel(fakeProvider, dispatchers)
        advanceUntilIdle()

        viewModel.effects.test {
            viewModel.onEvent(DiagnosticsUiEvent.ShareDiagnosticJson)
            advanceUntilIdle()

            assertEquals(DiagnosticsUiEffect.ShareDiagnosticJson(payload), awaitItem())
            assertEquals(payload, viewModel.uiState.value.exportedJson)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `share failure emits no effect and surfaces error`() = runTest(testDispatcher) {
        val error = AppError.Storage(
            location = "diagnostics:export",
            code = "APP_STORE_DIAG_001",
            message = "Unable to serialize diagnostics snapshot",
        )
        fakeProvider.failNextExport(error)
        val viewModel = DiagnosticsViewModel(fakeProvider, dispatchers)
        advanceUntilIdle()

        viewModel.effects.test {
            viewModel.onEvent(DiagnosticsUiEvent.ShareDiagnosticJson)
            advanceUntilIdle()

            expectNoEvents()
            assertEquals(error, viewModel.uiState.value.bannerError)
            assertEquals(ModLabErrorFormatter.toSnackbarMessage(error), viewModel.uiState.value.snackbarMessage)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `toggle preview and report action error update ui state cleanly`() = runTest(testDispatcher) {
        val viewModel = DiagnosticsViewModel(fakeProvider, dispatchers)
        advanceUntilIdle()

        assertTrue(viewModel.uiState.value.isJsonPreviewExpanded)
        viewModel.onEvent(DiagnosticsUiEvent.ToggleJsonPreview)
        assertFalse(viewModel.uiState.value.isJsonPreviewExpanded)
        viewModel.onEvent(DiagnosticsUiEvent.ToggleJsonPreview)
        assertTrue(viewModel.uiState.value.isJsonPreviewExpanded)

        val clipError = AppError.Permission(
            permission = "clipboard.write",
            code = "APP_PERM_CLIP_001",
            message = "Clipboard denied",
        )
        viewModel.onEvent(DiagnosticsUiEvent.ReportActionError(clipError))
        assertEquals(ModLabErrorFormatter.toSnackbarMessage(clipError), viewModel.uiState.value.snackbarMessage)
    }

    @Test
    fun `active guest with lazy-skipped xposed reports healthy 4 of 4 and zero-trace xposed label`() =
        runTest(testDispatcher) {
            val provider = FakeEngineDiagnosticsProvider(
                initialHealth = EngineHealthSnapshot(
                    isHiddenApiExempted = true,
                    isNativeIoReady = true,
                    isXposedReady = false,
                    isPageSize16KbAligned = true,
                    activeBinderProxyCount = 15,
                    activeSlotCount = 1,
                    nativeIoBackend = "LSPLT",
                    xposedLazySkipped = true,
                ),
            )
            val viewModel = DiagnosticsViewModel(provider, dispatchers)
            advanceUntilIdle()

            val state = viewModel.uiState.value
            assertEquals(DiagnosticStatus.HEALTHY, state.overallStatus)
            assertTrue(state.isOverallHealthy)
            assertEquals(DiagnosticsUiState.CORE_SUBSYSTEM_COUNT, state.readySubsystemCount)
            val xposedMetric = state.metric(DiagnosticMetricId.XPOSED)
            assertEquals(DiagnosticStatus.HEALTHY, xposedMetric.status)
            assertEquals("按需跳过 (零痕迹)", xposedMetric.valueLabel)
            assertFalse(state.health.isGuestIdle())
        }

    @Test
    fun `native io metric reflects live nativeIoBackend value including LSPLT`() = runTest(testDispatcher) {
        val provider = FakeEngineDiagnosticsProvider(
            initialHealth = EngineHealthSnapshot(
                isHiddenApiExempted = true,
                isNativeIoReady = true,
                isXposedReady = true,
                isPageSize16KbAligned = true,
                activeBinderProxyCount = 15,
                activeSlotCount = 1,
                nativeIoBackend = "LSPLT",
            ),
        )
        val viewModel = DiagnosticsViewModel(provider, dispatchers)
        advanceUntilIdle()

        val lspltMetric = viewModel.uiState.value.metric(DiagnosticMetricId.NATIVE_IO)
        assertEquals("Native IO (LSPLT)", lspltMetric.title)
        assertTrue(lspltMetric.supportingText.contains("LSPLT"))

        provider.updateHealth { it.copy(nativeIoBackend = "BYTEHOOK") }
        advanceUntilIdle()

        val byteHookMetric = viewModel.uiState.value.metric(DiagnosticMetricId.NATIVE_IO)
        assertEquals("Native IO (BYTEHOOK)", byteHookMetric.title)
        assertTrue(byteHookMetric.supportingText.contains("BYTEHOOK"))
    }

    private fun DiagnosticsUiState.metric(id: DiagnosticMetricId): DiagnosticMetricItem = metrics.first { it.id == id }
}
