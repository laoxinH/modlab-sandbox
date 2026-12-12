package com.modlab.sandbox.feature.modules

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.modlab.sandbox.core.error.AppResult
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
    viewModel: ModulesViewModel = hiltViewModel(),
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val coroutineScope = rememberCoroutineScope()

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
    )
}
