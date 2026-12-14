package com.modlab.sandbox.feature.apps

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FloatingToolbarDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.tooling.preview.Preview
import com.modlab.sandbox.core.designsystem.components.ModLabErrorFormatter
import com.modlab.sandbox.core.designsystem.components.ModLabTopAppBar
import com.modlab.sandbox.core.designsystem.icon.ModLabIcons
import com.modlab.sandbox.core.designsystem.theme.ModLabTheme
import com.modlab.sandbox.core.model.IconBadgePolicy
import com.modlab.sandbox.core.model.VirtualApp
import com.modlab.sandbox.feature.apps.components.AppStealthPolicySheet
import com.modlab.sandbox.feature.apps.components.AppStorageDialog
import com.modlab.sandbox.feature.apps.components.AppsFloatingToolbar
import com.modlab.sandbox.feature.apps.components.AppsListContent
import com.modlab.sandbox.feature.apps.components.AppsLoadingState
import com.modlab.sandbox.feature.apps.components.BackupProgressDialog
import com.modlab.sandbox.feature.apps.components.CreateCloneDialog
import com.modlab.sandbox.feature.apps.components.HostAppPickerSheet
import com.modlab.sandbox.feature.apps.components.ImportSourceSheet
import com.modlab.sandbox.feature.apps.components.RenameAppDialog
import com.modlab.sandbox.feature.apps.components.RestoreBackupConfirmDialog
import com.modlab.sandbox.feature.apps.components.UninstallAppDialog

@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun AppsScreen(
    uiState: AppsUiState,
    onEvent: (AppsUiEvent) -> Unit,
    onRequestImportApk: () -> Unit,
    onRequestExportBackup: (VirtualApp) -> Unit = {},
    onConfirmRestoreBackupPicker: (VirtualApp) -> Unit = {},
    onNavigateToDiagnostics: () -> Unit,
    modifier: Modifier = Modifier,
    onRequestExportLaunchLog: (VirtualApp) -> Unit = {},
    onRequestLaunchApp: ((VirtualApp) -> Unit)? = null,
    onRequestPinShortcut: (VirtualApp, IconBadgePolicy) -> Unit = { _, _ -> },
) {
    val snackbarHostState = remember { SnackbarHostState() }
    val scrollBehavior = TopAppBarDefaults.pinnedScrollBehavior()

    AppsSnackbarEffect(
        snackbar = uiState.snackbar,
        snackbarHostState = snackbarHostState,
        onNavigateToDiagnostics = onNavigateToDiagnostics,
        onDismiss = { onEvent(AppsUiEvent.DismissSnackbar) },
    )

    Scaffold(
        modifier = modifier
            .fillMaxSize()
            .nestedScroll(scrollBehavior.nestedScrollConnection),
        topBar = {
            ModLabTopAppBar(
                title = "沙盒应用",
                subtitle = "已安装 ${uiState.visibleAppCount} · 运行中 ${uiState.runningCount}",
                actions = {
                    AppsTopBarOverflowMenu(
                        showModules = uiState.showModulesInAppList,
                        sandboxedModuleCount = uiState.sandboxedModuleCount,
                        onToggleShowModules = { show -> onEvent(AppsUiEvent.ToggleShowModulesInAppList(show)) },
                    )
                },
                scrollBehavior = scrollBehavior,
            )
        },
        snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
        ) {
            if (uiState.isLoading) {
                AppsLoadingState()
            } else {
                AppsListContent(
                    uiState = uiState,
                    onEvent = onEvent,
                    onRequestImportApk = { onEvent(AppsUiEvent.OpenImportSourceChooser) },
                    onRequestExportBackup = onRequestExportBackup,
                    onRequestExportLaunchLog = onRequestExportLaunchLog,
                    onNavigateToDiagnostics = onNavigateToDiagnostics,
                    onRequestLaunchApp = onRequestLaunchApp,
                    onRequestPinShortcut = onRequestPinShortcut,
                )
            }
            AppsFloatingToolbar(
                isImporting = uiState.isImporting,
                activeFilter = uiState.filter,
                onImportApk = { onEvent(AppsUiEvent.OpenImportSourceChooser) },
                onToggleRunningOnly = {
                    val next = if (uiState.filter == AppFilter.RUNNING) AppFilter.ALL else AppFilter.RUNNING
                    onEvent(AppsUiEvent.SelectFilter(next))
                },
                onNavigateToDiagnostics = onNavigateToDiagnostics,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = FloatingToolbarDefaults.ScreenOffset),
            )
        }
    }

    AppsModalOverlays(
        uiState = uiState,
        onEvent = onEvent,
        onRequestImportApk = onRequestImportApk,
        onConfirmRestoreBackupPicker = onConfirmRestoreBackupPicker,
        onNavigateToDiagnostics = onNavigateToDiagnostics,
    )
}

