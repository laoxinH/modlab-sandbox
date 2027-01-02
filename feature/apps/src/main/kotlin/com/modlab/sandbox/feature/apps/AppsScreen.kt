package com.modlab.sandbox.feature.apps

import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.modlab.sandbox.core.designsystem.components.ModLabCollapsingTopAppBar
import com.modlab.sandbox.core.designsystem.components.ModLabErrorFormatter
import com.modlab.sandbox.core.designsystem.icon.ModLabIcons
import com.modlab.sandbox.core.designsystem.motion.LocalModLabReducedMotion
import com.modlab.sandbox.core.designsystem.motion.ModLabMotion
import com.modlab.sandbox.core.designsystem.theme.ModLabTheme
import com.modlab.sandbox.core.model.IconBadgePolicy
import com.modlab.sandbox.core.model.VirtualApp
import com.modlab.sandbox.feature.apps.components.AppStealthPolicySheet
import com.modlab.sandbox.feature.apps.components.AppStorageDialog
import com.modlab.sandbox.feature.apps.components.AppsGridContent
import com.modlab.sandbox.feature.apps.components.AppsListContent
import com.modlab.sandbox.feature.apps.components.AppsLoadingState
import com.modlab.sandbox.feature.apps.components.AppsModuleRedirectDialog
import com.modlab.sandbox.feature.apps.components.BackupProgressDialog
import com.modlab.sandbox.feature.apps.components.CreateCloneDialog
import com.modlab.sandbox.feature.apps.components.HostAppPickerSheet
import com.modlab.sandbox.feature.apps.components.ImportSourceSheet
import com.modlab.sandbox.feature.apps.components.ManualUpdateSheet
import com.modlab.sandbox.feature.apps.components.RenameAppDialog
import com.modlab.sandbox.feature.apps.components.RestoreBackupConfirmDialog
import com.modlab.sandbox.feature.apps.components.UninstallAppDialog

