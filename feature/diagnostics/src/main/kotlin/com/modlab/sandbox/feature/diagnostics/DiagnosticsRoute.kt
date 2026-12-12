package com.modlab.sandbox.feature.diagnostics

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.modlab.sandbox.core.error.AppError

@Composable
fun DiagnosticsRoute(
    modifier: Modifier = Modifier,
    initialModuleFilter: String? = null,
    onInitialModuleFilterConsumed: () -> Unit = {},
    viewModel: DiagnosticsViewModel = hiltViewModel(),
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    val context = LocalContext.current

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
            when (effect) {
                is DiagnosticsUiEffect.CopyToClipboard -> copyPlainText(
                    context = context,
                    label = CLIPBOARD_LABEL,
                    text = effect.json,
                    onError = { viewModel.onEvent(DiagnosticsUiEvent.ReportActionError(it)) },
                )

                is DiagnosticsUiEffect.CopyLogsToClipboard -> copyPlainText(
                    context = context,
                    label = CLIPBOARD_LOGS_LABEL,
                    text = effect.text,
                    onError = { viewModel.onEvent(DiagnosticsUiEvent.ReportActionError(it)) },
                )

                is DiagnosticsUiEffect.ShareDiagnosticJson -> shareDiagnosticJson(
                    context = context,
                    json = effect.json,
                    onError = { viewModel.onEvent(DiagnosticsUiEvent.ReportActionError(it)) },
                )
            }
        }
    }

    DiagnosticsScreen(
        uiState = uiState,
        snackbarHostState = snackbarHostState,
        onEvent = viewModel::onEvent,
        modifier = modifier,
    )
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

private fun shareDiagnosticJson(context: Context, json: String, onError: (AppError) -> Unit) {
    val sendIntent = Intent(Intent.ACTION_SEND).apply {
        type = MIME_JSON
        putExtra(Intent.EXTRA_SUBJECT, SHARE_SUBJECT)
        putExtra(Intent.EXTRA_TEXT, json)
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

private const val CLIPBOARD_LABEL = "ModLab Sandbox Diagnostics"
private const val CLIPBOARD_LOGS_LABEL = "ModLab Xposed Logs"
private const val MIME_JSON = "application/json"
private const val SHARE_SUBJECT = "ModLab Sandbox Diagnostic Report"
private const val SHARE_CHOOSER_TITLE = "分享 ModLab 诊断报告"
