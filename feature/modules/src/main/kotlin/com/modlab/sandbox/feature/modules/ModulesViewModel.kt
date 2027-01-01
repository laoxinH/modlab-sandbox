package com.modlab.sandbox.feature.modules

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.modlab.sandbox.core.common.DispatcherProvider
import com.modlab.sandbox.core.data.preferences.UserPreferences
import com.modlab.sandbox.core.data.repository.UserPreferencesRepository
import com.modlab.sandbox.core.data.repository.XposedModuleRepository
import com.modlab.sandbox.core.error.AppError
import com.modlab.sandbox.core.error.AppResult
import com.modlab.sandbox.core.error.EngineError
import com.modlab.sandbox.core.error.ModLabError
import com.modlab.sandbox.core.model.ModuleHostingMode
import com.modlab.sandbox.core.model.ModuleSource
import com.modlab.sandbox.core.model.VirtualApp
import com.modlab.sandbox.core.model.XposedModule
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
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject

@HiltViewModel
class ModulesViewModel private constructor(
    private val moduleController: XposedModuleController,
    private val appController: SandboxAppController,
    private val moduleRepository: XposedModuleRepository,
    private val dispatchers: DispatcherProvider,
    private val preferencesFlow: Flow<AppResult<UserPreferences>>,
    private val clock: () -> Long,
) : ViewModel() {
    @Inject
    constructor(
        moduleController: XposedModuleController,
        appController: SandboxAppController,
        moduleRepository: XposedModuleRepository,
        dispatchers: DispatcherProvider,
        preferencesRepository: UserPreferencesRepository,
    ) : this(
        moduleController = moduleController,
        appController = appController,
        moduleRepository = moduleRepository,
        dispatchers = dispatchers,
        preferencesFlow = preferencesRepository.observePreferences(),
        clock = System::currentTimeMillis,
    )

    internal constructor(
        moduleController: XposedModuleController,
        appController: SandboxAppController,
        moduleRepository: XposedModuleRepository,
        dispatchers: DispatcherProvider,
        clock: () -> Long = System::currentTimeMillis,
    ) : this(moduleController, appController, moduleRepository, dispatchers, emptyFlow(), clock)

    private val mutableUiState = MutableStateFlow(ModulesUiState())
    val uiState: StateFlow<ModulesUiState> = mutableUiState.asStateFlow()

    private var lastResumeSyncAtMs: Long = Long.MIN_VALUE

    private val scopeCoordinator = ModulesScopeCoordinator(
        moduleController = moduleController,
        moduleRepository = moduleRepository,
        dispatchers = dispatchers,
        scope = viewModelScope,
        uiState = mutableUiState,
        onError = ::recordError,
    )

    private val compatCoordinator = ModulesCompatCoordinator(
        moduleController = moduleController,
        appController = appController,
        dispatchers = dispatchers,
        scope = viewModelScope,
        uiState = mutableUiState,
        onInfo = ::showInfo,
        onError = ::recordError,
    )

    init {
        observeModules()
        observeDiscoveryFailures()
        observeInstalledApps()
        observeIconBadgePolicy()
    }

    fun onEvent(event: ModulesUiEvent) {
        when (event) {
            ModulesUiEvent.RefreshHostModules -> refreshHostModules(silent = false)
            ModulesUiEvent.SilentResumeSyncHostModules -> syncHostModulesOnResume()
            is ModulesUiEvent.ImportLocalModulePath -> importLocalModule(event.apkPath)
            is ModulesUiEvent.ImportFailed -> recordError(event.error)
            is ModulesUiEvent.ToggleModuleEnabled -> toggleModuleEnabled(event.packageName, event.enabled)
            is ModulesUiEvent.ImportModuleToSandbox -> importModuleToSandbox(event.module)
            is ModulesUiEvent.RemoveModuleFromSandbox -> removeModuleFromSandbox(event.module)
            is ModulesUiEvent.ScopeEvent -> scopeCoordinator.handleScopeEvent(event)
            is ModulesUiEvent.CompatEvent -> compatCoordinator.handleCompatEvent(event)
            else -> handleUiFeedbackEvent(event)
        }
    }

    private fun handleUiFeedbackEvent(event: ModulesUiEvent) {
        when (event) {
            is ModulesUiEvent.SelectSourceFilter -> mutableUiState.update {
                it.copy(sourceFilter = event.filter, pinnedInCurrentStatusFilter = emptySet())
            }

            is ModulesUiEvent.SelectStatusFilter -> mutableUiState.update {
                it.copy(statusFilter = event.filter, pinnedInCurrentStatusFilter = emptySet())
            }

            is ModulesUiEvent.UpdateSearchQuery -> mutableUiState.update {
                it.copy(searchQuery = event.query, pinnedInCurrentStatusFilter = emptySet())
            }

            is ModulesUiEvent.ShowInfoMessage -> showInfo(event.message)

            is ModulesUiEvent.InspectDiscoveryFailure -> mutableUiState.update {
                it.copy(inspectedFailure = event.failure)
            }

            ModulesUiEvent.DismissDiscoveryFailureDialog -> mutableUiState.update { it.copy(inspectedFailure = null) }

            ModulesUiEvent.DismissErrorBanner -> mutableUiState.update { it.copy(bannerError = null) }

            ModulesUiEvent.DismissSnackbar -> mutableUiState.update { it.copy(snackbar = null) }

            else -> Unit
        }
    }

    private fun observeIconBadgePolicy() {
        viewModelScope.launch(dispatchers.main) {
            preferencesFlow
                .flowOn(dispatchers.io)
                .catch { /* keep default IconBadgePolicy */ }
                .collect { result ->
                    if (result is AppResult.Success) {
                        mutableUiState.update { it.copy(iconBadgePolicy = result.data.iconBadgePolicy) }
                    }
                }
        }
    }

    private fun observeDiscoveryFailures() {
        viewModelScope.launch(dispatchers.main) {
            moduleController.discoveryFailures.collect { failures ->
                mutableUiState.update { it.copy(discoveryFailures = failures) }
            }
        }
    }

    private fun observeModules() {
        viewModelScope.launch(dispatchers.main) {
            moduleController
                .observeModules()
                .flowOn(dispatchers.io)
                .catch { cause ->
                    mutableUiState.update { state ->
                        state.copy(
                            isLoading = false,
                            snackbar = ModulesSnackbar.RecoverableError(
                                AppError.Unexpected(
                                    cause = cause,
                                    code = CODE_OBSERVE_MODULES_FAILED,
                                    message = cause.message ?: "无法读取 Xposed 模块列表",
                                ),
                            ),
                        )
                    }
                }
                .collect { modules ->
                    val sorted = modules.sortedWith(
                        compareBy<XposedModule> { it.name.lowercase() }
                            .thenBy { it.packageName },
                    )
                    mutableUiState.update { state ->
                        state.copy(isLoading = false, modules = sorted)
                    }
                    scopeCoordinator.hydrateScopeCounts(sorted)
                }
        }
    }

    private fun observeInstalledApps() {
        viewModelScope.launch(dispatchers.main) {
            appController
                .observeAllInstalledApps()
                .flowOn(dispatchers.io)
                .catch { cause ->
                    recordError(
                        AppError.Unexpected(
                            cause = cause,
                            code = CODE_OBSERVE_TARGETS_FAILED,
                            message = cause.message ?: "无法读取沙盒目标应用列表",
                        ),
                    )
                }
                .collect { apps ->
                    mutableUiState.update { state ->
                        state.copy(
                            installedApps = apps.sortedWith(
                                compareBy<VirtualApp> { it.label.lowercase() }
                                    .thenBy { it.packageName }
                                    .thenBy { it.userId },
                            ),
                        )
                    }
                }
        }
    }

    private fun syncHostModulesOnResume() {
        if (mutableUiState.value.isRefreshingHost) return
        val now = clock()
        if (lastResumeSyncAtMs != Long.MIN_VALUE && now - lastResumeSyncAtMs < RESUME_SYNC_DEBOUNCE_MS) return
        lastResumeSyncAtMs = now
        refreshHostModules(silent = true)
    }

    private fun refreshHostModules(silent: Boolean) {
        if (mutableUiState.value.isRefreshingHost) return
        viewModelScope.launch(dispatchers.main) {
            mutableUiState.update {
                it.copy(
                    isRefreshingHost = true,
                    pinnedInCurrentStatusFilter = if (silent) it.pinnedInCurrentStatusFilter else emptySet(),
                )
            }
            val result = withContext(dispatchers.io) { moduleController.refreshHostModules() }
            mutableUiState.update { it.copy(isRefreshingHost = false) }
            when (result) {
                is AppResult.Success -> if (!silent) {
                    val failureCount = moduleController.discoveryFailures.value.size
                    val suffix = if (failureCount > 0) "，$failureCount 个解析异常" else ""
                    showInfo("已扫描本机模块 (${result.data.size} 个$suffix)")
                }

                is AppResult.Failure -> if (!silent) {
                    recordError(result.error)
                }
            }
        }
    }

    private fun importLocalModule(apkPath: String) {
        if (mutableUiState.value.isImporting) return
        viewModelScope.launch(dispatchers.main) {
            mutableUiState.update { it.copy(isImporting = true) }
            val result = withContext(dispatchers.io) { moduleController.importLocalModule(apkPath) }
            when (result) {
                is AppResult.Success -> {
                    val msg = compatCoordinator.routeImportedLocalModule(result.data)
                    mutableUiState.update { it.copy(isImporting = false) }
                    showInfo(msg)
                }

                is AppResult.Failure -> {
                    mutableUiState.update { it.copy(isImporting = false) }
                    recordError(result.error)
                }
            }
        }
    }

    suspend fun deliverHostXposedServiceBinder(modulePackageName: String): Boolean = when (
        val result = withContext(dispatchers.io) {
            moduleController.deliverHostXposedServiceBinder(modulePackageName)
        }
    ) {
        is AppResult.Success -> result.data
        is AppResult.Failure -> false
    }

    private fun toggleModuleEnabled(packageName: String, enabled: Boolean) {
        if (packageName in mutableUiState.value.busyModules) return
        val wasPinned = packageName in mutableUiState.value.pinnedInCurrentStatusFilter
        viewModelScope.launch(dispatchers.main) {
            mutableUiState.update {
                it.copy(
                    busyModules = it.busyModules + packageName,
                    pinnedInCurrentStatusFilter = it.pinnedInCurrentStatusFilter + packageName,
                )
            }
            val result = withContext(dispatchers.io) {
                moduleController.setModuleEnabled(packageName, enabled)
            }
            mutableUiState.update { state ->
                val nextPinned = if (result is AppResult.Failure && !wasPinned) {
                    state.pinnedInCurrentStatusFilter - packageName
                } else {
                    state.pinnedInCurrentStatusFilter
                }
                state.copy(
                    busyModules = state.busyModules - packageName,
                    pinnedInCurrentStatusFilter = nextPinned,
                )
            }
            when (result) {
                is AppResult.Success -> showInfo(if (enabled) "已启用模块" else "已停用模块")
                is AppResult.Failure -> recordError(result.error)
            }
        }
    }

    private fun importModuleToSandbox(module: XposedModule) {
        if (module.packageName in mutableUiState.value.busyModules) return
        viewModelScope.launch(dispatchers.main) {
            mutableUiState.update { it.copy(busyModules = it.busyModules + module.packageName) }
            val result = withContext(dispatchers.io) {
                if (module.source == ModuleSource.HOST_INSTALLED) {
                    appController.installFromHostPackage(module.packageName, VirtualApp.DEFAULT_USER_ID)
                } else {
                    appController.installFromApkPath(module.apkPath, VirtualApp.DEFAULT_USER_ID)
                }
            }
            mutableUiState.update { it.copy(busyModules = it.busyModules - module.packageName) }
            when (result) {
                is AppResult.Success -> showInfo("已将「${module.name}」导入沙盒，点击「管理页」可在沙盒内激活配置")
                is AppResult.Failure -> recordError(result.error)
            }
        }
    }

    private fun removeModuleFromSandbox(module: XposedModule) {
        if (module.packageName in mutableUiState.value.busyModules) return
        viewModelScope.launch(dispatchers.main) {
            mutableUiState.update { it.copy(busyModules = it.busyModules + module.packageName) }
            val result = withContext(dispatchers.io) {
                if (module.isSandboxSameUidHosted) {
                    moduleController.updateModuleCompatOptions(
                        packageName = module.packageName,
                        hostingMode = ModuleHostingMode.HOST_DIRECT,
                        advertiseSystemCapCompat = module.advertiseSystemCapCompat,
                    )
                }
                appController.uninstallApp(module.packageName, VirtualApp.DEFAULT_USER_ID)
            }
            mutableUiState.update { it.copy(busyModules = it.busyModules - module.packageName) }
            when (result) {
                is AppResult.Success -> showInfo("已移除「${module.name}」的沙盒副本")
                is AppResult.Failure -> recordError(result.error)
            }
        }
    }

    private fun showInfo(message: String) {
        mutableUiState.update { it.copy(snackbar = ModulesSnackbar.Info(message)) }
    }

    private fun recordError(error: ModLabError) {
        mutableUiState.update { state ->
            if (isSevereEngineError(error)) {
                state.copy(bannerError = error)
            } else {
                state.copy(snackbar = ModulesSnackbar.RecoverableError(error))
            }
        }
    }

    private fun isSevereEngineError(error: ModLabError): Boolean = when (error) {
        is EngineError.Xposed,
        is EngineError.Binder,
        is EngineError.NativeIo,
        is EngineError.Process,
        -> true

        is EngineError.Package,
        is AppError,
        -> false
    }

    companion object {
        const val CODE_OBSERVE_MODULES_FAILED = "APP_UNEXP_MOD_001"
        const val CODE_OBSERVE_TARGETS_FAILED = "APP_UNEXP_MOD_002"
        const val RESUME_SYNC_DEBOUNCE_MS = 3_000L
    }
}
