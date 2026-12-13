package com.modlab.sandbox.feature.diagnostics

import app.cash.turbine.test
import com.modlab.sandbox.core.designsystem.components.ModLabErrorFormatter
import com.modlab.sandbox.core.error.AppError
import com.modlab.sandbox.core.error.EngineError
import com.modlab.sandbox.core.model.XposedLogEntry
import com.modlab.sandbox.core.model.XposedLogLevel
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
            initialHealth = healthSnapshot(
                hiddenApi = false,
                nativeIo = false,
                xposed = false,
                binderProxies = 0,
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
            initialHealth = healthSnapshot(
                hiddenApi = false,
                nativeIo = false,
                xposed = false,
                pageSize16Kb = false,
                binderProxies = 0,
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
            initialHealth = healthSnapshot(hiddenApi = false, nativeIo = false, xposed = false, binderProxies = 0),
        )
        val viewModel = DiagnosticsViewModel(provider, dispatchers)
        advanceUntilIdle()
        assertEquals(DiagnosticStatus.STANDBY, viewModel.uiState.value.overallStatus)

        provider.emitHealth(healthSnapshot(slots = 1))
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
                healthSnapshot(
                    nativeIo = false,
                    xposed = false,
                    binderProxies = 0,
                    slots = DiagnosticsUiState.MAX_PROCESS_SLOTS,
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
                initialHealth = healthSnapshot(xposed = false, slots = 1, xposedLazySkipped = true),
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
        val provider = FakeEngineDiagnosticsProvider(initialHealth = healthSnapshot(slots = 1))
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

    @Test
    fun `xposedLogs stream updates state reactively and preserves filters`() = runTest(testDispatcher) {
        val viewModel = DiagnosticsViewModel(fakeProvider, dispatchers)
        val first = logEntry(id = 1L, module = "com.xp.alpha", level = XposedLogLevel.INFO, message = "hook installed")
        val second = logEntry(id = 2L, module = "com.xp.beta", level = XposedLogLevel.ERROR, message = "hook crash")

        viewModel.uiState.test {
            val initial = awaitItem()
            assertEquals(DiagnosticsTab.HEALTH, initial.selectedTab)
            assertTrue(initial.xposedLogs.isEmpty())

            fakeProvider.appendXposedLog(first)
            val afterFirst = awaitItem()
            assertEquals(listOf(1L), afterFirst.xposedLogs.map { it.id })
            assertEquals(listOf("com.xp.alpha"), afterFirst.availableLogModules)

            fakeProvider.appendXposedLog(second)
            val afterSecond = awaitItem()
            assertEquals(listOf(1L, 2L), afterSecond.filteredXposedLogs.map { it.id })
            assertEquals(listOf("com.xp.alpha", "com.xp.beta"), afterSecond.availableLogModules)
            cancelAndIgnoreRemainingEvents()
        }
    }

    private fun DiagnosticsUiState.metric(id: DiagnosticMetricId): DiagnosticMetricItem = metrics.first { it.id == id }

    @Test
    fun `save diagnostic json emits SaveToDocument with filtered logs when filters are active`() =
        runTest(testDispatcher) {
            fakeProvider.setXposedLogs(
                listOf(
                    logEntry(id = 1L, module = "com.mod.alpha", message = "alpha ok"),
                    logEntry(id = 2L, module = "com.mod.beta", message = "beta err", level = XposedLogLevel.ERROR),
                ),
            )
            fakeProvider.setCustomDiagnosticJson("""{"schemaVersion":1,"activeSlotCount":1}""")
            val viewModel = DiagnosticsViewModel(fakeProvider, dispatchers)
            advanceUntilIdle()

            viewModel.onEvent(DiagnosticsUiEvent.SelectModuleFilter("com.mod.beta"))
            viewModel.effects.test {
                viewModel.onEvent(DiagnosticsUiEvent.SaveDiagnosticJson)
                advanceUntilIdle()

                val effect = awaitItem() as DiagnosticsUiEffect.SaveToDocument
                assertTrue(effect.suggestedFileName.startsWith("modlab-diagnostics-"))
                assertTrue(effect.suggestedFileName.endsWith(".json"))
                assertTrue(effect.json.contains("\"filteredXposedLogCount\": 1"))
                assertTrue(effect.json.contains("com.mod.beta"))
                assertFalse(effect.json.contains("alpha ok"))
                cancelAndIgnoreRemainingEvents()
            }

            viewModel.onEvent(DiagnosticsUiEvent.ReportSaveSuccess("report.json"))
            assertEquals("已保存诊断报告：report.json", viewModel.uiState.value.snackbarMessage)
        }

    private fun healthSnapshot(
        hiddenApi: Boolean = true,
        nativeIo: Boolean = true,
        xposed: Boolean = true,
        pageSize16Kb: Boolean = true,
        binderProxies: Int = 15,
        slots: Int = 0,
        nativeIoBackend: String = "LSPLT",
        xposedLazySkipped: Boolean = false,
    ): EngineHealthSnapshot = EngineHealthSnapshot(
        isHiddenApiExempted = hiddenApi,
        isNativeIoReady = nativeIo,
        isXposedReady = xposed,
        isPageSize16KbAligned = pageSize16Kb,
        activeBinderProxyCount = binderProxies,
        activeSlotCount = slots,
        nativeIoBackend = nativeIoBackend,
        xposedLazySkipped = xposedLazySkipped,
    )

    private fun logEntry(
        id: Long,
        module: String,
        target: String = "com.guest.app",
        level: XposedLogLevel = XposedLogLevel.INFO,
        tag: String = "Xposed",
        message: String = "msg",
        stackTrace: String? = null,
    ): XposedLogEntry = XposedLogEntry(
        id = id,
        timestampMs = 1_700_000_000_000L + id,
        level = level,
        modulePackage = module,
        targetPackage = target,
        userId = 0,
        slotIndex = 0,
        tag = tag,
        message = message,
        stackTrace = stackTrace,
    )
}
