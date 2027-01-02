package com.modlab.sandbox.engine.sandbox.controller

import com.modlab.sandbox.core.common.DefaultDispatcherProvider
import com.modlab.sandbox.core.common.DispatcherProvider
import com.modlab.sandbox.core.common.logging.ModLabLogger
import com.modlab.sandbox.core.common.logging.NoOpModLabLogger
import com.modlab.sandbox.core.error.AppResult
import com.modlab.sandbox.core.error.EngineError
import com.modlab.sandbox.core.error.runCatchingResult
import com.modlab.sandbox.core.model.ModuleDiscoveryFailure
import com.modlab.sandbox.core.model.ModuleHostingMode
import com.modlab.sandbox.core.model.ModuleScope
import com.modlab.sandbox.core.model.ModuleSource
import com.modlab.sandbox.core.model.VirtualApp
import com.modlab.sandbox.core.model.XposedLogEntry
import com.modlab.sandbox.core.model.XposedLogLevel
import com.modlab.sandbox.core.model.XposedModule
import com.modlab.sandbox.engine.api.XposedModuleController
import com.modlab.sandbox.engine.sandbox.diagnostics.XposedLogRingBuffer
import com.modlab.sandbox.engine.sandbox.ipc.HostXposedServiceHandshakeClient
import com.modlab.sandbox.engine.sandbox.path.SandboxPathLayout
import com.modlab.sandbox.engine.sandbox.persistence.SandboxPersistenceAdapter
import com.modlab.sandbox.engine.sandbox.pkg.ApkPackageParser
import com.modlab.sandbox.engine.sandbox.pkg.VirtualComponentKind
import com.modlab.sandbox.engine.sandbox.pkg.VirtualPackageRecord
import com.modlab.sandbox.engine.xposed.AndroidHostPackageProvider
import com.modlab.sandbox.engine.xposed.DualSourceModuleLoader
import com.modlab.sandbox.engine.xposed.HostModuleDiscoveryReport
import com.modlab.sandbox.engine.xposed.XposedModuleMetadataParser
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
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
    private val xposedLogRingBuffer: XposedLogRingBuffer = XposedLogRingBuffer(),
) : XposedModuleController {
    private val discoveryFailuresState = MutableStateFlow<Map<String, ModuleDiscoveryFailure>>(emptyMap())
    override val discoveryFailures: StateFlow<Map<String, ModuleDiscoveryFailure>> =
        discoveryFailuresState.asStateFlow()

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
            is AppResult.Success -> applyHostDiscoveryReport(discoveredResult.data)
        }
    }

    private suspend fun applyHostDiscoveryReport(report: HostModuleDiscoveryReport): AppResult<List<XposedModule>> {
        val existingList = (persistence.observeModules().first() as? AppResult.Success)?.data.orEmpty()
        val existingByPkg = existingList.associateBy { it.packageName }
        val merged = mergeDiscoveredHostModules(report, existingByPkg)
        val discoveredPkgs = merged.mapTo(hashSetOf()) { it.packageName }
        val surfacedFailures = collectInitialFailures(report, existingByPkg)

        reconcileMissingHostModules(
            existingList = existingList,
            discoveredPkgs = discoveredPkgs,
            report = report,
            surfacedFailures = surfacedFailures,
        )

        discoveryFailuresState.value = surfacedFailures.toMap()
        return when (val saveResult = persistence.upsertModules(merged)) {
            is AppResult.Failure -> saveResult
            is AppResult.Success -> AppResult.Success(merged)
        }
    }

    private fun mergeDiscoveredHostModules(
        report: HostModuleDiscoveryReport,
        existingByPkg: Map<String, XposedModule>,
    ): List<XposedModule> = report.discovered.map { discovered ->
        val existing = existingByPkg[discovered.module.packageName]
        discovered.module.copy(
            isEnabled = existing?.isEnabled ?: false,
            hostingMode = existing?.hostingMode ?: ModuleHostingMode.HOST_DIRECT,
            advertiseSystemCapCompat = existing?.advertiseSystemCapCompat ?: false,
        )
    }

    private fun collectInitialFailures(
        report: HostModuleDiscoveryReport,
        existingByPkg: Map<String, XposedModule>,
    ): LinkedHashMap<String, ModuleDiscoveryFailure> {
        val result = linkedMapOf<String, ModuleDiscoveryFailure>()
        for (failure in report.parseFailures) {
            if (failure.packageName in existingByPkg || failure.errorCode in SURFACED_NEW_FAILURE_CODES) {
                result[failure.packageName] = failure
            }
        }
        return result
    }

    private suspend fun reconcileMissingHostModules(
        existingList: List<XposedModule>,
        discoveredPkgs: Set<String>,
        report: HostModuleDiscoveryReport,
        surfacedFailures: MutableMap<String, ModuleDiscoveryFailure>,
    ) {
        val failuresByPkg = report.parseFailures.associateBy { it.packageName }
        val missingFromDiscovery = existingList.filter { module ->
            module.source == ModuleSource.HOST_INSTALLED && module.packageName !in discoveredPkgs
        }
        for (existing in missingFromDiscovery) {
            val stillInstalled = existing.packageName in report.installedHostPackages ||
                isHostPackageInstalled(existing.packageName)
            if (!stillInstalled) {
                persistence.deleteModule(existing.packageName)
            } else {
                val failure = failuresByPkg[existing.packageName] ?: ModuleDiscoveryFailure(
                    packageName = existing.packageName,
                    errorCode = XposedModuleMetadataParser.CODE_MISSING_MODULE_PROP,
                    reason = "本机已安装该模块，但本次扫描未解析到有效 Xposed（API 101–102 / 旧版 82–93）元数据；已保留启用状态与配置",
                    apkPath = existing.apkPath,
                )
                surfacedFailures[existing.packageName] = failure
                recordDiscoveryFailureDiagnostic(failure)
            }
        }
    }

    private fun recordDiscoveryFailureDiagnostic(failure: ModuleDiscoveryFailure) {
        logger.w(
            TAG,
            "Preserving host Xposed module after parse failure",
            mapOf(
                "module" to failure.packageName,
                "code" to failure.errorCode,
                "apkPath" to failure.apkPath,
                "reason" to failure.reason,
            ),
        )
        xposedLogRingBuffer.appendBatch(
            listOf(
                XposedLogEntry(
                    id = 0L,
                    timestampMs = System.currentTimeMillis(),
                    level = XposedLogLevel.WARN,
                    modulePackage = failure.packageName,
                    targetPackage = "",
                    userId = VirtualApp.DEFAULT_USER_ID,
                    slotIndex = -1,
                    tag = TAG,
                    message = "[${failure.errorCode}] ${failure.reason}",
                ),
            ),
        )
    }

    override suspend fun inspectLocalModuleForImport(apkPath: String): AppResult<XposedModule> =
        withContext(dispatchers.io) {
            parseAndInspectLocalApk(apkPath)
        }

    override suspend fun importLocalModule(apkPath: String): AppResult<XposedModule> = withContext(dispatchers.io) {
        when (val inspected = parseAndInspectLocalApk(apkPath)) {
            is AppResult.Failure -> inspected

            is AppResult.Success -> {
                val module = inspected.data
                val existing = (persistence.getModule(module.packageName) as? AppResult.Success)?.data
                val moduleToPersist = module.copy(
                    isEnabled = existing?.isEnabled ?: false,
                    hostingMode = existing?.hostingMode ?: ModuleHostingMode.HOST_DIRECT,
                    advertiseSystemCapCompat = existing?.advertiseSystemCapCompat ?: false,
                )
                stageAndPersistModule(File(apkPath), moduleToPersist)
            }
        }
    }

    private fun parseAndInspectLocalApk(apkPath: String): AppResult<XposedModule> {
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

        return when (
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
            is AppResult.Failure -> {
                recordLocalImportFailureDiagnostic(resolvedPkg, apkPath, inspected.error.code, inspected.error.message)
                inspected
            }

            is AppResult.Success -> AppResult.Success(inspected.data.module)
        }
    }

    private fun recordLocalImportFailureDiagnostic(
        modulePackage: String,
        apkPath: String,
        errorCode: String,
        reason: String,
    ) {
        logger.w(
            TAG,
            "Rejected local Xposed module APK during inspection",
            mapOf("module" to modulePackage, "code" to errorCode, "apkPath" to apkPath, "reason" to reason),
        )
        xposedLogRingBuffer.appendBatch(
            listOf(
                XposedLogEntry(
                    id = 0L,
                    timestampMs = System.currentTimeMillis(),
                    level = XposedLogLevel.WARN,
                    modulePackage = modulePackage,
                    targetPackage = "",
                    userId = VirtualApp.DEFAULT_USER_ID,
                    slotIndex = -1,
                    tag = TAG,
                    message = "[$errorCode] $reason",
                ),
            ),
        )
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

    override suspend fun removeLocalModule(packageName: String): AppResult<Unit> = withContext(dispatchers.io) {
        val validationError = SandboxPathLayout.validatePackageName(packageName)
        if (validationError != null) return@withContext AppResult.Failure(validationError)

        val existing = when (val query = persistence.getModule(packageName)) {
            is AppResult.Failure -> return@withContext query
            is AppResult.Success -> query.data
        } ?: return@withContext AppResult.Failure(
            EngineError.Xposed(
                modulePackage = packageName,
                code = CODE_MODULE_NOT_FOUND,
                message = "Xposed module '$packageName' not found",
            ),
        )
        if (existing.source != ModuleSource.LOCAL_IMPORTED) {
            return@withContext AppResult.Failure(
                EngineError.Xposed(
                    modulePackage = packageName,
                    code = CODE_MODULE_NOT_LOCAL,
                    message = "仅支持移除本地导入模块，本机已安装模块请在系统设置中卸载",
                ),
            )
        }
        when (val deleted = persistence.deleteModule(packageName)) {
            is AppResult.Failure -> return@withContext deleted
            is AppResult.Success -> Unit
        }
        deleteStagedLocalApk(packageName)
        discoveryFailuresState.value = discoveryFailuresState.value - packageName
        AppResult.Success(Unit)
    }

    private fun deleteStagedLocalApk(packageName: String) {
        val stagedFile = File(pathLayout.moduleApkPath(packageName))
        if (!stagedFile.exists()) return
        val deleted = runCatching {
            stagedFile.setWritable(true)
            stagedFile.delete()
        }.getOrElse { cause ->
            logger.w(TAG, "Failed to delete staged local module APK", mapOf("module" to packageName), cause)
            false
        }
        if (!deleted) {
            logger.w(TAG, "Staged local module APK was not deleted", mapOf("path" to stagedFile.absolutePath))
        }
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
        const val CODE_MODULE_NOT_LOCAL = "ENG_XP_NOT_LOCAL"
        const val CODE_MODULE_STAGE_IO = "ENG_XP_STAGE_IO"
        private const val ACTION_MAIN = "android.intent.action.MAIN"
        private val SURFACED_NEW_FAILURE_CODES = setOf(
            XposedModuleMetadataParser.CODE_APK_CORRUPT,
            XposedModuleMetadataParser.CODE_INVALID_API_VERSION,
            XposedModuleMetadataParser.CODE_UNSUPPORTED_API,
            XposedModuleMetadataParser.CODE_MISSING_ENTRY_CLASS,
        )

        internal fun resolveLocalSettingsActivity(record: VirtualPackageRecord): String? {
            val activities = record.components.filter { it.kind == VirtualComponentKind.ACTIVITY }
            for (category in AndroidHostPackageProvider.SETTINGS_CATEGORIES_PRIORITY) {
                val matching = activities.filter { comp ->
                    comp.intentFilters.any { filter ->
                        ACTION_MAIN in filter.actions && category in filter.categories
                    }
                }
                val match = matching.firstOrNull { it.enabled } ?: matching.firstOrNull()
                if (match != null) return match.className
            }
            return null
        }
    }
}
