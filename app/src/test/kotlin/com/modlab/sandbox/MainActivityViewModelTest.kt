package com.modlab.sandbox

import app.cash.turbine.test
import com.modlab.sandbox.core.common.logging.LogLevel
import com.modlab.sandbox.core.data.preferences.ThemeMode
import com.modlab.sandbox.core.data.preferences.UserPreferences
import com.modlab.sandbox.core.data.repository.UserPreferencesRepository
import com.modlab.sandbox.core.error.AppResult
import com.modlab.sandbox.core.testing.FakeModLabLogger
import com.modlab.sandbox.core.testing.TestDispatcherProvider
import com.modlab.sandbox.core.testing.TestFixtures
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

class MainActivityViewModelTest {
    private val testDispatcher = StandardTestDispatcher()
    private val dispatchers = TestDispatcherProvider(testDispatcher)
    private val logger = FakeModLabLogger()
    private val preferencesRepository: UserPreferencesRepository = mockk()

    @BeforeEach
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
    }

    @AfterEach
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun `keeps splash screen during loading and updates theme preferences reactively`() = runTest(testDispatcher) {
        val prefsFlow = MutableSharedFlow<AppResult<UserPreferences>>()
        every { preferencesRepository.observePreferences() } returns prefsFlow

        val viewModel = MainActivityViewModel(preferencesRepository, dispatchers, logger)

        viewModel.uiState.test {
            val initial = awaitItem()
            assertEquals(MainActivityUiState.Loading, initial)
            assertTrue(initial.shouldKeepSplashScreen)
            assertTrue(initial.useDynamicColor)

            advanceUntilIdle()
            prefsFlow.emit(
                AppResult.Success(
                    UserPreferences(themeMode = ThemeMode.DARK, dynamicColorEnabled = false),
                ),
            )
            val darkReady = awaitItem()
            assertEquals(
                MainActivityUiState.Ready(themeMode = ThemeMode.DARK, dynamicColorEnabled = false),
                darkReady,
            )
            assertFalse(darkReady.shouldKeepSplashScreen)
            assertFalse(darkReady.useDynamicColor)
            assertTrue(darkReady.resolveDarkTheme(isSystemInDarkTheme = false))

            prefsFlow.emit(
                AppResult.Success(
                    UserPreferences(themeMode = ThemeMode.LIGHT, dynamicColorEnabled = true),
                ),
            )
            val lightReady = awaitItem()
            assertEquals(
                MainActivityUiState.Ready(themeMode = ThemeMode.LIGHT, dynamicColorEnabled = true),
                lightReady,
            )
            assertTrue(lightReady.useDynamicColor)
            assertFalse(lightReady.resolveDarkTheme(isSystemInDarkTheme = true))
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `resolves dark theme across Loading SYSTEM LIGHT and DARK modes`() {
        assertTrue(MainActivityUiState.Loading.resolveDarkTheme(isSystemInDarkTheme = true))
        assertFalse(MainActivityUiState.Loading.resolveDarkTheme(isSystemInDarkTheme = false))

        val systemState = MainActivityUiState.Ready(themeMode = ThemeMode.SYSTEM)
        assertTrue(systemState.resolveDarkTheme(isSystemInDarkTheme = true))
        assertFalse(systemState.resolveDarkTheme(isSystemInDarkTheme = false))

        val lightState = MainActivityUiState.Ready(themeMode = ThemeMode.LIGHT)
        assertFalse(lightState.resolveDarkTheme(isSystemInDarkTheme = true))
        assertFalse(lightState.resolveDarkTheme(isSystemInDarkTheme = false))

        val darkState = MainActivityUiState.Ready(themeMode = ThemeMode.DARK)
        assertTrue(darkState.resolveDarkTheme(isSystemInDarkTheme = true))
        assertTrue(darkState.resolveDarkTheme(isSystemInDarkTheme = false))
    }

    @Test
    fun `falls back to default Ready state and logs when initial preferences load fails`() = runTest(testDispatcher) {
        val prefsFlow = MutableSharedFlow<AppResult<UserPreferences>>()
        every { preferencesRepository.observePreferences() } returns prefsFlow

        val viewModel = MainActivityViewModel(preferencesRepository, dispatchers, logger)
        advanceUntilIdle()
        assertTrue(viewModel.uiState.value.shouldKeepSplashScreen)

        prefsFlow.emit(AppResult.Failure(TestFixtures.storageError(message = "DataStore unreadable")))
        advanceUntilIdle()

        assertEquals(MainActivityUiState.Ready(), viewModel.uiState.value)
        assertFalse(viewModel.uiState.value.shouldKeepSplashScreen)
        assertTrue(logger.records.any { it.level == LogLevel.ERROR && it.message.contains("DataStore unreadable") })
    }

    @Test
    fun `retains previously loaded preferences when a subsequent failure arrives`() = runTest(testDispatcher) {
        val prefsFlow = MutableSharedFlow<AppResult<UserPreferences>>()
        every { preferencesRepository.observePreferences() } returns prefsFlow

        val viewModel = MainActivityViewModel(preferencesRepository, dispatchers, logger)
        advanceUntilIdle()

        val loadedPrefs = UserPreferences(themeMode = ThemeMode.DARK, dynamicColorEnabled = false)
        prefsFlow.emit(AppResult.Success(loadedPrefs))
        advanceUntilIdle()

        prefsFlow.emit(AppResult.Failure(TestFixtures.storageError(message = "transient io error")))
        advanceUntilIdle()

        assertEquals(
            MainActivityUiState.Ready(themeMode = ThemeMode.DARK, dynamicColorEnabled = false),
            viewModel.uiState.value,
        )
        assertEquals(1, logger.records.count { it.level == LogLevel.ERROR })
    }

    @Test
    fun `completeOnboarding marks terms accepted and clears needsOnboarding flag`() = runTest(testDispatcher) {
        val prefsFlow = MutableSharedFlow<AppResult<UserPreferences>>()
        every { preferencesRepository.observePreferences() } returns prefsFlow
        coEvery {
            preferencesRepository.completeOnboarding(
                termsVersion = UserPreferences.CURRENT_TERMS_VERSION,
                enableDefaultPublicDirectories = true,
            )
        } returns AppResult.Success(Unit)

        val viewModel = MainActivityViewModel(preferencesRepository, dispatchers, logger)
        advanceUntilIdle()
        prefsFlow.emit(AppResult.Success(UserPreferences()))
        advanceUntilIdle()
        assertTrue(viewModel.uiState.value.needsOnboarding)

        viewModel.completeOnboarding(enableDefaultPublicDirectories = true)
        advanceUntilIdle()

        assertFalse(viewModel.uiState.value.needsOnboarding)
        coVerify(exactly = 1) {
            preferencesRepository.completeOnboarding(
                termsVersion = UserPreferences.CURRENT_TERMS_VERSION,
                enableDefaultPublicDirectories = true,
            )
        }
    }

    @Test
    fun `logs and releases splash screen when preferences stream throws unexpectedly`() = runTest(testDispatcher) {
        every { preferencesRepository.observePreferences() } returns flow {
            throw IllegalStateException("corrupted datastore file")
        }

        val viewModel = MainActivityViewModel(preferencesRepository, dispatchers, logger)
        advanceUntilIdle()

        assertEquals(MainActivityUiState.Ready(), viewModel.uiState.value)
        assertFalse(viewModel.uiState.value.shouldKeepSplashScreen)
        assertTrue(logger.records.any { it.level == LogLevel.ERROR && it.throwable is IllegalStateException })
    }
}
