package com.modlab.sandbox.feature.modules

import com.modlab.sandbox.core.common.DispatcherProvider
import com.modlab.sandbox.core.error.AppResult
import com.modlab.sandbox.core.error.ModLabError
import com.modlab.sandbox.core.model.ModuleHostingMode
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
 * Coordinates per-module compatibility options (same-UID sandbox hosting, `PROP_CAP_SYSTEM` compat)
 * and static Manifest-based local import routing for [ModulesViewModel].
 */
internal class ModulesCompatCoordinator(
    private val moduleController: XposedModuleController,
    private val appController: SandboxAppController,
    private val dispatchers: DispatcherProvider,
    private val scope: CoroutineScope,
    private val uiState: MutableStateFlow<ModulesUiState>,
    private val onInfo: (String) -> Unit,
    private val onError: (ModLabError) -> Unit,
) {
    fun handleCompatEvent(event: ModulesUiEvent.CompatEvent) {
        when (event) {
            is ModulesUiEvent.OpenCompatSheet -> uiState.update {
                it.copy(compatSheetModulePackage = event.module.packageName)
            }

            ModulesUiEvent.DismissCompatSheet -> uiState.update {
                it.copy(compatSheetModulePackage = null)
            }

            is ModulesUiEvent.SetSandboxSameUidHosting -> setSandboxSameUidHosting(event.module, event.enabled)

            is ModulesUiEvent.SetSystemCapCompat -> setSystemCapCompat(event.module, event.enabled)
        }
    }

    /**
     * Static Manifest-based local module routing (zero bytecode scanning):
     * - Pure Hook module (no settings Activity, no `XposedProvider`, no custom `ContentProvider`):
     *   keeps APK read-only under `/modlab_sandbox/modules/`, never installs into sandbox container.
     * - Module declaring UI or provider when installed on host: keeps `HOST_DIRECT` and prompts user.
     * - Module declaring UI or provider when absent on host: auto-deploys as `SANDBOX_SAME_UID`.
     */
    suspend fun routeImportedLocalModule(module: XposedModule): String {
        if (module.source != ModuleSource.LOCAL_IMPORTED || !module.needsManagerOrProviderHosting) {
            return "已导入纯 Hook 模块 ${module.name}（仅以只读 APK 注入，无需部署沙盒容器）"
        }
        val installedOnHost = withContext(dispatchers.io) {
            moduleController.isHostPackageInstalled(module.packageName)
        }
        if (installedOnHost) {
            return "已导入模块 ${module.name}（宿主机已安装，建议优先使用宿主机直连）"
        }
        val deployed = withContext(dispatchers.io) {
            val installed = appController.installFromApkPath(module.apkPath, VirtualApp.DEFAULT_USER_ID)
            if (installed is AppResult.Success) {
                moduleController.updateModuleCompatOptions(
                    packageName = module.packageName,
                    hostingMode = ModuleHostingMode.SANDBOX_SAME_UID,
                    advertiseSystemCapCompat = module.advertiseSystemCapCompat,
                ) is AppResult.Success
            } else {
                false
            }
        }
        return if (deployed) {
            "已导入模块 ${module.name} 并自动部署为沙盒同 UID 托管，可直接打开「管理页」"
        } else {
            "已导入模块 ${module.name}"
        }
    }

    private fun setSandboxSameUidHosting(module: XposedModule, enabled: Boolean) {
        if (module.packageName in uiState.value.busyModules) return
        scope.launch(dispatchers.main) {
            uiState.update { it.copy(busyModules = it.busyModules + module.packageName) }
            val result = if (enabled) enableSameUidHosting(module) else disableSameUidHosting(module)
            uiState.update { it.copy(busyModules = it.busyModules - module.packageName) }
            when (result) {
                is AppResult.Success -> onInfo(result.data)
                is AppResult.Failure -> onError(result.error)
            }
        }
    }

    private suspend fun enableSameUidHosting(module: XposedModule): AppResult<String> = withContext(dispatchers.io) {
        val alreadyInSandbox = module.packageName in uiState.value.sandboxInstalledPackages
        if (!alreadyInSandbox) {
            val installResult = if (module.source == ModuleSource.HOST_INSTALLED) {
                appController.installFromHostPackage(module.packageName, VirtualApp.DEFAULT_USER_ID)
            } else {
                appController.installFromApkPath(module.apkPath, VirtualApp.DEFAULT_USER_ID)
            }
            if (installResult is AppResult.Failure) return@withContext installResult
        }
        when (
            val updated = moduleController.updateModuleCompatOptions(
                packageName = module.packageName,
                hostingMode = ModuleHostingMode.SANDBOX_SAME_UID,
                advertiseSystemCapCompat = module.advertiseSystemCapCompat,
            )
        ) {
            is AppResult.Failure -> updated

            is AppResult.Success -> AppResult.Success(
                "已为「${module.name}」开启沙盒同 UID 托管，请从本页点击「管理页」独立配置",
            )
        }
    }

    private suspend fun disableSameUidHosting(module: XposedModule): AppResult<String> = withContext(dispatchers.io) {
        val updated = moduleController.updateModuleCompatOptions(
            packageName = module.packageName,
            hostingMode = ModuleHostingMode.HOST_DIRECT,
            advertiseSystemCapCompat = module.advertiseSystemCapCompat,
        )
        if (updated is AppResult.Failure) return@withContext updated
        val hadSandboxCopy = module.packageName in uiState.value.sandboxInstalledPackages
        if (hadSandboxCopy) {
            val removed = appController.uninstallApp(module.packageName, VirtualApp.DEFAULT_USER_ID)
            if (removed is AppResult.Failure) return@withContext removed
        }
        AppResult.Success(
            if (hadSandboxCopy) {
                "已切回宿主机直连并清理「${module.name}」的沙盒副本"
            } else {
                "已为「${module.name}」切回宿主机直连"
            },
        )
    }

    private fun setSystemCapCompat(module: XposedModule, enabled: Boolean) {
        if (module.packageName in uiState.value.busyModules) return
        scope.launch(dispatchers.main) {
            uiState.update { it.copy(busyModules = it.busyModules + module.packageName) }
            val result = withContext(dispatchers.io) {
                moduleController.updateModuleCompatOptions(
                    packageName = module.packageName,
                    hostingMode = module.hostingMode,
                    advertiseSystemCapCompat = enabled,
                )
            }
            uiState.update { it.copy(busyModules = it.busyModules - module.packageName) }
            when (result) {
                is AppResult.Success -> onInfo(
                    if (enabled) {
                        "已开启「${module.name}」完整框架能力兼容，请重新保存模块配置并重启目标应用"
                    } else {
                        "已关闭「${module.name}」完整框架能力兼容，重启目标应用后生效"
                    },
                )

                is AppResult.Failure -> onError(result.error)
            }
        }
    }
}
