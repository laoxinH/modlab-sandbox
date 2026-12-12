package com.modlab.sandbox.feature.apps

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.modlab.sandbox.core.error.AppResult
import com.modlab.sandbox.core.model.IconBadgePolicy
import com.modlab.sandbox.core.model.VirtualApp
import com.modlab.sandbox.feature.apps.components.SafApkStager
import com.modlab.sandbox.feature.apps.components.SafBackupBridge
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val APK_MIME_TYPES = arrayOf(
    "application/vnd.android.package-archive",
    "application/octet-stream",
)
private const val ZIP_MIME_TYPE = "application/zip"
private val ZIP_OPEN_MIME_TYPES = arrayOf("application/zip", "application/octet-stream")

@Composable
fun AppsRoute(
    onNavigateToDiagnostics: () -> Unit,
    modifier: Modifier = Modifier,
    onRequestLaunchApp: ((VirtualApp) -> Unit)? = null,
    onRequestPinShortcut: (VirtualApp, IconBadgePolicy) -> Unit = { _, _ -> },
    viewModel: AppsViewModel = hiltViewModel(),
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val coroutineScope = rememberCoroutineScope()
    var pendingExportApp by remember { mutableStateOf<VirtualApp?>(null) }
    var pendingRestoreApp by remember { mutableStateOf<VirtualApp?>(null) }

    val apkPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null) {
            coroutineScope.launch {
                val staged = withContext(Dispatchers.IO) { SafApkStager.stageApkToCache(context, uri) }
                when (staged) {
                    is AppResult.Success -> viewModel.onEvent(AppsUiEvent.ImportApkPath(staged.data))
                    is AppResult.Failure -> viewModel.onEvent(AppsUiEvent.ImportFailed(staged.error))
                }
            }
        }
    }

    val exportBackupLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument(ZIP_MIME_TYPE),
    ) { uri ->
        val targetApp = pendingExportApp
        pendingExportApp = null
        if (uri != null && targetApp != null) {
            val tempFile = SafBackupBridge.createTempExportFile(context, targetApp)
            viewModel.onEvent(
                AppsUiEvent.ExportAppData(
                    app = targetApp,
                    outputZipPath = tempFile.absolutePath,
                    onArchiveReady = { SafBackupBridge.copyFileToUri(context, tempFile, uri) },
                ),
            )
        }
    }

    val restoreBackupLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri ->
        val targetApp = pendingRestoreApp
        pendingRestoreApp = null
        if (uri != null && targetApp != null) {
            coroutineScope.launch {
                val staged = withContext(Dispatchers.IO) { SafBackupBridge.stageZipToCache(context, uri) }
                when (staged) {
                    is AppResult.Success -> viewModel.onEvent(
                        AppsUiEvent.RestoreAppData(targetApp, staged.data, deleteAfterRestore = true),
                    )

                    is AppResult.Failure -> viewModel.onEvent(AppsUiEvent.ImportFailed(staged.error))
                }
            }
        }
    }

    AppsScreen(
        uiState = uiState,
        onEvent = viewModel::onEvent,
        onRequestImportApk = { apkPickerLauncher.launch(APK_MIME_TYPES) },
        onRequestExportBackup = { app ->
            pendingExportApp = app
            exportBackupLauncher.launch(SafBackupBridge.suggestedFileName(app))
        },
        onConfirmRestoreBackupPicker = { app ->
            pendingRestoreApp = app
            restoreBackupLauncher.launch(ZIP_OPEN_MIME_TYPES)
        },
        onNavigateToDiagnostics = onNavigateToDiagnostics,
        modifier = modifier,
        onRequestLaunchApp = onRequestLaunchApp,
        onRequestPinShortcut = onRequestPinShortcut,
    )
}
