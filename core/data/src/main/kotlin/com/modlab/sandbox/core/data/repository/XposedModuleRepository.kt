package com.modlab.sandbox.core.data.repository

import androidx.room.withTransaction
import com.modlab.sandbox.core.common.DispatcherProvider
import com.modlab.sandbox.core.data.local.ModLabDatabase
import com.modlab.sandbox.core.data.local.dao.ModuleScopeDao
import com.modlab.sandbox.core.data.local.dao.XposedModuleDao
import com.modlab.sandbox.core.data.mapper.toDomain
import com.modlab.sandbox.core.data.mapper.toEntity
import com.modlab.sandbox.core.error.AppError
import com.modlab.sandbox.core.error.AppResult
import com.modlab.sandbox.core.model.ModuleHostingMode
import com.modlab.sandbox.core.model.ModuleScope
import com.modlab.sandbox.core.model.VirtualApp
import com.modlab.sandbox.core.model.XposedModule
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import javax.inject.Inject
import javax.inject.Singleton

interface XposedModuleRepository {
    fun observeModules(): Flow<AppResult<List<XposedModule>>>

    fun observeScopesForModule(
        modulePackageName: String,
        userId: Int = VirtualApp.DEFAULT_USER_ID,
    ): Flow<AppResult<List<ModuleScope>>>

    fun observeAllScopesForModule(modulePackageName: String): Flow<AppResult<List<ModuleScope>>>

    fun observeScopesForTarget(
        targetPackageName: String,
        userId: Int = VirtualApp.DEFAULT_USER_ID,
    ): Flow<AppResult<List<ModuleScope>>>

    suspend fun getModule(packageName: String): AppResult<XposedModule?>

    suspend fun upsertModule(module: XposedModule): AppResult<Unit>

    suspend fun upsertModules(modules: List<XposedModule>): AppResult<Unit>

    suspend fun setModuleEnabled(packageName: String, enabled: Boolean): AppResult<Boolean>

    suspend fun updateModuleCompatOptions(
        packageName: String,
        hostingMode: ModuleHostingMode,
        advertiseSystemCapCompat: Boolean,
    ): AppResult<Boolean> = AppResult.Success(false)

    suspend fun deleteModule(packageName: String): AppResult<Boolean>

    suspend fun replaceScopes(
        modulePackageName: String,
        scopes: List<ModuleScope>,
        userId: Int = VirtualApp.DEFAULT_USER_ID,
    ): AppResult<Unit>

    suspend fun replaceAllScopesForModule(modulePackageName: String, scopes: List<ModuleScope>): AppResult<Unit>

    suspend fun getEnabledModulesForTarget(
        targetPackageName: String,
        userId: Int = VirtualApp.DEFAULT_USER_ID,
    ): AppResult<List<String>>
}

