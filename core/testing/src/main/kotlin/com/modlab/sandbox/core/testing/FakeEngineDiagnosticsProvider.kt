package com.modlab.sandbox.core.testing

import com.modlab.sandbox.core.error.AppResult
import com.modlab.sandbox.core.error.ModLabError
import com.modlab.sandbox.core.model.ManagedProcessSlot
import com.modlab.sandbox.core.model.ProcessSlotStatus
import com.modlab.sandbox.core.model.XposedLogEntry
import com.modlab.sandbox.engine.api.EngineDiagnosticsProvider
import com.modlab.sandbox.engine.api.EngineHealthSnapshot
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.util.concurrent.atomic.AtomicInteger

enum class DiagnosticsOperation {
    EXPORT_JSON,
    STOP_SLOT,
    STOP_ALL_SLOTS,
}

class FakeEngineDiagnosticsProvider(
    initialHealth: EngineHealthSnapshot = defaultHealthySnapshot(),
    initialXposedLogs: List<XposedLogEntry> = emptyList(),
    initialProcessSlots: List<ManagedProcessSlot> = defaultIdleSlots(),
) : EngineDiagnosticsProvider {
    private val healthState = MutableStateFlow(initialHealth)
    private val xposedLogsState = MutableStateFlow(initialXposedLogs)
    private val processSlotsState = MutableStateFlow(initialProcessSlots)
    private val errorInjector = FakeErrorInjector<DiagnosticsOperation>()
    private val exportCounter = AtomicInteger(0)
    private val clearLogsCounter = AtomicInteger(0)
    private val stopSlotCalls = mutableListOf<Int>()
    private val stopAllCounter = AtomicInteger(0)

    @Volatile
    private var customDiagnosticJson: String? = null

    override val health: StateFlow<EngineHealthSnapshot> = healthState.asStateFlow()

    override val xposedLogs: StateFlow<List<XposedLogEntry>> = xposedLogsState.asStateFlow()

    override val processSlots: StateFlow<List<ManagedProcessSlot>> = processSlotsState.asStateFlow()

    val exportCallCount: Int
        get() = exportCounter.get()

    val clearXposedLogsCallCount: Int
        get() = clearLogsCounter.get()

    val stoppedSlotIndices: List<Int>
        get() = stopSlotCalls.toList()

    val stopAllSlotsCallCount: Int
        get() = stopAllCounter.get()

    override fun clearXposedLogs() {
        clearLogsCounter.incrementAndGet()
        xposedLogsState.value = emptyList()
    }

    override suspend fun stopSlot(slotIndex: Int): AppResult<Unit> {
        errorInjector.consumeError(DiagnosticsOperation.STOP_SLOT)?.let { return AppResult.Failure(it) }
        stopSlotCalls.add(slotIndex)
        processSlotsState.update { slots ->
            slots.map { slot ->
                if (slot.slotIndex == slotIndex) ManagedProcessSlot(slotIndex = slotIndex) else slot
            }
        }
        syncActiveSlotCount()
        return AppResult.Success(Unit)
    }

    override suspend fun stopAllActiveSlots(): AppResult<Int> {
        errorInjector.consumeError(DiagnosticsOperation.STOP_ALL_SLOTS)?.let { return AppResult.Failure(it) }
        stopAllCounter.incrementAndGet()
        val activeCount = processSlotsState.value.count { it.isActive }
        processSlotsState.update { slots ->
            slots.map { slot -> ManagedProcessSlot(slotIndex = slot.slotIndex) }
        }
        syncActiveSlotCount()
        return AppResult.Success(activeCount)
    }

    override suspend fun exportDiagnosticJson(): AppResult<String> {
        exportCounter.incrementAndGet()
        errorInjector.consumeError(DiagnosticsOperation.EXPORT_JSON)?.let { return AppResult.Failure(it) }
        val payload = customDiagnosticJson ?: formatHealthAsJson(healthState.value)
        return AppResult.Success(payload)
    }

    fun emitHealth(snapshot: EngineHealthSnapshot) {
        healthState.value = snapshot
    }

    fun updateHealth(transform: (EngineHealthSnapshot) -> EngineHealthSnapshot) {
        healthState.update(transform)
    }

    fun setXposedLogs(entries: List<XposedLogEntry>) {
        xposedLogsState.value = entries
    }

    fun appendXposedLog(entry: XposedLogEntry) {
        xposedLogsState.update { it + entry }
    }

    fun setCustomDiagnosticJson(json: String?) {
        customDiagnosticJson = json
    }

    fun failNextExport(error: ModLabError) = errorInjector.failNext(error)

    fun setExportError(error: ModLabError?) = errorInjector.setOperationError(DiagnosticsOperation.EXPORT_JSON, error)

    fun setProcessSlots(slots: List<ManagedProcessSlot>) {
        processSlotsState.value = slots
        syncActiveSlotCount()
    }

    fun setStopSlotError(error: ModLabError?) = errorInjector.setOperationError(DiagnosticsOperation.STOP_SLOT, error)

    fun setStopAllError(error: ModLabError?) =
        errorInjector.setOperationError(DiagnosticsOperation.STOP_ALL_SLOTS, error)

    private fun syncActiveSlotCount() {
        val active = processSlotsState.value.count { it.status != ProcessSlotStatus.IDLE }
        healthState.update { it.copy(activeSlotCount = active) }
    }

    fun clearErrors() = errorInjector.clear()

    companion object {
        const val DEFAULT_SLOT_COUNT = 16

        fun defaultIdleSlots(): List<ManagedProcessSlot> =
            List(DEFAULT_SLOT_COUNT) { index -> ManagedProcessSlot(slotIndex = index) }

        fun defaultHealthySnapshot(): EngineHealthSnapshot = EngineHealthSnapshot(
            isHiddenApiExempted = true,
            isNativeIoReady = true,
            isXposedReady = true,
            isPageSize16KbAligned = true,
            activeBinderProxyCount = 15,
            activeSlotCount = 0,
        )
    }
}

private fun formatHealthAsJson(snapshot: EngineHealthSnapshot): String = buildString {
    append("{")
    append("\"isHiddenApiExempted\":${snapshot.isHiddenApiExempted},")
    append("\"isNativeIoReady\":${snapshot.isNativeIoReady},")
    append("\"isXposedReady\":${snapshot.isXposedReady},")
    append("\"isPageSize16KbAligned\":${snapshot.isPageSize16KbAligned},")
    append("\"activeBinderProxyCount\":${snapshot.activeBinderProxyCount},")
    append("\"activeSlotCount\":${snapshot.activeSlotCount},")
    append(""""nativeIoBackend":"${snapshot.nativeIoBackend}",""")
    append("\"xposedLazySkipped\":${snapshot.xposedLazySkipped}")
    append("}")
}
