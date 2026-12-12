package com.modlab.sandbox.feature.diagnostics

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.modlab.sandbox.core.common.DispatcherProvider
import com.modlab.sandbox.core.designsystem.components.ModLabErrorFormatter
import com.modlab.sandbox.core.error.AppResult
import com.modlab.sandbox.core.error.ModLabError
import com.modlab.sandbox.engine.api.EngineDiagnosticsProvider
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject

@HiltViewModel
class DiagnosticsViewModel @Inject constructor(
    private val diagnosticsProvider: EngineDiagnosticsProvider,
    private val dispatchers: DispatcherProvider,
) : ViewModel() {
    private val mutableUiState = MutableStateFlow(diagnosticsProvider.health.value.toDiagnosticsUiState())
    val uiState: StateFlow<DiagnosticsUiState> = mutableUiState.asStateFlow()

    private val mutableEffects = MutableSharedFlow<DiagnosticsUiEffect>(extraBufferCapacity = EFFECT_BUFFER_CAPACITY)
    val effects: SharedFlow<DiagnosticsUiEffect> = mutableEffects.asSharedFlow()

    init {
        viewModelScope.launch(dispatchers.main) {
            diagnosticsProvider.health.collect { snapshot ->
                mutableUiState.update { current -> snapshot.toDiagnosticsUiState(previous = current) }
            }
        }
    }

    fun onEvent(event: DiagnosticsUiEvent) {
        when (event) {
            DiagnosticsUiEvent.ExportDiagnosticJson -> exportJson(afterExport = PostExportAction.PREVIEW_ONLY)
            DiagnosticsUiEvent.CopyDiagnosticJson -> handleCopyRequest()
            DiagnosticsUiEvent.ShareDiagnosticJson -> handleShareRequest()
            DiagnosticsUiEvent.ToggleJsonPreview -> togglePreview()
            is DiagnosticsUiEvent.ReportActionError -> reportActionError(event.error)
            DiagnosticsUiEvent.DismissErrorBanner -> mutableUiState.update { it.copy(bannerError = null) }
            DiagnosticsUiEvent.ConsumeSnackbar -> mutableUiState.update { it.copy(snackbarMessage = null) }
        }
    }

    private fun handleCopyRequest() {
        val existingJson = mutableUiState.value.exportedJson
        if (existingJson != null) {
            mutableEffects.tryEmit(DiagnosticsUiEffect.CopyToClipboard(existingJson))
            mutableUiState.update { it.copy(snackbarMessage = MSG_COPIED) }
        } else {
            exportJson(afterExport = PostExportAction.COPY)
        }
    }

    private fun handleShareRequest() {
        val existingJson = mutableUiState.value.exportedJson
        if (existingJson != null) {
            mutableEffects.tryEmit(DiagnosticsUiEffect.ShareDiagnosticJson(existingJson))
        } else {
            exportJson(afterExport = PostExportAction.SHARE)
        }
    }

    private fun exportJson(afterExport: PostExportAction) {
        if (mutableUiState.value.isExporting) return
        viewModelScope.launch(dispatchers.main) {
            mutableUiState.update { it.copy(isExporting = true, bannerError = null) }
            val result = withContext(dispatchers.io) {
                diagnosticsProvider.exportDiagnosticJson()
            }
            when (result) {
                is AppResult.Success -> handleExportSuccess(result.data, afterExport)
                is AppResult.Failure -> handleExportFailure(result.error)
            }
        }
    }

    private fun handleExportSuccess(json: String, afterExport: PostExportAction) {
        val snackbar = when (afterExport) {
            PostExportAction.PREVIEW_ONLY -> MSG_EXPORTED

            PostExportAction.COPY -> {
                mutableEffects.tryEmit(DiagnosticsUiEffect.CopyToClipboard(json))
                MSG_EXPORTED_AND_COPIED
            }

            PostExportAction.SHARE -> {
                mutableEffects.tryEmit(DiagnosticsUiEffect.ShareDiagnosticJson(json))
                MSG_EXPORTED
            }
        }
        mutableUiState.update { current ->
            current.copy(
                exportedJson = json,
                isExporting = false,
                isJsonPreviewExpanded = true,
                bannerError = null,
                snackbarMessage = snackbar,
            )
        }
    }

    private fun handleExportFailure(error: ModLabError) {
        mutableUiState.update { current ->
            current.copy(
                isExporting = false,
                bannerError = error,
                snackbarMessage = ModLabErrorFormatter.toSnackbarMessage(error),
            )
        }
    }

    private fun reportActionError(error: ModLabError) {
        mutableUiState.update { current ->
            current.copy(snackbarMessage = ModLabErrorFormatter.toSnackbarMessage(error))
        }
    }

    private fun togglePreview() {
        mutableUiState.update { current ->
            current.copy(isJsonPreviewExpanded = !current.isJsonPreviewExpanded)
        }
    }

    private enum class PostExportAction {
        PREVIEW_ONLY,
        COPY,
        SHARE,
    }

    companion object {
        private const val EFFECT_BUFFER_CAPACITY = 4
        const val MSG_EXPORTED = "诊断 JSON 已生成"
        const val MSG_COPIED = "诊断 JSON 已复制到剪贴板"
        const val MSG_EXPORTED_AND_COPIED = "诊断 JSON 已生成并复制到剪贴板"
    }
}
