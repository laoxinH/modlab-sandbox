package com.modlab.sandbox.feature.apps

import com.modlab.sandbox.core.common.DispatcherProvider
import com.modlab.sandbox.core.error.AppResult
import com.modlab.sandbox.core.error.ModLabError
import com.modlab.sandbox.core.model.VirtualApp
import com.modlab.sandbox.engine.api.SandboxAppController
import com.modlab.sandbox.feature.apps.components.SafBackupBridge
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Storage inspection and cache/data cleanup collaborator extracted from [AppsViewModel].
 */
internal class AppsStorageCoordinator(
    private val sandboxAppController: SandboxAppController,
    private val dispatchers: DispatcherProvider,
    private val scope: CoroutineScope,
    private val uiState: MutableStateFlow<AppsUiState>,
    private val onInfo: (String) -> Unit,
    private val onError: (ModLabError) -> Unit,
) {
    fun handleEvent(event: AppsUiEvent.StorageEvent) {
        when (event) {
            is AppsUiEvent.OpenStorageDialog -> openStorageDialog(event.app)

            AppsUiEvent.DismissStorageDialog -> uiState.update { it.copy(storageDialog = null) }

            AppsUiEvent.ClearAppCache -> clearAppCache()

            AppsUiEvent.RequestClearAppData -> uiState.update { state ->
                state.copy(storageDialog = state.storageDialog?.copy(confirmClearData = true, error = null))
            }

            AppsUiEvent.CancelClearAppData -> uiState.update { state ->
                state.copy(storageDialog = state.storageDialog?.copy(confirmClearData = false))
            }

            AppsUiEvent.ConfirmClearAppData -> confirmClearAppData()
        }
    }

    private fun openStorageDialog(app: VirtualApp) {
        uiState.update { it.copy(storageDialog = AppStorageDialogState(app = app, isLoading = true)) }
        scope.launch(dispatchers.main) {
            val result = withContext(dispatchers.io) {
                sandboxAppController.getAppStorageStats(app.packageName, app.userId)
            }
            uiState.update { state ->
                val dialog = state.storageDialog ?: return@update state
                if (dialog.app.instanceKey != app.instanceKey) return@update state
                when (result) {
                    is AppResult.Success -> state.copy(
                        storageDialog = dialog.copy(isLoading = false, stats = result.data, error = null),
                    )

                    is AppResult.Failure -> state.copy(
                        storageDialog = dialog.copy(isLoading = false, error = result.error),
                    )
                }
            }
            if (result is AppResult.Failure) onError(result.error)
        }
    }

    private fun clearAppCache() {
        val current = uiState.value.storageDialog ?: return
        if (current.isBusy) return
        val app = current.app
        val beforeCache = current.stats?.cacheBytes ?: 0L
        scope.launch(dispatchers.main) {
            uiState.update { state ->
                state.copy(storageDialog = state.storageDialog?.copy(isClearingCache = true, error = null))
            }
            val result = withContext(dispatchers.io) {
                sandboxAppController.clearAppCache(app.packageName, app.userId)
            }
            when (result) {
                is AppResult.Success -> {
                    uiState.update { state ->
                        val dialog = state.storageDialog?.takeIf { it.app.instanceKey == app.instanceKey }
                        state.copy(
                            storageDialog = dialog?.copy(isClearingCache = false, stats = result.data, error = null),
                        )
                    }
                    val freed = (beforeCache - result.data.cacheBytes).coerceAtLeast(0L)
                    val label = SafBackupBridge.formatByteSize(freed)
                    onInfo("已清理 ${app.displayTitle} 缓存（释放 $label）")
                }

                is AppResult.Failure -> {
                    uiState.update { state ->
                        state.copy(
                            storageDialog = state.storageDialog?.copy(isClearingCache = false, error = result.error),
                        )
                    }
                    onError(result.error)
                }
            }
        }
    }

    private fun confirmClearAppData() {
        val current = uiState.value.storageDialog ?: return
        if (current.isBusy) return
        val app = current.app
        scope.launch(dispatchers.main) {
            uiState.update { state ->
                state.copy(
                    storageDialog = state.storageDialog?.copy(
                        isClearingData = true,
                        confirmClearData = false,
                        error = null,
                    ),
                )
            }
            val result = withContext(dispatchers.io) {
                sandboxAppController.clearAppData(app.packageName, app.userId)
            }
            when (result) {
                is AppResult.Success -> {
                    uiState.update { state ->
                        val dialog = state.storageDialog?.takeIf { it.app.instanceKey == app.instanceKey }
                        state.copy(
                            storageDialog = dialog?.copy(isClearingData = false, stats = result.data, error = null),
                        )
                    }
                    onInfo("已清除 ${app.displayTitle} 的沙盒数据")
                }

                is AppResult.Failure -> {
                    uiState.update { state ->
                        state.copy(
                            storageDialog = state.storageDialog?.copy(isClearingData = false, error = result.error),
                        )
                    }
                    onError(result.error)
                }
            }
        }
    }
}
