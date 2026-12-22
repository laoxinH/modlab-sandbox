package com.modlab.sandbox.feature.modules

import com.modlab.sandbox.core.model.ModuleScope

/**
 * Pure state transitions for the Xposed module scope editor sheet, always restricting scope
 * target candidates to [ModulesUiState.scopeTargetApps] (excluding known Xposed modules).
 */
internal object ModulesScopeStateReducer {
    fun toggleTarget(state: ModulesUiState, target: ScopeTargetKey): ModulesUiState {
        val editor = state.scopeEditor ?: return state
        val updated = if (target in editor.selectedTargets) {
            editor.selectedTargets - target
        } else {
            editor.selectedTargets + target
        }
        return state.copy(scopeEditor = editor.copy(selectedTargets = updated))
    }

    fun selectAll(state: ModulesUiState): ModulesUiState {
        val editor = state.scopeEditor ?: return state
        val allTargets = state.scopeTargetApps.map { ScopeTargetKey(it.packageName, it.userId) }.toSet()
        return state.copy(scopeEditor = editor.copy(selectedTargets = allTargets))
    }

    fun clearAll(state: ModulesUiState): ModulesUiState {
        val editor = state.scopeEditor ?: return state
        return state.copy(scopeEditor = editor.copy(selectedTargets = emptySet()))
    }

    fun applyRecommended(state: ModulesUiState): ModulesUiState {
        val editor = state.scopeEditor ?: return state
        val recommendedPackages = editor.module.defaultScopes.toSet()
        val matchedTargets = state.scopeTargetApps
            .filter { it.packageName in recommendedPackages }
            .map { ScopeTargetKey(it.packageName, it.userId) }
            .toSet()
        return state.copy(scopeEditor = editor.copy(selectedTargets = matchedTargets))
    }

    fun buildScopes(modulePackageName: String, targets: Set<ScopeTargetKey>): List<ModuleScope> = targets
        .sortedWith(compareBy<ScopeTargetKey> { it.targetPackageName }.thenBy { it.userId })
        .map { target ->
            ModuleScope(
                modulePackageName = modulePackageName,
                targetPackageName = target.targetPackageName,
                userId = target.userId,
            )
        }
}
