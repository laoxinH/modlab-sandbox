package com.modlab.sandbox.feature.apps

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.modlab.sandbox.core.common.DispatcherProvider
import com.modlab.sandbox.core.error.AppError
import com.modlab.sandbox.core.error.AppResult
import com.modlab.sandbox.core.error.EngineError
import com.modlab.sandbox.core.error.ModLabError
import com.modlab.sandbox.core.model.VirtualApp
import com.modlab.sandbox.engine.api.SandboxAppController
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject

@HiltViewModel
class AppsViewModel @Inject constructor(
    private val sandboxAppController: SandboxAppController,
    private val dispatchers: DispatcherProvider,
) : ViewModel() {
    private val mutableUiState = MutableStateFlow(AppsUiState())
    val uiState: StateFlow<AppsUiState> = mutableUiState.asStateFlow()

    init {
        observeInstalledApps()
    }

    fun onEvent(event: AppsUiEvent) {
        when (event) {
            is AppsUiEvent.ImportApkPath -> importApk(event.apkPath)
            is AppsUiEvent.ImportFailed -> recordError(event.error)
            is AppsUiEvent.LaunchApp -> launchApp(event.packageName)
            is AppsUiEvent.ForceStopApp -> forceStopApp(event.packageName)
            is AppsUiEvent.RequestUninstall -> mutableUiState.update { it.copy(pendingUninstallApp = event.app) }
            AppsUiEvent.CancelUninstall -> mutableUiState.update { it.copy(pendingUninstallApp = null) }
            AppsUiEvent.ConfirmUninstall -> confirmUninstall()
            is AppsUiEvent.SelectFilter -> mutableUiState.update { it.copy(filter = event.filter) }
            AppsUiEvent.DismissErrorBanner -> mutableUiState.update { it.copy(bannerError = null) }
            AppsUiEvent.DismissSnackbar -> mutableUiState.update { it.copy(snackbar = null) }
        }
    }

    private fun observeInstalledApps() {
        viewModelScope.launch(dispatchers.main) {
            sandboxAppController
                .observeInstalledApps()
                .flowOn(dispatchers.io)
                .catch { cause ->
                    mutableUiState.update { state ->
                        state.copy(
                            isLoading = false,
                            snackbar = AppsSnackbar.RecoverableError(
                                AppError.Unexpected(
                                    cause = cause,
                                    code = CODE_OBSERVE_APPS_FAILED,
                                    message = cause.message ?: "无法读取沙盒应用列表",
                                ),
                            ),
                        )
                    }
                }
                .collect { apps ->
                    mutableUiState.update { state ->
                        state.copy(
                            isLoading = false,
                            apps = apps.sortedWith(
                                compareByDescending<VirtualApp> { it.isRunning }
                                    .thenBy { it.label.lowercase() },
                            ),
                        )
                    }
                }
        }
    }

    private fun importApk(apkPath: String) {
        if (mutableUiState.value.isImporting) return
        viewModelScope.launch(dispatchers.main) {
            mutableUiState.update { it.copy(isImporting = true) }
            val result = withContext(dispatchers.io) {
                sandboxAppController.installFromApkPath(apkPath)
            }
            mutableUiState.update { it.copy(isImporting = false) }
            when (result) {
                is AppResult.Success -> showInfo("已导入 ${result.data.label}")
                is AppResult.Failure -> recordError(result.error)
            }
        }
    }

    private fun launchApp(packageName: String) {
        runPackageOperation(
            packageName = packageName,
            successMessage = "已启动应用",
            operation = { sandboxAppController.launchApp(packageName) },
        )
    }

    private fun forceStopApp(packageName: String) {
        runPackageOperation(
            packageName = packageName,
            successMessage = "已强行停止应用",
            operation = { sandboxAppController.forceStopApp(packageName) },
        )
    }

    private fun confirmUninstall() {
        val target = mutableUiState.value.pendingUninstallApp ?: return
        mutableUiState.update { it.copy(pendingUninstallApp = null) }
        runPackageOperation(
            packageName = target.packageName,
            successMessage = "已卸载 ${target.label}",
            operation = { sandboxAppController.uninstallApp(target.packageName) },
        )
    }

    private fun runPackageOperation(
        packageName: String,
        successMessage: String,
        operation: suspend () -> AppResult<Unit>,
    ) {
        if (packageName in mutableUiState.value.busyPackages) return
        viewModelScope.launch(dispatchers.main) {
            mutableUiState.update { it.copy(busyPackages = it.busyPackages + packageName) }
            val result = withContext(dispatchers.io) { operation() }
            mutableUiState.update { it.copy(busyPackages = it.busyPackages - packageName) }
            when (result) {
                is AppResult.Success -> showInfo(successMessage)
                is AppResult.Failure -> recordError(result.error)
            }
        }
    }

    private fun showInfo(message: String) {
        mutableUiState.update { it.copy(snackbar = AppsSnackbar.Info(message)) }
    }

    private fun recordError(error: ModLabError) {
        mutableUiState.update { state ->
            if (isSevereEngineError(error)) {
                state.copy(bannerError = error)
            } else {
                state.copy(snackbar = AppsSnackbar.RecoverableError(error))
            }
        }
    }

    private fun isSevereEngineError(error: ModLabError): Boolean = when (error) {
        is EngineError.Binder,
        is EngineError.NativeIo,
        is EngineError.Xposed,
        is EngineError.Process,
        -> true

        is EngineError.Package,
        is AppError,
        -> false
    }

    companion object {
        const val CODE_OBSERVE_APPS_FAILED = "APP_UNEXP_APPS_001"
    }
}
