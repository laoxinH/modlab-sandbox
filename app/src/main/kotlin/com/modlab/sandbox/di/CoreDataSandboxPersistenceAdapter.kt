package com.modlab.sandbox.di

import com.modlab.sandbox.core.data.repository.AppStealthPolicyRepository
import com.modlab.sandbox.core.data.repository.SandboxAppRepository
import com.modlab.sandbox.core.data.repository.UserPreferencesRepository
import com.modlab.sandbox.core.data.repository.XposedModuleRepository
import com.modlab.sandbox.core.error.AppError
import com.modlab.sandbox.core.error.AppResult
import com.modlab.sandbox.core.error.runCatchingResult
import com.modlab.sandbox.core.model.IconBadgePolicy
import com.modlab.sandbox.core.model.ModuleHostingMode
import com.modlab.sandbox.core.model.ModuleScope
import com.modlab.sandbox.core.model.SharedPublicDirectory
import com.modlab.sandbox.core.model.StealthPolicy
import com.modlab.sandbox.core.model.VirtualApp
import com.modlab.sandbox.core.model.XposedModule
import com.modlab.sandbox.engine.sandbox.persistence.IconBadgePolicyProvider
import com.modlab.sandbox.engine.sandbox.persistence.SandboxPersistenceAdapter
import com.modlab.sandbox.engine.sandbox.persistence.SharedPublicDirectoriesProvider
import com.modlab.sandbox.engine.sandbox.persistence.StealthPolicyProvider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Room-backed [SandboxPersistenceAdapter] bridging `engine:sandbox` to `core:data` repositories
 * as the single source of truth, preserving structured [AppResult] errors and rethrowing
 * [CancellationException] without swallowing.
 */
@Singleton
@Suppress("TooManyFunctions")
class CoreDataSandboxPersistenceAdapter @Inject constructor(
    private val appRepository: SandboxAppRepository,
    private val moduleRepository: XposedModuleRepository,
) : SandboxPersistenceAdapter {
    override fun observeApps(userId: Int): Flow<AppResult<List<VirtualApp>>> = guardFlow(
        operation = "observeApps",
        context = mapOf("userId" to userId.toString()),
    ) {
        appRepository.observeApps(userId)
    }

    override fun observeAllApps(): Flow<AppResult<List<VirtualApp>>> = guardFlow(
        operation = "observeAllApps",
    ) {
        appRepository.observeAllApps()
    }

    override suspend fun allocateNextUserId(packageName: String): AppResult<Int> = guardResult(
        operation = "allocateNextUserId",
        context = mapOf("packageName" to packageName),
    ) {
        appRepository.allocateNextUserId(packageName)
    }

    override suspend fun getApp(packageName: String, userId: Int): AppResult<VirtualApp?> = guardResult(
        operation = "getApp",
        context = mapOf("packageName" to packageName, "userId" to userId.toString()),
    ) {
        appRepository.getApp(packageName, userId)
    }

    override suspend fun upsertApp(app: VirtualApp): AppResult<Unit> = guardResult(
        operation = "upsertApp",
        context = mapOf("packageName" to app.packageName, "userId" to app.userId.toString()),
    ) {
        appRepository.upsertApp(app)
    }

    override suspend fun updateAppDisplayAlias(
        packageName: String,
        userId: Int,
        displayAlias: String?,
    ): AppResult<VirtualApp?> = guardResult(
        operation = "updateAppDisplayAlias",
        context = mapOf("packageName" to packageName, "userId" to userId.toString()),
    ) {
        appRepository.updateAppDisplayAlias(packageName, userId, displayAlias)
    }

    override suspend fun deleteApp(packageName: String, userId: Int): AppResult<Boolean> = guardResult(
        operation = "deleteApp",
        context = mapOf("packageName" to packageName, "userId" to userId.toString()),
    ) {
        appRepository.deleteApp(packageName, userId)
    }

    override fun observeModules(): Flow<AppResult<List<XposedModule>>> = guardFlow(
        operation = "observeModules",
    ) {
        moduleRepository.observeModules()
    }

    override suspend fun getModule(packageName: String): AppResult<XposedModule?> = guardResult(
        operation = "getModule",
        context = mapOf("packageName" to packageName),
    ) {
        moduleRepository.getModule(packageName)
    }

    override suspend fun upsertModule(module: XposedModule): AppResult<Unit> = guardResult(
        operation = "upsertModule",
        context = mapOf("packageName" to module.packageName),
    ) {
        moduleRepository.upsertModule(module)
    }

    override suspend fun upsertModules(modules: List<XposedModule>): AppResult<Unit> = guardResult(
        operation = "upsertModules",
        context = mapOf("count" to modules.size.toString()),
    ) {
        moduleRepository.upsertModules(modules)
    }

    override suspend fun setModuleEnabled(packageName: String, enabled: Boolean): AppResult<Boolean> = guardResult(
        operation = "setModuleEnabled",
        context = mapOf("packageName" to packageName, "enabled" to enabled.toString()),
    ) {
        moduleRepository.setModuleEnabled(packageName, enabled)
    }

    override suspend fun updateModuleCompatOptions(
        packageName: String,
        hostingMode: ModuleHostingMode,
        advertiseSystemCapCompat: Boolean,
    ): AppResult<Boolean> = guardResult(
        operation = "updateModuleCompatOptions",
        context = mapOf(
            "packageName" to packageName,
            "hostingMode" to hostingMode.name,
            "advertiseSystemCapCompat" to advertiseSystemCapCompat.toString(),
        ),
    ) {
        moduleRepository.updateModuleCompatOptions(packageName, hostingMode, advertiseSystemCapCompat)
    }

    override suspend fun deleteModule(packageName: String): AppResult<Boolean> = guardResult(
        operation = "deleteModule",
        context = mapOf("packageName" to packageName),
    ) {
        moduleRepository.deleteModule(packageName)
    }

    override fun observeScopesForModule(modulePackageName: String, userId: Int): Flow<AppResult<List<ModuleScope>>> =
        guardFlow(
            operation = "observeScopesForModule",
            context = mapOf("modulePackageName" to modulePackageName, "userId" to userId.toString()),
        ) {
            moduleRepository.observeScopesForModule(modulePackageName, userId)
        }

    override fun observeAllScopesForModule(modulePackageName: String): Flow<AppResult<List<ModuleScope>>> = guardFlow(
        operation = "observeAllScopesForModule",
        context = mapOf("modulePackageName" to modulePackageName),
    ) {
        moduleRepository.observeAllScopesForModule(modulePackageName)
    }

    override suspend fun replaceScopes(
        modulePackageName: String,
        scopes: List<ModuleScope>,
        userId: Int,
    ): AppResult<Unit> = guardResult(
        operation = "replaceScopes",
        context = mapOf(
            "modulePackageName" to modulePackageName,
            "scopeCount" to scopes.size.toString(),
            "userId" to userId.toString(),
        ),
    ) {
        moduleRepository.replaceScopes(modulePackageName, scopes, userId)
    }

    override suspend fun replaceAllScopesForModule(
        modulePackageName: String,
        scopes: List<ModuleScope>,
    ): AppResult<Unit> = guardResult(
        operation = "replaceAllScopesForModule",
        context = mapOf(
            "modulePackageName" to modulePackageName,
            "scopeCount" to scopes.size.toString(),
        ),
    ) {
        moduleRepository.replaceAllScopesForModule(modulePackageName, scopes)
    }

    override suspend fun getScopesForTarget(targetPackageName: String, userId: Int): AppResult<List<ModuleScope>> =
        guardResult(
            operation = "getScopesForTarget",
            context = mapOf("targetPackageName" to targetPackageName, "userId" to userId.toString()),
        ) {
            moduleRepository.observeScopesForTarget(targetPackageName, userId).first()
        }

    private suspend inline fun <T> guardResult(
        operation: String,
        context: Map<String, String> = emptyMap(),
        crossinline block: suspend () -> AppResult<T>,
    ): AppResult<T> = when (
        val outcome = runCatchingResult(
            errorMapper = { cause -> toBridgeError(operation, cause, context) },
        ) {
            block()
        }
    ) {
        is AppResult.Success -> outcome.data
        is AppResult.Failure -> outcome
    }

    private fun <T> guardFlow(
        operation: String,
        context: Map<String, String> = emptyMap(),
        source: () -> Flow<AppResult<T>>,
    ): Flow<AppResult<T>> = flow {
        emitAll(source())
    }.catch { cause ->
        if (cause is CancellationException) throw cause
        emit(AppResult.Failure(toBridgeError(operation, cause, context)))
    }

    private fun toBridgeError(operation: String, cause: Throwable, context: Map<String, String>): AppError.Storage =
        AppError.Storage(
            location = "$BRIDGE_LOCATION/$operation",
            code = CODE_BRIDGE_FAILED,
            message = "Sandbox persistence bridge failed during $operation: ${cause.message}",
            cause = cause,
            context = context,
        )

    companion object {
        private const val BRIDGE_LOCATION = "bridge:sandbox_persistence"
        const val CODE_BRIDGE_FAILED = "APP_STORE_BRIDGE_001"
    }
}

