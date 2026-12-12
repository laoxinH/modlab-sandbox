package com.modlab.sandbox.core.data.repository

import com.modlab.sandbox.core.common.DispatcherProvider
import com.modlab.sandbox.core.data.local.dao.ModuleScopeDao
import com.modlab.sandbox.core.data.local.dao.VirtualAppDao
import com.modlab.sandbox.core.data.mapper.toDomain
import com.modlab.sandbox.core.data.mapper.toEntity
import com.modlab.sandbox.core.error.AppResult
import com.modlab.sandbox.core.model.VirtualApp
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import javax.inject.Inject
import javax.inject.Singleton

interface SandboxAppRepository {
    fun observeApps(userId: Int = VirtualApp.DEFAULT_USER_ID): Flow<AppResult<List<VirtualApp>>>

    suspend fun getApp(packageName: String, userId: Int = VirtualApp.DEFAULT_USER_ID): AppResult<VirtualApp?>

    suspend fun upsertApp(app: VirtualApp): AppResult<Unit>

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
    }
}
