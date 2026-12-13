package com.modlab.sandbox.core.data.repository

import com.modlab.sandbox.core.common.DispatcherProvider
import com.modlab.sandbox.core.data.local.dao.AppStealthPolicyDao
import com.modlab.sandbox.core.data.mapper.toDomain
import com.modlab.sandbox.core.data.mapper.toEntity
import com.modlab.sandbox.core.error.AppResult
import com.modlab.sandbox.core.model.AppStealthPolicyOverride
import com.modlab.sandbox.core.model.VirtualApp
import kotlinx.coroutines.flow.Flow
import javax.inject.Inject
import javax.inject.Singleton

interface AppStealthPolicyRepository {
    fun observeAllOverrides(): Flow<AppResult<List<AppStealthPolicyOverride>>>

    fun observeOverrideForApp(
        packageName: String,
        userId: Int = VirtualApp.DEFAULT_USER_ID,
    ): Flow<AppResult<AppStealthPolicyOverride?>>

    suspend fun getOverrideForApp(
        packageName: String,
        userId: Int = VirtualApp.DEFAULT_USER_ID,
    ): AppResult<AppStealthPolicyOverride?>

    suspend fun saveOverride(override: AppStealthPolicyOverride): AppResult<Unit>

    suspend fun clearOverride(packageName: String, userId: Int = VirtualApp.DEFAULT_USER_ID): AppResult<Boolean>
}

@Singleton
class DefaultAppStealthPolicyRepository(
    private val dao: AppStealthPolicyDao,
    private val dispatchers: DispatcherProvider,
    private val clock: () -> Long,
) : AppStealthPolicyRepository {
    @Inject
    constructor(
        dao: AppStealthPolicyDao,
        dispatchers: DispatcherProvider,
    ) : this(dao = dao, dispatchers = dispatchers, clock = System::currentTimeMillis)

    override fun observeAllOverrides(): Flow<AppResult<List<AppStealthPolicyOverride>>> = dao.observeAll()
        .toSafeStorageFlow(
            dispatcher = dispatchers.io,
            location = LOCATION,
            code = CODE_OBSERVE_FAILED,
        ) { entities -> entities.map { it.toDomain() } }

    override fun observeOverrideForApp(packageName: String, userId: Int): Flow<AppResult<AppStealthPolicyOverride?>> =
        dao.observeForApp(packageName, userId)
            .toSafeStorageFlow(
                dispatcher = dispatchers.io,
                location = LOCATION,
                code = CODE_OBSERVE_FAILED,
                context = mapOf("packageName" to packageName, "userId" to userId.toString()),
            ) { entity -> entity?.toDomain() }

    override suspend fun getOverrideForApp(packageName: String, userId: Int): AppResult<AppStealthPolicyOverride?> {
        val validation = validatePackageName(packageName) ?: validateUserId(userId)
        if (validation != null) return AppResult.Failure(validation)
        return safeStorageCall(
            dispatcher = dispatchers.io,
            location = LOCATION,
            code = CODE_GET_FAILED,
            context = mapOf("packageName" to packageName, "userId" to userId.toString()),
        ) {
            dao.getForApp(packageName, userId)?.toDomain()
        }
    }

    override suspend fun saveOverride(override: AppStealthPolicyOverride): AppResult<Unit> {
        val validation = validatePackageName(override.packageName) ?: validateUserId(override.userId)
        if (validation != null) return AppResult.Failure(validation)
        return safeStorageCall(
            dispatcher = dispatchers.io,
            location = LOCATION,
            code = CODE_SAVE_FAILED,
            context = mapOf(
                "packageName" to override.packageName,
                "userId" to override.userId.toString(),
                "mode" to override.mode.name,
            ),
        ) {
            dao.upsert(override.toEntity(nowMs = clock()))
        }
    }

    override suspend fun clearOverride(packageName: String, userId: Int): AppResult<Boolean> {
        val validation = validatePackageName(packageName) ?: validateUserId(userId)
        if (validation != null) return AppResult.Failure(validation)
        return safeStorageCall(
            dispatcher = dispatchers.io,
            location = LOCATION,
            code = CODE_DELETE_FAILED,
            context = mapOf("packageName" to packageName, "userId" to userId.toString()),
        ) {
            dao.deleteForApp(packageName, userId) > 0
        }
    }

    companion object {
        private const val LOCATION = "room:app_stealth_policies"
        const val CODE_OBSERVE_FAILED = "APP_STORE_STEALTH_OBSERVE"
        const val CODE_GET_FAILED = "APP_STORE_STEALTH_GET"
        const val CODE_SAVE_FAILED = "APP_STORE_STEALTH_SAVE"
        const val CODE_DELETE_FAILED = "APP_STORE_STEALTH_DELETE"
    }
}