@Singleton
class CoreDataSharedPublicDirectoriesProvider @Inject constructor(
    private val preferencesRepository: UserPreferencesRepository,
) : SharedPublicDirectoriesProvider {
    override suspend fun getSharedDirectories(): Set<SharedPublicDirectory> =
        when (val result = preferencesRepository.observePreferences().first()) {
            is AppResult.Success -> result.data.sharedPublicDirectories
            is AppResult.Failure -> emptySet()
        }
}

@Singleton
class CoreDataStealthPolicyProvider @Inject constructor(
    private val preferencesRepository: UserPreferencesRepository,
    private val appStealthPolicyRepository: AppStealthPolicyRepository,
) : StealthPolicyProvider {
    override suspend fun getStealthPolicy(): StealthPolicy =
        when (val result = preferencesRepository.observePreferences().first()) {
            is AppResult.Success -> result.data.stealthPolicy
            is AppResult.Failure -> StealthPolicy()
        }

    override suspend fun getStealthPolicyForApp(packageName: String, userId: Int): StealthPolicy {
        val globalPolicy = getStealthPolicy()
        val override = (appStealthPolicyRepository.getOverrideForApp(packageName, userId) as? AppResult.Success)?.data
        return override?.resolveEffectivePolicy(globalPolicy) ?: globalPolicy
    }

    override suspend fun isNativeIoDebugLogEnabled(): Boolean =
        when (val result = preferencesRepository.observePreferences().first()) {
            is AppResult.Success -> result.data.nativeIoDebugLogEnabled
            is AppResult.Failure -> false
        }
}

@Singleton
class CoreDataIconBadgePolicyProvider @Inject constructor(
    private val preferencesRepository: UserPreferencesRepository,
) : IconBadgePolicyProvider {
    override suspend fun getIconBadgePolicy(): IconBadgePolicy =
        when (val result = preferencesRepository.observePreferences().first()) {
            is AppResult.Success -> result.data.iconBadgePolicy
            is AppResult.Failure -> IconBadgePolicy()
        }
}
