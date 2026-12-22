package com.modlab.sandbox.engine.sandbox.persistence

import com.modlab.sandbox.core.error.AppError
import com.modlab.sandbox.core.error.AppResult
import com.modlab.sandbox.core.model.ModuleHostingMode
import com.modlab.sandbox.core.model.ModuleScope
import com.modlab.sandbox.core.model.VirtualApp
import com.modlab.sandbox.core.model.XposedModule
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Thread- and coroutine-safe in-memory [SandboxPersistenceAdapter] for pure JVM tests and previews.
 */
@Suppress("TooManyFunctions")
class InMemorySandboxPersistenceAdapter : SandboxPersistenceAdapter {
    private val mutex = Mutex()
    private val appsState = MutableStateFlow<Map<AppKey, VirtualApp>>(emptyMap())
    private val modulesState = MutableStateFlow<Map<String, XposedModule>>(emptyMap())
    private val scopesState = MutableStateFlow<List<ModuleScope>>(emptyList())

    override fun observeApps(userId: Int): Flow<AppResult<List<VirtualApp>>> = appsState.map { map ->
        AppResult.Success(
            map.values
                .filter { it.userId == userId }
                .sortedBy { it.packageName },
        )
    }

    override fun observeAllApps(): Flow<AppResult<List<VirtualApp>>> = appsState.map { map ->
        AppResult.Success(
            map.values.sortedWith(
                compareBy<VirtualApp> { it.label.lowercase() }
                    .thenBy { it.packageName }
                    .thenBy { it.userId },
            ),
        )
    }

    override suspend fun allocateNextUserId(packageName: String): AppResult<Int> = mutex.withLock {
        val existing = appsState.value.values.filter { it.packageName == packageName }.map { it.userId }.toSet()
        val next = (1..VirtualApp.MAX_CLONES_PER_PACKAGE).firstOrNull { it !in existing }
        if (next == null) {
            AppResult.Failure(
                AppError.Validation(
                    field = "userId",
                    code = "APP_VALID_CLONE_001",
                    message = "Maximum clone limit (${VirtualApp.MAX_CLONES_PER_PACKAGE}) reached for $packageName",
                ),
            )
        } else {
            AppResult.Success(next)
        }
    }

    override suspend fun getApp(packageName: String, userId: Int): AppResult<VirtualApp?> =
        AppResult.Success(appsState.value[AppKey(userId, packageName)])

    override suspend fun upsertApp(app: VirtualApp): AppResult<Unit> = mutex.withLock {
        val next = appsState.value.toMutableMap()
        next[AppKey(app.userId, app.packageName)] = app
        appsState.value = next
        AppResult.Success(Unit)
    }

    override suspend fun deleteApp(packageName: String, userId: Int): AppResult<Boolean> = mutex.withLock {
        val next = appsState.value.toMutableMap()
        val removed = next.remove(AppKey(userId, packageName)) != null
        if (removed) {
            appsState.value = next
            scopesState.value = scopesState.value.filterNot {
                it.targetPackageName == packageName && it.userId == userId
            }
        }
        AppResult.Success(removed)
    }

    override fun observeModules(): Flow<AppResult<List<XposedModule>>> = modulesState.map { map ->
        AppResult.Success(map.values.sortedBy { it.packageName })
    }

    override suspend fun getModule(packageName: String): AppResult<XposedModule?> =
        AppResult.Success(modulesState.value[packageName])

    override suspend fun upsertModule(module: XposedModule): AppResult<Unit> = mutex.withLock {
        val next = modulesState.value.toMutableMap()
        next[module.packageName] = module
        modulesState.value = next
        AppResult.Success(Unit)
    }

    override suspend fun upsertModules(modules: List<XposedModule>): AppResult<Unit> = mutex.withLock {
        val next = modulesState.value.toMutableMap()
        modules.forEach { module -> next[module.packageName] = module }
        modulesState.value = next
        AppResult.Success(Unit)
    }

    override suspend fun setModuleEnabled(packageName: String, enabled: Boolean): AppResult<Boolean> = mutex.withLock {
        val existing = modulesState.value[packageName] ?: return@withLock AppResult.Success(false)
        val next = modulesState.value.toMutableMap()
        next[packageName] = existing.copy(isEnabled = enabled)
        modulesState.value = next
        AppResult.Success(true)
    }

    override suspend fun updateModuleCompatOptions(
        packageName: String,
        hostingMode: ModuleHostingMode,
        advertiseSystemCapCompat: Boolean,
    ): AppResult<Boolean> = mutex.withLock {
        val existing = modulesState.value[packageName] ?: return@withLock AppResult.Success(false)
        val next = modulesState.value.toMutableMap()
        next[packageName] = existing.copy(
            hostingMode = hostingMode,
            advertiseSystemCapCompat = advertiseSystemCapCompat,
        )
        modulesState.value = next
        AppResult.Success(true)
    }

    override suspend fun deleteModule(packageName: String): AppResult<Boolean> = mutex.withLock {
        val next = modulesState.value.toMutableMap()
        val removed = next.remove(packageName) != null
        if (removed) {
            modulesState.value = next
            scopesState.value = scopesState.value.filterNot { it.modulePackageName == packageName }
        }
        AppResult.Success(removed)
    }

    override fun observeScopesForModule(modulePackageName: String, userId: Int): Flow<AppResult<List<ModuleScope>>> =
        scopesState.map { list ->
            AppResult.Success(
                list.filter { it.modulePackageName == modulePackageName && it.userId == userId }
                    .sortedBy { it.targetPackageName },
            )
        }

    override fun observeAllScopesForModule(modulePackageName: String): Flow<AppResult<List<ModuleScope>>> =
        scopesState.map { list ->
            AppResult.Success(
                list.filter { it.modulePackageName == modulePackageName }
                    .sortedWith(compareBy<ModuleScope> { it.targetPackageName }.thenBy { it.userId }),
            )
        }

    override suspend fun replaceScopes(
        modulePackageName: String,
        scopes: List<ModuleScope>,
        userId: Int,
    ): AppResult<Unit> = mutex.withLock {
        val retained = scopesState.value.filterNot {
            it.modulePackageName == modulePackageName && it.userId == userId
        }
        val normalized = scopes.map { it.copy(modulePackageName = modulePackageName, userId = userId) }
        scopesState.value = retained + normalized
        AppResult.Success(Unit)
    }

    override suspend fun replaceAllScopesForModule(
        modulePackageName: String,
        scopes: List<ModuleScope>,
    ): AppResult<Unit> = mutex.withLock {
        val retained = scopesState.value.filterNot { it.modulePackageName == modulePackageName }
        val normalized = scopes.map { it.copy(modulePackageName = modulePackageName) }
        scopesState.value = retained + normalized
        AppResult.Success(Unit)
    }

    override suspend fun getScopesForTarget(targetPackageName: String, userId: Int): AppResult<List<ModuleScope>> {
        val matched = scopesState.value.filter { it.targetPackageName == targetPackageName && it.userId == userId }
        return AppResult.Success(matched)
    }

    private data class AppKey(val userId: Int, val packageName: String)
}
