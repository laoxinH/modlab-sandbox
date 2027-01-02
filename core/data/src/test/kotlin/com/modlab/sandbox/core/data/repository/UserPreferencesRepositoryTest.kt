package com.modlab.sandbox.core.data.repository

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import app.cash.turbine.test
import com.modlab.sandbox.core.common.DispatcherProvider
import com.modlab.sandbox.core.data.preferences.ThemeMode
import com.modlab.sandbox.core.data.preferences.UserPreferences
import com.modlab.sandbox.core.error.AppError
import com.modlab.sandbox.core.error.AppResult
import com.modlab.sandbox.core.model.IconBadgePolicy
import com.modlab.sandbox.core.model.IconBadgePosition
import com.modlab.sandbox.core.model.IconBadgeStyle
import com.modlab.sandbox.core.model.SharedPublicDirectory
import com.modlab.sandbox.core.model.StealthPolicy
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.io.IOException

private class PrefTestDispatchers(dispatcher: CoroutineDispatcher) : DispatcherProvider {
    override val io: CoroutineDispatcher = dispatcher
    override val default: CoroutineDispatcher = dispatcher
    override val main: CoroutineDispatcher = dispatcher
}

class UserPreferencesRepositoryTest {
    @Test
    fun `real DataStore persists theme mode and dynamic color changes`(@TempDir tempDir: File) = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val repo = createTempRepository(tempDir, "theme_prefs.preferences_pb", backgroundScope, dispatcher)
        repo.observePreferences().test {
            assertEquals(AppResult.Success(UserPreferences()), awaitItem())

            assertEquals(AppResult.Success(Unit), repo.setThemeMode(ThemeMode.DARK))
            assertEquals(AppResult.Success(UserPreferences(themeMode = ThemeMode.DARK)), awaitItem())

            assertEquals(AppResult.Success(Unit), repo.setDynamicColorEnabled(false))
            assertEquals(
                AppResult.Success(UserPreferences(themeMode = ThemeMode.DARK, dynamicColorEnabled = false)),
                awaitItem(),
            )
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `real DataStore persists engine debug toggles and resets cleanly`(@TempDir tempDir: File) = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val repo = createTempRepository(tempDir, "engine_prefs.preferences_pb", backgroundScope, dispatcher)
        repo.observePreferences().test {
            assertEquals(AppResult.Success(UserPreferences()), awaitItem())

            assertEquals(AppResult.Success(Unit), repo.setXposedEnabled(false))
            assertEquals(AppResult.Success(UserPreferences(xposedEnabled = false)), awaitItem())

            assertEquals(AppResult.Success(Unit), repo.setXposedDebugLogEnabled(true))
            assertEquals(
                AppResult.Success(UserPreferences(xposedEnabled = false, xposedDebugLogEnabled = true)),
                awaitItem(),
            )

            assertEquals(AppResult.Success(Unit), repo.setNativeIoEnabled(false))
            assertEquals(
                AppResult.Success(
                    UserPreferences(
                        xposedEnabled = false,
                        xposedDebugLogEnabled = true,
                        nativeIoEnabled = false,
                    ),
                ),
                awaitItem(),
            )

            assertEquals(AppResult.Success(Unit), repo.setNativeIoDebugLogEnabled(true))
            assertEquals(
                AppResult.Success(
                    UserPreferences(
                        xposedEnabled = false,
                        xposedDebugLogEnabled = true,
                        nativeIoEnabled = false,
                        nativeIoDebugLogEnabled = true,
                    ),
                ),
                awaitItem(),
            )

            assertEquals(AppResult.Success(Unit), repo.resetToDefaults())
            assertEquals(AppResult.Success(UserPreferences()), awaitItem())
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `real DataStore persists shared public directory toggles`(@TempDir tempDir: File) = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val repo = createTempRepository(tempDir, "shared_dirs.preferences_pb", backgroundScope, dispatcher)
        repo.observePreferences().test {
            assertEquals(AppResult.Success(UserPreferences()), awaitItem())

            assertEquals(
                AppResult.Success(Unit),
                repo.setSharedPublicDirectoryEnabled(SharedPublicDirectory.DOWNLOAD, true),
            )
            assertEquals(
                AppResult.Success(
                    UserPreferences(sharedPublicDirectories = setOf(SharedPublicDirectory.DOWNLOAD)),
                ),
                awaitItem(),
            )

            assertEquals(
                AppResult.Success(Unit),
                repo.setSharedPublicDirectoryEnabled(SharedPublicDirectory.DCIM, true),
            )
            assertEquals(
                AppResult.Success(
                    UserPreferences(
                        sharedPublicDirectories = setOf(SharedPublicDirectory.DOWNLOAD, SharedPublicDirectory.DCIM),
                    ),
                ),
                awaitItem(),
            )

            assertEquals(
                AppResult.Success(Unit),
                repo.setSharedPublicDirectoryEnabled(SharedPublicDirectory.DOWNLOAD, false),
            )
            assertEquals(
                AppResult.Success(
                    UserPreferences(sharedPublicDirectories = setOf(SharedPublicDirectory.DCIM)),
                ),
                awaitItem(),
            )
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `real DataStore persists stealth policy round-trip and resets to defaults`(@TempDir tempDir: File) = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val repo = createTempRepository(tempDir, "stealth_prefs.preferences_pb", backgroundScope, dispatcher)
        val customPolicy = StealthPolicy(
            enabled = true,
            hideProcMapsAndMountInfo = false,
            spoofOriginalSignature = true,
            hideHostAndXposedPackages = false,
            spoofProcessAndCodePath = true,
            lazyLoadXposedRuntime = false,
            spoofedInstallerPackage = "com.example.market",
        )
        repo.observePreferences().test {
            assertEquals(AppResult.Success(UserPreferences()), awaitItem())

            assertEquals(AppResult.Success(Unit), repo.setStealthPolicy(customPolicy))
            assertEquals(AppResult.Success(UserPreferences(stealthPolicy = customPolicy)), awaitItem())

            assertEquals(AppResult.Success(Unit), repo.resetToDefaults())
            assertEquals(AppResult.Success(UserPreferences()), awaitItem())
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `real DataStore persists icon badge toggles, position switches, policy updates, and reset`(
        @TempDir tempDir: File,
    ) = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val repo = createTempRepository(tempDir, "badge_prefs.preferences_pb", backgroundScope, dispatcher)
        repo.observePreferences().test {
            val initial = (awaitItem() as AppResult.Success).data
            assertEquals(
                IconBadgePolicy(enabled = true, position = IconBadgePosition.BOTTOM_END),
                initial.iconBadgePolicy,
            )
            assertEquals(true, initial.showSandboxIconBadge)
            assertEquals(IconBadgePosition.BOTTOM_END, initial.sandboxIconBadgePosition)

            assertEquals(AppResult.Success(Unit), repo.setShowSandboxIconBadge(false))
            val disabled = (awaitItem() as AppResult.Success).data
            assertEquals(
                IconBadgePolicy(enabled = false, position = IconBadgePosition.BOTTOM_END),
                disabled.iconBadgePolicy,
            )
            assertEquals(false, disabled.showSandboxIconBadge)

            assertEquals(AppResult.Success(Unit), repo.setSandboxIconBadgePosition(IconBadgePosition.BOTTOM_START))
            val movedToStart = (awaitItem() as AppResult.Success).data
            assertEquals(
                IconBadgePolicy(enabled = false, position = IconBadgePosition.BOTTOM_START),
                movedToStart.iconBadgePolicy,
            )
            assertEquals(IconBadgePosition.BOTTOM_START, movedToStart.sandboxIconBadgePosition)

            assertEquals(AppResult.Success(Unit), repo.setShowSandboxIconBadge(true))
            val reEnabled = (awaitItem() as AppResult.Success).data
            assertEquals(
                IconBadgePolicy(enabled = true, position = IconBadgePosition.BOTTOM_START),
                reEnabled.iconBadgePolicy,
            )

            val atomicPolicy = IconBadgePolicy(
                enabled = false,
                position = IconBadgePosition.BOTTOM_END,
                style = IconBadgeStyle.TONAL_LAYERS,
            )
            assertEquals(AppResult.Success(Unit), repo.setIconBadgePolicy(atomicPolicy))
            assertEquals(AppResult.Success(UserPreferences(iconBadgePolicy = atomicPolicy)), awaitItem())

            assertEquals(AppResult.Success(Unit), repo.setSandboxIconBadgeStyle(IconBadgeStyle.EXPRESSIVE_SHIELD))
            val styled = (awaitItem() as AppResult.Success).data
            assertEquals(IconBadgeStyle.EXPRESSIVE_SHIELD, styled.sandboxIconBadgeStyle)

            assertEquals(AppResult.Success(Unit), repo.resetToDefaults())
            assertEquals(AppResult.Success(UserPreferences()), awaitItem())
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `completeOnboarding persists terms version and optional shared dirs while resetToDefaults preserves onboarding`(
        @TempDir tempDir: File,
    ) = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val repo = createTempRepository(tempDir, "onboarding_prefs.preferences_pb", backgroundScope, dispatcher)
        repo.observePreferences().test {
            val initial = (awaitItem() as AppResult.Success).data
            assertEquals(true, initial.needsOnboarding)
            assertEquals(true, initial.stealthPolicy.enabled)

            assertEquals(
                AppResult.Success(Unit),
                repo.completeOnboarding(
                    termsVersion = UserPreferences.CURRENT_TERMS_VERSION,
                    enableDefaultPublicDirectories = true,
                ),
            )
            val onboarded = (awaitItem() as AppResult.Success).data
            assertEquals(false, onboarded.needsOnboarding)
            assertEquals(UserPreferences.CURRENT_TERMS_VERSION, onboarded.acceptedTermsVersion)
            assertEquals(true, onboarded.onboardingCompleted)
            assertEquals(UserPreferences.DEFAULT_ONBOARDING_SHARED_DIRECTORIES, onboarded.sharedPublicDirectories)

            assertEquals(AppResult.Success(Unit), repo.setThemeMode(ThemeMode.DARK))
            awaitItem()

            assertEquals(AppResult.Success(Unit), repo.resetToDefaults())
            val afterReset = (awaitItem() as AppResult.Success).data
            assertEquals(ThemeMode.SYSTEM, afterReset.themeMode)
            assertEquals(emptySet<SharedPublicDirectory>(), afterReset.sharedPublicDirectories)
            assertEquals(false, afterReset.needsOnboarding)
            assertEquals(UserPreferences.CURRENT_TERMS_VERSION, afterReset.acceptedTermsVersion)
            assertEquals(true, afterReset.onboardingCompleted)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `ThemeMode fromStoredValue falls back to SYSTEM on unknown values`() {
        assertEquals(ThemeMode.LIGHT, ThemeMode.fromStoredValue("LIGHT"))
        assertEquals(ThemeMode.DARK, ThemeMode.fromStoredValue("DARK"))
        assertEquals(ThemeMode.SYSTEM, ThemeMode.fromStoredValue("INVALID"))
        assertEquals(ThemeMode.SYSTEM, ThemeMode.fromStoredValue(null))
    }

    @Test
    fun `DataStore IO failures map to AppError Storage and rethrow CancellationException`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val failingStore = mockk<DataStore<Preferences>>()
        every { failingStore.data } returns flow { throw IOException("corrupt preferences") }
        coEvery { failingStore.updateData(any()) } throws IOException("disk full")

        val repo = DefaultUserPreferencesRepository(failingStore, PrefTestDispatchers(dispatcher))

        repo.observePreferences().test {
            val failure = assertInstanceOf(AppResult.Failure::class.java, awaitItem())
            val storage = assertInstanceOf(AppError.Storage::class.java, failure.error)
            assertEquals(DefaultUserPreferencesRepository.CODE_PREF_READ_FAILED, storage.code)
            awaitComplete()
        }

        val writeFailure = repo.setXposedEnabled(false)
        val writeError = assertInstanceOf(AppError.Storage::class.java, (writeFailure as AppResult.Failure).error)
        assertEquals(DefaultUserPreferencesRepository.CODE_PREF_WRITE_FAILED, writeError.code)

        coEvery { failingStore.updateData(any()) } throws CancellationException("cancelled")
        val thrown = runCatching { repo.setThemeMode(ThemeMode.LIGHT) }.exceptionOrNull()
        assertInstanceOf(CancellationException::class.java, thrown)
    }

    private fun createTempRepository(
        tempDir: File,
        fileName: String,
        scope: CoroutineScope,
        dispatcher: CoroutineDispatcher,
    ): DefaultUserPreferencesRepository {
        val dataStore = PreferenceDataStoreFactory.create(
            scope = scope,
            produceFile = { File(tempDir, fileName) },
        )
        return DefaultUserPreferencesRepository(dataStore, PrefTestDispatchers(dispatcher))
    }
}
