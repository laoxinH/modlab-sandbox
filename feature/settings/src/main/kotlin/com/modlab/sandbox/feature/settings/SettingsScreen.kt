package com.modlab.sandbox.feature.settings

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.tooling.preview.Preview
import com.modlab.sandbox.core.data.preferences.ThemeMode
import com.modlab.sandbox.core.data.preferences.UserPreferences
import com.modlab.sandbox.core.designsystem.components.ModLabCollapsingTopAppBar
import com.modlab.sandbox.core.designsystem.components.ModLabErrorBanner
import com.modlab.sandbox.core.designsystem.components.ModLabOptionInfoDialog
import com.modlab.sandbox.core.designsystem.components.ModLabOptionInfoSpec
import com.modlab.sandbox.core.designsystem.components.ModLabTermsModalSheet
import com.modlab.sandbox.core.designsystem.icon.ModLabIcons
import com.modlab.sandbox.core.designsystem.motion.LocalModLabReducedMotion
import com.modlab.sandbox.core.designsystem.motion.ModLabMotion
import com.modlab.sandbox.core.designsystem.theme.ModLabSpacing
import com.modlab.sandbox.core.designsystem.theme.ModLabTheme
import com.modlab.sandbox.core.model.ModLabVersion
import com.modlab.sandbox.core.model.StealthPolicy
import com.modlab.sandbox.engine.api.EngineHealthSnapshot
import com.modlab.sandbox.feature.settings.components.AppUpdateDialog
import com.modlab.sandbox.feature.settings.components.AppearanceSettingsSection
import com.modlab.sandbox.feature.settings.components.EngineSettingsSection
import com.modlab.sandbox.feature.settings.components.PublicStorageSettingsSection
import com.modlab.sandbox.feature.settings.components.PublicStorageSheet
import com.modlab.sandbox.feature.settings.components.RuntimeAboutSection
import com.modlab.sandbox.feature.settings.components.RuntimeAndAboutSheet
import com.modlab.sandbox.feature.settings.components.SettingsResetConfirmDialog
import com.modlab.sandbox.feature.settings.components.StealthMitigationsSheet
import com.modlab.sandbox.feature.settings.components.StealthSettingsSection

private enum class SettingsSheet {
    PUBLIC_STORAGE,
    STEALTH_MITIGATIONS,
    TERMS_PRIVACY,
    RUNTIME_ABOUT,
}

@Suppress("LongParameterList")
@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun SettingsScreen(
    uiState: SettingsUiState,
    snackbarHostState: SnackbarHostState,
    onEvent: (SettingsUiEvent) -> Unit,
    onNavigateToDiagnostics: () -> Unit,
    onRequestStoragePermission: () -> Unit = {},
    onOpenUrl: (String) -> Unit = {},
    onCopyUrl: (label: String, url: String) -> Unit = { _, _ -> },
    modifier: Modifier = Modifier,
) {
    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    var activeSheet by remember { mutableStateOf<SettingsSheet?>(null) }
    var activeInfoSpec by remember { mutableStateOf<ModLabOptionInfoSpec?>(null) }
    var showResetConfirm by remember { mutableStateOf(false) }

    Scaffold(
        modifier = modifier
            .fillMaxSize()
            .nestedScroll(scrollBehavior.nestedScrollConnection),
        containerColor = MaterialTheme.colorScheme.surfaceContainer,
        topBar = {
            ModLabCollapsingTopAppBar(
                title = "设置",
                subtitle = "外观、存储、隐身与运行环境",
                actions = {
                    IconButton(
                        onClick = { showResetConfirm = true },
                        enabled = !uiState.isUpdating,
                    ) {
                        Icon(
                            imageVector = ModLabIcons.RestartAlt,
                            contentDescription = "恢复默认设置",
                        )
                    }
                },
                scrollBehavior = scrollBehavior,
            )
        },
        snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
    ) { innerPadding ->
        SettingsContentList(
            uiState = uiState,
            onEvent = onEvent,
            onNavigateToDiagnostics = onNavigateToDiagnostics,
            onOpenUrl = onOpenUrl,
            onCopyUrl = onCopyUrl,
            onOpenSheet = { activeSheet = it },
            onShowInfo = { activeInfoSpec = it },
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
        )
    }

    SettingsModalOverlays(
        uiState = uiState,
        activeSheet = activeSheet,
        activeInfoSpec = activeInfoSpec,
        showResetConfirm = showResetConfirm,
        onEvent = onEvent,
        onRequestStoragePermission = onRequestStoragePermission,
        onOpenUrl = onOpenUrl,
        onShowInfo = { activeInfoSpec = it },
        onDismissSheet = { activeSheet = null },
        onDismissInfo = { activeInfoSpec = null },
        onDismissReset = { showResetConfirm = false },
    )
}