@Composable
private fun AppsTopBarOverflowMenu(
    showModules: Boolean,
    sandboxedModuleCount: Int,
    onToggleShowModules: (Boolean) -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { expanded = true }) {
            Icon(
                imageVector = ModLabIcons.MoreVert,
                contentDescription = "应用列表显示选项",
            )
        }
        DropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false },
        ) {
            val label = if (sandboxedModuleCount > 0) {
                "显示已入盒模块 ($sandboxedModuleCount)"
            } else {
                "显示已入盒模块"
            }
            DropdownMenuItem(
                text = { Text(label) },
                trailingIcon = {
                    Checkbox(
                        checked = showModules,
                        onCheckedChange = null,
                    )
                },
                onClick = {
                    expanded = false
                    onToggleShowModules(!showModules)
                },
            )
        }
    }
}

@Composable
private fun AppsModalOverlays(
    uiState: AppsUiState,
    onEvent: (AppsUiEvent) -> Unit,
    onRequestImportApk: () -> Unit,
    onConfirmRestoreBackupPicker: (VirtualApp) -> Unit,
    onNavigateToDiagnostics: () -> Unit,
) {
    if (uiState.isImportSourceSheetOpen) {
        ImportSourceSheet(
            onSelectHostInstalledApps = { onEvent(AppsUiEvent.OpenHostAppPicker) },
            onSelectLocalApkFile = {
                onEvent(AppsUiEvent.DismissImportSourceChooser)
                onRequestImportApk()
            },
            onDismiss = { onEvent(AppsUiEvent.DismissImportSourceChooser) },
        )
    }

    if (uiState.hostPicker.isOpen) {
        HostAppPickerSheet(
            state = uiState.hostPicker,
            onSearchQueryChange = { onEvent(AppsUiEvent.UpdateHostSearchQuery(it)) },
            onToggleIncludeSystemApps = { onEvent(AppsUiEvent.ToggleIncludeSystemApps(it)) },
            onImportPackage = { onEvent(AppsUiEvent.ImportHostPackage(it)) },
            onNavigateToDiagnostics = {
                onEvent(AppsUiEvent.DismissHostAppPicker)
                onNavigateToDiagnostics()
            },
            onDismiss = { onEvent(AppsUiEvent.DismissHostAppPicker) },
        )
    }

    uiState.pendingUninstallApp?.let { targetApp ->
        UninstallAppDialog(
            app = targetApp,
            onConfirm = { onEvent(AppsUiEvent.ConfirmUninstall) },
            onDismiss = { onEvent(AppsUiEvent.CancelUninstall) },
        )
    }

    uiState.pendingCloneSourceApp?.let { sourceApp ->
        CreateCloneDialog(
            sourceApp = sourceApp,
            onConfirm = { alias -> onEvent(AppsUiEvent.ConfirmCreateClone(alias)) },
            onDismiss = { onEvent(AppsUiEvent.CancelCreateClone) },
        )
    }

    uiState.pendingRenameApp?.let { targetApp ->
        RenameAppDialog(
            app = targetApp,
            onConfirm = { alias -> onEvent(AppsUiEvent.ConfirmRenameApp(alias)) },
            onDismiss = { onEvent(AppsUiEvent.CancelRenameApp) },
        )
    }

    uiState.pendingRestoreConfirmApp?.let { targetApp ->
        RestoreBackupConfirmDialog(
            app = targetApp,
            onConfirm = {
                onEvent(AppsUiEvent.CancelRestoreBackup)
                onConfirmRestoreBackupPicker(targetApp)
            },
            onDismiss = { onEvent(AppsUiEvent.CancelRestoreBackup) },
        )
    }

    uiState.backupProgress?.let { progressState ->
        BackupProgressDialog(state = progressState)
    }

    uiState.storageDialog?.let { storageState ->
        AppStorageDialog(
            state = storageState,
            onClearCache = { onEvent(AppsUiEvent.ClearAppCache) },
            onRequestClearData = { onEvent(AppsUiEvent.RequestClearAppData) },
            onCancelClearData = { onEvent(AppsUiEvent.CancelClearAppData) },
            onConfirmClearData = { onEvent(AppsUiEvent.ConfirmClearAppData) },
            onDismiss = { onEvent(AppsUiEvent.DismissStorageDialog) },
        )
    }

    uiState.stealthSheet?.let { stealthState ->
        AppStealthPolicySheet(
            state = stealthState,
            onSelectMode = { mode -> onEvent(AppsUiEvent.SelectAppStealthMode(mode)) },
            onUpdatePolicy = { transform -> onEvent(AppsUiEvent.UpdateAppStealthPolicy(transform)) },
            onDismiss = { onEvent(AppsUiEvent.DismissStealthPolicySheet) },
        )
    }
}

