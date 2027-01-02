package com.modlab.sandbox.feature.apps

import com.modlab.sandbox.core.common.DispatcherProvider
import com.modlab.sandbox.core.error.AppResult
import com.modlab.sandbox.core.error.ModLabError
import com.modlab.sandbox.core.model.ApkSignatureStatus
import com.modlab.sandbox.core.model.VirtualApp
import com.modlab.sandbox.engine.api.SandboxAppController
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal class AppsImportCoordinator(
    private val sandboxAppController: SandboxAppController,
    private val dispatchers: DispatcherProvider,
    private val scope: CoroutineScope,
    private val uiState: MutableStateFlow<AppsUiState>,
    private val onInfo: (String) -> Unit,
    private val onError: (ModLabError) -> Unit,
) {
    fun handleEvent(event: AppsUiEvent): Boolean {
        if (handleManualUpdateEvent(event)) return true
        when (event) {
            AppsUiEvent.OpenImportSourceChooser -> uiState.update { it.copy(isImportSourceSheetOpen = true) }
            AppsUiEvent.DismissImportSourceChooser -> uiState.update { it.copy(isImportSourceSheetOpen = false) }
            AppsUiEvent.OpenHostAppPicker -> openHostAppPicker()
            AppsUiEvent.DismissHostAppPicker -> dismissHostAppPicker()
            is AppsUiEvent.UpdateHostSearchQuery -> updateHostSearchQuery(event.query)
            is AppsUiEvent.ToggleIncludeSystemApps -> toggleIncludeSystemApps(event.include)
            is AppsUiEvent.ImportHostPackage -> importHostPackage(event.packageName)
            is AppsUiEvent.ImportApkPath -> importApk(event.apkPath)
            is AppsUiEvent.ImportFailed -> onError(event.error)
            else -> return false
        }
        return true
    }

    private fun handleManualUpdateEvent(event: AppsUiEvent): Boolean {
        when (event) {
            is AppsUiEvent.ToggleManualUpdateTarget -> toggleManualUpdateTarget(event.userId)
            is AppsUiEvent.ToggleAllManualUpdateTargets -> toggleAllManualUpdateTargets(event.selectAll)
            AppsUiEvent.ConfirmManualUpdate -> confirmManualUpdate()
            AppsUiEvent.DismissManualUpdate -> dismissManualUpdate()
            AppsUiEvent.DismissModuleRedirect -> uiState.update { it.copy(pendingModuleRedirect = null) }
            else -> return false
        }
        return true
    }

    private fun openHostAppPicker() {
        val includeSystem = uiState.value.hostPicker.includeSystemApps
        uiState.update { state ->
            state.copy(
                isImportSourceSheetOpen = false,
                hostPicker = state.hostPicker.copy(isOpen = true, error = null),
            )
        }
        loadHostInstalledApps(includeSystem)
    }

    private fun dismissHostAppPicker() {
        uiState.update { state ->
            state.copy(hostPicker = state.hostPicker.copy(isOpen = false, error = null))
        }
    }

    private fun updateHostSearchQuery(query: String) {
        uiState.update { state ->
            state.copy(hostPicker = state.hostPicker.copy(searchQuery = query))
        }
    }

    private fun toggleIncludeSystemApps(include: Boolean) {
        uiState.update { state ->
            state.copy(hostPicker = state.hostPicker.copy(includeSystemApps = include, error = null))
        }
        loadHostInstalledApps(include)
    }

    private fun loadHostInstalledApps(includeSystemApps: Boolean) {
        scope.launch(dispatchers.main) {
            uiState.update { state ->
                state.copy(hostPicker = state.hostPicker.copy(isLoading = true, error = null))
            }
            val result = withContext(dispatchers.io) {
                sandboxAppController.listHostInstalledApps(includeSystemApps = includeSystemApps)
            }
            when (result) {
                is AppResult.Success -> uiState.update { state ->
                    state.copy(
                        hostPicker = state.hostPicker.copy(
                            isLoading = false,
                            apps = result.data,
                            error = null,
                        ),
                    )
                }

                is AppResult.Failure -> {
                    uiState.update { state ->
                        state.copy(hostPicker = state.hostPicker.copy(isLoading = false, error = result.error))
                    }
                    onError(result.error)
                }
            }
        }
    }

    private fun importHostPackage(packageName: String) {
        if (uiState.value.isImporting) return
        val existing = existingInstancesOf(packageName)
        if (existing.isNotEmpty()) {
            val hostApp = uiState.value.hostPicker.apps.firstOrNull { it.packageName == packageName }
            val targetVersionCode = hostApp?.versionCode ?: existing.maxOf { it.versionCode }
            uiState.update { state ->
                state.copy(
                    hostPicker = state.hostPicker.copy(isOpen = false, error = null),
                    pendingManualUpdate = PendingManualUpdateState(
                        source = ManualUpdateSource.HostPackage(packageName),
                        packageName = packageName,
                        label = hostApp?.label ?: existing.first().label,
                        targetVersionName = hostApp?.versionName ?: existing.first().versionName,
                        targetVersionCode = targetVersionCode,
                        instances = existing,
                        isDowngrade = hostApp != null && existing.any { hostApp.versionCode < it.versionCode },
                    ),
                )
            }
            return
        }
        installFreshHostPackage(packageName)
    }

    private fun installFreshHostPackage(packageName: String) {
        scope.launch(dispatchers.main) {
            uiState.update { state ->
                state.copy(
                    isImporting = true,
                    hostPicker = state.hostPicker.copy(importingPackageName = packageName, error = null),
                )
            }
            val result = withContext(dispatchers.io) {
                sandboxAppController.installFromHostPackage(packageName, VirtualApp.DEFAULT_USER_ID)
            }
            handleHostImportResult(packageName, result)
        }
    }

    private fun handleHostImportResult(packageName: String, result: AppResult<VirtualApp>) {
        when (result) {
            is AppResult.Success -> {
                uiState.update { state ->
                    state.copy(
                        isImporting = false,
                        hostPicker = state.hostPicker.copy(
                            importingPackageName = null,
                            apps = updateHostPickerEntry(state.hostPicker.apps, packageName, result.data.versionCode),
                        ),
                    )
                }
                onInfo("已导入 ${result.data.label}")
            }

            is AppResult.Failure -> {
                uiState.update { state ->
                    state.copy(
                        isImporting = false,
                        hostPicker = state.hostPicker.copy(importingPackageName = null, error = result.error),
                    )
                }
                onError(result.error)
            }
        }
    }

    private fun importApk(apkPath: String) {
        if (uiState.value.isImporting) return
        scope.launch(dispatchers.main) {
            uiState.update { it.copy(isImporting = true) }
            val previewResult = withContext(dispatchers.io) {
                sandboxAppController.inspectApkForInstall(apkPath, VirtualApp.DEFAULT_USER_ID)
            }
            when (previewResult) {
                is AppResult.Failure -> handlePreviewFailure(apkPath, previewResult.error)

                is AppResult.Success -> {
                    val preview = previewResult.data
                    val existing = existingInstancesOf(preview.packageName)
                    val isKnownModule = preview.packageName in uiState.value.xposedModulePackages
                    if (existing.isEmpty() && (preview.isXposedModule || isKnownModule)) {
                        uiState.update { state ->
                            state.copy(
                                isImporting = false,
                                pendingModuleRedirect = PendingModuleRedirectState(
                                    packageName = preview.packageName,
                                    label = preview.label,
                                    alreadyRecognizedInModules = isKnownModule,
                                ),
                            )
                        }
                    } else if (existing.isEmpty()) {
                        installFreshApk(apkPath)
                    } else {
                        uiState.update { state ->
                            state.copy(
                                isImporting = false,
                                pendingManualUpdate = PendingManualUpdateState(
                                    source = ManualUpdateSource.ApkFile(apkPath),
                                    packageName = preview.packageName,
                                    label = preview.label,
                                    targetVersionName = preview.versionName,
                                    targetVersionCode = preview.versionCode,
                                    instances = existing,
                                    isDowngrade = existing.any { preview.versionCode < it.versionCode },
                                    isSignatureMismatched = preview.signatureStatus == ApkSignatureStatus.MISMATCHED,
                                    signatureStatus = preview.signatureStatus,
                                ),
                            )
                        }
                    }
                }
            }
        }
    }

    private suspend fun handlePreviewFailure(apkPath: String, error: ModLabError) {
        if (error.code == CODE_PREVIEW_UNSUPPORTED) {
            installFreshApk(apkPath)
        } else {
            uiState.update { it.copy(isImporting = false) }
            onError(error)
        }
    }

    private suspend fun installFreshApk(apkPath: String) {
        val result = withContext(dispatchers.io) {
            sandboxAppController.installFromApkPath(apkPath, VirtualApp.DEFAULT_USER_ID)
        }
        uiState.update { it.copy(isImporting = false) }
        when (result) {
            is AppResult.Success -> onInfo("已导入 ${result.data.label}")
            is AppResult.Failure -> onError(result.error)
        }
    }

    private fun toggleManualUpdateTarget(userId: Int) {
        uiState.update { state ->
            val pending = state.pendingManualUpdate ?: return@update state
            if (pending.isUpdating) return@update state
            val updated = if (userId in pending.selectedUserIds) {
                pending.selectedUserIds - userId
            } else {
                pending.selectedUserIds + userId
            }
            state.copy(pendingManualUpdate = pending.copy(selectedUserIds = updated))
        }
    }

    private fun toggleAllManualUpdateTargets(selectAll: Boolean) {
        uiState.update { state ->
            val pending = state.pendingManualUpdate ?: return@update state
            if (pending.isUpdating) return@update state
            val next = if (selectAll) pending.instances.mapTo(linkedSetOf()) { it.userId } else emptySet()
            state.copy(pendingManualUpdate = pending.copy(selectedUserIds = next))
        }
    }

    private fun dismissManualUpdate() {
        uiState.update { state ->
            if (state.pendingManualUpdate?.isUpdating == true) {
                state
            } else {
                state.copy(pendingManualUpdate = null)
            }
        }
    }

    private fun confirmManualUpdate() {
        val pending = uiState.value.pendingManualUpdate ?: return
        if (pending.isUpdating || pending.selectedUserIds.isEmpty()) return
        val targets = pending.instances.filter { it.userId in pending.selectedUserIds }.sortedBy { it.userId }
        scope.launch(dispatchers.main) {
            uiState.update { state ->
                state.copy(
                    isImporting = true,
                    pendingManualUpdate = pending.copy(isUpdating = true),
                )
            }
            val updatedApps = mutableListOf<VirtualApp>()
            var failureError: ModLabError? = null
            for (target in targets) {
                val res = withContext(dispatchers.io) { executeSingleTargetUpdate(pending.source, target.userId) }
                when (res) {
                    is AppResult.Success -> updatedApps += res.data

                    is AppResult.Failure -> {
                        failureError = res.error
                        break
                    }
                }
            }
            finishManualUpdate(pending, updatedApps, failureError)
        }
    }

    private suspend fun executeSingleTargetUpdate(source: ManualUpdateSource, userId: Int): AppResult<VirtualApp> =
        when (source) {
            is ManualUpdateSource.ApkFile -> sandboxAppController.installOrUpdateFromApkPaths(source.apkPath, userId)
            is ManualUpdateSource.HostPackage -> sandboxAppController.installFromHostPackage(source.packageName, userId)
        }

    private fun finishManualUpdate(
        pending: PendingManualUpdateState,
        updatedApps: List<VirtualApp>,
        failureError: ModLabError?,
    ) {
        val latestMinVersion = computeMinVersionAfterUpdate(pending, updatedApps)
        uiState.update { state ->
            state.copy(
                isImporting = false,
                pendingManualUpdate = null,
                hostPicker = state.hostPicker.copy(
                    apps = if (latestMinVersion != null) {
                        updateHostPickerEntry(state.hostPicker.apps, pending.packageName, latestMinVersion)
                    } else {
                        state.hostPicker.apps
                    },
                ),
            )
        }
        when {
            failureError != null && updatedApps.isEmpty() -> onError(failureError)

            failureError != null -> {
                onInfo("已更新 ${updatedApps.size} 个实例，其余实例失败：${failureError.message}")
            }

            updatedApps.size == 1 -> {
                val app = updatedApps.single()
                onInfo("已更新 ${app.displayTitle} 至 v${app.versionName}（数据已完整保留）")
            }

            else -> {
                val version = updatedApps.last().versionName
                onInfo("已同步更新 ${pending.label} 共 ${updatedApps.size} 个实例至 v$version（各自数据已完整保留）")
            }
        }
    }

    private fun computeMinVersionAfterUpdate(pending: PendingManualUpdateState, updatedApps: List<VirtualApp>): Long? {
        if (updatedApps.isEmpty()) return null
        val updatedByUser = updatedApps.associate { it.userId to it.versionCode }
        return pending.instances.minOfOrNull { instance ->
            updatedByUser[instance.userId] ?: instance.versionCode
        }
    }

    private fun existingInstancesOf(packageName: String): List<VirtualApp> = uiState.value.apps
        .filter { it.packageName == packageName }
        .sortedBy { it.userId }

    private fun updateHostPickerEntry(
        apps: List<com.modlab.sandbox.core.model.HostInstalledApp>,
        packageName: String,
        sandboxVersionCode: Long,
    ): List<com.modlab.sandbox.core.model.HostInstalledApp> = apps.map { app ->
        if (app.packageName == packageName) {
            app.copy(isAlreadyInSandbox = true, sandboxVersionCode = sandboxVersionCode)
        } else {
            app
        }
    }

    companion object {
        private const val CODE_PREVIEW_UNSUPPORTED = "ENG_PKG_PREVIEW_UNSUPPORTED"
    }
}
