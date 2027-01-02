package com.modlab.sandbox.feature.settings

import app.cash.turbine.test
import com.modlab.sandbox.core.data.preferences.ThemeMode
import com.modlab.sandbox.core.data.preferences.UserPreferences
import com.modlab.sandbox.core.data.repository.UserPreferencesRepository
import com.modlab.sandbox.core.designsystem.components.ModLabErrorFormatter
import com.modlab.sandbox.core.error.AppError
import com.modlab.sandbox.core.error.AppResult
import com.modlab.sandbox.core.error.ModLabError
import com.modlab.sandbox.core.model.IconBadgePolicy
import com.modlab.sandbox.core.model.IconBadgePosition
import com.modlab.sandbox.core.model.IconBadgeStyle
import com.modlab.sandbox.core.model.SharedPublicDirectory
import com.modlab.sandbox.core.model.StealthPolicy
import com.modlab.sandbox.core.testing.FakeEngineDiagnosticsProvider
import com.modlab.sandbox.core.testing.TestDispatcherProvider
import com.modlab.sandbox.engine.api.EngineHealthSnapshot
import com.modlab.sandbox.feature.settings.update.AppUpdateChecker
import com.modlab.sandbox.feature.settings.update.GitHubReleaseInfo
import com.modlab.sandbox.feature.settings.update.UpdateCheckOutcome
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

@OptIn(ExperimentalCoroutinesApi::class)
class SettingsViewModelTest {
    private val testDispatcher = StandardTestDispatcher()
    private val dispatchers = TestDispatcherProvider(testDispatcher)
    private lateinit var fakePreferencesRepository: InMemoryUserPreferencesRepository
    private lateinit var fakeDiagnosticsProvider: FakeEngineDiagnosticsProvider

