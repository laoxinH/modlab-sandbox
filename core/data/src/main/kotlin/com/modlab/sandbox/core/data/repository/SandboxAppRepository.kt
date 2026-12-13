package com.modlab.sandbox.core.data.repository

import com.modlab.sandbox.core.common.DispatcherProvider
import com.modlab.sandbox.core.data.local.dao.ModuleScopeDao
import com.modlab.sandbox.core.data.local.dao.VirtualAppDao
import com.modlab.sandbox.core.data.mapper.toDomain
import com.modlab.sandbox.core.data.mapper.toEntity
import com.modlab.sandbox.core.error.AppError
import com.modlab.sandbox.core.error.AppResult
import com.modlab.sandbox.core.model.VirtualApp
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import javax.inject.Inject
import javax.inject.Singleton

interface SandboxAppRepository {
    fun observeApps(userId: Int = VirtualApp.DEFAULT_USER_ID): Flow<AppResult<List<VirtualApp>>>

    fun observeAllApps(): Flow<AppResult<List<VirtualApp>>>

    suspend fun allocateNextUserId(packageName: String): AppResult<Int>

    suspend fun getApp(packageName: String, userId: Int = VirtualApp.DEFAULT_USER_ID): AppResult<VirtualApp?>

    suspend fun upsertApp(app: VirtualApp): AppResult<Unit>

    suspend fun updateAppDisplayAlias(
        packageName: String,
        userId: Int = VirtualApp.DEFAULT_USER_ID,
        displayAlias: String?,
    ): AppResult<VirtualApp?>

    suspend fun deleteApp(packageName: String, userId: Int = VirtualApp.DEFAULT_USER_ID): AppResult<Boolean>
}

@Singleton
class DefaultSandboxAppRepository @Inject constructor(
    private val virtualAppDao: VirtualAppDao,
    private val moduleScopeDao: ModuleScopeDao,
    private val dispatchers: DispatcherProvider,
) : SandboxAppRepository {
    override fun observeApps(userId: Int): Flow<AppResult<List<VirtualApp>>> {
        validateUserId(userId)?.let { return flowOf(AppResult.Failure(it)) }
        return virtualAppDao
            .observeAll(userId)
            .toSafeStorageFlow(
                dispatcher = dispatchers.io,
                location = STORAGE_LOCATION,
                code = CODE_OBSERVE_FAILED,
                context = mapOf("userId" to userId.toString()),
            ) { entities ->
                entities.map { it.toDomain() }
            }
    }

    override fun observeAllApps(): Flow<AppResult<List<VirtualApp>>> = virtualAppDao
        .observeAllUsers()
        .toSafeStorageFlow(
            dispatcher = dispatchers.io,
            location = STORAGE_LOCATION,
            code = CODE_OBSERVE_FAILED,
            context = mapOf("scope" to "all_users"),
        ) { entities ->
            entities.map { it.toDomain() }
        }

    override suspend fun allocateNextUserId(packageName: String): AppResult<Int> {
        validatePackageName(packageName)?.let { return AppResult.Failure(it) }
        val existingResult = safeStorageCall(
            dispatcher = dispatchers.io,
            location = STORAGE_LOCATION,
            code = CODE_READ_FAILED,
            context = mapOf("packageName" to packageName),
        ) {
            virtualAppDao.getUserIdsForPackage(packageName).toSet()
        }
        return when (existingResult) {
            is AppResult.Failure -> existingResult

            is AppResult.Success -> {
                val next = (1..VirtualApp.MAX_CLONES_PER_PACKAGE).firstOrNull { it !in existingResult.data }
                if (next == null) {
                    AppResult.Failure(
                        AppError.Validation(
                            field = "userId",
                            code = CODE_CLONE_LIMIT_REACHED,
                            message = "Maximum clone limit " +
                                "(${VirtualApp.MAX_CLONES_PER_PACKAGE}) reached for $packageName",
                        ),
                    )
                } else {
                    AppResult.Success(next)
                }
            }
        }
    }

    override suspend fun getApp(packageName: String, userId: Int): AppResult<VirtualApp?> {
        val validationError = validatePackageName(packageName) ?: validateUserId(userId)
        if (validationError != null) return AppResult.Failure(validationError)
        return safeStorageCall(
            dispatcher = dispatchers.io,
            location = STORAGE_LOCATION,
            code = CODE_READ_FAILED,
            context = mapOf("packageName" to packageName, "userId" to userId.toString()),
        ) {
            virtualAppDao.getByPackage(packageName, userId)?.toDomain()
        }
    }

    override suspend fun upsertApp(app: VirtualApp): AppResult<Unit> {
        val validationError = validatePackageName(app.packageName) ?: validateUserId(app.userId)
        if (validationError != null) return AppResult.Failure(validationError)
        return safeStorageCall(
            dispatcher = dispatchers.io,
            location = STORAGE_LOCATION,
            code = CODE_WRITE_FAILED,
            context = mapOf("packageName" to app.packageName, "userId" to app.userId.toString()),
        ) {
            virtualAppDao.upsert(app.toEntity(installedAtMs = System.currentTimeMillis()))
        }
    }

    override suspend fun updateAppDisplayAlias(
        packageName: String,
        userId: Int,
        displayAlias: String?,
    ): AppResult<VirtualApp?> {
        val validationError = validatePackageName(packageName) ?: validateUserId(userId)
        if (validationError != null) return AppResult.Failure(validationError)
        val normalized = displayAlias?.trim()?.ifBlank { null }
        return safeStorageCall(
            dispatcher = dispatchers.io,
            location = STORAGE_LOCATION,
            code = CODE_WRITE_FAILED,
            context = mapOf("packageName" to packageName, "userId" to userId.toString()),
        ) {
            val updated = virtualAppDao.updateDisplayAlias(packageName, userId, normalized)
            if (updated > 0) virtualAppDao.getByPackage(packageName, userId)?.toDomain() else null
        }
    }

    override suspend fun deleteApp(packageName: String, userId: Int): AppResult<Boolean> {
        val validationError = validatePackageName(packageName) ?: validateUserId(userId)
        if (validationError != null) return AppResult.Failure(validationError)
        return safeStorageCall(
            dispatcher = dispatchers.io,
            location = STORAGE_LOCATION,
            code = CODE_DELETE_FAILED,
            context = mapOf("packageName" to packageName, "userId" to userId.toString()),
        ) {
            moduleScopeDao.deleteScopesForTarget(packageName, userId)
            virtualAppDao.delete(packageName, userId) > 0
        }
    }

    companion object {
        private const val STORAGE_LOCATION = "room:virtual_apps"
        const val CODE_OBSERVE_FAILED = "APP_STORE_APP_001"
        const val CODE_READ_FAILED = "APP_STORE_APP_002"
        const val CODE_WRITE_FAILED = "APP_STORE_APP_003"
        const val CODE_DELETE_FAILED = "APP_STORE_APP_004"
        const val CODE_CLONE_LIMIT_REACHED = "APP_VALID_CLONE_001"
    }
}
