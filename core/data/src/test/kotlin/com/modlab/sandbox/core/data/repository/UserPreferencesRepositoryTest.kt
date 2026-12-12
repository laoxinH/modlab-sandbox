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
