package com.modlab.sandbox.feature.apps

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
import com.modlab.sandbox.feature.apps.components.SafApkStager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val APK_MIME_TYPES = arrayOf(
    "application/vnd.android.package-archive",
    "application/octet-stream",
)

@Composable
fun AppsRoute(
    onNavigateToDiagnostics: () -> Unit,
    modifier: Modifier = Modifier,
    viewModel: AppsViewModel = hiltViewModel(),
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
                    SafApkStager.stageApkToCache(context, uri)
                }
                when (staged) {
                    is AppResult.Success -> viewModel.onEvent(AppsUiEvent.ImportApkPath(staged.data))
                    is AppResult.Failure -> viewModel.onEvent(AppsUiEvent.ImportFailed(staged.error))
                }
            }
        }
    }

    AppsScreen(
        uiState = uiState,
        onEvent = viewModel::onEvent,
        onRequestImportApk = { apkPickerLauncher.launch(APK_MIME_TYPES) },
        onNavigateToDiagnostics = onNavigateToDiagnostics,
        modifier = modifier,
    )
}