@Singleton
class DefaultXposedModuleRepository internal constructor(
    private val xposedModuleDao: XposedModuleDao,
    private val moduleScopeDao: ModuleScopeDao,
    private val dispatchers: DispatcherProvider,
    private val runInTransaction: suspend (suspend () -> Boolean) -> Boolean,
) : XposedModuleRepository {
    @Inject
    constructor(
        database: ModLabDatabase,
        xposedModuleDao: XposedModuleDao,
        moduleScopeDao: ModuleScopeDao,
        dispatchers: DispatcherProvider,
    ) : this(
        xposedModuleDao = xposedModuleDao,
        moduleScopeDao = moduleScopeDao,
        dispatchers = dispatchers,
        runInTransaction = { block -> database.withTransaction(block) },
    )

    internal constructor(
        xposedModuleDao: XposedModuleDao,
        moduleScopeDao: ModuleScopeDao,
        dispatchers: DispatcherProvider,
    ) : this(
        xposedModuleDao = xposedModuleDao,
        moduleScopeDao = moduleScopeDao,
        dispatchers = dispatchers,
        runInTransaction = { block -> block() },
    )
    override fun observeModules(): Flow<AppResult<List<XposedModule>>> = xposedModuleDao
        .observeAll()
        .toSafeStorageFlow(
            dispatcher = dispatchers.io,
            location = MODULE_LOCATION,
            code = CODE_MODULE_OBSERVE_FAILED,
        ) { entities ->
            entities.map { it.toDomain() }
        }

    override fun observeScopesForModule(modulePackageName: String, userId: Int): Flow<AppResult<List<ModuleScope>>> {
        val validationError = validatePackageName(modulePackageName, "modulePackageName") ?: validateUserId(userId)
        if (validationError != null) return flowOf(AppResult.Failure(validationError))
        return moduleScopeDao
            .observeScopesForModule(modulePackageName, userId)
            .toSafeStorageFlow(
                dispatcher = dispatchers.io,
                location = SCOPE_LOCATION,
                code = CODE_SCOPE_OBSERVE_FAILED,
                context = mapOf("modulePackageName" to modulePackageName, "userId" to userId.toString()),
            ) { entities ->
                entities.map { it.toDomain() }
            }
    }

    override fun observeAllScopesForModule(modulePackageName: String): Flow<AppResult<List<ModuleScope>>> {
        validatePackageName(modulePackageName, "modulePackageName")?.let { return flowOf(AppResult.Failure(it)) }
        return moduleScopeDao
            .observeAllScopesForModule(modulePackageName)
            .toSafeStorageFlow(
                dispatcher = dispatchers.io,
                location = SCOPE_LOCATION,
                code = CODE_SCOPE_OBSERVE_FAILED,
                context = mapOf("modulePackageName" to modulePackageName, "scope" to "all_users"),
            ) { entities ->
                entities.map { it.toDomain() }
            }
    }

    override fun observeScopesForTarget(targetPackageName: String, userId: Int): Flow<AppResult<List<ModuleScope>>> {
        val validationError = validatePackageName(targetPackageName, "targetPackageName") ?: validateUserId(userId)
        if (validationError != null) return flowOf(AppResult.Failure(validationError))
        return moduleScopeDao
            .observeScopesForTarget(targetPackageName, userId)
            .toSafeStorageFlow(
                dispatcher = dispatchers.io,
                location = SCOPE_LOCATION,
                code = CODE_SCOPE_OBSERVE_FAILED,
                context = mapOf("targetPackageName" to targetPackageName, "userId" to userId.toString()),
            ) { entities ->
                entities.map { it.toDomain() }
            }
    }

    override suspend fun getModule(packageName: String): AppResult<XposedModule?> {
        validatePackageName(packageName)?.let { return AppResult.Failure(it) }
        return safeStorageCall(
            dispatcher = dispatchers.io,
            location = MODULE_LOCATION,
            code = CODE_MODULE_READ_FAILED,
            context = mapOf("packageName" to packageName),
        ) {
            xposedModuleDao.getByPackage(packageName)?.toDomain()
        }
    }

    override suspend fun upsertModule(module: XposedModule): AppResult<Unit> {
        validatePackageName(module.packageName)?.let { return AppResult.Failure(it) }
        return safeStorageCall(
            dispatcher = dispatchers.io,
            location = MODULE_LOCATION,
            code = CODE_MODULE_WRITE_FAILED,
            context = mapOf("packageName" to module.packageName),
        ) {
            xposedModuleDao.upsert(module.toEntity(updatedAtMs = System.currentTimeMillis()))
        }
    }

    override suspend fun upsertModules(modules: List<XposedModule>): AppResult<Unit> {
        val invalid = modules.firstOrNull { it.packageName.isBlank() }
        if (invalid != null) {
            return AppResult.Failure(
                AppError.Validation(
                    field = "modules",
                    code = "APP_VALID_PKG_001",
                    message = "All modules must have non-blank packageName",
                ),
            )
        }
        return safeStorageCall(
            dispatcher = dispatchers.io,
            location = MODULE_LOCATION,
            code = CODE_MODULE_WRITE_FAILED,
            context = mapOf("count" to modules.size.toString()),
        ) {
            val now = System.currentTimeMillis()
            xposedModuleDao.upsertAll(modules.map { it.toEntity(updatedAtMs = now) })
        }
    }

    override suspend fun setModuleEnabled(packageName: String, enabled: Boolean): AppResult<Boolean> {
        validatePackageName(packageName)?.let { return AppResult.Failure(it) }
        return safeStorageCall(
            dispatcher = dispatchers.io,
            location = MODULE_LOCATION,
            code = CODE_MODULE_WRITE_FAILED,
            context = mapOf("packageName" to packageName, "enabled" to enabled.toString()),
        ) {
            xposedModuleDao.updateEnabled(packageName, enabled, System.currentTimeMillis()) > 0
        }
    }

    override suspend fun updateModuleCompatOptions(
        packageName: String,
        hostingMode: ModuleHostingMode,
        advertiseSystemCapCompat: Boolean,
    ): AppResult<Boolean> {
        validatePackageName(packageName)?.let { return AppResult.Failure(it) }
        return safeStorageCall(
            dispatcher = dispatchers.io,
            location = MODULE_LOCATION,
            code = CODE_MODULE_WRITE_FAILED,
            context = mapOf(
                "packageName" to packageName,
                "hostingMode" to hostingMode.name,
                "advertiseSystemCapCompat" to advertiseSystemCapCompat.toString(),
            ),
        ) {
            xposedModuleDao.updateCompatOptions(
                packageName = packageName,
                hostingMode = hostingMode.name,
                advertiseSystemCapCompat = advertiseSystemCapCompat,
                updatedAtMs = System.currentTimeMillis(),
            ) > 0
        }
    }

    override suspend fun deleteModule(packageName: String): AppResult<Boolean> {
        validatePackageName(packageName)?.let { return AppResult.Failure(it) }
        return safeStorageCall(
            dispatcher = dispatchers.io,
            location = MODULE_LOCATION,
            code = CODE_MODULE_DELETE_FAILED,
            context = mapOf("packageName" to packageName),
        ) {
            runInTransaction {
                moduleScopeDao.deleteAllScopesForModule(packageName)
                xposedModuleDao.delete(packageName) > 0
            }
        }
    }

    override suspend fun replaceScopes(
        modulePackageName: String,
        scopes: List<ModuleScope>,
        userId: Int,
    ): AppResult<Unit> {
        validateScopesForUser(modulePackageName, scopes, userId)?.let { return AppResult.Failure(it) }
        return safeStorageCall(
            dispatcher = dispatchers.io,
            location = SCOPE_LOCATION,
            code = CODE_SCOPE_WRITE_FAILED,
            context = mapOf(
                "modulePackageName" to modulePackageName,
                "scopeCount" to scopes.size.toString(),
                "userId" to userId.toString(),
            ),
        ) {
            val entities = scopes.map { scope ->
                scope.copy(modulePackageName = modulePackageName, userId = userId).toEntity()
            }
            moduleScopeDao.replaceScopesForModule(modulePackageName, userId, entities)
        }
    }

    override suspend fun replaceAllScopesForModule(
        modulePackageName: String,
        scopes: List<ModuleScope>,
    ): AppResult<Unit> {
        validateScopesAcrossUsers(modulePackageName, scopes)?.let { return AppResult.Failure(it) }
        return safeStorageCall(
            dispatcher = dispatchers.io,
            location = SCOPE_LOCATION,
            code = CODE_SCOPE_WRITE_FAILED,
            context = mapOf(
                "modulePackageName" to modulePackageName,
                "scopeCount" to scopes.size.toString(),
            ),
        ) {
            val entities = scopes.map { it.copy(modulePackageName = modulePackageName).toEntity() }
            moduleScopeDao.replaceAllScopesForModule(modulePackageName, entities)
        }
    }

    override suspend fun getEnabledModulesForTarget(targetPackageName: String, userId: Int): AppResult<List<String>> {
        val validationError = validatePackageName(targetPackageName, "targetPackageName") ?: validateUserId(userId)
        if (validationError != null) return AppResult.Failure(validationError)
        return safeStorageCall(
            dispatcher = dispatchers.io,
            location = SCOPE_LOCATION,
            code = CODE_SCOPE_READ_FAILED,
            context = mapOf("targetPackageName" to targetPackageName, "userId" to userId.toString()),
        ) {
            moduleScopeDao.getEnabledModulePackagesForTarget(targetPackageName, userId)
        }
    }

    companion object {
        private const val MODULE_LOCATION = "room:xposed_modules"
        private const val SCOPE_LOCATION = "room:module_scopes"
        const val CODE_MODULE_OBSERVE_FAILED = "APP_STORE_MOD_001"
        const val CODE_MODULE_READ_FAILED = "APP_STORE_MOD_002"
        const val CODE_MODULE_WRITE_FAILED = "APP_STORE_MOD_003"
        const val CODE_MODULE_DELETE_FAILED = "APP_STORE_MOD_004"
        const val CODE_SCOPE_OBSERVE_FAILED = "APP_STORE_SCOPE_001"
        const val CODE_SCOPE_READ_FAILED = "APP_STORE_SCOPE_002"
        const val CODE_SCOPE_WRITE_FAILED = "APP_STORE_SCOPE_003"
        const val CODE_SCOPE_MISMATCH = "APP_VALID_SCOPE_001"
        const val CODE_SCOPE_DUPLICATE = "APP_VALID_SCOPE_002"
    }
}
