package com.modlab.sandbox.core.testing

import com.modlab.sandbox.core.error.AppError
import com.modlab.sandbox.core.error.AppResult
import com.modlab.sandbox.core.error.EngineError
import com.modlab.sandbox.core.error.ModLabError
import com.modlab.sandbox.core.model.ModuleDiscoveryFailure
import com.modlab.sandbox.core.model.ModuleHostingMode
import com.modlab.sandbox.core.model.ModuleScope
import com.modlab.sandbox.core.model.ModuleSource
import com.modlab.sandbox.core.model.XposedModule
import com.modlab.sandbox.engine.api.LocalModuleApkPreview
import com.modlab.sandbox.engine.api.XposedModuleController
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import java.util.concurrent.CopyOnWriteArrayList

enum class XposedModuleOperation {
    REFRESH_HOST,
    IMPORT_LOCAL,
    SET_ENABLED,
    UPDATE_SCOPES,
}

@Suppress("TooManyFunctions")
class FakeXposedModuleController(
    initialModules: List<XposedModule> = emptyList(),
    initialHostModules: List<XposedModule> = emptyList(),
    initialScopes: Map<String, List<ModuleScope>> = emptyMap(),
    private val installedHostPackages: Set<String> = emptySet(),
    private val moduleImporter: (apkPath: String) -> XposedModule = ::defaultImportModule,
) : XposedModuleController {
    val deliveredHostBinders: CopyOnWriteArrayList<String> = CopyOnWriteArrayList()
    val removedLocalPackages: CopyOnWriteArrayList<String> = CopyOnWriteArrayList()
    private val modulesState = MutableStateFlow(initialModules)
    private val scopesState = MutableStateFlow(initialScopes)
    private val discoveryFailuresState = MutableStateFlow<Map<String, ModuleDiscoveryFailure>>(emptyMap())
    private val apkVersionCodes = mutableMapOf<String, Long>()
    private val errorInjector = FakeErrorInjector<XposedModuleOperation>()
    private val calls = CopyOnWriteArrayList<XposedModuleOperation>()

    override val discoveryFailures: StateFlow<Map<String, ModuleDiscoveryFailure>> =
        discoveryFailuresState.asStateFlow()

    @Volatile
    private var hostModulesToDiscover: List<XposedModule> = initialHostModules

    val recordedOperations: List<XposedModuleOperation>
        get() = calls.toList()

    override fun observeModules(): Flow<List<XposedModule>> = modulesState

    override suspend fun refreshHostModules(): AppResult<List<XposedModule>> {
        calls += XposedModuleOperation.REFRESH_HOST
        errorInjector.consumeError(XposedModuleOperation.REFRESH_HOST)?.let { return AppResult.Failure(it) }
        val discovered = hostModulesToDiscover
        modulesState.update { current ->
            val localOnly = current.filter { it.source == ModuleSource.LOCAL_IMPORTED }
            val localPackages = localOnly.mapTo(hashSetOf()) { it.packageName }
            val existingEnabled = current.associate { it.packageName to it.isEnabled }
            val mergedHost = discovered
                .filterNot { it.packageName in localPackages }
                .map { mod ->
                    mod.copy(isEnabled = existingEnabled[mod.packageName] ?: mod.isEnabled)
                }
            mergedHost + localOnly
        }
        return AppResult.Success(discovered)
    }

    fun setApkVersionCode(apkPath: String, versionCode: Long) {
        apkVersionCodes[apkPath] = versionCode
    }

    override suspend fun inspectLocalModuleApk(apkPath: String): AppResult<LocalModuleApkPreview> {
        errorInjector.consumeError(XposedModuleOperation.IMPORT_LOCAL)?.let { return AppResult.Failure(it) }
        if (apkPath.isBlank()) {
            return AppResult.Failure(
                AppError.Validation(
                    field = "apkPath",
                    code = "APP_VALID_MOD_001",
                    message = "Module APK path must not be blank",
                ),
            )
        }
        val candidate = moduleImporter(apkPath)
        val existing = modulesState.value.firstOrNull { it.packageName == candidate.packageName }
        return AppResult.Success(
            LocalModuleApkPreview(
                apkPath = apkPath,
                candidate = candidate,
                targetVersionCode = apkVersionCodes[apkPath],
                existingModule = existing,
                existingVersionCode = existing?.let { apkVersionCodes[it.apkPath] },
                isInstalledOnHost = existing?.source == ModuleSource.HOST_INSTALLED ||
                    candidate.packageName in installedHostPackages,
            ),
        )
    }

    override suspend fun importLocalModule(apkPath: String): AppResult<XposedModule> {
        calls += XposedModuleOperation.IMPORT_LOCAL
        errorInjector.consumeError(XposedModuleOperation.IMPORT_LOCAL)?.let { return AppResult.Failure(it) }
        if (apkPath.isBlank()) {
            return AppResult.Failure(
                AppError.Validation(
                    field = "apkPath",
                    code = "APP_VALID_MOD_001",
                    message = "Module APK path must not be blank",
                ),
            )
        }
        val imported = moduleImporter(apkPath)
        modulesState.update { current ->
            current.filterNot { it.packageName == imported.packageName } + imported
        }
        return AppResult.Success(imported)
    }

    override suspend fun setModuleEnabled(packageName: String, enabled: Boolean): AppResult<Unit> {
        calls += XposedModuleOperation.SET_ENABLED
        errorInjector.consumeError(XposedModuleOperation.SET_ENABLED)?.let { return AppResult.Failure(it) }
        val exists = modulesState.value.any { it.packageName == packageName }
        return if (!exists) {
            AppResult.Failure(
                EngineError.Xposed(
                    modulePackage = packageName,
                    code = "ENG_XP_NOT_FOUND",
                    message = "Module $packageName not found",
                ),
            )
        } else {
            modulesState.update { current ->
                current.map { mod -> if (mod.packageName == packageName) mod.copy(isEnabled = enabled) else mod }
            }
            AppResult.Success(Unit)
        }
    }

    override suspend fun updateScopes(modulePackageName: String, scopes: List<ModuleScope>): AppResult<Unit> {
        calls += XposedModuleOperation.UPDATE_SCOPES
        errorInjector.consumeError(XposedModuleOperation.UPDATE_SCOPES)?.let { return AppResult.Failure(it) }
        val exists = modulesState.value.any { it.packageName == modulePackageName }
        return if (!exists) {
            AppResult.Failure(
                EngineError.Xposed(
                    modulePackage = modulePackageName,
                    code = "ENG_XP_NOT_FOUND",
                    message = "Module $modulePackageName not found",
                ),
            )
        } else {
            scopesState.update { current -> current + (modulePackageName to scopes) }
            AppResult.Success(Unit)
        }
    }

    override suspend fun deliverHostXposedServiceBinder(modulePackageName: String): AppResult<Boolean> {
        deliveredHostBinders += modulePackageName
        return AppResult.Success(true)
    }

    override suspend fun isHostPackageInstalled(packageName: String): Boolean = packageName in installedHostPackages

    override suspend fun removeLocalModule(packageName: String): AppResult<Unit> {
        val target = modulesState.value.firstOrNull { it.packageName == packageName }
            ?: return AppResult.Failure(
                EngineError.Xposed(
                    modulePackage = packageName,
                    code = "FAKE_MODULE_NOT_FOUND",
                    message = "Module $packageName not found",
                ),
            )
        if (target.source != ModuleSource.LOCAL_IMPORTED) {
            return AppResult.Failure(
                EngineError.Xposed(
                    modulePackage = packageName,
                    code = "FAKE_MODULE_NOT_LOCAL",
                    message = "仅支持移除本地导入模块",
                ),
            )
        }
        modulesState.update { current -> current.filterNot { it.packageName == packageName } }
        scopesState.update { current -> current - packageName }
        discoveryFailuresState.update { current -> current - packageName }
        removedLocalPackages += packageName
        return AppResult.Success(Unit)
    }

    override suspend fun updateModuleCompatOptions(
        packageName: String,
        hostingMode: ModuleHostingMode,
        advertiseSystemCapCompat: Boolean,
    ): AppResult<Unit> {
        val current = modulesState.value
        val idx = current.indexOfFirst { it.packageName == packageName }
        if (idx < 0) {
            return AppResult.Failure(
                EngineError.Xposed(
                    modulePackage = packageName,
                    code = "ENG_XP_NOT_FOUND",
                    message = "Module $packageName not found",
                ),
            )
        }
        val updated = current.toMutableList()
        updated[idx] = current[idx].copy(
            hostingMode = hostingMode,
            advertiseSystemCapCompat = advertiseSystemCapCompat,
        )
        modulesState.value = updated
        return AppResult.Success(Unit)
    }

    fun observeScopes(modulePackageName: String): Flow<List<ModuleScope>> =
        scopesState.map { map -> map[modulePackageName].orEmpty() }

    fun scopesFor(modulePackageName: String): List<ModuleScope> = scopesState.value[modulePackageName].orEmpty()

    fun setModules(modules: List<XposedModule>) {
        modulesState.value = modules
    }

    fun setHostModulesToDiscover(modules: List<XposedModule>) {
        hostModulesToDiscover = modules
    }

    fun setDiscoveryFailures(failures: Map<String, ModuleDiscoveryFailure>) {
        discoveryFailuresState.value = failures
    }

    fun failNextOperation(error: ModLabError) = errorInjector.failNext(error)

    fun setOperationError(operation: XposedModuleOperation, error: ModLabError?) =
        errorInjector.setOperationError(operation, error)

    fun setGlobalError(error: ModLabError?) = errorInjector.setGlobalError(error)

    fun clearErrors() = errorInjector.clear()

    fun reset(modules: List<XposedModule> = emptyList(), scopes: Map<String, List<ModuleScope>> = emptyMap()) {
        modulesState.value = modules
        scopesState.value = scopes
        hostModulesToDiscover = emptyList()
        calls.clear()
        errorInjector.clear()
    }
}

private fun defaultImportModule(apkPath: String): XposedModule {
    val fileName = apkPath.substringAfterLast('/').substringAfterLast('\\').removeSuffix(".apk")
    val sanitized = fileName.lowercase().replace(Regex("[^a-z0-9_]"), "_").ifBlank { "module" }
    return XposedModule(
        packageName = "com.example.xposed.$sanitized",
        name = fileName.ifBlank { "Local Xposed Module" },
        versionName = "1.0.0",
        apiVersion = 102,
        source = ModuleSource.LOCAL_IMPORTED,
        apkPath = apkPath,
        isEnabled = false,
    )
}
