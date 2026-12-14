package com.modlab.sandbox.feature.apps

import com.modlab.sandbox.core.common.DispatcherProvider
import com.modlab.sandbox.core.error.AppError
import com.modlab.sandbox.core.error.AppResult
import com.modlab.sandbox.core.error.ModLabError
import com.modlab.sandbox.engine.api.EngineDiagnosticsProvider
import com.modlab.sandbox.engine.api.SandboxAppController
import com.modlab.sandbox.feature.apps.components.SafBackupBridge
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Backup & restore coroutine collaborator extracted from [AppsViewModel] to keep the ViewModel lean.
 */
internal class AppsBackupCoordinator(
    private val sandboxAppController: SandboxAppController,
    private val diagnosticsProvider: EngineDiagnosticsProvider? = null,
    private val dispatchers: DispatcherProvider,
    private val scope: CoroutineScope,
    private val uiState: MutableStateFlow<AppsUiState>,
    private val onInfo: (String) -> Unit,
    private val onError: (ModLabError) -> Unit,
) {
    fun handleEvent(event: AppsUiEvent): Boolean {
        when (event) {
            is AppsUiEvent.ExportAppData -> exportAppData(event)
            is AppsUiEvent.RestoreAppData -> restoreAppData(event)
            is AppsUiEvent.ExportLaunchCrashLog -> exportLaunchCrashLog(event)
            else -> return false
        }
        return true
    }

    fun exportAppData(event: AppsUiEvent.ExportAppData) {
        if (uiState.value.backupProgress != null) return
        scope.launch(dispatchers.main) {
            uiState.update { it.copy(backupProgress = BackupProgressState(event.app, isRestore = false)) }
            val result = withContext(dispatchers.io) {
                val exportRes = sandboxAppController.exportAppDataBackup(
                    packageName = event.app.packageName,
                    userId = event.app.userId,
                    outputZipPath = event.outputZipPath,
                    onProgress = ::updateBackupProgress,
                )
                if (exportRes is AppResult.Success && event.onArchiveReady != null) {
                    when (val commitRes = event.onArchiveReady.invoke()) {
                        is AppResult.Failure -> commitRes
                        is AppResult.Success -> exportRes
                    }
                } else {
                    exportRes
                }
            }
            uiState.update { it.copy(backupProgress = null) }
            when (result) {
                is AppResult.Success -> {
                    val s = result.data
                    val sizeLabel = SafBackupBridge.formatByteSize(s.totalBytes)
                    onInfo("已备份 ${event.app.displayTitle}（${s.fileCount} 个文件，$sizeLabel）")
                }

                is AppResult.Failure -> onError(result.error)
            }
        }
    }

    fun restoreAppData(event: AppsUiEvent.RestoreAppData) {
        if (uiState.value.backupProgress != null) return
        scope.launch(dispatchers.main) {
            uiState.update {
                it.copy(
                    pendingRestoreConfirmApp = null,
                    backupProgress = BackupProgressState(event.app, isRestore = true),
                )
            }
            val result = withContext(dispatchers.io) {
                try {
                    sandboxAppController.restoreAppDataBackup(
                        packageName = event.app.packageName,
                        userId = event.app.userId,
                        inputZipPath = event.inputZipPath,
                        onProgress = ::updateBackupProgress,
                    )
                } finally {
                    if (event.deleteAfterRestore) {
                        File(event.inputZipPath).delete()
                    }
                }
            }
            uiState.update { it.copy(backupProgress = null) }
            when (result) {
                is AppResult.Success -> onInfo("已恢复 ${event.app.displayTitle}（${result.data.restoredFileCount} 个文件）")
                is AppResult.Failure -> onError(result.error)
            }
        }
    }

    fun exportLaunchCrashLog(event: AppsUiEvent.ExportLaunchCrashLog) {
        val provider = diagnosticsProvider
        if (provider == null) {
            onError(
                AppError.Unexpected(
                    cause = IllegalStateException("EngineDiagnosticsProvider unavailable"),
                    code = "APP_UNEXP_CRASH_LOG_UNAVAILABLE",
                    message = "诊断日志服务尚未就绪",
                ),
            )
            return
        }
        scope.launch(dispatchers.main) {
            val result = withContext(dispatchers.io) {
                when (val report = provider.exportLaunchCrashReport(event.app.packageName, event.app.userId)) {
                    is AppResult.Failure -> report
                    is AppResult.Success -> event.onReportReady(report.data)
                }
            }
            when (result) {
                is AppResult.Success -> onInfo("已导出 ${event.app.displayTitle} 启动/闪退日志")
                is AppResult.Failure -> onError(result.error)
            }
        }
    }

    private fun updateBackupProgress(progress: Float) {
        uiState.update { state ->
            state.copy(backupProgress = state.backupProgress?.copy(progress = progress))
        }
    }
}
