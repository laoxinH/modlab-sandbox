package com.modlab.sandbox.feature.settings

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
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
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.tooling.preview.Preview
import com.modlab.sandbox.core.data.preferences.ThemeMode
import com.modlab.sandbox.core.data.preferences.UserPreferences
import com.modlab.sandbox.core.designsystem.components.ModLabErrorBanner
import com.modlab.sandbox.core.designsystem.components.ModLabTopAppBar
import com.modlab.sandbox.core.designsystem.icon.ModLabIcons
import com.modlab.sandbox.core.designsystem.theme.ModLabSpacing
import com.modlab.sandbox.core.designsystem.theme.ModLabTheme
import com.modlab.sandbox.core.model.StealthPolicy
import com.modlab.sandbox.engine.api.EngineHealthSnapshot
import com.modlab.sandbox.feature.settings.components.AboutModLabSection
import com.modlab.sandbox.feature.settings.components.AppearanceSettingsSection
import com.modlab.sandbox.feature.settings.components.EngineSettingsSection
import com.modlab.sandbox.feature.settings.components.IconBadgeSettingsSection
import com.modlab.sandbox.feature.settings.components.PublicStorageSettingsSection
import com.modlab.sandbox.feature.settings.components.RuntimeAboutSection
import com.modlab.sandbox.feature.settings.components.StealthSettingsSection

@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun SettingsScreen(
    uiState: SettingsUiState,
    snackbarHostState: SnackbarHostState,
    onEvent: (SettingsUiEvent) -> Unit,
    onNavigateToDiagnostics: () -> Unit,
    onRequestStoragePermission: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val scrollBehavior = TopAppBarDefaults.pinnedScrollBehavior()

    Scaffold(
        modifier = modifier
            .fillMaxSize()
            .nestedScroll(scrollBehavior.nestedScrollConnection),
        topBar = {
            ModLabTopAppBar(
                title = "设置",
                subtitle = "外观、引擎与运行环境",
                actions = {
                    IconButton(
                        onClick = { onEvent(SettingsUiEvent.ResetDefaults) },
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
            onRequestStoragePermission = onRequestStoragePermission,
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
        )
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun SettingsContentList(
    uiState: SettingsUiState,
    onEvent: (SettingsUiEvent) -> Unit,
    onNavigateToDiagnostics: () -> Unit,
    onRequestStoragePermission: () -> Unit,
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
        item(key = "appearance_section") {
            Column {
                AnimatedVisibility(
                    visible = uiState.bannerError != null,
                    enter = expandVertically(MaterialTheme.motionScheme.defaultSpatialSpec()) +
                        fadeIn(MaterialTheme.motionScheme.defaultEffectsSpec()),
                    exit = shrinkVertically(MaterialTheme.motionScheme.defaultSpatialSpec()) +
                        fadeOut(MaterialTheme.motionScheme.defaultEffectsSpec()),
                ) {
                    uiState.bannerError?.let { error ->
                        ModLabErrorBanner(
                            error = error,
                            onInspectDiagnostics = onNavigateToDiagnostics,
                            onDismiss = { onEvent(SettingsUiEvent.DismissErrorBanner) },
                            modifier = Modifier.padding(bottom = ModLabSpacing.Medium),
                        )
                    }
                }
                AppearanceSettingsSection(
                    preferences = uiState.preferences,
                    isUpdating = uiState.isUpdating,
                    onEvent = onEvent,
                )
            }
        }
        item(key = "icon_badge_section") {
            IconBadgeSettingsSection(
                iconBadgePolicy = uiState.iconBadgePolicy,
                isUpdating = uiState.isUpdating,
                onEvent = onEvent,
            )
        }
        item(key = "engine_section") {
            EngineSettingsSection(
                preferences = uiState.preferences,
                isUpdating = uiState.isUpdating,
                onEvent = onEvent,
            )
        }
        item(key = "public_storage_section") {
            PublicStorageSettingsSection(
                preferences = uiState.preferences,
                hasAllFilesAccess = uiState.hasAllFilesAccess,
                isUpdating = uiState.isUpdating,
                onEvent = onEvent,
                onRequestStoragePermission = onRequestStoragePermission,
            )
        }
        item(key = "stealth_section") {
            StealthSettingsSection(
                stealthPolicy = uiState.preferences.stealthPolicy,
                isUpdating = uiState.isUpdating,
                onEvent = onEvent,
            )
        }
        item(key = "runtime_about_section") {
            RuntimeAboutSection(
                runtimeSpecs = uiState.runtimeSpecs,
                engineHealth = uiState.engineHealth,
                onNavigateToDiagnostics = onNavigateToDiagnostics,
            )
        }
        item(key = "about_modlab_section") {
            AboutModLabSection()
        }
        item(key = "bottom_spacer") {
            Spacer(modifier = Modifier.height(ModLabSpacing.Large))
        }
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
                    xposedDebugLogEnabled = false,
                    nativeIoEnabled = true,
                    nativeIoDebugLogEnabled = false,
                ),
                isLoading = false,
                engineHealth = EngineHealthSnapshot(
                    isHiddenApiExempted = true,
                    isNativeIoReady = true,
                    isXposedReady = true,
                    isPageSize16KbAligned = true,
                    activeBinderProxyCount = 15,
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
                    xposedEnabled = false,
                    xposedDebugLogEnabled = true,
                    nativeIoEnabled = true,
                    nativeIoDebugLogEnabled = true,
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
