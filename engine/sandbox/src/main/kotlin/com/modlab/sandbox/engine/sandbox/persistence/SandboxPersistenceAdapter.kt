package com.modlab.sandbox.engine.sandbox.persistence

import com.modlab.sandbox.core.error.AppResult
import com.modlab.sandbox.core.model.ModuleHostingMode
import com.modlab.sandbox.core.model.ModuleScope
import com.modlab.sandbox.core.model.VirtualApp
import com.modlab.sandbox.core.model.XposedModule
import kotlinx.coroutines.flow.Flow

/**
 * Inverted persistence contract decoupling `engine:sandbox` from `core:data`.
 *
 * Wave 4 binds a Room-backed implementation in `:app` delegating to `core:data` repositories.
 * Pure JVM tests and standalone callers may use [InMemorySandboxPersistenceAdapter].
 */
@Suppress("TooManyFunctions")
interface SandboxPersistenceAdapter {
    fun observeApps(userId: Int = VirtualApp.DEFAULT_USER_ID): Flow<AppResult<List<VirtualApp>>>

    fun observeAllApps(): Flow<AppResult<List<VirtualApp>>>

    suspend fun allocateNextUserId(packageName: String): AppResult<Int>

    suspend fun getApp(packageName: String, userId: Int = VirtualApp.DEFAULT_USER_ID): AppResult<VirtualApp?>

    suspend fun upsertApp(app: VirtualApp): AppResult<Unit>

    suspend fun updateAppDisplayAlias(
        packageName: String,
        userId: Int = VirtualApp.DEFAULT_USER_ID,
        displayAlias: String?,
    ): AppResult<VirtualApp?> = when (val existing = getApp(packageName, userId)) {
        is AppResult.Failure -> existing

        is AppResult.Success -> {
            val current = existing.data ?: return AppResult.Success(null)
            val updated = current.copy(displayAlias = displayAlias?.trim()?.ifBlank { null })
            when (val saved = upsertApp(updated)) {
                is AppResult.Failure -> saved
                is AppResult.Success -> AppResult.Success(updated)
            }
        }
    }

    suspend fun deleteApp(packageName: String, userId: Int = VirtualApp.DEFAULT_USER_ID): AppResult<Boolean>

    fun observeModules(): Flow<AppResult<List<XposedModule>>>

    suspend fun getModule(packageName: String): AppResult<XposedModule?>

    suspend fun upsertModule(module: XposedModule): AppResult<Unit>

    suspend fun upsertModules(modules: List<XposedModule>): AppResult<Unit>

    suspend fun setModuleEnabled(packageName: String, enabled: Boolean): AppResult<Boolean>

    suspend fun updateModuleCompatOptions(
        packageName: String,
        hostingMode: ModuleHostingMode,
        advertiseSystemCapCompat: Boolean,
    ): AppResult<Boolean> = when (val existing = getModule(packageName)) {
        is AppResult.Failure -> existing

        is AppResult.Success -> {
            val current = existing.data ?: return AppResult.Success(false)
            val updated = current.copy(
                hostingMode = hostingMode,
                advertiseSystemCapCompat = advertiseSystemCapCompat,
            )
            when (val saved = upsertModule(updated)) {
                is AppResult.Failure -> saved
                is AppResult.Success -> AppResult.Success(true)
            }
        }
    }

    suspend fun deleteModule(packageName: String): AppResult<Boolean>

    fun observeScopesForModule(
        modulePackageName: String,
        userId: Int = VirtualApp.DEFAULT_USER_ID,
    ): Flow<AppResult<List<ModuleScope>>>

    fun observeAllScopesForModule(modulePackageName: String): Flow<AppResult<List<ModuleScope>>>

    suspend fun replaceScopes(
        modulePackageName: String,
        scopes: List<ModuleScope>,
        userId: Int = VirtualApp.DEFAULT_USER_ID,
    ): AppResult<Unit>

    suspend fun replaceAllScopesForModule(modulePackageName: String, scopes: List<ModuleScope>): AppResult<Unit>

    suspend fun getScopesForTarget(
        targetPackageName: String,
        userId: Int = VirtualApp.DEFAULT_USER_ID,
    ): AppResult<List<ModuleScope>>
}
