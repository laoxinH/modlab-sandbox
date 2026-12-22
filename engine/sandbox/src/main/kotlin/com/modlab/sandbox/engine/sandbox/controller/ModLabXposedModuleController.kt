package com.modlab.sandbox.engine.sandbox.controller

import com.modlab.sandbox.core.common.DefaultDispatcherProvider
import com.modlab.sandbox.core.common.DispatcherProvider
import com.modlab.sandbox.core.common.logging.ModLabLogger
import com.modlab.sandbox.core.common.logging.NoOpModLabLogger
import com.modlab.sandbox.core.error.AppResult
import com.modlab.sandbox.core.error.EngineError
import com.modlab.sandbox.core.error.runCatchingResult
import com.modlab.sandbox.core.model.ModuleHostingMode
import com.modlab.sandbox.core.model.ModuleScope
import com.modlab.sandbox.core.model.ModuleSource
import com.modlab.sandbox.core.model.XposedModule
import com.modlab.sandbox.engine.api.XposedModuleController
import com.modlab.sandbox.engine.sandbox.ipc.HostXposedServiceHandshakeClient
import com.modlab.sandbox.engine.sandbox.path.SandboxPathLayout
import com.modlab.sandbox.engine.sandbox.persistence.SandboxPersistenceAdapter
import com.modlab.sandbox.engine.sandbox.pkg.ApkPackageParser
import com.modlab.sandbox.engine.sandbox.pkg.VirtualComponentKind
import com.modlab.sandbox.engine.sandbox.pkg.VirtualPackageRecord
import com.modlab.sandbox.engine.xposed.AndroidHostPackageProvider
import com.modlab.sandbox.engine.xposed.DualSourceModuleLoader
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Production implementation of [XposedModuleController] managing host-installed and locally imported
 * `libxposed API 102` modules and their per-package scopes via [SandboxPersistenceAdapter].
 */
