package com.modlab.sandbox.feature.modules

import android.content.Context
import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.modlab.sandbox.core.error.AppError
import com.modlab.sandbox.core.error.AppResult
import com.modlab.sandbox.core.model.ModuleSource
import com.modlab.sandbox.core.model.VirtualApp
import com.modlab.sandbox.core.model.XposedModule
import com.modlab.sandbox.feature.modules.components.ModuleApkStager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val MODULE_APK_MIME_TYPES = arrayOf(
    "application/vnd.android.package-archive",
    "application/octet-stream",
)

@Composable
fun ModulesRoute(
    onNavigateToDiagnostics: () -> Unit,
    modifier: Modifier = Modifier,
    onOpenModuleLogs: (String) -> Unit = {},
    onRequestLaunchSandboxApp: (VirtualApp) -> Unit = {},
    viewModel: ModulesViewModel = hiltViewModel(),
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val coroutineScope = rememberCoroutineScope()

    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        viewModel.onEvent(ModulesUiEvent.SilentResumeSyncHostModules)
    }

    val apkPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null) {
            coroutineScope.launch {
                val staged = withContext(Dispatchers.IO) {
                    ModuleApkStager.stageModuleApkToCache(context, uri)
                }
                when (staged) {
                    is AppResult.Success -> viewModel.onEvent(ModulesUiEvent.ImportLocalModulePath(staged.data))
                    is AppResult.Failure -> viewModel.onEvent(ModulesUiEvent.ImportFailed(staged.error))
                }
            }
        }
    }

    ModulesScreen(
        uiState = uiState,
        onEvent = viewModel::onEvent,
        onRequestImportLocalApk = { apkPickerLauncher.launch(MODULE_APK_MIME_TYPES) },
        onNavigateToDiagnostics = onNavigateToDiagnostics,
        modifier = modifier,
        onOpenModuleLogs = onOpenModuleLogs,
        onOpenModuleSettings = { module ->
            if (module.isSandboxSameUidHosted) {
                val sandboxApp = uiState.findSandboxApp(module.packageName)
                if (sandboxApp != null) {
                    onRequestLaunchSandboxApp(sandboxApp)
                } else {
                    viewModel.onEvent(
                        ModulesUiEvent.ShowInfoMessage(
                            "模块「${module.name}」的沙盒托管副本尚未就绪，请在「兼容」中重新开启沙盒同 UID 托管",
                        ),
                    )
                }
            } else if (module.source == ModuleSource.HOST_INSTALLED) {
                coroutineScope.launch {
                    if (module.hasXposedServiceProvider) {
                        viewModel.deliverHostXposedServiceBinder(module.packageName)
                    }
                    openModuleSettingsEntry(context, module, viewModel::onEvent)
                }
            } else {
                val sandboxApp = uiState.findSandboxApp(module.packageName)
                if (sandboxApp != null) {
                    onRequestLaunchSandboxApp(sandboxApp)
                } else {
                    openModuleSettingsEntry(context, module, viewModel::onEvent)
                }
            }
        },
    )
}

private fun openModuleSettingsEntry(context: Context, module: XposedModule, onEvent: (ModulesUiEvent) -> Unit) {
    val activityClass = module.settingsActivityClassName?.takeIf { it.isNotBlank() } ?: return
    if (module.source == ModuleSource.LOCAL_IMPORTED) {
        onEvent(
            ModulesUiEvent.ShowInfoMessage(
                "本地模块「${module.name}」未安装在本机，请先在「兼容」中开启「沙盒同 UID 托管」后再打开管理页",
            ),
        )
        return
    }
    val intent = Intent(Intent.ACTION_MAIN).apply {
        setClassName(module.packageName, activityClass)
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
    runCatching { context.startActivity(intent) }.onFailure { cause ->
        onEvent(
            ModulesUiEvent.ImportFailed(
                AppError.Unexpected(
                    cause = cause,
                    code = "APP_MOD_OPEN_SETTINGS",
                    message = "无法打开 ${module.name} 的管理页：${cause.message}",
                ),
            ),
        )
    }
}
