package com.modlab.sandbox.feature.apps

import android.content.Context
import android.net.Uri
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
import com.modlab.sandbox.core.error.AppError
import com.modlab.sandbox.core.error.AppResult
import com.modlab.sandbox.core.model.IconBadgePolicy
import com.modlab.sandbox.core.model.VirtualApp
import com.modlab.sandbox.feature.apps.components.SafApkStager
import com.modlab.sandbox.feature.apps.components.SafBackupBridge
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

private val APK_MIME_TYPES = arrayOf(
    "application/vnd.android.package-archive",
    "application/octet-stream",
)
private const val ZIP_MIME_TYPE = "application/zip"
private const val TEXT_MIME_TYPE = "text/plain"
private val ZIP_OPEN_MIME_TYPES = arrayOf("application/zip", "application/octet-stream")
private val LOG_TIMESTAMP_FORMATTER: DateTimeFormatter =
    DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss").withZone(ZoneOffset.UTC)

@Composable
fun AppsRoute(
    onNavigateToDiagnostics: () -> Unit,
    modifier: Modifier = Modifier,
    onRequestLaunchApp: ((VirtualApp) -> Unit)? = null,
    onRequestPinShortcut: (VirtualApp, IconBadgePolicy) -> Unit = { _, _ -> },
    onRequestViewCrashLog: ((VirtualApp) -> Unit)? = null,
    onNavigateToModules: () -> Unit = {},
    viewModel: AppsViewModel = hiltViewModel(),
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val coroutineScope = rememberCoroutineScope()
    var pendingExportApp by remember { mutableStateOf<VirtualApp?>(null) }
    var pendingRestoreApp by remember { mutableStateOf<VirtualApp?>(null) }
    val fallbackCrashLogExporter = rememberCrashLogExporter(context, viewModel)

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
        onRequestExportLaunchLog = { app -> (onRequestViewCrashLog ?: fallbackCrashLogExporter)(app) },
        onConfirmRestoreBackupPicker = { app ->
            pendingRestoreApp = app
            restoreBackupLauncher.launch(ZIP_OPEN_MIME_TYPES)
        },
        onNavigateToDiagnostics = onNavigateToDiagnostics,
        modifier = modifier,
        onRequestLaunchApp = onRequestLaunchApp,
        onRequestPinShortcut = onRequestPinShortcut,
        onNavigateToModules = onNavigateToModules,
    )
}

@Composable
private fun rememberCrashLogExporter(context: Context, viewModel: AppsViewModel): (VirtualApp) -> Unit {
    var pendingCrashLogApp by remember { mutableStateOf<VirtualApp?>(null) }
    val launcher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument(TEXT_MIME_TYPE),
    ) { uri ->
        val targetApp = pendingCrashLogApp
        pendingCrashLogApp = null
        if (uri != null && targetApp != null) {
            viewModel.onEvent(
                AppsUiEvent.ExportLaunchCrashLog(
                    app = targetApp,
                    onReportReady = { report -> writeCrashReportToUri(context, uri, report) },
                ),
            )
        }
    }
    return { app ->
        pendingCrashLogApp = app
        launcher.launch(suggestedCrashLogFileName(app))
    }
}

private fun suggestedCrashLogFileName(app: VirtualApp): String {
    val ts = LOG_TIMESTAMP_FORMATTER.format(Instant.now())
    val safePkg = app.packageName.replace(Regex("[^A-Za-z0-9._-]"), "_")
    return "modlab-crash-$safePkg-$ts.txt"
}

private fun writeCrashReportToUri(context: Context, uri: Uri, content: String): AppResult<Unit> = try {
    val stream = context.contentResolver.openOutputStream(uri)
        ?: return AppResult.Failure(
            AppError.Storage(
                location = uri.toString(),
                code = "APP_STORE_CRASH_LOG_001",
                message = "无法打开日志文件输出流",
            ),
        )
    stream.use { output ->
        output.write(content.toByteArray(Charsets.UTF_8))
        output.flush()
    }
    AppResult.Success(Unit)
} catch (ex: IOException) {
    AppResult.Failure(
        AppError.Storage(
            location = uri.toString(),
            code = "APP_STORE_CRASH_LOG_002",
            message = "写入启动/闪退日志失败：${ex.message}",
            cause = ex,
        ),
    )
} catch (ex: SecurityException) {
    AppResult.Failure(
        AppError.Permission(
            permission = "saf.write",
            code = "APP_PERM_CRASH_LOG_001",
            message = "系统拒绝写入所选日志位置",
            cause = ex,
        ),
    )
}
