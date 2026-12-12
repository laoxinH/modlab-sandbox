package com.modlab.sandbox.feature.apps.components

import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.HealthAndSafety
import androidx.compose.material.icons.rounded.PlayCircleOutline
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FloatingToolbarDefaults
import androidx.compose.material3.HorizontalFloatingToolbar
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import com.modlab.sandbox.feature.apps.AppFilter

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun AppsFloatingToolbar(
    isImporting: Boolean,
    activeFilter: AppFilter,
    onImportApk: () -> Unit,
    onToggleRunningOnly: () -> Unit,
    onNavigateToDiagnostics: () -> Unit,
    modifier: Modifier = Modifier,
) {
    HorizontalFloatingToolbar(
        expanded = true,
        floatingActionButton = {
            FloatingToolbarDefaults.VibrantFloatingActionButton(
                onClick = { if (!isImporting) onImportApk() },
            ) {
                if (isImporting) {
                    CircularProgressIndicator(modifier = Modifier.size(ButtonDefaults.IconSize))
                } else {
                    Icon(
                        imageVector = Icons.Rounded.Add,
                        contentDescription = "导入 APK 到沙盒",
                    )
                }
            }
        },
        modifier = modifier,
        colors = FloatingToolbarDefaults.vibrantFloatingToolbarColors(),
    ) {
        IconButton(onClick = onToggleRunningOnly) {
            Icon(
                imageVector = Icons.Rounded.PlayCircleOutline,
                contentDescription = if (activeFilter == AppFilter.RUNNING) {
                    "显示全部应用"
                } else {
                    "仅看运行中应用"
                },
            )
        }
        IconButton(onClick = onNavigateToDiagnostics) {
            Icon(
                imageVector = Icons.Rounded.HealthAndSafety,
                contentDescription = "查看引擎诊断",
            )
        }
    }
}
