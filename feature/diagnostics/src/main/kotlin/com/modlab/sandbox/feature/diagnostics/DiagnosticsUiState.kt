package com.modlab.sandbox.feature.diagnostics

import com.modlab.sandbox.core.error.ModLabError
import com.modlab.sandbox.engine.api.EngineHealthSnapshot
import kotlinx.serialization.Serializable

@Serializable
data object DiagnosticsDestination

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
    val exportedJson: String? = null,
    val isExporting: Boolean = false,
    val isJsonPreviewExpanded: Boolean = true,
    val bannerError: ModLabError? = null,
    val snackbarMessage: String? = null,
) {
    val isOverallHealthy: Boolean
        get() = overallStatus == DiagnosticStatus.HEALTHY

    companion object {
        const val CORE_SUBSYSTEM_COUNT = 4
        const val MAX_PROCESS_SLOTS = 16
    }
}

sealed interface DiagnosticsUiEvent {
    data object ExportDiagnosticJson : DiagnosticsUiEvent

    data object CopyDiagnosticJson : DiagnosticsUiEvent

    data object ShareDiagnosticJson : DiagnosticsUiEvent

    data object ToggleJsonPreview : DiagnosticsUiEvent

    data class ReportActionError(val error: ModLabError) : DiagnosticsUiEvent

    data object DismissErrorBanner : DiagnosticsUiEvent

    data object ConsumeSnackbar : DiagnosticsUiEvent
}

sealed interface DiagnosticsUiEffect {
    data class CopyToClipboard(val json: String) : DiagnosticsUiEffect

    data class ShareDiagnosticJson(val json: String) : DiagnosticsUiEffect
}
