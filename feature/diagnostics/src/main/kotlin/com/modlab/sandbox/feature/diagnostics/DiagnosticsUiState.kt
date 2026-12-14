package com.modlab.sandbox.feature.diagnostics

import com.modlab.sandbox.core.error.ModLabError
import com.modlab.sandbox.core.model.ManagedProcessSlot
import com.modlab.sandbox.core.model.XposedLogEntry
import com.modlab.sandbox.core.model.XposedLogLevel
import com.modlab.sandbox.engine.api.EngineHealthSnapshot
import kotlinx.serialization.Serializable

@Serializable
data object DiagnosticsDestination

enum class DiagnosticsTab {
    HEALTH,
    PROCESS_SLOTS,
    XPOSED_LOGS,
}

enum class DiagnosticStatus {
    HEALTHY,
    STANDBY,
    DEGRADED,
}

enum class DiagnosticMetricId {
    HIDDEN_API,
    NATIVE_IO,
    XPOSED,
    PAGE_SIZE_16KB,
    BINDER_PROXIES,
    PROCESS_SLOTS,
}

data class DiagnosticMetricItem(
    val id: DiagnosticMetricId,
    val title: String,
    val valueLabel: String,
    val supportingText: String,
    val status: DiagnosticStatus,
) {
    val isHealthy: Boolean
        get() = status == DiagnosticStatus.HEALTHY
}

data class DiagnosticsUiState(
    val health: EngineHealthSnapshot,
    val overallStatus: DiagnosticStatus,
    val readySubsystemCount: Int,
    val totalSubsystemCount: Int = CORE_SUBSYSTEM_COUNT,
    val metrics: List<DiagnosticMetricItem>,
    val selectedTab: DiagnosticsTab = DiagnosticsTab.HEALTH,
    val processSlots: List<ManagedProcessSlot> = emptyList(),
    val stoppingSlotIndices: Set<Int> = emptySet(),
    val isStoppingAllSlots: Boolean = false,
    val xposedLogs: List<XposedLogEntry> = emptyList(),
    val filteredXposedLogs: List<XposedLogEntry> = emptyList(),
    val availableLogModules: List<String> = emptyList(),
    val selectedModuleFilter: String? = null,
    val minLogLevel: XposedLogLevel = XposedLogLevel.VERBOSE,
    val logSearchQuery: String = "",
    val expandedLogIds: Set<Long> = emptySet(),
    val exportedJson: String? = null,
    val isExporting: Boolean = false,
    val isJsonPreviewExpanded: Boolean = true,
    val bannerError: ModLabError? = null,
    val snackbarMessage: String? = null,
) {
    val isOverallHealthy: Boolean
        get() = overallStatus == DiagnosticStatus.HEALTHY

    val activeManagedSlots: List<ManagedProcessSlot>
        get() = processSlots.filter { it.isActive }

    val idleManagedSlots: List<ManagedProcessSlot>
        get() = processSlots.filterNot { it.isActive }

    val hasActiveLogFilters: Boolean
        get() = selectedModuleFilter != null ||
            minLogLevel != XposedLogLevel.VERBOSE ||
            logSearchQuery.isNotBlank()

    companion object {
        const val CORE_SUBSYSTEM_COUNT = 4
        const val MAX_PROCESS_SLOTS = 16
    }
}

sealed interface DiagnosticsUiEvent {
    sealed interface LogEvent : DiagnosticsUiEvent

    data object ExportDiagnosticJson : DiagnosticsUiEvent

    data object SaveDiagnosticJson : DiagnosticsUiEvent

    data object CopyDiagnosticJson : DiagnosticsUiEvent

    data object ShareDiagnosticJson : DiagnosticsUiEvent

    data object SaveLaunchCrashLog : DiagnosticsUiEvent

    data object ShareLaunchCrashLog : DiagnosticsUiEvent

    data class ReportSaveSuccess(val displayName: String? = null) : DiagnosticsUiEvent

    data object ToggleJsonPreview : DiagnosticsUiEvent

    data class ReportActionError(val error: ModLabError) : DiagnosticsUiEvent

    data object DismissErrorBanner : DiagnosticsUiEvent

    data object ConsumeSnackbar : DiagnosticsUiEvent

    sealed interface SlotEvent : DiagnosticsUiEvent

    data class StopSlot(val slotIndex: Int) : SlotEvent

    data object StopAllActiveSlots : SlotEvent

    data class SelectTab(val tab: DiagnosticsTab) : LogEvent

    data class SelectModuleFilter(val modulePackage: String?) : LogEvent

    data class SelectMinLogLevel(val level: XposedLogLevel) : LogEvent

    data class UpdateLogSearchQuery(val query: String) : LogEvent

    data class ToggleLogExpanded(val id: Long) : LogEvent

    data object CopyFilteredLogs : LogEvent

    data object ClearXposedLogs : LogEvent

    data class ApplyInitialModuleFilter(val modulePackage: String?) : LogEvent
}

sealed interface DiagnosticsUiEffect {
    data class CopyToClipboard(val json: String) : DiagnosticsUiEffect

    data class CopyLogsToClipboard(val text: String) : DiagnosticsUiEffect

    data class ShareDiagnosticJson(val json: String) : DiagnosticsUiEffect

    data class SaveToDocument(val suggestedFileName: String, val json: String) : DiagnosticsUiEffect

    data class SaveTextDocument(val suggestedFileName: String, val text: String) : DiagnosticsUiEffect

    data class SharePlainText(val subject: String, val text: String) : DiagnosticsUiEffect
}
