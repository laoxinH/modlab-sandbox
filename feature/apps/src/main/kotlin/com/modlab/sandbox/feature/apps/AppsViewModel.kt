package com.modlab.sandbox.feature.apps

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.modlab.sandbox.core.common.DispatcherProvider
import com.modlab.sandbox.core.data.repository.UserPreferencesRepository
import com.modlab.sandbox.core.error.AppError
import com.modlab.sandbox.core.error.AppResult
import com.modlab.sandbox.core.error.EngineError
import com.modlab.sandbox.core.error.ModLabError
import com.modlab.sandbox.core.model.VirtualApp
import com.modlab.sandbox.engine.api.SandboxAppController
import com.modlab.sandbox.engine.api.XposedModuleController
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject

@HiltViewModel
class AppsViewModel private constructor(
    private val sandboxAppController: SandboxAppController,
    private val userPreferencesRepository: UserPreferencesRepository,
    private val dispatchers: DispatcherProvider,
    private val modulePackagesFlow: Flow<Set<String>>,
) : ViewModel() {
    @Inject
    constructor(
        sandboxAppController: SandboxAppController,
        userPreferencesRepository: UserPreferencesRepository,
        moduleController: XposedModuleController,
        dispatchers: DispatcherProvider,
    ) : this(
        sandboxAppController = sandboxAppController,
        userPreferencesRepository = userPreferencesRepository,
        dispatchers = dispatchers,
        modulePackagesFlow = moduleController.observeModules().map { list ->
            list.mapTo(linkedSetOf()) { it.packageName }
        },
    )

    internal constructor(
        sandboxAppController: SandboxAppController,
        userPreferencesRepository: UserPreferencesRepository,
        dispatchers: DispatcherProvider,
    ) : this(sandboxAppController, userPreferencesRepository, dispatchers, emptyFlow())
    private val mutableUiState = MutableStateFlow(AppsUiState())
    val uiState: StateFlow<AppsUiState> = mutableUiState.asStateFlow()

    private val backupCoordinator = AppsBackupCoordinator(
        sandboxAppController = sandboxAppController,
        dispatchers = dispatchers,
        scope = viewModelScope,
        uiState = mutableUiState,
        onInfo = ::showInfo,
        onError = ::recordError,
    )

    private val storageCoordinator = AppsStorageCoordinator(
        sandboxAppController = sandboxAppController,
        dispatchers = dispatchers,
        scope = viewModelScope,
        uiState = mutableUiState,
        onInfo = ::showInfo,
        onError = ::recordError,
    )

    init {
        observeInstalledApps()
        observeIconBadgePolicy()
        observeModulePackages()
    }

    private fun observeModulePackages() {
        viewModelScope.launch(dispatchers.main) {
            modulePackagesFlow
                .flowOn(dispatchers.io)
                .catch { /* keep empty module set */ }
                .collect { pkgs -> mutableUiState.update { it.copy(xposedModulePackages = pkgs) } }
        }
    }

    fun onEvent(event: AppsUiEvent) {
        if (event is AppsUiEvent.StorageEvent) {
            storageCoordinator.handleEvent(event)
            return
        }
        if (handleImportEvent(event) || handleCloneAndBackupEvent(event) || handleFilterAndFeedbackEvent(event)) return
        when (event) {
            is AppsUiEvent.LaunchApp -> launchApp(event.packageName, event.userId)
            is AppsUiEvent.ForceStopApp -> forceStopApp(event.packageName, event.userId)
            is AppsUiEvent.RequestUninstall -> mutableUiState.update { it.copy(pendingUninstallApp = event.app) }
            AppsUiEvent.CancelUninstall -> mutableUiState.update { it.copy(pendingUninstallApp = null) }
            AppsUiEvent.ConfirmUninstall -> confirmUninstall()
            else -> Unit
        }
    }

    private fun handleFilterAndFeedbackEvent(event: AppsUiEvent): Boolean {
        when (event) {
            is AppsUiEvent.SelectFilter -> mutableUiState.update { it.copy(filter = event.filter) }
            is AppsUiEvent.UpdateSearchQuery -> mutableUiState.update { it.copy(searchQuery = event.query) }
            is AppsUiEvent.ToggleShowModulesInAppList -> toggleShowModulesInAppList(event.show)
            AppsUiEvent.DismissErrorBanner -> mutableUiState.update { it.copy(bannerError = null) }
            AppsUiEvent.DismissSnackbar -> mutableUiState.update { it.copy(snackbar = null) }
            else -> return false
        }
        return true
    }

    private fun toggleShowModulesInAppList(show: Boolean) {
        mutableUiState.update { it.copy(showModulesInAppList = show) }
        viewModelScope.launch(dispatchers.main) {
            val result = withContext(dispatchers.io) {
                userPreferencesRepository.setShowModulesInAppList(show)
            }
            if (result is AppResult.Failure) {
                recordError(result.error)
            }
        }
    }

    private fun handleCloneAndBackupEvent(event: AppsUiEvent): Boolean {
        when (event) {
            is AppsUiEvent.RequestCreateClone -> mutableUiState.update { it.copy(pendingCloneSourceApp = event.app) }

            AppsUiEvent.CancelCreateClone -> mutableUiState.update { it.copy(pendingCloneSourceApp = null) }

            is AppsUiEvent.ConfirmCreateClone -> confirmCreateClone(event.displayAlias)

            is AppsUiEvent.RequestRenameApp -> mutableUiState.update { it.copy(pendingRenameApp = event.app) }

            AppsUiEvent.CancelRenameApp -> mutableUiState.update { it.copy(pendingRenameApp = null) }

            is AppsUiEvent.ConfirmRenameApp -> confirmRenameApp(event.displayAlias)

            is AppsUiEvent.RequestRestoreBackup -> mutableUiState.update {
                it.copy(pendingRestoreConfirmApp = event.app)
            }

            AppsUiEvent.CancelRestoreBackup -> mutableUiState.update { it.copy(pendingRestoreConfirmApp = null) }

            is AppsUiEvent.ExportAppData -> backupCoordinator.exportAppData(event)

            is AppsUiEvent.RestoreAppData -> backupCoordinator.restoreAppData(event)

            else -> return false
        }
        return true
    }

    private fun handleImportEvent(event: AppsUiEvent): Boolean {
        when (event) {
            AppsUiEvent.OpenImportSourceChooser -> mutableUiState.update { it.copy(isImportSourceSheetOpen = true) }
            AppsUiEvent.DismissImportSourceChooser -> mutableUiState.update { it.copy(isImportSourceSheetOpen = false) }
            AppsUiEvent.OpenHostAppPicker -> openHostAppPicker()
            AppsUiEvent.DismissHostAppPicker -> dismissHostAppPicker()
            is AppsUiEvent.UpdateHostSearchQuery -> updateHostSearchQuery(event.query)
            is AppsUiEvent.ToggleIncludeSystemApps -> toggleIncludeSystemApps(event.include)
            is AppsUiEvent.ImportHostPackage -> importHostPackage(event.packageName)
            is AppsUiEvent.ImportApkPath -> importApk(event.apkPath)
            is AppsUiEvent.ImportFailed -> recordError(event.error)
            else -> return false
        }
        return true
    }

    private fun observeIconBadgePolicy() {
        viewModelScope.launch(dispatchers.main) {
            userPreferencesRepository
                .observePreferences()
                .flowOn(dispatchers.io)
                .collect { result ->
                    if (result is AppResult.Success) {
                        mutableUiState.update {
                            it.copy(
                                iconBadgePolicy = result.data.iconBadgePolicy,
                                showModulesInAppList = result.data.showModulesInAppList,
                            )
                        }
                    }
                }
        }
    }

    private fun observeInstalledApps() {
        viewModelScope.launch(dispatchers.main) {
            sandboxAppController
                .observeAllInstalledApps()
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
                    val installedPackages = apps.map { it.packageName }.toSet()
                    mutableUiState.update { state ->
                        state.copy(
                            isLoading = false,
                            apps = apps.sortedWith(
                                compareByDescending<VirtualApp> { it.isRunning }
                                    .thenBy { it.label.lowercase() }
                                    .thenBy { it.userId },
                            ),
                            hostPicker = state.hostPicker.copy(
                                apps = state.hostPicker.apps.map { hostApp ->
                                    hostApp.copy(isAlreadyInSandbox = hostApp.packageName in installedPackages)
                                },
                            ),
                        )
                    }
                }
        }
    }

    private fun openHostAppPicker() {
        val includeSystem = mutableUiState.value.hostPicker.includeSystemApps
        mutableUiState.update { state ->
            state.copy(
                isImportSourceSheetOpen = false,
                hostPicker = state.hostPicker.copy(isOpen = true, error = null),
            )
        }
        loadHostInstalledApps(includeSystem)
    }

    private fun dismissHostAppPicker() {
        mutableUiState.update { state ->
            state.copy(hostPicker = state.hostPicker.copy(isOpen = false, error = null))
        }
    }

    private fun updateHostSearchQuery(query: String) {
        mutableUiState.update { state ->
            state.copy(hostPicker = state.hostPicker.copy(searchQuery = query))
        }
    }

    private fun toggleIncludeSystemApps(include: Boolean) {
        mutableUiState.update { state ->
            state.copy(hostPicker = state.hostPicker.copy(includeSystemApps = include, error = null))
        }
        loadHostInstalledApps(include)
    }

    private fun loadHostInstalledApps(includeSystemApps: Boolean) {
        viewModelScope.launch(dispatchers.main) {
            mutableUiState.update { state ->
                state.copy(hostPicker = state.hostPicker.copy(isLoading = true, error = null))
            }
            val result = withContext(dispatchers.io) {
                sandboxAppController.listHostInstalledApps(includeSystemApps = includeSystemApps)
            }
            when (result) {
                is AppResult.Success -> mutableUiState.update { state ->
                    state.copy(
                        hostPicker = state.hostPicker.copy(
                            isLoading = false,
                            apps = result.data,
                            error = null,
                        ),
                    )
                }

                is AppResult.Failure -> {
                    mutableUiState.update { state ->
                        state.copy(hostPicker = state.hostPicker.copy(isLoading = false, error = result.error))
                    }
                    recordError(result.error)
                }
            }
        }
    }

    private fun importHostPackage(packageName: String) {
        if (mutableUiState.value.isImporting) return
        viewModelScope.launch(dispatchers.main) {
            mutableUiState.update { state ->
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
                mutableUiState.update { state ->
                    state.copy(
                        isImporting = false,
                        hostPicker = state.hostPicker.copy(
                            importingPackageName = null,
                            apps = state.hostPicker.apps.map { app ->
                                if (app.packageName == packageName) app.copy(isAlreadyInSandbox = true) else app
                            },
                        ),
                    )
                }
                showInfo("已导入 ${result.data.label}")
            }

            is AppResult.Failure -> {
                mutableUiState.update { state ->
                    state.copy(
                        isImporting = false,
                        hostPicker = state.hostPicker.copy(importingPackageName = null, error = result.error),
                    )
                }
                recordError(result.error)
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

    private fun launchApp(packageName: String, userId: Int) {
        runInstanceOperation(
            instanceKey = "$packageName:$userId",
            successMessage = "已启动应用",
            operation = { sandboxAppController.launchApp(packageName, userId) },
        )
    }

    private fun forceStopApp(packageName: String, userId: Int) {
        runInstanceOperation(
            instanceKey = "$packageName:$userId",
            successMessage = "已强行停止应用",
            operation = { sandboxAppController.forceStopApp(packageName, userId) },
        )
    }

    private fun confirmCreateClone(displayAlias: String?) {
        val source = mutableUiState.value.pendingCloneSourceApp ?: return
        mutableUiState.update { it.copy(pendingCloneSourceApp = null) }
        runInstanceResultOperation(
            instanceKey = source.instanceKey,
            operation = { sandboxAppController.createAppClone(source.packageName, source.userId, displayAlias) },
            onSuccess = { clone -> showInfo("已创建 ${clone.label}（${clone.displayAlias ?: "分身 ${clone.userId}"}）") },
        )
    }

    private fun confirmRenameApp(displayAlias: String?) {
        val target = mutableUiState.value.pendingRenameApp ?: return
        mutableUiState.update { it.copy(pendingRenameApp = null) }
        runInstanceResultOperation(
            instanceKey = target.instanceKey,
            operation = { sandboxAppController.renameApp(target.packageName, target.userId, displayAlias) },
            onSuccess = { renamed ->
                val msg = if (renamed.displayAlias.isNullOrBlank()) {
                    "已恢复默认名称：${renamed.label}"
                } else {
                    "已重命名为：${renamed.displayTitle}"
                }
                showInfo(msg)
            },
        )
    }

    private fun confirmUninstall() {
        val target = mutableUiState.value.pendingUninstallApp ?: return
        mutableUiState.update { it.copy(pendingUninstallApp = null) }
        runInstanceOperation(
            instanceKey = target.instanceKey,
            successMessage = "已卸载 ${target.label}",
            operation = { sandboxAppController.uninstallApp(target.packageName, target.userId) },
        )
    }

    private fun runInstanceOperation(
        instanceKey: String,
        successMessage: String,
        operation: suspend () -> AppResult<Unit>,
    ) = runInstanceResultOperation(instanceKey, operation) { showInfo(successMessage) }

    private fun <T> runInstanceResultOperation(
        instanceKey: String,
        operation: suspend () -> AppResult<T>,
        onSuccess: (T) -> Unit,
    ) {
        if (instanceKey in mutableUiState.value.busyInstances) return
        viewModelScope.launch(dispatchers.main) {
            mutableUiState.update { it.copy(busyInstances = it.busyInstances + instanceKey) }
            val result = withContext(dispatchers.io) { operation() }
            mutableUiState.update { it.copy(busyInstances = it.busyInstances - instanceKey) }
            when (result) {
                is AppResult.Success -> onSuccess(result.data)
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
