package com.modlab.sandbox.engine.sandbox.ipc

import android.os.IBinder
import com.modlab.sandbox.core.common.logging.ModLabLogger
import com.modlab.sandbox.core.common.logging.NoOpModLabLogger
import com.modlab.sandbox.core.error.AppResult
import com.modlab.sandbox.core.error.EngineError
import com.modlab.sandbox.core.model.ModLabVersion
import com.modlab.sandbox.core.model.ModuleScope
import com.modlab.sandbox.core.model.VirtualApp
import com.modlab.sandbox.engine.sandbox.bootstrap.ModuleRuntimeAssetPreparer
import com.modlab.sandbox.engine.sandbox.path.SandboxPathLayout
import com.modlab.sandbox.engine.sandbox.persistence.SandboxPersistenceAdapter
import com.modlab.sandbox.engine.sandbox.process.SandboxCoreCoordinator
import com.modlab.sandbox.engine.xposed.ModLabXposedInterface
import com.modlab.sandbox.engine.xposed.ModLabXposedServiceStub
import com.modlab.sandbox.engine.xposed.ModuleRemoteStorage
import com.modlab.sandbox.engine.xposed.XposedServiceBackend
import io.github.libxposed.service.HookedProcess
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import java.util.concurrent.ConcurrentHashMap

/**
 * Host-process registry vending per-module [ModLabXposedServiceStub] binders (`IXposedService` API 102)
 * backed by ModLab's Room scope persistence and shared [ModuleRemoteStorage].
 */
