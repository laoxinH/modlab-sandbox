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
    fun `initial state exposes all six healthy metrics from snapshot`() = runTest(testDispatcher) {
        val viewModel = DiagnosticsViewModel(fakeProvider, dispatchers)
        advanceUntilIdle()

        val state = viewModel.uiState.value
        assertTrue(state.isOverallHealthy)
        assertEquals(DiagnosticsUiState.CORE_SUBSYSTEM_COUNT, state.readySubsystemCount)
        assertEquals(6, state.metrics.size)
        assertTrue(state.metrics.all { it.isHealthy })
        assertNull(state.exportedJson)
        assertNull(state.bannerError)
    }

    @Test
    fun `health stream updates reactively reflect degraded subsystems and slot saturation`() = runTest(testDispatcher) {
        val viewModel = DiagnosticsViewModel(fakeProvider, dispatchers)

        viewModel.uiState.test {
            val initial = awaitItem()
            assertTrue(initial.isOverallHealthy)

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
            assertFalse(degraded.isOverallHealthy)
            assertEquals(2, degraded.readySubsystemCount)
            assertEquals("未就绪", degraded.metrics.first { it.id == DiagnosticMetricId.NATIVE_IO }.valueLabel)
            assertEquals("未就绪", degraded.metrics.first { it.id == DiagnosticMetricId.XPOSED }.valueLabel)
            assertFalse(degraded.metrics.first { it.id == DiagnosticMetricId.BINDER_PROXIES }.isHealthy)
            assertFalse(degraded.metrics.first { it.id == DiagnosticMetricId.PROCESS_SLOTS }.isHealthy)
            assertEquals("16 / 16", degraded.metrics.first { it.id == DiagnosticMetricId.PROCESS_SLOTS }.valueLabel)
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
}
