package com.modlab.sandbox.feature.modules

import com.modlab.sandbox.core.common.DispatcherProvider
import com.modlab.sandbox.core.data.repository.XposedModuleRepository
import com.modlab.sandbox.core.error.AppResult
import com.modlab.sandbox.core.error.ModLabError
import com.modlab.sandbox.core.model.ModuleScope
import com.modlab.sandbox.core.model.XposedModule
import com.modlab.sandbox.engine.api.XposedModuleController
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Handles scope-count preloading and scope editor state mutations for [ModulesViewModel], keeping
 * the ViewModel compact and well below the 450-line budget.
 */
internal class ModulesScopeCoordinator(
    private val moduleController: XposedModuleController,
    private val moduleRepository: XposedModuleRepository,
    private val dispatchers: DispatcherProvider,
    private val scope: CoroutineScope,
    private val uiState: MutableStateFlow<ModulesUiState>,
    private val onError: (ModLabError) -> Unit,
) {
    private val cachedScopes = mutableMapOf<String, Set<ScopeTargetKey>>()

    fun hydrateScopeCounts(modules: List<XposedModule>) {
        if (modules.isEmpty()) return
        scope.launch(dispatchers.main) {
            val counts = withContext(dispatchers.io) {
                buildMap {
                    for (module in modules) {
                        val loaded = runCatching {
                            moduleRepository.observeAllScopesForModule(module.packageName).first()
                        }.getOrNull()
                        if (loaded is AppResult.Success) {
                            val targets = loaded.data.map { ScopeTargetKey(it.targetPackageName, it.userId) }.toSet()
                            put(module.packageName, targets)
                        }
                    }
                }
            }
            if (counts.isEmpty()) return@launch
            counts.forEach { (pkg, targets) -> cachedScopes[pkg] = targets }
            uiState.update { state ->
                val mergedCounts = state.scopeCounts + counts.mapValues { it.value.size }
                state.copy(scopeCounts = mergedCounts)
            }
        }
    }

    fun handleScopeEvent(event: ModulesUiEvent.ScopeEvent) {
        when (event) {
            is ModulesUiEvent.OpenScopeEditor -> openScopeEditor(event.module)

            is ModulesUiEvent.UpdateScopeSearchQuery -> uiState.update { state ->
                val editor = state.scopeEditor ?: return@update state
                state.copy(scopeEditor = editor.copy(searchQuery = event.query))
            }

            is ModulesUiEvent.ToggleScopeTarget -> uiState.update {
                ModulesScopeStateReducer.toggleTarget(it, event.target)
            }

            ModulesUiEvent.SelectAllScopeTargets -> uiState.update(ModulesScopeStateReducer::selectAll)

            ModulesUiEvent.ClearAllScopeTargets -> uiState.update(ModulesScopeStateReducer::clearAll)

            ModulesUiEvent.ApplyRecommendedScopes -> uiState.update(ModulesScopeStateReducer::applyRecommended)

            ModulesUiEvent.SaveScopes -> saveScopes()

            ModulesUiEvent.DismissScopeEditor -> uiState.update { it.copy(scopeEditor = null) }
        }
    }

    private fun openScopeEditor(module: XposedModule) {
        val initialSelected = cachedScopes[module.packageName].orEmpty()
        uiState.update { state ->
            state.copy(
                scopeEditor = ScopeEditorState(
                    module = module,
                    selectedTargets = initialSelected,
                    isLoadingScopes = true,
                ),
            )
        }
        scope.launch(dispatchers.main) {
            val loaded = withContext(dispatchers.io) {
                moduleRepository.observeAllScopesForModule(module.packageName).first()
            }
            when (loaded) {
                is AppResult.Success -> applyLoadedScopes(module.packageName, loaded.data)

                is AppResult.Failure -> {
                    uiState.update { state ->
                        val editor = state.scopeEditor
                        if (editor?.module?.packageName == module.packageName) {
                            state.copy(scopeEditor = editor.copy(isLoadingScopes = false))
                        } else {
                            state
                        }
                    }
                    onError(loaded.error)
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
        uiState.update { state ->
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

    private fun saveScopes() {
        val editor = uiState.value.scopeEditor ?: return
        if (editor.isSaving) return
        val modulePkg = editor.module.packageName
        val scopes = ModulesScopeStateReducer.buildScopes(modulePkg, editor.selectedTargets)
        scope.launch(dispatchers.main) {
            uiState.update { state ->
                state.copy(scopeEditor = state.scopeEditor?.copy(isSaving = true))
            }
            val result = withContext(dispatchers.io) {
                moduleController.updateScopes(modulePkg, scopes)
            }
            when (result) {
                is AppResult.Success -> {
                    cachedScopes[modulePkg] = editor.selectedTargets
                    uiState.update { state ->
                        state.copy(
                            scopeCounts = state.scopeCounts + (modulePkg to scopes.size),
                            scopeEditor = null,
                            snackbar = ModulesSnackbar.Info("已保存 ${editor.module.name} 作用域 (${scopes.size} 个实例)"),
                        )
                    }
                }

                is AppResult.Failure -> {
                    uiState.update { state ->
                        state.copy(scopeEditor = state.scopeEditor?.copy(isSaving = false))
                    }
                    onError(result.error)
                }
            }
        }
    }
}
