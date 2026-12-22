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
import com.modlab.sandbox.core.model.ModuleScope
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
import kotlinx.coroutines.flow.first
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
    )

    internal constructor(
        moduleController: XposedModuleController,
        appController: SandboxAppController,
        moduleRepository: XposedModuleRepository,
        dispatchers: DispatcherProvider,
    ) : this(moduleController, appController, moduleRepository, dispatchers, emptyFlow())

    private val mutableUiState = MutableStateFlow(ModulesUiState())
    val uiState: StateFlow<ModulesUiState> = mutableUiState.asStateFlow()

    private val cachedScopes = mutableMapOf<String, Set<ScopeTargetKey>>()

    init {
        observeModules()
        observeInstalledApps()
        observeIconBadgePolicy()
    }

    fun onEvent(event: ModulesUiEvent) {
        when (event) {
            ModulesUiEvent.RefreshHostModules -> refreshHostModules()
            is ModulesUiEvent.ImportLocalModulePath -> importLocalModule(event.apkPath)
            is ModulesUiEvent.ImportFailed -> recordError(event.error)
            is ModulesUiEvent.ToggleModuleEnabled -> toggleModuleEnabled(event.packageName, event.enabled)
            is ModulesUiEvent.ImportModuleToSandbox -> importModuleToSandbox(event.module)
            is ModulesUiEvent.RemoveModuleFromSandbox -> removeModuleFromSandbox(event.module)
            is ModulesUiEvent.ScopeEvent -> handleScopeEvent(event)
            else -> handleUiFeedbackEvent(event)
        }
    }

    private fun handleUiFeedbackEvent(event: ModulesUiEvent) {
        when (event) {
            is ModulesUiEvent.SelectSourceFilter -> mutableUiState.update { it.copy(sourceFilter = event.filter) }
            is ModulesUiEvent.UpdateSearchQuery -> mutableUiState.update { it.copy(searchQuery = event.query) }
            is ModulesUiEvent.ShowInfoMessage -> showInfo(event.message)
            ModulesUiEvent.DismissErrorBanner -> mutableUiState.update { it.copy(bannerError = null) }
            ModulesUiEvent.DismissSnackbar -> mutableUiState.update { it.copy(snackbar = null) }
            else -> Unit
        }
    }

    private fun handleScopeEvent(event: ModulesUiEvent.ScopeEvent) {
        when (event) {
            is ModulesUiEvent.OpenScopeEditor -> openScopeEditor(event.module)

            is ModulesUiEvent.UpdateScopeSearchQuery -> mutableUiState.update { state ->
                val editor = state.scopeEditor ?: return@update state
                state.copy(scopeEditor = editor.copy(searchQuery = event.query))
            }

            is ModulesUiEvent.ToggleScopeTarget -> toggleScopeTarget(event.target)

            ModulesUiEvent.SelectAllScopeTargets -> selectAllScopeTargets()

            ModulesUiEvent.ClearAllScopeTargets -> clearAllScopeTargets()

            ModulesUiEvent.ApplyRecommendedScopes -> applyRecommendedScopes()

            ModulesUiEvent.SaveScopes -> saveScopes()

            ModulesUiEvent.DismissScopeEditor -> mutableUiState.update { it.copy(scopeEditor = null) }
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
                    mutableUiState.update { state ->
                        state.copy(
                            isLoading = false,
                            modules = modules.sortedWith(
                                compareByDescending<XposedModule> { it.isEnabled }
                                    .thenBy { it.name.lowercase() },
                            ),
                        )
                    }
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

    private fun refreshHostModules() {
        if (mutableUiState.value.isRefreshingHost) return
        viewModelScope.launch(dispatchers.main) {
            mutableUiState.update { it.copy(isRefreshingHost = true) }
            val result = withContext(dispatchers.io) { moduleController.refreshHostModules() }
            mutableUiState.update { it.copy(isRefreshingHost = false) }
            when (result) {
                is AppResult.Success -> showInfo("已扫描宿主机模块 (${result.data.size} 个)")
                is AppResult.Failure -> recordError(result.error)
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
                    val module = result.data
                    val autoSandboxed = autoInstallLocalModuleInSandbox(module)
                    mutableUiState.update { it.copy(isImporting = false) }
                    val msg = if (autoSandboxed) {
                        "已导入模块 ${module.name} 并自动部署至沙盒，可直接打开「管理页」"
                    } else {
                        "已导入模块 ${module.name}"
                    }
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

    private suspend fun autoInstallLocalModuleInSandbox(module: XposedModule): Boolean {
        val needsSandboxApp = module.source == ModuleSource.LOCAL_IMPORTED &&
            (!module.settingsActivityClassName.isNullOrBlank() || module.hasXposedServiceProvider)
        if (!needsSandboxApp) return false
        val installedOnHost = mutableUiState.value.hostModules.any { it.packageName == module.packageName } ||
            withContext(dispatchers.io) { moduleController.isHostPackageInstalled(module.packageName) }
        if (installedOnHost) return false
        val installResult = withContext(dispatchers.io) {
            appController.installFromApkPath(module.apkPath, VirtualApp.DEFAULT_USER_ID)
        }
        return installResult is AppResult.Success
    }

    private fun toggleModuleEnabled(packageName: String, enabled: Boolean) {
        if (packageName in mutableUiState.value.busyModules) return
        viewModelScope.launch(dispatchers.main) {
            mutableUiState.update { it.copy(busyModules = it.busyModules + packageName) }
            val result = withContext(dispatchers.io) {
                moduleController.setModuleEnabled(packageName, enabled)
            }
            mutableUiState.update { it.copy(busyModules = it.busyModules - packageName) }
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
                appController.uninstallApp(module.packageName, VirtualApp.DEFAULT_USER_ID)
            }
            mutableUiState.update { it.copy(busyModules = it.busyModules - module.packageName) }
            when (result) {
                is AppResult.Success -> showInfo("已移除「${module.name}」的沙盒副本")
                is AppResult.Failure -> recordError(result.error)
            }
        }
    }

    private fun openScopeEditor(module: XposedModule) {
        val initialSelected = cachedScopes[module.packageName].orEmpty()
        mutableUiState.update { state ->
            state.copy(
                scopeEditor = ScopeEditorState(
                    module = module,
                    selectedTargets = initialSelected,
                    isLoadingScopes = true,
                ),
            )
        }
        viewModelScope.launch(dispatchers.main) {
            val loaded = withContext(dispatchers.io) {
                moduleRepository.observeAllScopesForModule(module.packageName).first()
            }
            when (loaded) {
                is AppResult.Success -> applyLoadedScopes(module.packageName, loaded.data)

                is AppResult.Failure -> {
                    mutableUiState.update { state ->
                        val editor = state.scopeEditor
                        if (editor?.module?.packageName == module.packageName) {
                            state.copy(scopeEditor = editor.copy(isLoadingScopes = false))
                        } else {
                            state
                        }
                    }
                    recordError(loaded.error)
                }
            }
        }
    }

    private fun applyLoadedScopes(modulePackageName: String, scopes: List<ModuleScope>) {
        val targetSet = scopes.map { ScopeTargetKey(it.targetPackageName, it.userId) }.toSet()
        val effectiveSet = if (targetSet.isNotEmpty() || modulePackageName !in cachedScopes) {
            cachedScopes[modulePackageName] = targetSet
            targetSet
        } else {
            cachedScopes[modulePackageName].orEmpty()
        }
        mutableUiState.update { state ->
            val updatedCounts = state.scopeCounts + (modulePackageName to effectiveSet.size)
            val editor = state.scopeEditor
            if (editor?.module?.packageName == modulePackageName) {
                state.copy(
                    scopeCounts = updatedCounts,
                    scopeEditor = editor.copy(selectedTargets = effectiveSet, isLoadingScopes = false),
                )
            } else {
                state.copy(scopeCounts = updatedCounts)
            }
        }
    }

    private fun toggleScopeTarget(target: ScopeTargetKey) {
        mutableUiState.update { ModulesScopeStateReducer.toggleTarget(it, target) }
    }

    private fun selectAllScopeTargets() {
        mutableUiState.update(ModulesScopeStateReducer::selectAll)
    }

    private fun clearAllScopeTargets() {
        mutableUiState.update(ModulesScopeStateReducer::clearAll)
    }

    private fun applyRecommendedScopes() {
        mutableUiState.update(ModulesScopeStateReducer::applyRecommended)
    }

    private fun saveScopes() {
        val editor = mutableUiState.value.scopeEditor ?: return
        if (editor.isSaving) return
        val modulePkg = editor.module.packageName
        val scopes = ModulesScopeStateReducer.buildScopes(modulePkg, editor.selectedTargets)
        viewModelScope.launch(dispatchers.main) {
            mutableUiState.update { state ->
                state.copy(scopeEditor = state.scopeEditor?.copy(isSaving = true))
            }
            val result = withContext(dispatchers.io) {
                moduleController.updateScopes(modulePkg, scopes)
            }
            when (result) {
                is AppResult.Success -> {
                    cachedScopes[modulePkg] = editor.selectedTargets
                    mutableUiState.update { state ->
                        state.copy(
                            scopeCounts = state.scopeCounts + (modulePkg to scopes.size),
                            scopeEditor = null,
                            snackbar = ModulesSnackbar.Info("已保存 ${editor.module.name} 作用域 (${scopes.size} 个实例)"),
                        )
                    }
                }

                is AppResult.Failure -> {
                    mutableUiState.update { state ->
                        state.copy(scopeEditor = state.scopeEditor?.copy(isSaving = false))
                    }
                    recordError(result.error)
                }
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
    }
}
