package com.modlab.sandbox.feature.modules

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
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
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.tooling.preview.Preview
import com.modlab.sandbox.core.designsystem.components.ModLabErrorFormatter
import com.modlab.sandbox.core.designsystem.components.ModLabTopAppBar
import com.modlab.sandbox.core.designsystem.icon.ModLabIcons
import com.modlab.sandbox.core.designsystem.theme.ModLabTheme
import com.modlab.sandbox.core.model.ModuleSource
import com.modlab.sandbox.core.model.XposedModule
import com.modlab.sandbox.feature.modules.components.ModuleCompatBottomSheet
import com.modlab.sandbox.feature.modules.components.ModuleScopeBottomSheet
import com.modlab.sandbox.feature.modules.components.ModulesFloatingToolbar
import com.modlab.sandbox.feature.modules.components.ModulesListContent
import com.modlab.sandbox.feature.modules.components.ModulesLoadingState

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
    val scrollBehavior = TopAppBarDefaults.pinnedScrollBehavior()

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
        topBar = {
            ModLabTopAppBar(
                title = "Xposed 模块",
                subtitle = "已发现 ${uiState.modules.size} · 已启用 ${uiState.enabledCount}",
                actions = {
                    IconButton(
                        onClick = { onEvent(ModulesUiEvent.RefreshHostModules) },
                        enabled = !uiState.isRefreshingHost,
                    ) {
                        Icon(
                            imageVector = ModLabIcons.Refresh,
                            contentDescription = "刷新宿主机模块",
                        )
                    }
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
                ModulesLoadingState()
            } else {
                ModulesListContent(
                    uiState = uiState,
                    onEvent = onEvent,
                    onRequestImportLocalApk = onRequestImportLocalApk,
                    onNavigateToDiagnostics = onNavigateToDiagnostics,
                    onOpenModuleLogs = onOpenModuleLogs,
                    onOpenModuleSettings = onOpenModuleSettings,
                )
            }
            ModulesFloatingToolbar(
                isImporting = uiState.isImporting,
                isRefreshingHost = uiState.isRefreshingHost,
                onImportLocalApk = onRequestImportLocalApk,
                onRefreshHostModules = { onEvent(ModulesUiEvent.RefreshHostModules) },
                onNavigateToDiagnostics = onNavigateToDiagnostics,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = FloatingToolbarDefaults.ScreenOffset),
            )
        }
    }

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
            onDismiss = { onEvent(ModulesUiEvent.DismissCompatSheet) },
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

@Preview(showBackground = true)
@Composable
private fun ModulesScreenEmptyPreview() {
    ModLabTheme(dynamicColor = false) {
        ModulesScreen(
            uiState = ModulesUiState(isLoading = false, modules = emptyList()),
            onEvent = {},
            onRequestImportLocalApk = {},
            onNavigateToDiagnostics = {},
        )
    }
}
