package com.modlab.sandbox.feature.modules

import com.modlab.sandbox.core.common.DispatcherProvider
import com.modlab.sandbox.core.designsystem.components.ModLabErrorFormatter
import com.modlab.sandbox.core.error.AppResult
import com.modlab.sandbox.core.error.ModLabError
import com.modlab.sandbox.core.model.ModuleSource
import com.modlab.sandbox.core.model.VirtualApp
import com.modlab.sandbox.core.model.XposedModule
import com.modlab.sandbox.engine.api.LocalModuleApkPreview
import com.modlab.sandbox.engine.api.ModuleVersionChangeKind
import com.modlab.sandbox.engine.api.SandboxAppController
import com.modlab.sandbox.engine.api.XposedModuleController
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Coordinates local Xposed module APK pre-inspection (A/B1/B2/C/D), version-aware update prompts
 * with hosted sandbox copy synchronization, friendly error dialogs, and local module removal.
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

            ModulesUiEvent.DismissPendingLocalModuleImport -> uiState.update {
                it.copy(pendingLocalModuleImport = null)
            }

            ModulesUiEvent.OpenCompatForPendingLocalModuleImport -> openCompatForPendingLocalModuleImport()

            ModulesUiEvent.ConfirmPendingLocalModuleImport -> confirmPendingLocalModuleImport()

            ModulesUiEvent.DismissImportErrorDialog -> uiState.update { it.copy(importErrorDialog = null) }
        }
    }

    fun importLocalModule(apkPath: String) {
        if (uiState.value.isImporting) return
        scope.launch(dispatchers.main) {
            uiState.update { it.copy(isImporting = true) }
            val precheck = withContext(dispatchers.io) { moduleController.inspectLocalModuleApk(apkPath) }
            when (precheck) {
                is AppResult.Failure -> {
                    uiState.update { it.copy(isImporting = false) }
                    handleImportFailure(precheck.error)
                }

                is AppResult.Success -> handlePrecheckSuccess(precheck.data)

                null -> executeFreshLocalImport(apkPath)
            }
        }
    }

    private suspend fun handlePrecheckSuccess(preview: LocalModuleApkPreview) {
        val existing = preview.existingModule
            ?: uiState.value.modules.firstOrNull { it.packageName == preview.candidate.packageName }
        val effective = if (preview.existingModule == null && existing != null) {
            preview.copy(existingModule = existing)
        } else {
            preview
        }
        val promptKind = classifyImportPrompt(effective, existing)
        if (promptKind != null) {
            uiState.update {
                it.copy(
                    isImporting = false,
                    pendingLocalModuleImport = PendingLocalModuleImportState(promptKind, effective),
                )
            }
        } else {
            executeFreshLocalImport(preview.apkPath)
        }
    }

    private fun classifyImportPrompt(
        preview: LocalModuleApkPreview,
        existing: XposedModule?,
    ): LocalModuleImportPromptKind? {
        val installedOnHost = preview.isInstalledOnHost || existing?.source == ModuleSource.HOST_INSTALLED
        return when {
            existing?.source == ModuleSource.LOCAL_IMPORTED -> LocalModuleImportPromptKind.LOCAL_UPDATE

            existing?.source == ModuleSource.HOST_INSTALLED && existing.isSandboxSameUidHosted ->
                if (preview.versionChangeKind == ModuleVersionChangeKind.SAME_VERSION) {
                    LocalModuleImportPromptKind.HOST_SAME_UID_SAME_VERSION
                } else {
                    LocalModuleImportPromptKind.HOST_SAME_UID_UPDATE
                }

            installedOnHost -> LocalModuleImportPromptKind.HOST_DIRECT_DUPLICATE

            else -> null
        }
    }

    private fun openCompatForPendingLocalModuleImport() {
        val pending = uiState.value.pendingLocalModuleImport ?: return
        uiState.update { it.copy(pendingLocalModuleImport = null) }
        val pkg = pending.preview.candidate.packageName
        if (uiState.value.modules.any { it.packageName == pkg }) {
            uiState.update { it.copy(compatSheetModulePackage = pkg) }
            return
        }
        scope.launch(dispatchers.main) {
            withContext(dispatchers.io) { moduleController.refreshHostModules() }
            uiState.update { it.copy(compatSheetModulePackage = pkg) }
        }
    }

    private fun confirmPendingLocalModuleImport() {
        val pending = uiState.value.pendingLocalModuleImport ?: return
        uiState.update { it.copy(pendingLocalModuleImport = null, isImporting = true) }
        scope.launch(dispatchers.main) {
            val result = withContext(dispatchers.io) { moduleController.importLocalModule(pending.preview.apkPath) }
            when (result) {
                is AppResult.Failure -> {
                    uiState.update { it.copy(isImporting = false) }
                    handleImportFailure(result.error)
                }

                is AppResult.Success -> finishConfirmedImport(pending.kind, result.data)
            }
        }
    }

    private suspend fun finishConfirmedImport(kind: LocalModuleImportPromptKind, imported: XposedModule) {
        val inSandbox = imported.packageName in uiState.value.sandboxInstalledPackages
        val shouldSyncHostedCopy = when (kind) {
            LocalModuleImportPromptKind.HOST_SAME_UID_UPDATE -> true

            LocalModuleImportPromptKind.LOCAL_UPDATE -> imported.isSandboxSameUidHosted || inSandbox

            LocalModuleImportPromptKind.HOST_DIRECT_DUPLICATE -> {
                val msg = compatCoordinator.routeImportedLocalModule(imported)
                uiState.update { it.copy(isImporting = false) }
                onInfo(msg)
                return
            }

            LocalModuleImportPromptKind.HOST_SAME_UID_SAME_VERSION -> false
        }
        val syncResult = if (shouldSyncHostedCopy) {
            withContext(dispatchers.io) {
                appController.installOrUpdateFromApkPaths(imported.apkPath, VirtualApp.DEFAULT_USER_ID)
            }
        } else {
            null
        }
        uiState.update { it.copy(isImporting = false) }
        if (syncResult is AppResult.Failure) {
            onError(syncResult.error)
            return
        }
        val message = when {
            kind == LocalModuleImportPromptKind.HOST_SAME_UID_UPDATE ->
                "已将「${imported.name}」转为本地模块并同步更新沙盒托管副本至 v${imported.versionName}"

            shouldSyncHostedCopy ->
                "已更新本地模块「${imported.name}」至 v${imported.versionName}，并同步更新沙盒托管副本"

            else -> "已更新本地模块「${imported.name}」至 v${imported.versionName}"
        }
        onInfo(message)
    }

    private suspend fun executeFreshLocalImport(apkPath: String) {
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

    private fun requestRemoveLocalModule(module: XposedModule) {
        if (module.source != ModuleSource.LOCAL_IMPORTED) return
        uiState.update { it.copy(pendingRemoveLocalModule = module) }
    }

    private fun confirmRemoveLocalModule() {
        val module = uiState.value.pendingRemoveLocalModule ?: return
        val isInSandbox = module.packageName in uiState.value.sandboxInstalledPackages
        uiState.update { current ->
            current.copy(
                pendingRemoveLocalModule = null,
                compatSheetModulePackage = current.compatSheetModulePackage?.takeUnless { it == module.packageName },
            )
        }
        if (module.packageName in uiState.value.busyModules) return
        scope.launch(dispatchers.main) {
            uiState.update { it.copy(busyModules = it.busyModules + module.packageName) }
            val outcome = withContext(dispatchers.io) { performLocalModuleRemoval(module, isInSandbox) }
            uiState.update { current ->
                current.copy(
                    busyModules = current.busyModules - module.packageName,
                    scopeCounts = if (outcome is AppResult.Success) {
                        current.scopeCounts - module.packageName
                    } else {
                        current.scopeCounts
                    },
                )
            }
            when (outcome) {
                is AppResult.Success -> onInfo(outcome.data)
                is AppResult.Failure -> onError(outcome.error)
            }
        }
    }

    private suspend fun performLocalModuleRemoval(module: XposedModule, isInSandbox: Boolean): AppResult<String> {
        if (isInSandbox) {
            val uninstallResult = appController.uninstallApp(module.packageName, VirtualApp.DEFAULT_USER_ID)
            if (uninstallResult is AppResult.Failure) return uninstallResult
        }
        val removed = moduleController.removeLocalModule(module.packageName)
        if (removed is AppResult.Failure) return removed
        val hostStillInstalled = moduleController.isHostPackageInstalled(module.packageName)
        if (hostStillInstalled) {
            moduleController.refreshHostModules()
        }
        val message = if (hostStillInstalled) {
            "已移除本地模块「${module.name}」，已恢复为本机直连"
        } else {
            "已移除本地模块「${module.name}」"
        }
        return AppResult.Success(message)
    }
}
