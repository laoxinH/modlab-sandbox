package com.modlab.sandbox.core.data.repository

import com.modlab.sandbox.core.error.AppError
import com.modlab.sandbox.core.model.ModuleScope

internal fun validateScopesForUser(
    modulePackageName: String,
    scopes: List<ModuleScope>,
    userId: Int,
): AppError.Validation? {
    val baseError = validatePackageName(modulePackageName, "modulePackageName") ?: validateUserId(userId)
    val duplicates = scopes.map { it.targetPackageName }.groupingBy { it }.eachCount().filterValues { it > 1 }
    return when {
        baseError != null -> baseError

        scopes.any { it.modulePackageName != modulePackageName } -> AppError.Validation(
            field = "scopes",
            code = DefaultXposedModuleRepository.CODE_SCOPE_MISMATCH,
            message = "All scopes must match modulePackageName '$modulePackageName'",
        )

        scopes.any { it.targetPackageName.isBlank() } -> AppError.Validation(
            field = "scopes",
            code = "APP_VALID_PKG_001",
            message = "Target packageName in scope must not be blank",
        )

        duplicates.isNotEmpty() -> AppError.Validation(
            field = "scopes",
            code = DefaultXposedModuleRepository.CODE_SCOPE_DUPLICATE,
            message = "Duplicate target packages in scope: ${duplicates.keys.joinToString()}",
            context = mapOf("duplicates" to duplicates.keys.joinToString()),
        )

        else -> null
    }
}

internal fun validateScopesAcrossUsers(modulePackageName: String, scopes: List<ModuleScope>): AppError.Validation? {
    val baseError = validatePackageName(modulePackageName, "modulePackageName")
    val invalidUser = scopes.firstOrNull { it.userId < 0 }
    val duplicates = scopes
        .map { "${it.targetPackageName}:${it.userId}" }
        .groupingBy { it }
        .eachCount()
        .filterValues { it > 1 }
    return when {
        baseError != null -> baseError

        invalidUser != null -> validateUserId(invalidUser.userId)

        scopes.any { it.modulePackageName != modulePackageName } -> AppError.Validation(
            field = "scopes",
            code = DefaultXposedModuleRepository.CODE_SCOPE_MISMATCH,
            message = "All scopes must match modulePackageName '$modulePackageName'",
        )

        scopes.any { it.targetPackageName.isBlank() } -> AppError.Validation(
            field = "scopes",
            code = "APP_VALID_PKG_001",
            message = "Target packageName in scope must not be blank",
        )

        duplicates.isNotEmpty() -> AppError.Validation(
            field = "scopes",
            code = DefaultXposedModuleRepository.CODE_SCOPE_DUPLICATE,
            message = "Duplicate (targetPackage, userId) pairs in scope: ${duplicates.keys.joinToString()}",
            context = mapOf("duplicates" to duplicates.keys.joinToString()),
        )

        else -> null
    }
}