@Suppress("LongParameterList")
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun SettingsContentList(
    uiState: SettingsUiState,
    onEvent: (SettingsUiEvent) -> Unit,
    onNavigateToDiagnostics: () -> Unit,
    onOpenUrl: (String) -> Unit,
    onCopyUrl: (String, String) -> Unit,
    onOpenSheet: (SettingsSheet) -> Unit,
    onShowInfo: (ModLabOptionInfoSpec) -> Unit,
    modifier: Modifier = Modifier,
) {
    LazyColumn(
        modifier = modifier,
        contentPadding = PaddingValues(
            horizontal = ModLabSpacing.Medium,
            vertical = ModLabSpacing.Small,
        ),
        verticalArrangement = Arrangement.spacedBy(ModLabSpacing.Large),
    ) {
        item(key = "group_appearance") {
            Column {
                SettingsErrorBannerSlot(
                    uiState = uiState,
                    onNavigateToDiagnostics = onNavigateToDiagnostics,
                    onDismiss = { onEvent(SettingsUiEvent.DismissErrorBanner) },
                )
                AppearanceSettingsSection(
                    preferences = uiState.preferences,
                    iconBadgePolicy = uiState.iconBadgePolicy,
                    isUpdating = uiState.isUpdating,
                    onEvent = onEvent,
                    onShowInfo = onShowInfo,
                )
            }
        }
        item(key = "group_storage") {
            PublicStorageSettingsSection(
                preferences = uiState.preferences,
                hasAllFilesAccess = uiState.hasAllFilesAccess,
                isUpdating = uiState.isUpdating,
                onOpenSheet = { onOpenSheet(SettingsSheet.PUBLIC_STORAGE) },
                onShowInfo = onShowInfo,
            )
        }
        item(key = "group_stealth") {
            StealthSettingsSection(
                stealthPolicy = uiState.preferences.stealthPolicy,
                isUpdating = uiState.isUpdating,
                onEvent = onEvent,
                onOpenMitigationsSheet = { onOpenSheet(SettingsSheet.STEALTH_MITIGATIONS) },
                onShowInfo = onShowInfo,
            )
        }
        item(key = "group_engine") {
            EngineSettingsSection(
                preferences = uiState.preferences,
                isUpdating = uiState.isUpdating,
                onEvent = onEvent,
                onShowInfo = onShowInfo,
            )
        }
        item(key = "group_diagnostics_about") {
            RuntimeAboutSection(
                engineHealth = uiState.engineHealth,
                isCheckingUpdate = uiState.isCheckingUpdate,
                onNavigateToDiagnostics = onNavigateToDiagnostics,
                onCheckForUpdates = { onEvent(SettingsUiEvent.CheckForUpdates) },
                onOpenRepoUrl = onOpenUrl,
                onCopyRepoUrl = { url -> onCopyUrl("ModLab GitHub", url) },
                onOpenTermsSheet = { onOpenSheet(SettingsSheet.TERMS_PRIVACY) },
                onOpenRuntimeAboutSheet = { onOpenSheet(SettingsSheet.RUNTIME_ABOUT) },
            )
        }
        item(key = "bottom_spacer") {
            Spacer(modifier = Modifier.height(ModLabSpacing.Large))
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun SettingsErrorBannerSlot(
    uiState: SettingsUiState,
    onNavigateToDiagnostics: () -> Unit,
    onDismiss: () -> Unit,
) {
    val motionScheme = MaterialTheme.motionScheme
    val reducedMotion = LocalModLabReducedMotion.current
    AnimatedVisibility(
        visible = uiState.bannerError != null,
        enter = ModLabMotion.expandSection(motionScheme, reducedMotion),
        exit = ModLabMotion.collapseSection(motionScheme, reducedMotion),
    ) {
        uiState.bannerError?.let { error ->
            ModLabErrorBanner(
                error = error,
                onInspectDiagnostics = onNavigateToDiagnostics,
                onDismiss = onDismiss,
                modifier = Modifier.padding(bottom = ModLabSpacing.Medium),
            )
        }
    }
}

@Suppress("LongParameterList")
@Composable
private fun SettingsModalOverlays(
    uiState: SettingsUiState,
    activeSheet: SettingsSheet?,
    activeInfoSpec: ModLabOptionInfoSpec?,
    showResetConfirm: Boolean,
    onEvent: (SettingsUiEvent) -> Unit,
    onRequestStoragePermission: () -> Unit,
    onOpenUrl: (String) -> Unit,
    onShowInfo: (ModLabOptionInfoSpec) -> Unit,
    onDismissSheet: () -> Unit,
    onDismissInfo: () -> Unit,
    onDismissReset: () -> Unit,
) {
    when (activeSheet) {
        SettingsSheet.PUBLIC_STORAGE -> PublicStorageSheet(
            preferences = uiState.preferences,
            hasAllFilesAccess = uiState.hasAllFilesAccess,
            isUpdating = uiState.isUpdating,
            onEvent = onEvent,
            onRequestStoragePermission = onRequestStoragePermission,
            onDismiss = onDismissSheet,
        )

        SettingsSheet.STEALTH_MITIGATIONS -> StealthMitigationsSheet(
            stealthPolicy = uiState.preferences.stealthPolicy,
            isUpdating = uiState.isUpdating,
            onEvent = onEvent,
            onShowInfo = onShowInfo,
            onDismiss = onDismissSheet,
        )

        SettingsSheet.TERMS_PRIVACY -> ModLabTermsModalSheet(onDismiss = onDismissSheet)

        SettingsSheet.RUNTIME_ABOUT -> RuntimeAndAboutSheet(
            runtimeSpecs = uiState.runtimeSpecs,
            onDismiss = onDismissSheet,
        )

        null -> Unit
    }

    if (showResetConfirm) {
        SettingsResetConfirmDialog(
            onConfirm = {
                onDismissReset()
                onEvent(SettingsUiEvent.ResetDefaults)
            },
            onDismiss = onDismissReset,
        )
    }

    activeInfoSpec?.let { spec ->
        ModLabOptionInfoDialog(spec = spec, onDismiss = onDismissInfo)
    }

    uiState.availableUpdate?.let { release ->
        AppUpdateDialog(
            currentVersion = ModLabVersion.VERSION_NAME,
            release = release,
            onOpenDownload = onOpenUrl,
            onOpenReleasePage = onOpenUrl,
            onDismiss = { onEvent(SettingsUiEvent.DismissUpdateDialog) },
        )
    }
}

@Preview(showBackground = true)
@Composable
private fun SettingsScreenLightPreview() {
    ModLabTheme(darkTheme = false, dynamicColor = false) {
        SettingsScreen(
            uiState = SettingsUiState(
                preferences = UserPreferences(
                    themeMode = ThemeMode.SYSTEM,
                    dynamicColorEnabled = true,
                    xposedEnabled = true,
                    nativeIoEnabled = true,
                ),
                isLoading = false,
                engineHealth = EngineHealthSnapshot(
                    isHiddenApiExempted = true,
                    isNativeIoReady = true,
                    isXposedReady = true,
                    isPageSize16KbAligned = true,
                    activeBinderProxyCount = 23,
                    activeSlotCount = 1,
                ),
            ),
            snackbarHostState = remember { SnackbarHostState() },
            onEvent = {},
            onNavigateToDiagnostics = {},
        )
    }
}

@Preview(showBackground = true)
@Composable
private fun SettingsScreenDarkPreview() {
    ModLabTheme(darkTheme = true, dynamicColor = false) {
        SettingsScreen(
            uiState = SettingsUiState(
                preferences = UserPreferences(
                    themeMode = ThemeMode.DARK,
                    dynamicColorEnabled = false,
                    stealthPolicy = StealthPolicy(enabled = true),
                ),
                isLoading = false,
            ),
            snackbarHostState = remember { SnackbarHostState() },
            onEvent = {},
            onNavigateToDiagnostics = {},
        )
    }
}
