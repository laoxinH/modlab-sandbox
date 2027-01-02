package com.modlab.sandbox.feature.settings

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Environment
import android.provider.Settings
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.modlab.sandbox.core.model.IconBadgePolicy

@Composable
fun SettingsRoute(
    onNavigateToDiagnostics: () -> Unit,
    modifier: Modifier = Modifier,
    onIconBadgePolicyChanged: (IconBadgePolicy) -> Unit = {},
    viewModel: SettingsViewModel = hiltViewModel(),
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                viewModel.onEvent(
                    SettingsUiEvent.RefreshStoragePermission(Environment.isExternalStorageManager()),
                )
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        viewModel.onEvent(
            SettingsUiEvent.RefreshStoragePermission(Environment.isExternalStorageManager()),
        )
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    var lastSyncedBadgePolicy by remember { mutableStateOf<IconBadgePolicy?>(null) }
    LaunchedEffect(uiState.isLoading, uiState.iconBadgePolicy) {
        if (uiState.isLoading) return@LaunchedEffect
        val previous = lastSyncedBadgePolicy
        lastSyncedBadgePolicy = uiState.iconBadgePolicy
        if (previous != null && previous != uiState.iconBadgePolicy) {
            onIconBadgePolicyChanged(uiState.iconBadgePolicy)
        }
    }

    LaunchedEffect(uiState.snackbarMessage) {
        val message = uiState.snackbarMessage ?: return@LaunchedEffect
        snackbarHostState.showSnackbar(message)
        viewModel.onEvent(SettingsUiEvent.ConsumeSnackbar)
    }

    SettingsScreen(
        uiState = uiState,
        snackbarHostState = snackbarHostState,
        onEvent = viewModel::onEvent,
        onNavigateToDiagnostics = onNavigateToDiagnostics,
        onRequestStoragePermission = { openAllFilesAccessSettings(context) },
        onOpenUrl = { url ->
            openExternalUrl(context, url) {
                viewModel.onEvent(SettingsUiEvent.ShowInfoMessage("未找到可打开链接的浏览器"))
            }
        },
        onCopyUrl = { label, url ->
            val copied = copyUrlToClipboard(context, label, url)
            val msg = if (copied) "已复制链接：$url" else "无法访问剪贴板"
            viewModel.onEvent(SettingsUiEvent.ShowInfoMessage(msg))
        },
        modifier = modifier,
    )
}

private fun openAllFilesAccessSettings(context: Context) {
    val packageIntent = Intent(
        Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
        Uri.parse("package:${context.packageName}"),
    ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    runCatching { context.startActivity(packageIntent) }.onFailure {
        val fallback = Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        runCatching { context.startActivity(fallback) }
    }
}

private fun openExternalUrl(context: Context, url: String, onFailed: () -> Unit) {
    val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    runCatching { context.startActivity(intent) }.onFailure { onFailed() }
}

private fun copyUrlToClipboard(context: Context, label: String, url: String): Boolean = runCatching {
    val clipboard = context.getSystemService(ClipboardManager::class.java) ?: return false
    clipboard.setPrimaryClip(ClipData.newPlainText(label, url))
    true
}.getOrDefault(false)
