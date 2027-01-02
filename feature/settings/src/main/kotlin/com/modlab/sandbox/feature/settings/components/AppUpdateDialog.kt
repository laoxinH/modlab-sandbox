package com.modlab.sandbox.feature.settings.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.unit.dp
import com.modlab.sandbox.core.designsystem.components.ModLabIconTone
import com.modlab.sandbox.core.designsystem.components.ModLabMarkdownText
import com.modlab.sandbox.core.designsystem.components.ModLabTonalIconBadge
import com.modlab.sandbox.core.designsystem.components.ModLabTonePill
import com.modlab.sandbox.core.designsystem.icon.ModLabIcons
import com.modlab.sandbox.core.designsystem.theme.ModLabSpacing
import com.modlab.sandbox.feature.settings.update.GitHubReleaseInfo

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun AppUpdateDialog(
    currentVersion: String,
    release: GitHubReleaseInfo,
    onOpenDownload: (String) -> Unit,
    onOpenReleasePage: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val primaryUrl = release.apkDownloadUrl ?: release.htmlUrl
    val uriHandler = LocalUriHandler.current
    AlertDialog(
        onDismissRequest = onDismiss,
        icon = {
            ModLabTonalIconBadge(
                icon = ModLabIcons.Download,
                tone = ModLabIconTone.PRIMARY,
            )
        },
        title = {
            Text(
                text = "发现新版本 ${release.tagName}",
                style = MaterialTheme.typography.headlineSmallEmphasized,
            )
        },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(ModLabSpacing.Medium),
            ) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(ModLabSpacing.Small),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    ModLabTonePill(text = "当前 v$currentVersion", tone = ModLabIconTone.NEUTRAL)
                    Text(
                        text = "→",
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    ModLabTonePill(text = "最新 v${release.versionName}", tone = ModLabIconTone.PRIMARY)
                }
                Surface(
                    shape = MaterialTheme.shapes.medium,
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = NOTES_MAX_HEIGHT),
                ) {
                    if (release.releaseNotes.isBlank()) {
                        Text(
                            text = "暂无更新说明",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(ModLabSpacing.Medium),
                        )
                    } else {
                        ModLabMarkdownText(
                            markdown = release.releaseNotes,
                            onLinkClick = { url ->
                                if (isSafeExternalHttpUrl(url)) {
                                    runCatching { uriHandler.openUri(url.trim()) }
                                }
                            },
                            modifier = Modifier
                                .fillMaxWidth()
                                .verticalScroll(rememberScrollState())
                                .padding(ModLabSpacing.Medium),
                        )
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    onDismiss()
                    onOpenDownload(primaryUrl)
                },
            ) {
                Text(text = if (release.apkDownloadUrl != null) "前往下载 APK" else "查看发布页")
            }
        },
        dismissButton = {
            Row(horizontalArrangement = Arrangement.spacedBy(ModLabSpacing.ExtraSmall)) {
                if (release.apkDownloadUrl != null) {
                    TextButton(
                        onClick = {
                            onDismiss()
                            onOpenReleasePage(release.htmlUrl)
                        },
                    ) {
                        Text(text = "发布页")
                    }
                }
                TextButton(onClick = onDismiss) {
                    Text(text = "稍后")
                }
            }
        },
    )
}

internal fun isSafeExternalHttpUrl(url: String): Boolean {
    val trimmed = url.trim().lowercase()
    return trimmed.startsWith("http://") || trimmed.startsWith("https://")
}

private val NOTES_MAX_HEIGHT = 300.dp
