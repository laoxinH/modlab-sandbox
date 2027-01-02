package com.modlab.sandbox.feature.modules

import com.modlab.sandbox.core.common.DispatcherProvider
import com.modlab.sandbox.core.designsystem.components.ModLabErrorFormatter
import com.modlab.sandbox.core.error.AppResult
import com.modlab.sandbox.core.error.ModLabError
import com.modlab.sandbox.core.model.ModuleSource
import com.modlab.sandbox.core.model.VirtualApp
import com.modlab.sandbox.core.model.XposedModule
import com.modlab.sandbox.engine.api.SandboxAppController
import com.modlab.sandbox.engine.api.XposedModuleController
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Coordinates local Xposed module APK validation, duplicate host-module pre-check guidance,
 * friendly error dialogs, and local module removal for [ModulesViewModel].
 */
internal class ModulesLocalImportCoordinator(
    private val moduleController: XposedModuleController,
    private val appController: SandboxAppController,
    private val compatCoordinator: ModulesCompatCoordinator,
    private val dispatchers: DispatcherProvider,
    private val scope: CoroutineScope,
    private val uiState: MutableStateFlow<ModulesUiState>,
    private val onInfo: (String) -> Unit,
    private val onError: (ModLabError) -> Unit,
) {
    fun handleEvent(event: ModulesUiEvent.LocalImportEvent) {
        when (event) {
            is ModulesUiEvent.ImportLocalModulePath -> importLocalModule(event.apkPath)
            is ModulesUiEvent.ImportFailed -> handleImportFailure(event.error)
            is ModulesUiEvent.RequestRemoveLocalModule -> requestRemoveLocalModule(event.module)
            ModulesUiEvent.DismissRemoveLocalModuleDialog -> uiState.update { it.copy(pendingRemoveLocalModule = null) }
            ModulesUiEvent.ConfirmRemoveLocalModule -> confirmRemoveLocalModule()
            ModulesUiEvent.DismissDuplicateHostImport -> uiState.update { it.copy(pendingDuplicateHostImport = null) }
            ModulesUiEvent.OpenCompatForDuplicateHostImport -> openCompatForDuplicateHostImport()
            ModulesUiEvent.ConfirmForceImportDuplicateLocalModule -> confirmForceImportDuplicateLocalModule()
            ModulesUiEvent.DismissImportErrorDialog -> uiState.update { it.copy(importErrorDialog = null) }
        }
    }

    fun importLocalModule(apkPath: String) {
        if (uiState.value.isImporting) return
        scope.launch(dispatchers.main) {
            uiState.update { it.copy(isImporting = true) }
            val precheck = withContext(dispatchers.io) {
                moduleController.inspectLocalModuleForImport(apkPath)
            }
            when (precheck) {
                is AppResult.Failure -> {
                    uiState.update { it.copy(isImporting = false) }
                    handleImportFailure(precheck.error)
                }

                is AppResult.Success -> handlePrecheckSuccess(apkPath, precheck.data)

                null -> executeLocalModuleImport(apkPath)
            }
        }
    }

    private suspend fun handlePrecheckSuccess(apkPath: String, candidate: XposedModule) {
        val existingHost = uiState.value.modules.firstOrNull {
            it.packageName == candidate.packageName && it.source == ModuleSource.HOST_INSTALLED
        }
        val installedOnHost = existingHost != null || withContext(dispatchers.io) {
            moduleController.isHostPackageInstalled(candidate.packageName)
        }
        if (installedOnHost) {
            uiState.update {
                it.copy(
                    isImporting = false,
                    pendingDuplicateHostImport = DuplicateHostModuleImportState(
                        apkPath = apkPath,
                        candidate = candidate,
                        existingHostModule = existingHost,
                    ),
                )
            }
        } else {
            executeLocalModuleImport(apkPath)
        }
    }

    fun openCompatForDuplicateHostImport() {
        val pending = uiState.value.pendingDuplicateHostImport ?: return
        uiState.update { it.copy(pendingDuplicateHostImport = null) }
        val existing = pending.existingHostModule
        if (existing != null) {
            uiState.update { it.copy(compatSheetModulePackage = existing.packageName) }
            return
        }
        scope.launch(dispatchers.main) {
            withContext(dispatchers.io) { moduleController.refreshHostModules() }
            uiState.update { it.copy(compatSheetModulePackage = pending.candidate.packageName) }
        }
    }

    fun confirmForceImportDuplicateLocalModule() {
        val pending = uiState.value.pendingDuplicateHostImport ?: return
        uiState.update { it.copy(pendingDuplicateHostImport = null, isImporting = true) }
        scope.launch(dispatchers.main) {
            executeLocalModuleImport(pending.apkPath)
        }
    }

    private suspend fun executeLocalModuleImport(apkPath: String) {
        val result = withContext(dispatchers.io) { moduleController.importLocalModule(apkPath) }
        when (result) {
            is AppResult.Success -> {
                val msg = compatCoordinator.routeImportedLocalModule(result.data)
                uiState.update { it.copy(isImporting = false) }
                onInfo(msg)
            }

            is AppResult.Failure -> {
                uiState.update { it.copy(isImporting = false) }
                handleImportFailure(result.error)
            }
        }
    }

    fun handleImportFailure(error: ModLabError) {
        if (ModLabErrorFormatter.isModuleImportValidationError(error)) {
            uiState.update {
                it.copy(
                    importErrorDialog = ModuleImportErrorState(
                        title = "无法导入该模块",
                        message = ModLabErrorFormatter.toFriendlyMessage(error),
                        errorCode = error.code,
                    ),
                )
            }
        } else {
            onError(error)
        }
    }

    fun requestRemoveLocalModule(module: XposedModule) {
        if (module.source != ModuleSource.LOCAL_IMPORTED) return
        uiState.update { it.copy(pendingRemoveLocalModule = module) }
    }

    fun confirmRemoveLocalModule() {
        val module = uiState.value.pendingRemoveLocalModule ?: return
        val isInSandbox = module.packageName in uiState.value.sandboxInstalledPackages
        uiState.update { current ->
            current.copy(
                pendingRemoveLocalModule = null,
                compatSheetModulePackage = current.compatSheetModulePackage
                    ?.takeUnless { it == module.packageName },
            )
        }
        if (module.packageName in uiState.value.busyModules) return
        scope.launch(dispatchers.main) {
            uiState.update { it.copy(busyModules = it.busyModules + module.packageName) }
            val result = withContext(dispatchers.io) {
                if (isInSandbox) {
                    val uninstallResult = appController.uninstallApp(module.packageName, VirtualApp.DEFAULT_USER_ID)
                    if (uninstallResult is AppResult.Failure) return@withContext uninstallResult
                }
                moduleController.removeLocalModule(module.packageName)
            }
            uiState.update { current ->
                current.copy(
                    busyModules = current.busyModules - module.packageName,
                    scopeCounts = if (result is AppResult.Success) {
                        current.scopeCounts - module.packageName
                    } else {
                        current.scopeCounts
                    },
                )
            }
            when (result) {
                is AppResult.Success -> onInfo("已移除本地模块「${module.name}」")
                is AppResult.Failure -> onError(result.error)
            }
        }
    }
}