@Composable
private fun AppsSnackbarEffect(
    snackbar: AppsSnackbar?,
    snackbarHostState: SnackbarHostState,
    onNavigateToDiagnostics: () -> Unit,
    onDismiss: () -> Unit,
) {
    LaunchedEffect(snackbar) {
        when (snackbar) {
            null -> Unit

            is AppsSnackbar.Info -> {
                snackbarHostState.showSnackbar(
                    message = snackbar.message,
                    duration = SnackbarDuration.Short,
                )
                onDismiss()
            }

            is AppsSnackbar.RecoverableError -> {
                val result = snackbarHostState.showSnackbar(
                    message = ModLabErrorFormatter.toSnackbarMessage(snackbar.error),
                    actionLabel = "查看详情",
                    withDismissAction = true,
                    duration = SnackbarDuration.Long,
                )
                if (result == SnackbarResult.ActionPerformed) {
                    onNavigateToDiagnostics()
                }
                onDismiss()
            }
        }
    }
}

@Preview(showBackground = true)
@Composable
private fun AppsScreenPopulatedPreview() {
    ModLabTheme(dynamicColor = false) {
        AppsScreen(
            uiState = AppsUiState(
                isLoading = false,
                apps = listOf(
                    VirtualApp(
                        packageName = "com.example.sandbox.demo",
                        label = "Demo Guest",
                        versionName = "2.4.0",
                        versionCode = 240L,
                        isRunning = true,
                    ),
                    VirtualApp(
                        packageName = "com.example.sandbox.notes",
                        label = "Notes Lab",
                        versionName = "1.2.1",
                        versionCode = 121L,
                        isRunning = false,
                    ),
                ),
            ),
            onEvent = {},
            onRequestImportApk = {},
            onNavigateToDiagnostics = {},
        )
    }
}

@Preview(showBackground = true)
@Composable
private fun AppsScreenEmptyPreview() {
    ModLabTheme(dynamicColor = false) {
        AppsScreen(
            uiState = AppsUiState(isLoading = false, apps = emptyList()),
            onEvent = {},
            onRequestImportApk = {},
            onNavigateToDiagnostics = {},
        )
    }
}