@Suppress("LongParameterList")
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
    onNavigateToModules: () -> Unit = {},
) {
    val snackbarHostState = remember { SnackbarHostState() }
    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    var isGridView by rememberSaveable { mutableStateOf(false) }
    val listState = rememberLazyListState()
    val gridState = rememberLazyGridState()
    val fabExpanded by remember(isGridView) {
        derivedStateOf {
            if (isGridView) {
                gridState.firstVisibleItemIndex == 0 && gridState.firstVisibleItemScrollOffset < FAB_COLLAPSE_THRESHOLD
            } else {
                listState.firstVisibleItemIndex == 0 && listState.firstVisibleItemScrollOffset < FAB_COLLAPSE_THRESHOLD
            }
        }
    }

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
        containerColor = MaterialTheme.colorScheme.surfaceContainer,
        topBar = {
            ModLabCollapsingTopAppBar(
                title = "沙盒应用",
                subtitle = "已安装 ${uiState.visibleAppCount} · 运行中 ${uiState.runningCount}",
                actions = {
                    IconButton(onClick = { isGridView = !isGridView }) {
                        Icon(
                            imageVector = if (isGridView) ModLabIcons.ViewList else ModLabIcons.ViewModule,
                            contentDescription = if (isGridView) "切换为列表视图" else "切换为网格视图",
                        )
                    }
                    AppsTopBarOverflowMenu(
                        showModules = uiState.showModulesInAppList,
                        sandboxedModuleCount = uiState.sandboxedModuleCount,
                        onToggleShowModules = { show -> onEvent(AppsUiEvent.ToggleShowModulesInAppList(show)) },
                    )
                },
                scrollBehavior = scrollBehavior,
            )
        },
        floatingActionButton = {
            ExtendedFloatingActionButton(
                expanded = fabExpanded,
                onClick = {
                    if (!uiState.isImporting) onEvent(AppsUiEvent.OpenImportSourceChooser)
                },
                icon = {
                    if (uiState.isImporting) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(20.dp),
                            strokeWidth = 2.dp,
                        )
                    } else {
                        Icon(imageVector = ModLabIcons.Add, contentDescription = null)
                    }
                },
                text = { Text(text = if (uiState.isImporting) "导入中…" else "导入应用") },
            )
        },
        snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
        ) {
            val motionScheme = MaterialTheme.motionScheme
            val reducedMotion = LocalModLabReducedMotion.current
            if (uiState.isLoading) {
                AppsLoadingState()
            } else {
                AnimatedContent(
                    targetState = isGridView,
                    transitionSpec = { ModLabMotion.contentSwapTransform(motionScheme, reducedMotion) },
                    label = "AppsViewModeSwap",
                ) { gridMode ->
                    if (gridMode) {
                        AppsGridContent(
                            uiState = uiState,
                            gridState = gridState,
                            onEvent = onEvent,
                            onRequestImportApk = { onEvent(AppsUiEvent.OpenImportSourceChooser) },
                            onRequestExportBackup = onRequestExportBackup,
                            onRequestExportLaunchLog = onRequestExportLaunchLog,
                            onNavigateToDiagnostics = onNavigateToDiagnostics,
                            onRequestLaunchApp = onRequestLaunchApp,
                            onRequestPinShortcut = onRequestPinShortcut,
                        )
                    } else {
                        AppsListContent(
                            uiState = uiState,
                            listState = listState,
                            onEvent = onEvent,
                            onRequestImportApk = { onEvent(AppsUiEvent.OpenImportSourceChooser) },
                            onRequestExportBackup = onRequestExportBackup,
                            onRequestExportLaunchLog = onRequestExportLaunchLog,
                            onNavigateToDiagnostics = onNavigateToDiagnostics,
                            onRequestLaunchApp = onRequestLaunchApp,
                            onRequestPinShortcut = onRequestPinShortcut,
                        )
                    }
                }
            }
        }
    }

    AppsModalOverlays(
        uiState = uiState,
        onEvent = onEvent,
        onRequestImportApk = onRequestImportApk,
        onConfirmRestoreBackupPicker = onConfirmRestoreBackupPicker,
        onNavigateToDiagnostics = onNavigateToDiagnostics,
        onNavigateToModules = onNavigateToModules,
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
                "显示沙盒内托管模块 ($sandboxedModuleCount)"
            } else {
                "显示沙盒内托管模块"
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

@Suppress("LongParameterList")
@Composable
private fun AppsModalOverlays(
    uiState: AppsUiState,
    onEvent: (AppsUiEvent) -> Unit,
    onRequestImportApk: () -> Unit,
    onConfirmRestoreBackupPicker: (VirtualApp) -> Unit,
    onNavigateToDiagnostics: () -> Unit,
    onNavigateToModules: () -> Unit,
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

    uiState.pendingManualUpdate?.let { updateState ->
        ManualUpdateSheet(
            state = updateState,
            iconBadgePolicy = uiState.iconBadgePolicy,
            onToggleTarget = { uid -> onEvent(AppsUiEvent.ToggleManualUpdateTarget(uid)) },
            onToggleAll = { selectAll -> onEvent(AppsUiEvent.ToggleAllManualUpdateTargets(selectAll)) },
            onConfirm = { onEvent(AppsUiEvent.ConfirmManualUpdate) },
            onDismiss = { onEvent(AppsUiEvent.DismissManualUpdate) },
        )
    }

    uiState.pendingModuleRedirect?.let { redirectState ->
        AppsModuleRedirectDialog(
            state = redirectState,
            onGoToModules = {
                onEvent(AppsUiEvent.DismissModuleRedirect)
                onNavigateToModules()
            },
            onDismiss = { onEvent(AppsUiEvent.DismissModuleRedirect) },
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
                        label = "示例应用",
                        versionName = "2.4.0",
                        versionCode = 240L,
                        isRunning = true,
                    ),
                    VirtualApp(
                        packageName = "com.example.sandbox.notes",
                        label = "笔记实验室",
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

private const val FAB_COLLAPSE_THRESHOLD = 48
