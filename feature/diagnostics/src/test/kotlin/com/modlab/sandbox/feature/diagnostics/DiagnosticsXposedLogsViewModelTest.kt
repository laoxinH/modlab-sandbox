package com.modlab.sandbox.feature.diagnostics

import app.cash.turbine.test
import com.modlab.sandbox.core.model.XposedLogEntry
import com.modlab.sandbox.core.model.XposedLogLevel
import com.modlab.sandbox.core.testing.FakeEngineDiagnosticsProvider
import com.modlab.sandbox.core.testing.TestDispatcherProvider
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
class DiagnosticsXposedLogsViewModelTest {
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
    fun `module level and search filters narrow xposedLogs accurately`() = runTest(testDispatcher) {
        val logs = listOf(
            logEntry(id = 1L, module = "com.xp.alpha", level = XposedLogLevel.DEBUG, tag = "Init", message = "boot"),
            logEntry(id = 2L, module = "com.xp.alpha", level = XposedLogLevel.INFO, tag = "Hook", message = "ok"),
            logEntry(id = 3L, module = "com.xp.beta", level = XposedLogLevel.WARN, tag = "Warn", message = "slow"),
            logEntry(
                id = 4L,
                module = "com.xp.beta",
                level = XposedLogLevel.ERROR,
                tag = "Fault",
                message = "boom",
                stackTrace = "java.lang.IllegalStateException: hook failed",
            ),
        )
        fakeProvider.setXposedLogs(logs)
        val viewModel = DiagnosticsViewModel(fakeProvider, dispatchers)
        advanceUntilIdle()

        viewModel.onEvent(DiagnosticsUiEvent.SelectModuleFilter("com.xp.beta"))
        assertEquals(listOf(3L, 4L), viewModel.uiState.value.filteredXposedLogs.map { it.id })

        viewModel.onEvent(DiagnosticsUiEvent.SelectMinLogLevel(XposedLogLevel.ERROR))
        assertEquals(listOf(4L), viewModel.uiState.value.filteredXposedLogs.map { it.id })

        viewModel.onEvent(DiagnosticsUiEvent.SelectModuleFilter(null))
        viewModel.onEvent(DiagnosticsUiEvent.SelectMinLogLevel(XposedLogLevel.VERBOSE))
        viewModel.onEvent(DiagnosticsUiEvent.UpdateLogSearchQuery("IllegalStateException"))
        assertEquals(listOf(4L), viewModel.uiState.value.filteredXposedLogs.map { it.id })

        viewModel.onEvent(DiagnosticsUiEvent.UpdateLogSearchQuery("INIT"))
        assertEquals(listOf(1L), viewModel.uiState.value.filteredXposedLogs.map { it.id })
    }

    @Test
    fun `ApplyInitialModuleFilter switches to logs tab and ClearXposedLogs resets state`() = runTest(testDispatcher) {
        val alpha = logEntry(id = 10L, module = "com.xp.alpha", level = XposedLogLevel.INFO, message = "alpha log")
        val beta = logEntry(id = 11L, module = "com.xp.beta", level = XposedLogLevel.INFO, message = "beta log")
        fakeProvider.setXposedLogs(listOf(alpha, beta))
        val viewModel = DiagnosticsViewModel(fakeProvider, dispatchers)
        advanceUntilIdle()

        viewModel.onEvent(DiagnosticsUiEvent.ApplyInitialModuleFilter("  "))
        assertEquals(DiagnosticsTab.HEALTH, viewModel.uiState.value.selectedTab)
        assertNull(viewModel.uiState.value.selectedModuleFilter)

        viewModel.onEvent(DiagnosticsUiEvent.ApplyInitialModuleFilter("com.xp.alpha"))
        assertEquals(DiagnosticsTab.XPOSED_LOGS, viewModel.uiState.value.selectedTab)
        assertEquals("com.xp.alpha", viewModel.uiState.value.selectedModuleFilter)
        assertEquals(listOf(10L), viewModel.uiState.value.filteredXposedLogs.map { it.id })

        viewModel.onEvent(DiagnosticsUiEvent.ToggleLogExpanded(10L))
        assertTrue(10L in viewModel.uiState.value.expandedLogIds)
        viewModel.onEvent(DiagnosticsUiEvent.ToggleLogExpanded(10L))
        assertFalse(10L in viewModel.uiState.value.expandedLogIds)
        viewModel.onEvent(DiagnosticsUiEvent.ToggleLogExpanded(10L))

        viewModel.onEvent(DiagnosticsUiEvent.ClearXposedLogs)
        advanceUntilIdle()
        assertEquals(1, fakeProvider.clearXposedLogsCallCount)
        assertTrue(viewModel.uiState.value.xposedLogs.isEmpty())
        assertTrue(viewModel.uiState.value.filteredXposedLogs.isEmpty())
        assertTrue(viewModel.uiState.value.expandedLogIds.isEmpty())
        assertEquals(DiagnosticsViewModel.MSG_LOGS_CLEARED, viewModel.uiState.value.snackbarMessage)
    }

    @Test
    fun `formatLogsForClipboard and CopyFilteredLogs emit formatted filtered log text`() = runTest(testDispatcher) {
        val entry = logEntry(
            id = 21L,
            module = "com.xp.demo",
            target = "com.guest.demo",
            level = XposedLogLevel.ERROR,
            tag = "DemoHook",
            message = "HOOKED_BY_MODLAB_LSPLANT_102",
            stackTrace = "RuntimeException: trace line",
        )
        fakeProvider.setXposedLogs(listOf(entry))
        val viewModel = DiagnosticsViewModel(fakeProvider, dispatchers)
        advanceUntilIdle()

        val formatted = viewModel.formatLogsForClipboard()
        assertTrue(formatted.contains("[E]"))
        assertTrue(formatted.contains("com.xp.demo -> com.guest.demo"))
        assertTrue(formatted.contains("DemoHook: HOOKED_BY_MODLAB_LSPLANT_102"))
        assertTrue(formatted.contains("RuntimeException: trace line"))

        viewModel.effects.test {
            viewModel.onEvent(DiagnosticsUiEvent.CopyFilteredLogs)
            assertEquals(DiagnosticsUiEffect.CopyLogsToClipboard(formatted), awaitItem())
            assertEquals(DiagnosticsViewModel.MSG_LOGS_COPIED, viewModel.uiState.value.snackbarMessage)

            viewModel.onEvent(DiagnosticsUiEvent.ClearXposedLogs)
            viewModel.onEvent(DiagnosticsUiEvent.CopyFilteredLogs)
            expectNoEvents()
            assertEquals(DiagnosticsViewModel.MSG_NO_LOGS_TO_COPY, viewModel.uiState.value.snackbarMessage)
            cancelAndIgnoreRemainingEvents()
        }
    }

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
