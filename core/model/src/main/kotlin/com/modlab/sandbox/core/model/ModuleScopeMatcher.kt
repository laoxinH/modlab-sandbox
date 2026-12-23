package com.modlab.sandbox.core.model

/**
 * Single source of truth for matching whether an [XposedModule] applies to
 * `(targetPackageName, userId)` across both Host launch bundle assembly and Guest module loading.
 */
object ModuleScopeMatcher {
    fun matchesTarget(
        module: XposedModule,
        explicitScopesForModule: List<ModuleScope>,
        targetPackageName: String,
        userId: Int = VirtualApp.DEFAULT_USER_ID,
    ): Boolean = when {
        module.staticScope -> targetPackageName in module.defaultScopes

        explicitScopesForModule.isNotEmpty() -> explicitScopesForModule.any { scope ->
            scope.targetPackageName == targetPackageName && scope.userId == userId
        }

        else -> targetPackageName in module.defaultScopes
    }
}

/**
 * Structured metadata/archive failure captured while scanning or reconciling a host Xposed module.
 */
data class ModuleDiscoveryFailure(
    val packageName: String,
    val errorCode: String,
    val reason: String,
    val apkPath: String = "",
)
