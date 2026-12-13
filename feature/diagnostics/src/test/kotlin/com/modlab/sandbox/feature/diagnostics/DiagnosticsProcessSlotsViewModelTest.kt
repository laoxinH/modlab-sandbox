package com.modlab.sandbox.feature.diagnostics

import com.modlab.sandbox.core.error.EngineError
import com.modlab.sandbox.core.model.ManagedProcessSlot
import com.modlab.sandbox.core.model.ProcessSlotStatus
import com.modlab.sandbox.core.testing.FakeEngineDiagnosticsProvider
import com.modlab.sandbox.core.testing.TestDispatcherProvider
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

@OptIn(ExperimentalCoroutinesApi::class)
class DiagnosticsProcessSlotsViewModelTest {
    private val testDispatcher = StandardTestDispatcher()
    private val dispatchers = TestDispatcherProvider(testDispatcher)

    @Test
    fun `observes process slots and stops single slot or all active slots cleanly`() = runTest(testDispatcher) {
        val slots = FakeEngineDiagnosticsProvider.defaultIdleSlots().toMutableList().apply {
            this[0] = ManagedProcessSlot(
                slotIndex = 0,
                status = ProcessSlotStatus.RUNNING,
                packageName = "tv.danmaku.bili",
                appLabel = "哔哩哔哩",
                processName = "tv.danmaku.bili",
                pid = 4100,
                startedAtMs = 1_700_000_000_000L,
            )
            this[1] = ManagedProcessSlot(
                slotIndex = 1,
                status = ProcessSlotStatus.RUNNING,
                packageName = "tv.danmaku.bili",
                appLabel = "哔哩哔哩",
                processName = "tv.danmaku.bili:web",
                pid = 4101,
                startedAtMs = 1_700_000_001_000L,
            )
        }
        val provider = FakeEngineDiagnosticsProvider(initialProcessSlots = slots)
        val viewModel = DiagnosticsViewModel(provider, dispatchers)
        advanceUntilIdle()

        viewModel.onEvent(DiagnosticsUiEvent.SelectTab(DiagnosticsTab.PROCESS_SLOTS))
        assertEquals(DiagnosticsTab.PROCESS_SLOTS, viewModel.uiState.value.selectedTab)
        assertEquals(2, viewModel.uiState.value.activeManagedSlots.size)
        assertEquals(14, viewModel.uiState.value.idleManagedSlots.size)

        viewModel.onEvent(DiagnosticsUiEvent.StopSlot(1))
        advanceUntilIdle()
        assertEquals(listOf(1), provider.stoppedSlotIndices)
        assertEquals(1, viewModel.uiState.value.activeManagedSlots.size)
        assertEquals("已终止槽位 :p1", viewModel.uiState.value.snackbarMessage)

        viewModel.onEvent(DiagnosticsUiEvent.StopAllActiveSlots)
        advanceUntilIdle()
        assertEquals(1, provider.stopAllSlotsCallCount)
        assertTrue(viewModel.uiState.value.activeManagedSlots.isEmpty())
        assertEquals("已停止全部 1 个运行中槽位", viewModel.uiState.value.snackbarMessage)
    }

    @Test
    fun `surfaces EngineError when stopSlot fails`() = runTest(testDispatcher) {
        val error = EngineError.Process(
            slotIndex = 0,
            packageName = "com.example.app",
            code = "ENG_PROC_KILL_STUB",
            message = "Kill denied",
        )
        val provider = FakeEngineDiagnosticsProvider()
        provider.setStopSlotError(error)
        val viewModel = DiagnosticsViewModel(provider, dispatchers)
        advanceUntilIdle()

        viewModel.onEvent(DiagnosticsUiEvent.StopSlot(0))
        advanceUntilIdle()

        assertEquals(error, viewModel.uiState.value.bannerError)
        assertTrue(viewModel.uiState.value.stoppingSlotIndices.isEmpty())
    }
}
