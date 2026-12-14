package com.modlab.sandbox.feature.diagnostics

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.modlab.sandbox.core.common.DispatcherProvider
import com.modlab.sandbox.core.designsystem.components.ModLabErrorFormatter
import com.modlab.sandbox.core.error.AppResult
import com.modlab.sandbox.core.error.ModLabError
import com.modlab.sandbox.core.model.XposedLogEntry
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
    private val mutableUiState = MutableStateFlow(
        diagnosticsProvider.health.value
            .toDiagnosticsUiState()
            .copy(processSlots = diagnosticsProvider.processSlots.value)
            .withUpdatedXposedLogs(diagnosticsProvider.xposedLogs.value),
    )
    val uiState: StateFlow<DiagnosticsUiState> = mutableUiState.asStateFlow()

    private val mutableEffects = MutableSharedFlow<DiagnosticsUiEffect>(extraBufferCapacity = EFFECT_BUFFER_CAPACITY)
    val effects: SharedFlow<DiagnosticsUiEffect> = mutableEffects.asSharedFlow()

    init {
        viewModelScope.launch(dispatchers.main) {
            diagnosticsProvider.health.collect { snapshot ->
                mutableUiState.update { current -> snapshot.toDiagnosticsUiState(previous = current) }
            }
        }
        viewModelScope.launch(dispatchers.main) {
            diagnosticsProvider.xposedLogs.collect { logs ->
                mutableUiState.update { current -> current.withUpdatedXposedLogs(logs) }
            }
        }
        viewModelScope.launch(dispatchers.main) {
            diagnosticsProvider.processSlots.collect { slots ->
                mutableUiState.update { current -> current.copy(processSlots = slots) }
            }
        }
    }

    fun onEvent(event: DiagnosticsUiEvent) {
        if (handleExportEvent(event)) return
        when (event) {
            is DiagnosticsUiEvent.ReportSaveSuccess -> handleSaveSuccess(event.displayName)
            DiagnosticsUiEvent.ToggleJsonPreview -> togglePreview()
            is DiagnosticsUiEvent.ReportActionError -> reportActionError(event.error)
            DiagnosticsUiEvent.DismissErrorBanner -> mutableUiState.update { it.copy(bannerError = null) }
            DiagnosticsUiEvent.ConsumeSnackbar -> mutableUiState.update { it.copy(snackbarMessage = null) }
            is DiagnosticsUiEvent.SlotEvent -> handleSlotEvent(event)
            is DiagnosticsUiEvent.LogEvent -> handleLogEvent(event)
            else -> Unit
        }
    }

    private fun handleExportEvent(event: DiagnosticsUiEvent): Boolean {
        when (event) {
            DiagnosticsUiEvent.ExportDiagnosticJson -> exportJson(afterExport = PostExportAction.PREVIEW_ONLY)
            DiagnosticsUiEvent.SaveDiagnosticJson -> handleSaveRequest()
            DiagnosticsUiEvent.CopyDiagnosticJson -> handleCopyRequest()
            DiagnosticsUiEvent.ShareDiagnosticJson -> handleShareRequest()
            DiagnosticsUiEvent.SaveLaunchCrashLog -> exportLaunchCrashLog(shareAfter = false)
            DiagnosticsUiEvent.ShareLaunchCrashLog -> exportLaunchCrashLog(shareAfter = true)
            else -> return false
        }
        return true
    }

    private fun handleSlotEvent(event: DiagnosticsUiEvent.SlotEvent) {
        when (event) {
            is DiagnosticsUiEvent.StopSlot -> stopSingleSlot(event.slotIndex)
            DiagnosticsUiEvent.StopAllActiveSlots -> stopAllActiveSlots()
        }
    }

    fun formatLogsForClipboard(logs: List<XposedLogEntry> = uiState.value.filteredXposedLogs): String =
        formatXposedLogsForClipboard(logs)

    private fun handleLogEvent(event: DiagnosticsUiEvent.LogEvent) {
        when (event) {
            is DiagnosticsUiEvent.SelectTab -> mutableUiState.update { it.copy(selectedTab = event.tab) }

            is DiagnosticsUiEvent.SelectModuleFilter -> mutableUiState.update { current ->
                current.copy(selectedModuleFilter = event.modulePackage?.trim()?.takeIf { it.isNotEmpty() })
                    .recomputeLogView()
            }

            is DiagnosticsUiEvent.SelectMinLogLevel -> mutableUiState.update { current ->
                current.copy(minLogLevel = event.level).recomputeLogView()
            }

            is DiagnosticsUiEvent.UpdateLogSearchQuery -> mutableUiState.update { current ->
                current.copy(logSearchQuery = event.query).recomputeLogView()
            }

            is DiagnosticsUiEvent.ToggleLogExpanded -> toggleLogExpanded(event.id)

            DiagnosticsUiEvent.CopyFilteredLogs -> handleCopyLogsRequest()

            DiagnosticsUiEvent.ClearXposedLogs -> clearXposedLogs()

            is DiagnosticsUiEvent.ApplyInitialModuleFilter -> applyInitialModuleFilter(event.modulePackage)
        }
    }

    private fun toggleLogExpanded(id: Long) {
        mutableUiState.update { current ->
            val updated = if (id in current.expandedLogIds) {
                current.expandedLogIds - id
            } else {
                current.expandedLogIds + id
            }
            current.copy(expandedLogIds = updated)
        }
    }

    private fun handleCopyLogsRequest() {
        val formatted = formatLogsForClipboard()
        if (formatted.isBlank()) {
            mutableUiState.update { it.copy(snackbarMessage = MSG_NO_LOGS_TO_COPY) }
            return
        }
        mutableEffects.tryEmit(DiagnosticsUiEffect.CopyLogsToClipboard(formatted))
        mutableUiState.update { it.copy(snackbarMessage = MSG_LOGS_COPIED) }
    }

    private fun clearXposedLogs() {
        diagnosticsProvider.clearXposedLogs()
        mutableUiState.update { current ->
            current.copy(
                xposedLogs = emptyList(),
                expandedLogIds = emptySet(),
                snackbarMessage = MSG_LOGS_CLEARED,
            ).recomputeLogView()
        }
    }

    private fun applyInitialModuleFilter(modulePackage: String?) {
        val normalized = modulePackage?.trim()?.takeIf { it.isNotEmpty() } ?: return
        mutableUiState.update { current ->
            current.copy(
                selectedTab = DiagnosticsTab.XPOSED_LOGS,
                selectedModuleFilter = normalized,
            ).recomputeLogView()
        }
    }

    private fun handleSaveRequest() {
        exportJson(afterExport = PostExportAction.SAVE)
    }

    private fun handleSaveSuccess(displayName: String?) {
        val message = if (displayName.isNullOrBlank()) MSG_SAVED else "已保存诊断报告：$displayName"
        mutableUiState.update { it.copy(snackbarMessage = message) }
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

    private fun exportLaunchCrashLog(shareAfter: Boolean) {
        if (mutableUiState.value.isExporting) return
        viewModelScope.launch(dispatchers.main) {
            mutableUiState.update { it.copy(isExporting = true, bannerError = null) }
            val result = withContext(dispatchers.io) {
                diagnosticsProvider.exportLaunchCrashReport()
            }
            when (result) {
                is AppResult.Success -> {
                    if (shareAfter) {
                        mutableEffects.tryEmit(
                            DiagnosticsUiEffect.SharePlainText(
                                subject = SHARE_CRASH_LOG_SUBJECT,
                                text = result.data,
                            ),
                        )
                    } else {
                        mutableEffects.tryEmit(
                            DiagnosticsUiEffect.SaveTextDocument(
                                suggestedFileName = DiagnosticsExportFormatter.suggestedLaunchCrashLogFileName(),
                                text = result.data,
                            ),
                        )
                    }
                    mutableUiState.update {
                        it.copy(
                            isExporting = false,
                            bannerError = null,
                            snackbarMessage = if (shareAfter) MSG_CRASH_LOG_READY else null,
                        )
                    }
                }

                is AppResult.Failure -> handleExportFailure(result.error)
            }
        }
    }

    private fun handleExportSuccess(rawJson: String, afterExport: PostExportAction) {
        val json = DiagnosticsExportFormatter.enrichExportPayload(rawJson, mutableUiState.value)
        val snackbar = when (afterExport) {
            PostExportAction.PREVIEW_ONLY -> MSG_EXPORTED

            PostExportAction.SAVE -> {
                mutableEffects.tryEmit(
                    DiagnosticsUiEffect.SaveToDocument(
                        suggestedFileName = DiagnosticsExportFormatter.suggestedExportFileName(),
                        json = json,
                    ),
                )
                null
            }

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

    private fun stopSingleSlot(slotIndex: Int) {
        if (slotIndex in mutableUiState.value.stoppingSlotIndices) return
        viewModelScope.launch(dispatchers.main) {
            mutableUiState.update { it.copy(stoppingSlotIndices = it.stoppingSlotIndices + slotIndex) }
            val result = withContext(dispatchers.io) { diagnosticsProvider.stopSlot(slotIndex) }
            mutableUiState.update { current ->
                val remaining = current.stoppingSlotIndices - slotIndex
                when (result) {
                    is AppResult.Success -> current.copy(
                        stoppingSlotIndices = remaining,
                        snackbarMessage = "已终止槽位 :p$slotIndex",
                    )

                    is AppResult.Failure -> current.copy(
                        stoppingSlotIndices = remaining,
                        bannerError = result.error,
                        snackbarMessage = ModLabErrorFormatter.toSnackbarMessage(result.error),
                    )
                }
            }
        }
    }

    private fun stopAllActiveSlots() {
        if (mutableUiState.value.isStoppingAllSlots) return
        viewModelScope.launch(dispatchers.main) {
            mutableUiState.update { it.copy(isStoppingAllSlots = true) }
            val result = withContext(dispatchers.io) { diagnosticsProvider.stopAllActiveSlots() }
            mutableUiState.update { current ->
                when (result) {
                    is AppResult.Success -> current.copy(
                        isStoppingAllSlots = false,
                        snackbarMessage = if (result.data > 0) {
                            "已停止全部 ${result.data} 个运行中槽位"
                        } else {
                            MSG_NO_ACTIVE_SLOTS
                        },
                    )

                    is AppResult.Failure -> current.copy(
                        isStoppingAllSlots = false,
                        bannerError = result.error,
                        snackbarMessage = ModLabErrorFormatter.toSnackbarMessage(result.error),
                    )
                }
            }
        }
    }

    private fun togglePreview() {
        mutableUiState.update { current ->
            current.copy(isJsonPreviewExpanded = !current.isJsonPreviewExpanded)
        }
    }

    private enum class PostExportAction {
        PREVIEW_ONLY,
        SAVE,
        COPY,
        SHARE,
    }

    companion object {
        private const val EFFECT_BUFFER_CAPACITY = 4
        const val MSG_EXPORTED = "诊断 JSON 已生成"
        const val MSG_SAVED = "诊断报告 JSON 已保存"
        const val MSG_CRASH_LOG_READY = "启动与闪退日志已生成"
        const val SHARE_CRASH_LOG_SUBJECT = "ModLab Sandbox Launch & Crash Log"
        const val MSG_COPIED = "诊断 JSON 已复制到剪贴板"
        const val MSG_EXPORTED_AND_COPIED = "诊断 JSON 已生成并复制到剪贴板"
        const val MSG_LOGS_COPIED = "过滤后的模块日志已复制到剪贴板"
        const val MSG_NO_LOGS_TO_COPY = "当前没有可复制的模块日志"
        const val MSG_LOGS_CLEARED = "模块日志已清空"
        const val MSG_NO_ACTIVE_SLOTS = "当前无运行中的沙盒进程槽"
    }
}
