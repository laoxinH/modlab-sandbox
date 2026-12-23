package com.modlab.sandbox.feature.modules

import com.modlab.sandbox.core.model.ModuleScope
import com.modlab.sandbox.core.model.XposedModule

enum class ModuleScopeBadgeKind {
    EXPLICIT,
    DEFAULT_FALLBACK,
    NONE,
}

data class ModuleScopeBadge(val kind: ModuleScopeBadgeKind, val label: String)

/**
 * Pure state transitions for the Xposed module scope editor sheet and three-state scope badges,
 * always restricting scope target candidates to [ModulesUiState.scopeTargetApps] (excluding known
 * Xposed modules).
 */
internal object ModulesScopeStateReducer {
    fun resolveScopeBadge(module: XposedModule, explicitScopeCount: Int?): ModuleScopeBadge {
        val count = explicitScopeCount ?: 0
        return when {
            count > 0 -> ModuleScopeBadge(
                kind = ModuleScopeBadgeKind.EXPLICIT,
                label = "作用域 $count",
            )

            module.defaultScopes.isNotEmpty() -> ModuleScopeBadge(
                kind = ModuleScopeBadgeKind.DEFAULT_FALLBACK,
                label = "默认作用域 ${module.defaultScopes.size}",
            )

            else -> ModuleScopeBadge(
                kind = ModuleScopeBadgeKind.NONE,
                label = "无作用域 · 未生效",
            )
        }
    }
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
