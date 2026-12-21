package com.modlab.sandbox.feature.apps

import com.modlab.sandbox.core.common.DispatcherProvider
import com.modlab.sandbox.core.error.AppResult
import com.modlab.sandbox.core.error.ModLabError
import com.modlab.sandbox.core.model.VirtualApp
import com.modlab.sandbox.engine.api.SandboxAppController
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal class AppsImportCoordinator(
    private val sandboxAppController: SandboxAppController,
    private val dispatchers: DispatcherProvider,
    private val scope: CoroutineScope,
    private val uiState: MutableStateFlow<AppsUiState>,
    private val onInfo: (String) -> Unit,
    private val onError: (ModLabError) -> Unit,
) {
    fun handleEvent(event: AppsUiEvent): Boolean {
        when (event) {
            AppsUiEvent.OpenImportSourceChooser -> uiState.update { it.copy(isImportSourceSheetOpen = true) }
            AppsUiEvent.DismissImportSourceChooser -> uiState.update { it.copy(isImportSourceSheetOpen = false) }
            AppsUiEvent.OpenHostAppPicker -> openHostAppPicker()
            AppsUiEvent.DismissHostAppPicker -> dismissHostAppPicker()
            is AppsUiEvent.UpdateHostSearchQuery -> updateHostSearchQuery(event.query)
            is AppsUiEvent.ToggleIncludeSystemApps -> toggleIncludeSystemApps(event.include)
            is AppsUiEvent.ImportHostPackage -> importHostPackage(event.packageName)
            is AppsUiEvent.ImportApkPath -> importApk(event.apkPath)
            is AppsUiEvent.ImportFailed -> onError(event.error)
            else -> return false
        }
        return true
    }

    private fun openHostAppPicker() {
        val includeSystem = uiState.value.hostPicker.includeSystemApps
        uiState.update { state ->
            state.copy(
                isImportSourceSheetOpen = false,
                hostPicker = state.hostPicker.copy(isOpen = true, error = null),
            )
        }
        loadHostInstalledApps(includeSystem)
    }

    private fun dismissHostAppPicker() {
        uiState.update { state ->
            state.copy(hostPicker = state.hostPicker.copy(isOpen = false, error = null))
        }
    }

    private fun updateHostSearchQuery(query: String) {
        uiState.update { state ->
            state.copy(hostPicker = state.hostPicker.copy(searchQuery = query))
        }
    }

    private fun toggleIncludeSystemApps(include: Boolean) {
        uiState.update { state ->
            state.copy(hostPicker = state.hostPicker.copy(includeSystemApps = include, error = null))
        }
        loadHostInstalledApps(include)
    }

    private fun loadHostInstalledApps(includeSystemApps: Boolean) {
        scope.launch(dispatchers.main) {
            uiState.update { state ->
                state.copy(hostPicker = state.hostPicker.copy(isLoading = true, error = null))
            }
            val result = withContext(dispatchers.io) {
                sandboxAppController.listHostInstalledApps(includeSystemApps = includeSystemApps)
            }
            when (result) {
                is AppResult.Success -> uiState.update { state ->
                    state.copy(
                        hostPicker = state.hostPicker.copy(
                            isLoading = false,
                            apps = result.data,
                            error = null,
                        ),
                    )
                }

                is AppResult.Failure -> {
                    uiState.update { state ->
                        state.copy(hostPicker = state.hostPicker.copy(isLoading = false, error = result.error))
                    }
                    onError(result.error)
                }
            }
        }
    }

    private fun importHostPackage(packageName: String) {
        if (uiState.value.isImporting) return
        scope.launch(dispatchers.main) {
            uiState.update { state ->
                state.copy(
                    isImporting = true,
                    hostPicker = state.hostPicker.copy(importingPackageName = packageName, error = null),
                )
            }
            val result = withContext(dispatchers.io) {
                sandboxAppController.installFromHostPackage(packageName)
            }
            handleHostImportResult(packageName, result)
        }
    }

    private fun handleHostImportResult(packageName: String, result: AppResult<VirtualApp>) {
        when (result) {
            is AppResult.Success -> {
                uiState.update { state ->
                    state.copy(
                        isImporting = false,
                        hostPicker = state.hostPicker.copy(
                            importingPackageName = null,
                            apps = state.hostPicker.apps.map { app ->
                                if (app.packageName == packageName) {
                                    app.copy(isAlreadyInSandbox = true, sandboxVersionCode = app.versionCode)
                                } else {
                                    app
                                }
                            },
                        ),
                    )
                }
                onInfo("已导入 ${result.data.label}")
            }

            is AppResult.Failure -> {
                uiState.update { state ->
                    state.copy(
                        isImporting = false,
                        hostPicker = state.hostPicker.copy(importingPackageName = null, error = result.error),
                    )
                }
                onError(result.error)
            }
        }
    }

    private fun importApk(apkPath: String) {
        if (uiState.value.isImporting) return
        scope.launch(dispatchers.main) {
            uiState.update { it.copy(isImporting = true) }
            val result = withContext(dispatchers.io) {
                sandboxAppController.installFromApkPath(apkPath)
            }
            uiState.update { it.copy(isImporting = false) }
            when (result) {
                is AppResult.Success -> onInfo("已导入 ${result.data.label}")
                is AppResult.Failure -> onError(result.error)
            }
        }
    }
}
