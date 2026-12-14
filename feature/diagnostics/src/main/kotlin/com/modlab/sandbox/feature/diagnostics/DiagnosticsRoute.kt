package com.modlab.sandbox.feature.diagnostics

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException

@Composable
fun DiagnosticsRoute(
    modifier: Modifier = Modifier,
    initialModuleFilter: String? = null,
    onInitialModuleFilterConsumed: () -> Unit = {},
    onRequestViewCrashLog: () -> Unit = {},
    viewModel: DiagnosticsViewModel = hiltViewModel(),
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    val context = LocalContext.current
    val saveJsonFile = rememberSafTextWriter(
        mimeType = MIME_JSON,
        context = context,
        onError = { viewModel.onEvent(DiagnosticsUiEvent.ReportActionError(it)) },
        onSuccess = { viewModel.onEvent(DiagnosticsUiEvent.ReportSaveSuccess(it)) },
    )
    val saveTextFile = rememberSafTextWriter(
        mimeType = MIME_TEXT,
        context = context,
        onError = { viewModel.onEvent(DiagnosticsUiEvent.ReportActionError(it)) },
        onSuccess = { viewModel.onEvent(DiagnosticsUiEvent.ReportSaveSuccess(it)) },
    )

    LaunchedEffect(initialModuleFilter) {
        if (!initialModuleFilter.isNullOrBlank()) {
            viewModel.onEvent(DiagnosticsUiEvent.ApplyInitialModuleFilter(initialModuleFilter))
            onInitialModuleFilterConsumed()
        }
    }

    LaunchedEffect(uiState.snackbarMessage) {
        val message = uiState.snackbarMessage ?: return@LaunchedEffect
        snackbarHostState.showSnackbar(message)
        viewModel.onEvent(DiagnosticsUiEvent.ConsumeSnackbar)
    }

    LaunchedEffect(viewModel, context) {
        viewModel.effects.collect { effect ->
            dispatchDiagnosticsEffect(
                context = context,
                effect = effect,
                onSaveJson = saveJsonFile,
                onSaveText = saveTextFile,
                onError = { viewModel.onEvent(DiagnosticsUiEvent.ReportActionError(it)) },
            )
        }
    }

    DiagnosticsScreen(
        uiState = uiState,
        snackbarHostState = snackbarHostState,
        onEvent = viewModel::onEvent,
        onViewCrashLog = onRequestViewCrashLog,
        modifier = modifier,
    )
}

@Composable
private fun rememberSafTextWriter(
    mimeType: String,
    context: Context,
    onError: (AppError) -> Unit,
    onSuccess: (String?) -> Unit,
): (String, String) -> Unit {
    val coroutineScope = rememberCoroutineScope()
    var pendingContent by remember { mutableStateOf<String?>(null) }
    var pendingFileName by remember { mutableStateOf<String?>(null) }
    val launcher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument(mimeType),
    ) { targetUri: Uri? ->
        val contentToWrite = pendingContent
        val fileName = pendingFileName
        pendingContent = null
        pendingFileName = null
        if (targetUri != null && contentToWrite != null) {
            coroutineScope.launch {
                val writeError = withContext(Dispatchers.IO) { writeTextToUri(context, targetUri, contentToWrite) }
                if (writeError != null) onError(writeError) else onSuccess(fileName)
            }
        }
    }
    return { suggestedFileName, content ->
        pendingContent = content
        pendingFileName = suggestedFileName
        launchSafCreate(
            suggestedFileName = suggestedFileName,
            launch = launcher::launch,
            onFailed = { err ->
                pendingContent = null
                pendingFileName = null
                onError(err)
            },
        )
    }
}