@Singleton
class ModLabXposedModuleController @Inject constructor(
    private val persistence: SandboxPersistenceAdapter,
    private val moduleLoader: DualSourceModuleLoader,
    private val pathLayout: SandboxPathLayout,
    private val apkPackageParser: ApkPackageParser,
    private val dispatchers: DispatcherProvider = DefaultDispatcherProvider,
    private val logger: ModLabLogger = NoOpModLabLogger,
    private val hostHandshakeClient: HostXposedServiceHandshakeClient? = null,
) : XposedModuleController {
    override fun observeModules(): Flow<List<XposedModule>> = persistence.observeModules().map { result ->
        when (result) {
            is AppResult.Success -> result.data

            is AppResult.Failure -> {
                logger.e(
                    TAG,
                    "Failed to observe Xposed modules",
                    mapOf("code" to result.error.code),
                    result.error.cause,
                )
                emptyList()
            }
        }
    }

    override suspend fun refreshHostModules(): AppResult<List<XposedModule>> = withContext(dispatchers.io) {
        when (val discoveredResult = moduleLoader.discoverHostModules()) {
            is AppResult.Failure -> discoveredResult

            is AppResult.Success -> {
                val existingList = (persistence.observeModules().first() as? AppResult.Success)?.data.orEmpty()
                val existingByPkg = existingList.associateBy { it.packageName }
                val merged = discoveredResult.data.map { discovered ->
                    val existing = existingByPkg[discovered.module.packageName]
                    discovered.module.copy(
                        isEnabled = existing?.isEnabled ?: false,
                        hostingMode = existing?.hostingMode ?: ModuleHostingMode.HOST_DIRECT,
                        advertiseSystemCapCompat = existing?.advertiseSystemCapCompat ?: false,
                    )
                }
                val discoveredPkgs = merged.mapTo(hashSetOf()) { it.packageName }
                val staleHostModules = existingList.filter { module ->
                    module.source == ModuleSource.HOST_INSTALLED && module.packageName !in discoveredPkgs
                }
                staleHostModules.forEach { stale ->
                    persistence.deleteModule(stale.packageName)
                }
                when (val saveResult = persistence.upsertModules(merged)) {
                    is AppResult.Failure -> saveResult
                    is AppResult.Success -> AppResult.Success(merged)
                }
            }
        }
    }

    override suspend fun importLocalModule(apkPath: String): AppResult<XposedModule> = withContext(dispatchers.io) {
        val sourceFile = File(apkPath)
        val parsedRecord = (apkPackageParser.parseArchive(apkPath) as? AppResult.Success)?.data
        val resolvedPkg = parsedRecord?.packageName ?: sourceFile.nameWithoutExtension
        val settingsActivity = parsedRecord?.let(::resolveLocalSettingsActivity)
        val hasServiceProvider = parsedRecord?.components?.let { components ->
            com.modlab.sandbox.engine.sandbox.bootstrap.XposedServiceHandshakeInjector.hasXposedServiceProvider(
                components,
            )
        } == true
        val hasCustomProvider = parsedRecord?.components?.any { comp ->
            comp.kind == VirtualComponentKind.PROVIDER &&
                comp.authorities.any { auth ->
                    AndroidHostPackageProvider.isCustomModuleProvider(comp.className, auth)
                }
        } == true

        when (
            val inspected = moduleLoader.inspectLocalApk(
                apkFile = sourceFile,
                packageName = resolvedPkg,
                displayName = parsedRecord?.label,
                versionName = parsedRecord?.versionName,
                settingsActivityClassName = settingsActivity,
                hasXposedServiceProvider = hasServiceProvider,
                hasCustomContentProvider = hasCustomProvider,
            )
        ) {
            is AppResult.Failure -> inspected

            is AppResult.Success -> {
                val existing = (persistence.getModule(resolvedPkg) as? AppResult.Success)?.data
                val moduleToPersist = inspected.data.module.copy(
                    isEnabled = existing?.isEnabled ?: false,
                    hostingMode = existing?.hostingMode ?: ModuleHostingMode.HOST_DIRECT,
                    advertiseSystemCapCompat = existing?.advertiseSystemCapCompat ?: false,
                )
                stageAndPersistModule(sourceFile, moduleToPersist)
            }
        }
    }

    override suspend fun setModuleEnabled(packageName: String, enabled: Boolean): AppResult<Unit> =
        withContext(dispatchers.io) {
            val validationError = SandboxPathLayout.validatePackageName(packageName)
            if (validationError != null) return@withContext AppResult.Failure(validationError)

            when (val updated = persistence.setModuleEnabled(packageName, enabled)) {
                is AppResult.Failure -> updated

                is AppResult.Success -> if (updated.data) {
                    AppResult.Success(Unit)
                } else {
                    AppResult.Failure(
                        EngineError.Xposed(
                            modulePackage = packageName,
                            code = CODE_MODULE_NOT_FOUND,
                            message = "Xposed module '$packageName' not found",
                        ),
                    )
                }
            }
        }

    override suspend fun updateScopes(modulePackageName: String, scopes: List<ModuleScope>): AppResult<Unit> =
        withContext(dispatchers.io) {
            val validationError = SandboxPathLayout.validatePackageName(modulePackageName, "modulePackageName")
            if (validationError != null) return@withContext AppResult.Failure(validationError)
            persistence.replaceAllScopesForModule(modulePackageName, scopes)
        }

    override suspend fun deliverHostXposedServiceBinder(modulePackageName: String): AppResult<Boolean> =
        withContext(dispatchers.io) {
            hostHandshakeClient?.deliverBinderToHostModule(modulePackageName) ?: AppResult.Success(false)
        }

    override suspend fun isHostPackageInstalled(packageName: String): Boolean = withContext(dispatchers.io) {
        hostHandshakeClient?.isHostPackageInstalled(packageName) == true
    }

    override suspend fun updateModuleCompatOptions(
        packageName: String,
        hostingMode: ModuleHostingMode,
        advertiseSystemCapCompat: Boolean,
    ): AppResult<Unit> = withContext(dispatchers.io) {
        val validationError = SandboxPathLayout.validatePackageName(packageName)
        if (validationError != null) return@withContext AppResult.Failure(validationError)
        when (val updated = persistence.updateModuleCompatOptions(packageName, hostingMode, advertiseSystemCapCompat)) {
            is AppResult.Failure -> updated

            is AppResult.Success -> if (updated.data) {
                AppResult.Success(Unit)
            } else {
                AppResult.Failure(
                    EngineError.Xposed(
                        modulePackage = packageName,
                        code = CODE_MODULE_NOT_FOUND,
                        message = "Xposed module '$packageName' not found",
                    ),
                )
            }
        }
    }

    private suspend fun stageAndPersistModule(
        sourceFile: File,
        inspectedModule: XposedModule,
    ): AppResult<XposedModule> {
        val pkgName = inspectedModule.packageName
        val validationError = SandboxPathLayout.validatePackageName(pkgName)
        if (validationError != null) return AppResult.Failure(validationError)

        val copyResult = runCatchingResult(
            errorMapper = { cause ->
                EngineError.Xposed(
                    modulePackage = pkgName,
                    code = CODE_MODULE_STAGE_IO,
                    message = "Failed to copy local module APK into sandbox modules dir: ${cause.message}",
                    cause = cause,
                )
            },
        ) {
            val dest = File(pathLayout.moduleApkPath(pkgName))
            dest.parentFile?.mkdirs()
            if (dest.exists()) dest.setWritable(true)
            sourceFile.copyTo(dest, overwrite = true)
            // Android 14+ (API 34+) rejects PathClassLoader on writable APK/DEX files.
            dest.setReadOnly()
            dest.absolutePath
        }
        return when (copyResult) {
            is AppResult.Failure -> copyResult

            is AppResult.Success -> {
                val stagedModule = inspectedModule.copy(apkPath = copyResult.data)
                when (val saveResult = persistence.upsertModule(stagedModule)) {
                    is AppResult.Failure -> saveResult
                    is AppResult.Success -> AppResult.Success(stagedModule)
                }
            }
        }
    }

    companion object {
        private const val TAG = "XposedModuleController"
        const val CODE_MODULE_NOT_FOUND = "ENG_XP_MODULE_NOT_FOUND"
        const val CODE_MODULE_STAGE_IO = "ENG_XP_STAGE_IO"
        private const val ACTION_MAIN = "android.intent.action.MAIN"

        internal fun resolveLocalSettingsActivity(record: VirtualPackageRecord): String? {
            val activities = record.components.filter { it.kind == VirtualComponentKind.ACTIVITY }
            for (category in AndroidHostPackageProvider.SETTINGS_CATEGORIES_PRIORITY) {
                val match = activities.firstOrNull { comp ->
                    comp.intentFilters.any { filter ->
                        ACTION_MAIN in filter.actions && category in filter.categories
                    }
                }
                if (match != null) return match.className
            }
            return null
        }
    }
}
