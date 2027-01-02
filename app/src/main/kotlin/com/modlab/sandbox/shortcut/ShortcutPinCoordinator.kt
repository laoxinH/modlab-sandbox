package com.modlab.sandbox.shortcut

import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.IntentFilter
import android.widget.Toast
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import com.modlab.sandbox.core.designsystem.icon.ModLabIcons
import com.modlab.sandbox.core.error.AppResult
import com.modlab.sandbox.core.model.IconBadgePolicy
import com.modlab.sandbox.core.model.VirtualApp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private data class ShortcutPermissionDialogState(
    val title: String,
    val message: String,
    val confirmLabel: String,
    val dismissLabel: String,
)

private const val SILENT_DROP_CHECK_DELAY_MS = 1_800L

/**
 * Coordinates off-main-thread shortcut pinning, pinned callback confirmation, silent OEM drop
 * detection, and permission-settings guidance dialog.
 */
@Composable
fun rememberShortcutPinAction(context: Context): (VirtualApp, IconBadgePolicy) -> Unit {
    val scope = rememberCoroutineScope()
    val appContext = remember(context) { context.applicationContext }
    val pendingTokens = remember { linkedSetOf<String>() }
    val watcherJobs = remember { linkedMapOf<String, Job>() }
    var dialogState by remember { mutableStateOf<ShortcutPermissionDialogState?>(null) }

    DisposableEffect(appContext) {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(recvContext: Context?, intent: Intent?) {
                if (intent?.action != SandboxShortcutPinHelper.ACTION_SHORTCUT_PINNED) return
                val token = intent.getStringExtra(SandboxShortcutPinHelper.EXTRA_PIN_TOKEN) ?: return
                if (!pendingTokens.remove(token)) return
                watcherJobs.remove(token)?.cancel()
                val label = intent.getStringExtra(SandboxShortcutPinHelper.EXTRA_PIN_LABEL).orEmpty()
                val msg = if (label.isNotBlank()) "已将「$label」添加到桌面" else "已添加到桌面"
                Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
            }
        }
        ContextCompat.registerReceiver(
            appContext,
            receiver,
            IntentFilter(SandboxShortcutPinHelper.ACTION_SHORTCUT_PINNED),
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        onDispose {
            watcherJobs.values.forEach(Job::cancel)
            watcherJobs.clear()
            pendingTokens.clear()
            runCatching { appContext.unregisterReceiver(receiver) }
        }
    }

    dialogState?.let { state ->
        ShortcutPermissionDialog(
            state = state,
            onConfirm = {
                dialogState = null
                if (!ShortcutPinPermissionHelper.openShortcutPermissionSettings(context)) {
                    Toast.makeText(context, "未能打开权限设置，请在系统设置中手动开启", Toast.LENGTH_SHORT).show()
                }
            },
            onDismiss = { dialogState = null },
        )
    }

    return remember(context, scope) {
        { app, badgePolicy ->
            scope.launch {
                val result = withContext(Dispatchers.IO) {
                    SandboxShortcutPinHelper.requestPinShortcut(context, app, badgePolicy)
                }
                when (result) {
                    is AppResult.Failure -> Toast.makeText(context, result.error.message, Toast.LENGTH_SHORT).show()

                    is AppResult.Success -> when (val outcome = result.data) {
                        is ShortcutPinOutcome.UpdatedExisting -> Toast.makeText(
                            context,
                            "「${outcome.label}」桌面快捷方式已存在，已同步更新图标与名称",
                            Toast.LENGTH_SHORT,
                        ).show()

                        is ShortcutPinOutcome.PermissionRequired -> {
                            dialogState = ShortcutPermissionDialogState(
                                title = "需要开启「桌面快捷方式」权限",
                                message = outcome.message,
                                confirmLabel = "前往开启",
                                dismissLabel = "取消",
                            )
                        }

                        is ShortcutPinOutcome.Requested -> {
                            pendingTokens += outcome.requestToken
                            watcherJobs[outcome.requestToken] = scope.launch {
                                delay(SILENT_DROP_CHECK_DELAY_MS)
                                if (outcome.requestToken !in pendingTokens) return@launch
                                val nowPinned = withContext(Dispatchers.IO) {
                                    SandboxShortcutPinHelper.isShortcutPinned(context, outcome.shortcutId)
                                }
                                if (nowPinned) {
                                    pendingTokens.remove(outcome.requestToken)
                                    Toast.makeText(
                                        context,
                                        "已将「${outcome.label}」添加到桌面",
                                        Toast.LENGTH_SHORT,
                                    ).show()
                                } else if (context.findHostActivity()?.hasWindowFocus() != false) {
                                    pendingTokens.remove(outcome.requestToken)
                                    dialogState = ShortcutPermissionDialogState(
                                        title = "未能确认快捷方式已添加",
                                        message = "系统桌面未弹出确认窗口，可能是「桌面快捷方式」权限被拦截。你可以前往系统权限设置确认并开启该权限。",
                                        confirmLabel = "去权限设置",
                                        dismissLabel = "稍后再说",
                                    )
                                }
                                watcherJobs.remove(outcome.requestToken)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ShortcutPermissionDialog(
    state: ShortcutPermissionDialogState,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        icon = {
            Icon(
                imageVector = ModLabIcons.Info,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
            )
        },
        title = { Text(text = state.title) },
        text = { Text(text = state.message, style = MaterialTheme.typography.bodyMedium) },
        confirmButton = {
            Button(onClick = onConfirm) {
                Text(text = state.confirmLabel)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(text = state.dismissLabel)
            }
        },
    )
}

private tailrec fun Context.findHostActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findHostActivity()
    else -> null
}

/**
 * Returns a fire-and-forget callback that refreshes all pinned ModLab desktop shortcuts
 * on [Dispatchers.IO] whenever the user changes the sandbox icon badge policy.
 */
@Composable
fun rememberShortcutBadgeSyncAction(context: Context): (IconBadgePolicy) -> Unit {
    val scope = rememberCoroutineScope()
    val appContext = remember(context) { context.applicationContext }
    return remember(appContext, scope) {
        { policy ->
            scope.launch(Dispatchers.IO) {
                SandboxShortcutPinHelper.syncPinnedShortcutsBadge(appContext, policy)
            }
        }
    }
}