class XposedServiceHostRegistry(
    private val pathLayout: SandboxPathLayout,
    private val persistence: SandboxPersistenceAdapter,
    private val coreCoordinator: SandboxCoreCoordinator,
    private val hostUid: Int,
    private val frameworkVersion: String = DEFAULT_FRAMEWORK_VERSION,
    private val frameworkVersionCode: Long = DEFAULT_FRAMEWORK_VERSION_CODE,
    private val moduleVersionCodeResolver: (String) -> Long = { 0L },
    private val logger: ModLabLogger = NoOpModLabLogger,
) {
    private val stubsByModule = ConcurrentHashMap<String, ModLabXposedServiceStub>()

    internal val backend = object : XposedServiceBackend {
        override val frameworkVersion: String = this@XposedServiceHostRegistry.frameworkVersion
        override val frameworkVersionCode: Long = this@XposedServiceHostRegistry.frameworkVersionCode

        override fun getScope(modulePackage: String): List<String> = readModuleScopePackages(modulePackage)

        override fun requestScope(modulePackage: String, packages: List<String>): AppResult<List<String>> =
            approveScopePackages(modulePackage, packages)

        override fun removeScope(modulePackage: String, packages: List<String>): AppResult<Unit> =
            removeScopePackages(modulePackage, packages)

        override fun getRunningTargets(modulePackage: String): List<HookedProcess> =
            collectRunningTargets(modulePackage)

        override fun getFrameworkProperties(modulePackage: String): Long =
            resolveModuleFrameworkProperties(modulePackage)
    }

    fun getOrCreateServiceBinder(modulePackage: String): AppResult<IBinder> {
        val validationError = SandboxPathLayout.validatePackageName(modulePackage, "modulePackage")
        if (validationError != null) return AppResult.Failure(validationError)
        val stub = stubsByModule.computeIfAbsent(modulePackage) { pkg ->
            val storageDir = ModuleRuntimeAssetPreparer.moduleStorageDir(pathLayout.sandboxRoot, pkg)
            logger.i(
                TAG,
                "Created IXposedService API 102 binder for sandboxed module",
                mapOf("module" to pkg, "storageDir" to storageDir.absolutePath),
            )
            ModLabXposedServiceStub(
                modulePackage = pkg,
                remoteStorage = ModuleRemoteStorage(storageDir),
                backend = backend,
            )
        }
        return AppResult.Success(stub.asBinder())
    }

    private fun readModuleScopePackages(modulePackage: String): List<String> = runBlocking {
        val explicit = (persistence.observeAllScopesForModule(modulePackage).first() as? AppResult.Success)
            ?.data
            .orEmpty()
            .map { it.targetPackageName }
            .distinct()
        if (explicit.isNotEmpty()) {
            explicit
        } else {
            val module = (persistence.getModule(modulePackage) as? AppResult.Success)?.data
            if (module?.staticScope == true) module.defaultScopes.distinct() else emptyList()
        }
    }

    private fun resolveModuleFrameworkProperties(modulePackage: String): Long = runBlocking {
        val module = (persistence.getModule(modulePackage) as? AppResult.Success)?.data
        ModLabXposedInterface.resolveFrameworkProperties(module?.advertiseSystemCapCompat == true)
    }

    private fun approveScopePackages(modulePackage: String, requested: List<String>): AppResult<List<String>> =
        runBlocking {
            val allowedRequested = requested.filterNot { it in SYSTEM_SCOPE_DENYLIST }
            if (allowedRequested.size != requested.size) {
                logger.i(
                    TAG,
                    "Ignored non-sandbox system packages in module requestScope",
                    mapOf(
                        "module" to modulePackage,
                        "ignored" to requested.filter { it in SYSTEM_SCOPE_DENYLIST }.joinToString(","),
                    ),
                )
            }
            val existing = (persistence.observeAllScopesForModule(modulePackage).first() as? AppResult.Success)
                ?.data
                .orEmpty()
            val merged = LinkedHashMap<Pair<String, Int>, ModuleScope>()
            existing.forEach { scope -> merged[scope.targetPackageName to scope.userId] = scope }
            val installedApps = (persistence.observeAllApps().first() as? AppResult.Success)?.data.orEmpty()
            for (pkg in allowedRequested) {
                val matchingUsers = installedApps.filter { it.packageName == pkg }.map { it.userId }.distinct()
                val targetUsers = matchingUsers.ifEmpty { listOf(VirtualApp.DEFAULT_USER_ID) }
                targetUsers.forEach { userId ->
                    merged[pkg to userId] = ModuleScope(
                        modulePackageName = modulePackage,
                        targetPackageName = pkg,
                        userId = userId,
                    )
                }
            }
            when (val saved = persistence.replaceAllScopesForModule(modulePackage, merged.values.toList())) {
                is AppResult.Failure -> saved
                is AppResult.Success -> AppResult.Success(allowedRequested)
            }
        }

    private fun removeScopePackages(modulePackage: String, toRemove: List<String>): AppResult<Unit> = runBlocking {
        val removeSet = toRemove.toSet()
        val existing = (persistence.observeAllScopesForModule(modulePackage).first() as? AppResult.Success)
            ?.data
            .orEmpty()
        val remaining = existing.filterNot { it.targetPackageName in removeSet }
        persistence.replaceAllScopesForModule(modulePackage, remaining)
    }

    internal fun resolveModuleVersionCode(modulePackage: String): Long = runBlocking {
        val persisted = (persistence.getApp(modulePackage, VirtualApp.DEFAULT_USER_ID) as? AppResult.Success)
            ?.data
            ?.versionCode
            ?.takeIf { it > 0L }
        persisted ?: moduleVersionCodeResolver(modulePackage).coerceAtLeast(0L)
    }

    private fun collectRunningTargets(modulePackage: String): List<HookedProcess> {
        val scopedPackages = readModuleScopePackages(modulePackage).toSet()
        if (scopedPackages.isEmpty()) return emptyList()
        val resolvedVersionCode = resolveModuleVersionCode(modulePackage)
        return coreCoordinator.observeSlots().value
            .filter { slot -> slot.isActive && slot.packageName in scopedPackages }
            .map { slot ->
                HookedProcess().apply {
                    targetId = slot.slotIndex.toLong() + 1L
                    uid = hostUid
                    pid = slot.pid ?: 0
                    processName = slot.effectiveProcessName ?: slot.packageName.orEmpty()
                    state = HookedProcess.TARGET_STATE_UP_TO_DATE
                    loadedVersionCode = resolvedVersionCode
                }
            }
    }

    companion object {
        private const val TAG = "XposedServiceHost"
        const val DEFAULT_FRAMEWORK_VERSION = ModLabVersion.VERSION_NAME
        const val DEFAULT_FRAMEWORK_VERSION_CODE = ModLabVersion.VERSION_CODE
        const val CODE_SERVICE_UNAVAILABLE = "ENG_XP_SERVICE_UNAVAILABLE"
        private val SYSTEM_SCOPE_DENYLIST = setOf("android", "system")

        fun unavailableError(modulePackage: String): EngineError.Xposed = EngineError.Xposed(
            modulePackage = modulePackage,
            code = CODE_SERVICE_UNAVAILABLE,
            message = "Host XposedService registry is not available",
        )
    }
}