    @BeforeEach
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
        fakePreferencesRepository = InMemoryUserPreferencesRepository()
        fakeDiagnosticsProvider = FakeEngineDiagnosticsProvider()
    }

    @AfterEach
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun `initial observation loads user preferences, runtime specs, and engine health`() = runTest(testDispatcher) {
        val viewModel = SettingsViewModel(fakePreferencesRepository, fakeDiagnosticsProvider, dispatchers)
        advanceUntilIdle()

        val state = viewModel.uiState.value
        assertFalse(state.isLoading)
        assertEquals(UserPreferences(), state.preferences)
        assertEquals(4, state.runtimeSpecs.size)
        assertEquals(FakeEngineDiagnosticsProvider.defaultHealthySnapshot(), state.engineHealth)
        assertNull(state.bannerError)
    }

    @Test
    fun `appearance events update theme mode and dynamic color`() = runTest(testDispatcher) {
        val viewModel = SettingsViewModel(fakePreferencesRepository, fakeDiagnosticsProvider, dispatchers)
        advanceUntilIdle()

        viewModel.onEvent(SettingsUiEvent.SelectThemeMode(ThemeMode.DARK))
        advanceUntilIdle()
        assertEquals(ThemeMode.DARK, viewModel.uiState.value.preferences.themeMode)

        viewModel.onEvent(SettingsUiEvent.SelectThemeMode(ThemeMode.LIGHT))
        advanceUntilIdle()
        assertEquals(ThemeMode.LIGHT, viewModel.uiState.value.preferences.themeMode)

        viewModel.onEvent(SettingsUiEvent.SetDynamicColorEnabled(false))
        advanceUntilIdle()
        assertFalse(viewModel.uiState.value.preferences.dynamicColorEnabled)
        assertFalse(viewModel.uiState.value.isUpdating)
    }

    @Test
    fun `engine switch events persist xposed, native io, and debug log flags and reset restores defaults`() =
        runTest(testDispatcher) {
            val viewModel = SettingsViewModel(fakePreferencesRepository, fakeDiagnosticsProvider, dispatchers)
            advanceUntilIdle()

            viewModel.onEvent(SettingsUiEvent.SetXposedEnabled(false))
            viewModel.onEvent(SettingsUiEvent.SetXposedDebugLogEnabled(true))
            viewModel.onEvent(SettingsUiEvent.SetNativeIoEnabled(false))
            viewModel.onEvent(SettingsUiEvent.SetNativeIoDebugLogEnabled(true))
            advanceUntilIdle()

            val updated = viewModel.uiState.value.preferences
            assertFalse(updated.xposedEnabled)
            assertTrue(updated.xposedDebugLogEnabled)
            assertFalse(updated.nativeIoEnabled)
            assertTrue(updated.nativeIoDebugLogEnabled)

            viewModel.onEvent(SettingsUiEvent.ResetDefaults)
            advanceUntilIdle()

            assertEquals(UserPreferences(), viewModel.uiState.value.preferences)
            assertEquals(SettingsViewModel.MSG_RESET_DEFAULTS, viewModel.uiState.value.snackbarMessage)
        }

    @Test
    fun `storage read failure maps AppError Storage to banner and formatted snackbar`() = runTest(testDispatcher) {
        val readError = AppError.Storage(
            location = "datastore:user_preferences",
            code = "APP_STORE_PREF_001",
            message = "Failed to read DataStore preferences",
        )
        val mockRepo = mockk<UserPreferencesRepository>()
        every { mockRepo.observePreferences() } returns flowOf(AppResult.Failure(readError))

        val viewModel = SettingsViewModel(mockRepo, fakeDiagnosticsProvider, dispatchers)
        advanceUntilIdle()

        val state = viewModel.uiState.value
        assertFalse(state.isLoading)
        assertEquals(readError, state.bannerError)
        assertEquals(ModLabErrorFormatter.toSnackbarMessage(readError), state.snackbarMessage)
    }

    @Test
    fun `storage write failure maps AppError Storage and dismiss clears transient messages`() =
        runTest(testDispatcher) {
            val writeError = AppError.Storage(
                location = "datastore:user_preferences",
                code = "APP_STORE_PREF_002",
                message = "Disk full while saving theme_mode",
            )
            val mockRepo = mockk<UserPreferencesRepository>()
            every { mockRepo.observePreferences() } returns flowOf(AppResult.Success(UserPreferences()))
            coEvery { mockRepo.setThemeMode(ThemeMode.DARK) } returns AppResult.Failure(writeError)

            val viewModel = SettingsViewModel(mockRepo, fakeDiagnosticsProvider, dispatchers)
            advanceUntilIdle()

            viewModel.onEvent(SettingsUiEvent.SelectThemeMode(ThemeMode.DARK))
            advanceUntilIdle()

            coVerify(exactly = 1) { mockRepo.setThemeMode(ThemeMode.DARK) }
            assertFalse(viewModel.uiState.value.isUpdating)
            assertEquals(writeError, viewModel.uiState.value.bannerError)
            assertEquals(ModLabErrorFormatter.toSnackbarMessage(writeError), viewModel.uiState.value.snackbarMessage)

            viewModel.onEvent(SettingsUiEvent.DismissErrorBanner)
            viewModel.onEvent(SettingsUiEvent.ConsumeSnackbar)
            assertNull(viewModel.uiState.value.bannerError)
            assertNull(viewModel.uiState.value.snackbarMessage)
        }

    @Test
    fun `engine health updates stream into settings ui state`() = runTest(testDispatcher) {
        val viewModel = SettingsViewModel(fakePreferencesRepository, fakeDiagnosticsProvider, dispatchers)
        advanceUntilIdle()

        viewModel.uiState.test {
            val initial = awaitItem()
            assertEquals(0, initial.engineHealth?.activeSlotCount)

            val updatedSnapshot = EngineHealthSnapshot(
                isHiddenApiExempted = true,
                isNativeIoReady = true,
                isXposedReady = false,
                isPageSize16KbAligned = true,
                activeBinderProxyCount = 12,
                activeSlotCount = 4,
            )
            fakeDiagnosticsProvider.emitHealth(updatedSnapshot)

            val updated = awaitItem()
            assertEquals(updatedSnapshot, updated.engineHealth)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `engine toggle write failure preserves previous preference and surfaces storage error`() =
        runTest(testDispatcher) {
            val viewModel = SettingsViewModel(fakePreferencesRepository, fakeDiagnosticsProvider, dispatchers)
            advanceUntilIdle()

            val writeError = AppError.Storage(
                location = "datastore:user_preferences",
                code = "APP_STORE_PREF_002",
                message = "Write failed for native_io_enabled",
            )
            fakePreferencesRepository.failNextWrite(writeError)

            viewModel.onEvent(SettingsUiEvent.SetNativeIoEnabled(false))
            advanceUntilIdle()

            assertTrue(viewModel.uiState.value.preferences.nativeIoEnabled)
            assertEquals(writeError, viewModel.uiState.value.bannerError)
            assertEquals(ModLabErrorFormatter.toSnackbarMessage(writeError), viewModel.uiState.value.snackbarMessage)
        }

    @Test
    fun `public storage directory toggles and permission state update ui state`() = runTest(testDispatcher) {
        val viewModel = SettingsViewModel(fakePreferencesRepository, fakeDiagnosticsProvider, dispatchers)
        advanceUntilIdle()

        viewModel.onEvent(SettingsUiEvent.RefreshStoragePermission(true))
        viewModel.onEvent(SettingsUiEvent.SetSharedPublicDirectoryEnabled(SharedPublicDirectory.DOWNLOAD, true))
        viewModel.onEvent(SettingsUiEvent.SetSharedPublicDirectoryEnabled(SharedPublicDirectory.DCIM, true))
        advanceUntilIdle()

        assertTrue(viewModel.uiState.value.hasAllFilesAccess)
        assertEquals(
            setOf(SharedPublicDirectory.DOWNLOAD, SharedPublicDirectory.DCIM),
            viewModel.uiState.value.preferences.sharedPublicDirectories,
        )

        viewModel.onEvent(SettingsUiEvent.SetSharedPublicDirectoryEnabled(SharedPublicDirectory.DOWNLOAD, false))
        advanceUntilIdle()
        assertEquals(
            setOf(SharedPublicDirectory.DCIM),
            viewModel.uiState.value.preferences.sharedPublicDirectories,
        )
    }

    @Test
    fun `stealth policy master and sub-toggles persist through ui state stream`() = runTest(testDispatcher) {
        val viewModel = SettingsViewModel(fakePreferencesRepository, fakeDiagnosticsProvider, dispatchers)
        advanceUntilIdle()

        viewModel.uiState.test {
            val initial = awaitItem()
            assertTrue(initial.preferences.stealthPolicy.enabled)
            assertTrue(initial.preferences.stealthPolicy.lazyLoadXposedRuntime)

            val updatedPolicy = initial.preferences.stealthPolicy.copy(
                enabled = false,
                spoofProcessAndCodePath = false,
                lazyLoadXposedRuntime = false,
            )
            viewModel.onEvent(SettingsUiEvent.UpdateStealthPolicy(updatedPolicy))
            advanceUntilIdle()

            var latest = initial
            while (latest.preferences.stealthPolicy != updatedPolicy) {
                latest = awaitItem()
            }
            assertFalse(latest.preferences.stealthPolicy.enabled)
            assertTrue(latest.preferences.stealthPolicy.hideProcMapsAndMountInfo)
            assertTrue(latest.preferences.stealthPolicy.spoofOriginalSignature)
            assertTrue(latest.preferences.stealthPolicy.hideHostAndXposedPackages)
            assertFalse(latest.preferences.stealthPolicy.spoofProcessAndCodePath)
            assertFalse(latest.preferences.stealthPolicy.lazyLoadXposedRuntime)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `runtime specs reflect live native io backend from engine health`() = runTest(testDispatcher) {
        val viewModel = SettingsViewModel(fakePreferencesRepository, fakeDiagnosticsProvider, dispatchers)
        advanceUntilIdle()

        val initialBackendSpec = viewModel.uiState.value.runtimeSpecs.first {
            it.id == RuntimeSpecId.NATIVE_IO_BACKEND
        }
        assertTrue(initialBackendSpec.value.contains("LSPLT"))

        fakeDiagnosticsProvider.updateHealth { it.copy(nativeIoBackend = "BYTEHOOK") }
        advanceUntilIdle()

        val updatedBackendSpec = viewModel.uiState.value.runtimeSpecs.first {
            it.id == RuntimeSpecId.NATIVE_IO_BACKEND
        }
        assertTrue(updatedBackendSpec.value.contains("BYTEHOOK"))
    }

    @Test
    fun `check for updates exposes available release dialog and up-to-date snackbar`() = runTest(testDispatcher) {
        val release = GitHubReleaseInfo(
            tagName = "v1.4.0",
            versionName = "1.4.0",
            title = "ModLab 1.4.0",
            releaseNotes = "Changelog",
            htmlUrl = "https://github.com/laoxinH/modlab-sandbox/releases/tag/v1.4.0",
            apkDownloadUrl = "https://github.com/laoxinH/modlab-sandbox/releases/download/v1.4.0/app.apk",
            publishedAt = "2026-12-23T00:00:00Z",
        )
        var outcome: AppResult<UpdateCheckOutcome> = AppResult.Success(
            UpdateCheckOutcome.UpdateAvailable(currentVersion = "1.3.0", release = release),
        )
        val viewModel = SettingsViewModel(
            preferencesRepository = fakePreferencesRepository,
            diagnosticsProvider = fakeDiagnosticsProvider,
            dispatchers = dispatchers,
            updateChecker = AppUpdateChecker { outcome },
            currentVersionProvider = { "1.3.0" },
        )
        advanceUntilIdle()

        viewModel.onEvent(SettingsUiEvent.CheckForUpdates)
        advanceUntilIdle()
        assertFalse(viewModel.uiState.value.isCheckingUpdate)
        assertEquals(release, viewModel.uiState.value.availableUpdate)

        viewModel.onEvent(SettingsUiEvent.DismissUpdateDialog)
        assertNull(viewModel.uiState.value.availableUpdate)

        outcome = AppResult.Success(UpdateCheckOutcome.UpToDate(currentVersion = "1.3.0", latestTag = "v1.3.0"))
        viewModel.onEvent(SettingsUiEvent.CheckForUpdates)
        advanceUntilIdle()
        assertNull(viewModel.uiState.value.availableUpdate)
        assertTrue(viewModel.uiState.value.snackbarMessage?.contains("1.3.0") == true)
    }

    @Test
    fun `icon badge toggle and position events persist through ui state`() = runTest(testDispatcher) {
        val viewModel = SettingsViewModel(fakePreferencesRepository, fakeDiagnosticsProvider, dispatchers)
        advanceUntilIdle()

        assertEquals(
            IconBadgePolicy(enabled = true, position = IconBadgePosition.BOTTOM_END),
            viewModel.uiState.value.iconBadgePolicy,
        )

        viewModel.onEvent(SettingsUiEvent.SetSandboxIconBadgePosition(IconBadgePosition.BOTTOM_START))
        advanceUntilIdle()
        assertEquals(IconBadgePosition.BOTTOM_START, viewModel.uiState.value.iconBadgePolicy.position)
        assertEquals(IconBadgePosition.BOTTOM_START, viewModel.uiState.value.preferences.sandboxIconBadgePosition)

        viewModel.onEvent(SettingsUiEvent.SetShowSandboxIconBadge(false))
        advanceUntilIdle()
        assertFalse(viewModel.uiState.value.iconBadgePolicy.enabled)
        assertFalse(viewModel.uiState.value.preferences.showSandboxIconBadge)
        assertEquals(IconBadgePosition.BOTTOM_START, viewModel.uiState.value.iconBadgePolicy.position)

        viewModel.onEvent(SettingsUiEvent.SetShowSandboxIconBadge(true))
        viewModel.onEvent(SettingsUiEvent.SetSandboxIconBadgePosition(IconBadgePosition.BOTTOM_END))
        viewModel.onEvent(SettingsUiEvent.SetSandboxIconBadgeStyle(IconBadgeStyle.EXPRESSIVE_SHIELD))
        advanceUntilIdle()
        assertTrue(viewModel.uiState.value.iconBadgePolicy.enabled)
        assertEquals(IconBadgePosition.BOTTOM_END, viewModel.uiState.value.iconBadgePolicy.position)
        assertEquals(IconBadgeStyle.EXPRESSIVE_SHIELD, viewModel.uiState.value.iconBadgePolicy.style)
        assertEquals(IconBadgeStyle.EXPRESSIVE_SHIELD, viewModel.uiState.value.preferences.sandboxIconBadgeStyle)
    }
}

private class InMemoryUserPreferencesRepository : UserPreferencesRepository {
    private val state = MutableStateFlow<AppResult<UserPreferences>>(AppResult.Success(UserPreferences()))
    private var current = UserPreferences()
    private var nextWriteError: ModLabError? = null

    fun failNextWrite(error: ModLabError) {
        nextWriteError = error
    }

    override fun observePreferences(): Flow<AppResult<UserPreferences>> = state.asStateFlow()

    override suspend fun setThemeMode(mode: ThemeMode): AppResult<Unit> = mutate { copy(themeMode = mode) }

    override suspend fun setDynamicColorEnabled(enabled: Boolean): AppResult<Unit> =
        mutate { copy(dynamicColorEnabled = enabled) }

    override suspend fun setXposedEnabled(enabled: Boolean): AppResult<Unit> = mutate { copy(xposedEnabled = enabled) }

    override suspend fun setXposedDebugLogEnabled(enabled: Boolean): AppResult<Unit> =
        mutate { copy(xposedDebugLogEnabled = enabled) }

    override suspend fun setNativeIoEnabled(enabled: Boolean): AppResult<Unit> =
        mutate { copy(nativeIoEnabled = enabled) }

    override suspend fun setNativeIoDebugLogEnabled(enabled: Boolean): AppResult<Unit> =
        mutate { copy(nativeIoDebugLogEnabled = enabled) }

    override suspend fun setSharedPublicDirectoryEnabled(
        directory: SharedPublicDirectory,
        enabled: Boolean,
    ): AppResult<Unit> = mutate {
        val next = if (enabled) sharedPublicDirectories + directory else sharedPublicDirectories - directory
        copy(sharedPublicDirectories = next)
    }

    override suspend fun setStealthPolicy(policy: StealthPolicy): AppResult<Unit> =
        mutate { copy(stealthPolicy = policy) }

    override suspend fun setIconBadgePolicy(policy: IconBadgePolicy): AppResult<Unit> =
        mutate { copy(iconBadgePolicy = policy) }

    override suspend fun setShowSandboxIconBadge(enabled: Boolean): AppResult<Unit> =
        mutate { copy(iconBadgePolicy = iconBadgePolicy.copy(enabled = enabled)) }

    override suspend fun setSandboxIconBadgePosition(position: IconBadgePosition): AppResult<Unit> =
        mutate { copy(iconBadgePolicy = iconBadgePolicy.copy(position = position)) }

    override suspend fun setSandboxIconBadgeStyle(style: IconBadgeStyle): AppResult<Unit> =
        mutate { copy(iconBadgePolicy = iconBadgePolicy.copy(style = style)) }

    override suspend fun resetToDefaults(): AppResult<Unit> = mutate { UserPreferences() }

    private fun mutate(transform: UserPreferences.() -> UserPreferences): AppResult<Unit> {
        nextWriteError?.let { error ->
            nextWriteError = null
            return AppResult.Failure(error)
        }
        current = current.transform()
        state.value = AppResult.Success(current)
        return AppResult.Success(Unit)
    }
}
