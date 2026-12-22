package com.modlab.sandbox.engine.sandbox.ipc

import com.modlab.sandbox.core.common.logging.ModLabLogger
import com.modlab.sandbox.core.common.logging.NoOpModLabLogger
import com.modlab.sandbox.core.error.AppResult
import com.modlab.sandbox.core.error.EngineError
import com.modlab.sandbox.engine.sandbox.pkg.VirtualComponentResolver
import com.modlab.sandbox.engine.sandbox.pkg.VirtualPackageRecord
import com.modlab.sandbox.engine.sandbox.pkg.VirtualPackageStore
import com.modlab.sandbox.engine.sandbox.process.ProcessSlotPool
import kotlinx.coroutines.flow.first
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/**
 * Host-side resolver enabling cross-app virtual `ContentProvider` routing and sibling virtual
 * package lookups across `:p0`..`:p15` guest slots.
 */
internal class SandboxVirtualProviderResolverHost(
    private val packageStore: VirtualPackageStore,
    private val componentResolver: VirtualComponentResolver,
    private val listPersistedPackagesForUser: suspend (Int) -> List<String>,
    private val resolveOrHydratePackage: suspend (String, Int) -> AppResult<VirtualPackageRecord>,
    private val resolveComponentSlot: suspend (
        packageName: String,
        processName: String,
        userId: Int,
    ) -> AppResult<ComponentSlotResolutionPayload>,
    private val isHostInstalledXposedModule: suspend (String) -> Boolean = { false },
    private val logger: ModLabLogger = NoOpModLabLogger,
    private val json: Json = Json { ignoreUnknownKeys = true },
) {
    suspend fun resolveProviderAuthorityJson(authority: String, userId: Int): AppResult<String> =
        when (val result = resolveProviderAuthority(authority, userId)) {
            is AppResult.Failure -> result
            is AppResult.Success -> AppResult.Success(json.encodeToString(result.data))
        }

    suspend fun resolveProviderAuthority(authority: String, userId: Int): AppResult<ComponentSlotResolutionPayload> {
        val cleanAuthority = authority.trim()
        val provider = cleanAuthority.takeIf { it.isNotBlank() }?.let { findProviderComponent(it, userId) }
            ?: return AppResult.Failure(notFoundError(cleanAuthority))
        if (isHostInstalledXposedModule(provider.packageName)) {
            logger.i(
                TAG,
                "Passing through ContentProvider authority owned by host-installed Xposed module",
                mapOf("authority" to cleanAuthority, "ownerPackage" to provider.packageName),
            )
            return AppResult.Failure(notFoundError(cleanAuthority))
        }

        val targetProcess = ProcessSlotPool.normalizeProcessName(provider.packageName, provider.processName)
        logger.i(
            TAG,
            "Resolved cross-app virtual ContentProvider authority",
            mapOf(
                "authority" to cleanAuthority,
                "ownerPackage" to provider.packageName,
                "targetProcess" to targetProcess,
                "userId" to userId.toString(),
            ),
        )
        return resolveComponentSlot(provider.packageName, targetProcess, userId)
    }

    suspend fun fetchVirtualPackageJson(packageName: String, userId: Int): AppResult<String> {
        if (isHostInstalledXposedModule(packageName)) {
            return AppResult.Failure(notFoundError(packageName))
        }
        return when (val resolved = resolveOrHydratePackage(packageName, userId)) {
            is AppResult.Failure -> resolved
            is AppResult.Success -> AppResult.Success(json.encodeToString(resolved.data.toDto()))
        }
    }

    private suspend fun findProviderComponent(authority: String, userId: Int) =
        componentResolver.resolveProviderByAuthority(authority, userId) ?: run {
            hydrateMissingPackages(userId)
            componentResolver.resolveProviderByAuthority(authority, userId)
        }

    private suspend fun hydrateMissingPackages(userId: Int) {
        val persistedPackages = runCatching { listPersistedPackagesForUser(userId) }.getOrDefault(emptyList())
        for (pkg in persistedPackages) {
            if (!packageStore.contains(pkg, userId) && !isHostInstalledXposedModule(pkg)) {
                resolveOrHydratePackage(pkg, userId)
            }
        }
    }

    private fun notFoundError(authority: String): EngineError.Package = EngineError.Package(
        packageName = authority,
        code = CODE_PROVIDER_NOT_VIRTUAL,
        message = "Authority '$authority' is not owned by any sandboxed package",
    )

    companion object {
        private const val TAG = "VirtualProviderHost"
        const val CODE_PROVIDER_NOT_VIRTUAL = "ENG_PKG_PROVIDER_NOT_VIRTUAL"

        suspend fun loadPersistedPackageNames(
            observeApps: () -> kotlinx.coroutines.flow.Flow<AppResult<List<com.modlab.sandbox.core.model.VirtualApp>>>,
        ): List<String> = (observeApps().first() as? AppResult.Success)
            ?.data
            .orEmpty()
            .map { it.packageName }
            .distinct()
            .sorted()
    }
}
