package com.modlab.sandbox.feature.modules.components

import androidx.compose.foundation.layout.size
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FloatingToolbarDefaults
import androidx.compose.material3.HorizontalFloatingToolbar
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import com.modlab.sandbox.core.designsystem.icon.ModLabIcons

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun ModulesFloatingToolbar(
    isImporting: Boolean,
    isRefreshingHost: Boolean,
    onImportLocalApk: () -> Unit,
    onRefreshHostModules: () -> Unit,
    onNavigateToDiagnostics: () -> Unit,
    modifier: Modifier = Modifier,
) {
    HorizontalFloatingToolbar(
        expanded = true,
        floatingActionButton = {
            FloatingToolbarDefaults.VibrantFloatingActionButton(
                onClick = { if (!isImporting) onImportLocalApk() },
            ) {
                if (isImporting) {
                    CircularProgressIndicator(modifier = Modifier.size(ButtonDefaults.IconSize))
                } else {
                    Icon(
                        imageVector = ModLabIcons.Add,
                        contentDescription = "本地导入模块 APK",
                    )
                }
            }
        },
        modifier = modifier,
        colors = FloatingToolbarDefaults.vibrantFloatingToolbarColors(),
    ) {
        IconButton(
            onClick = onRefreshHostModules,
            enabled = !isRefreshingHost,
        ) {
            if (isRefreshingHost) {
                CircularProgressIndicator(modifier = Modifier.size(ButtonDefaults.IconSize))
            } else {
                Icon(
                    imageVector = ModLabIcons.Refresh,
                    contentDescription = "刷新宿主机已装模块",
                )
            }
        }
        IconButton(onClick = onNavigateToDiagnostics) {
            Icon(
                imageVector = ModLabIcons.HealthAndSafety,
                contentDescription = "查看引擎诊断",
            )
        }
    }
}
