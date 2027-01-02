package com.modlab.sandbox.feature.modules

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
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
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.modlab.sandbox.core.designsystem.components.ModLabCollapsingTopAppBar
import com.modlab.sandbox.core.designsystem.components.ModLabErrorFormatter
import com.modlab.sandbox.core.designsystem.icon.ModLabIcons
import com.modlab.sandbox.core.designsystem.theme.ModLabSpacing
import com.modlab.sandbox.core.designsystem.theme.ModLabTheme
import com.modlab.sandbox.core.model.ModuleSource
import com.modlab.sandbox.core.model.XposedModule
import com.modlab.sandbox.feature.modules.components.DuplicateHostModuleImportDialog
import com.modlab.sandbox.feature.modules.components.ModuleCompatBottomSheet
import com.modlab.sandbox.feature.modules.components.ModuleImportErrorDialog
import com.modlab.sandbox.feature.modules.components.ModuleScopeBottomSheet
import com.modlab.sandbox.feature.modules.components.ModulesListContent
import com.modlab.sandbox.feature.modules.components.ModulesLoadingState
import com.modlab.sandbox.feature.modules.components.RemoveLocalModuleDialog

@Suppress("LongParameterList")
@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun ModulesScreen(
    uiState: ModulesUiState,
    onEvent: (ModulesUiEvent) -> Unit,
    onRequestImportLocalApk: () -> Unit,
    onNavigateToDiagnostics: () -> Unit,
    modifier: Modifier = Modifier,
    onOpenModuleLogs: (String) -> Unit = {},
    onOpenModuleSettings: (XposedModule) -> Unit = {},
) {
    val snackbarHostState = remember { SnackbarHostState() }
    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    val listState = rememberLazyListState()
    val fabExpanded by remember {
        derivedStateOf {
            listState.firstVisibleItemIndex == 0 && listState.firstVisibleItemScrollOffset < FAB_COLLAPSE_THRESHOLD
        }
    }

    ModulesSnackbarEffect(
        snackbar = uiState.snackbar,
        snackbarHostState = snackbarHostState,
        onNavigateToDiagnostics = onNavigateToDiagnostics,
        onDismiss = { onEvent(ModulesUiEvent.DismissSnackbar) },
    )

    Scaffold(
        modifier = modifier
            .fillMaxSize()
            .nestedScroll(scrollBehavior.nestedScrollConnection),
        containerColor = MaterialTheme.colorScheme.surfaceContainer,
        topBar = {
            ModLabCollapsingTopAppBar(
                title = "Xposed 模块",
                subtitle = "已发现 ${uiState.modules.size} · 已启用 ${uiState.enabledCount}",
                actions = {
                    IconButton(
                        onClick = { onEvent(ModulesUiEvent.RefreshHostModules) },
                        enabled = !uiState.isRefreshingHost,
                    ) {
                        Icon(
                            imageVector = ModLabIcons.Refresh,
                            contentDescription = "刷新本机模块",
                        )
                    }
                },
                scrollBehavior = scrollBehavior,
            )
        },
        floatingActionButton = {
            ExtendedFloatingActionButton(
                expanded = fabExpanded,
                onClick = {
                    if (!uiState.isImporting) onRequestImportLocalApk()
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
                text = { Text(text = if (uiState.isImporting) "导入中…" else "导入本地模块") },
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
                ModulesLoadingState()
            } else {
                PullToRefreshBox(
                    isRefreshing = uiState.isRefreshingHost,
                    onRefresh = { onEvent(ModulesUiEvent.RefreshHostModules) },
                    modifier = Modifier.fillMaxSize(),
                ) {
                    ModulesListContent(
                        uiState = uiState,
                        listState = listState,
                        onEvent = onEvent,
                        onRequestImportLocalApk = onRequestImportLocalApk,
                        onNavigateToDiagnostics = onNavigateToDiagnostics,
                        onOpenModuleLogs = onOpenModuleLogs,
                        onOpenModuleSettings = onOpenModuleSettings,
                    )
                }
            }
        }
    }

    ModulesModalOverlays(uiState = uiState, onEvent = onEvent)
}

@Composable
private fun ModulesModalOverlays(uiState: ModulesUiState, onEvent: (ModulesUiEvent) -> Unit) {
    uiState.scopeEditor?.let { editor ->
        ModuleScopeBottomSheet(
            editorState = editor,
            installedApps = uiState.scopeTargetApps,
            iconBadgePolicy = uiState.iconBadgePolicy,
            onSearchQueryChange = { onEvent(ModulesUiEvent.UpdateScopeSearchQuery(it)) },
            onToggleTarget = { onEvent(ModulesUiEvent.ToggleScopeTarget(it)) },
            onSelectAll = { onEvent(ModulesUiEvent.SelectAllScopeTargets) },
            onClearAll = { onEvent(ModulesUiEvent.ClearAllScopeTargets) },
            onApplyRecommended = { onEvent(ModulesUiEvent.ApplyRecommendedScopes) },
            onSave = { onEvent(ModulesUiEvent.SaveScopes) },
            onDismiss = { onEvent(ModulesUiEvent.DismissScopeEditor) },
        )
    }

    uiState.compatSheetModule?.let { compatModule ->
        ModuleCompatBottomSheet(
            module = compatModule,
            isInstalledInSandbox = compatModule.packageName in uiState.sandboxInstalledPackages,
            isBusy = compatModule.packageName in uiState.busyModules,
            onToggleSameUidHosting = { enabled ->
                onEvent(ModulesUiEvent.SetSandboxSameUidHosting(compatModule, enabled))
            },
            onToggleSystemCapCompat = { enabled ->
                onEvent(ModulesUiEvent.SetSystemCapCompat(compatModule, enabled))
            },
            onRemoveStaleSandboxCopy = {
                onEvent(ModulesUiEvent.RemoveModuleFromSandbox(compatModule))
            },
            onRemoveLocalModule = {
                onEvent(ModulesUiEvent.RequestRemoveLocalModule(compatModule))
            },
            onDismiss = { onEvent(ModulesUiEvent.DismissCompatSheet) },
        )
    }

    uiState.pendingRemoveLocalModule?.let { pendingModule ->
        RemoveLocalModuleDialog(
            module = pendingModule,
            onConfirm = { onEvent(ModulesUiEvent.ConfirmRemoveLocalModule) },
            onDismiss = { onEvent(ModulesUiEvent.DismissRemoveLocalModuleDialog) },
        )
    }

    uiState.pendingDuplicateHostImport?.let { duplicateState ->
        DuplicateHostModuleImportDialog(
            state = duplicateState,
            onOpenCompat = { onEvent(ModulesUiEvent.OpenCompatForDuplicateHostImport) },
            onForceImport = { onEvent(ModulesUiEvent.ConfirmForceImportDuplicateLocalModule) },
            onDismiss = { onEvent(ModulesUiEvent.DismissDuplicateHostImport) },
        )
    }

    uiState.importErrorDialog?.let { errorState ->
        ModuleImportErrorDialog(
            state = errorState,
            onDismiss = { onEvent(ModulesUiEvent.DismissImportErrorDialog) },
        )
    }

    uiState.inspectedFailure?.let { failure ->
        AlertDialog(
            onDismissRequest = { onEvent(ModulesUiEvent.DismissDiscoveryFailureDialog) },
            title = { Text(text = "模块解析异常") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(ModLabSpacing.Small)) {
                    Text(
                        text = "本机仍检测到该模块，ModLab 已保留原有启用状态与兼容配置，未执行误删。",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    Text(
                        text = "包名：${failure.packageName}\n错误码：${failure.errorCode}\n原因：${failure.reason}" +
                            if (failure.apkPath.isNotBlank()) "\n路径：${failure.apkPath}" else "",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = { onEvent(ModulesUiEvent.DismissDiscoveryFailureDialog) }) {
                    Text(text = "知道了")
                }
            },
        )
    }
}

@Composable
private fun ModulesSnackbarEffect(
    snackbar: ModulesSnackbar?,
    snackbarHostState: SnackbarHostState,
    onNavigateToDiagnostics: () -> Unit,
    onDismiss: () -> Unit,
) {
    LaunchedEffect(snackbar) {
        when (snackbar) {
            null -> Unit

            is ModulesSnackbar.Info -> {
                snackbarHostState.showSnackbar(
                    message = snackbar.message,
                    duration = SnackbarDuration.Short,
                )
                onDismiss()
            }

            is ModulesSnackbar.RecoverableError -> {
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
private fun ModulesScreenPopulatedPreview() {
    ModLabTheme(dynamicColor = false) {
        ModulesScreen(
            uiState = ModulesUiState(
                isLoading = false,
                modules = listOf(
                    XposedModule(
                        packageName = "com.example.xposed.host",
                        name = "Host Logger",
                        versionName = "1.4.0",
                        apiVersion = 102,
                        source = ModuleSource.HOST_INSTALLED,
                        apkPath = "/data/app/host.apk",
                        isEnabled = true,
                    ),
                    XposedModule(
                        packageName = "com.example.xposed.local",
                        name = "Local Inspector",
                        versionName = "2.0.1",
                        apiVersion = 102,
                        source = ModuleSource.LOCAL_IMPORTED,
                        apkPath = "/data/user/0/com.modlab.sandbox/files/modules/local.apk",
                        isEnabled = false,
                    ),
                ),
                scopeCounts = mapOf("com.example.xposed.host" to 2),
            ),
            onEvent = {},
            onRequestImportLocalApk = {},
            onNavigateToDiagnostics = {},
        )
    }
}

private const val FAB_COLLAPSE_THRESHOLD = 48
