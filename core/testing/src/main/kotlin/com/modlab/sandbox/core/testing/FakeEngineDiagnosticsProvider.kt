package com.modlab.sandbox.core.testing

import com.modlab.sandbox.core.error.AppResult
import com.modlab.sandbox.core.error.ModLabError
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
}

class FakeEngineDiagnosticsProvider(
    initialHealth: EngineHealthSnapshot = defaultHealthySnapshot(),
    initialXposedLogs: List<XposedLogEntry> = emptyList(),
) : EngineDiagnosticsProvider {
    private val healthState = MutableStateFlow(initialHealth)
    private val xposedLogsState = MutableStateFlow(initialXposedLogs)
    private val errorInjector = FakeErrorInjector<DiagnosticsOperation>()
    private val exportCounter = AtomicInteger(0)
    private val clearLogsCounter = AtomicInteger(0)

    @Volatile
    private var customDiagnosticJson: String? = null

    override val health: StateFlow<EngineHealthSnapshot> = healthState.asStateFlow()

    override val xposedLogs: StateFlow<List<XposedLogEntry>> = xposedLogsState.asStateFlow()

    val exportCallCount: Int
        get() = exportCounter.get()

    val clearXposedLogsCallCount: Int
        get() = clearLogsCounter.get()

    override fun clearXposedLogs() {
        clearLogsCounter.incrementAndGet()
        xposedLogsState.value = emptyList()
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

    fun clearErrors() = errorInjector.clear()

    companion object {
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