private fun dispatchDiagnosticsEffect(
    context: Context,
    effect: DiagnosticsUiEffect,
    onSaveJson: (String, String) -> Unit,
    onSaveText: (String, String) -> Unit,
    onError: (AppError) -> Unit,
) {
    when (effect) {
        is DiagnosticsUiEffect.CopyToClipboard -> copyPlainText(context, CLIPBOARD_LABEL, effect.json, onError)

        is DiagnosticsUiEffect.CopyLogsToClipboard -> copyPlainText(context, CLIPBOARD_LOGS_LABEL, effect.text, onError)

        is DiagnosticsUiEffect.ShareDiagnosticJson ->
            shareTextContent(context, MIME_JSON, SHARE_SUBJECT, effect.json, onError)

        is DiagnosticsUiEffect.SharePlainText ->
            shareTextContent(context, MIME_TEXT, effect.subject, effect.text, onError)

        is DiagnosticsUiEffect.SaveToDocument -> onSaveJson(effect.suggestedFileName, effect.json)

        is DiagnosticsUiEffect.SaveTextDocument -> onSaveText(effect.suggestedFileName, effect.text)
    }
}

private fun copyPlainText(context: Context, label: String, text: String, onError: (AppError) -> Unit) {
    val clipboard = context.getSystemService(ClipboardManager::class.java)
    if (clipboard == null) {
        onError(
            AppError.Storage(
                location = "system:clipboard",
                code = "APP_STORE_CLIP_001",
                message = "系统剪贴板服务不可用",
            ),
        )
        return
    }
    try {
        val clip = ClipData.newPlainText(label, text)
        clipboard.setPrimaryClip(clip)
    } catch (ex: SecurityException) {
        onError(
            AppError.Permission(
                permission = "clipboard.write",
                code = "APP_PERM_CLIP_001",
                message = "写入剪贴板被系统拒绝",
                cause = ex,
            ),
        )
    }
}

private fun launchSafCreate(suggestedFileName: String, launch: (String) -> Unit, onFailed: (AppError) -> Unit) {
    runCatching { launch(suggestedFileName) }.onFailure { cause ->
        onFailed(
            AppError.Storage(
                location = "saf:create_document",
                code = "APP_STORE_SAF_001",
                message = "无法打开系统文件保存选择器",
                cause = cause,
            ),
        )
    }
}

private fun shareTextContent(
    context: Context,
    mimeType: String,
    subject: String,
    text: String,
    onError: (AppError) -> Unit,
) {
    val sendIntent = Intent(Intent.ACTION_SEND).apply {
        type = mimeType
        putExtra(Intent.EXTRA_SUBJECT, subject)
        putExtra(Intent.EXTRA_TEXT, text)
    }
    val chooser = Intent.createChooser(sendIntent, SHARE_CHOOSER_TITLE).apply {
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
    try {
        context.startActivity(chooser)
    } catch (ex: ActivityNotFoundException) {
        onError(
            AppError.Storage(
                location = "system:share",
                code = "APP_STORE_SHARE_001",
                message = "未找到可接收诊断报告的分享应用",
                cause = ex,
            ),
        )
    }
}

private fun writeTextToUri(context: Context, uri: Uri, content: String): AppError? = try {
    val stream = context.contentResolver.openOutputStream(uri)
        ?: return AppError.Storage(
            location = uri.toString(),
            code = "APP_STORE_SAF_002",
            message = "无法打开目标文件输出流",
        )
    stream.use { output ->
        output.write(content.toByteArray(Charsets.UTF_8))
        output.flush()
    }
    null
} catch (ex: IOException) {
    AppError.Storage(
        location = uri.toString(),
        code = "APP_STORE_SAF_003",
        message = "写入诊断日志文件失败：${ex.message}",
        cause = ex,
    )
} catch (ex: SecurityException) {
    AppError.Permission(
        permission = "saf.write",
        code = "APP_PERM_SAF_001",
        message = "系统拒绝写入所选文件位置",
        cause = ex,
    )
}

private const val CLIPBOARD_LABEL = "ModLab Sandbox Diagnostics"
private const val CLIPBOARD_LOGS_LABEL = "ModLab Xposed Logs"
private const val MIME_JSON = "application/json"
private const val MIME_TEXT = "text/plain"
private const val SHARE_SUBJECT = "ModLab Sandbox Diagnostic Report"
private const val SHARE_CHOOSER_TITLE = "分享 ModLab 诊断日志"
