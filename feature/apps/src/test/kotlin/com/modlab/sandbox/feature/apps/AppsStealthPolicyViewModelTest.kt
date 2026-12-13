package com.modlab.sandbox.feature.apps

import com.modlab.sandbox.core.data.preferences.UserPreferences
import com.modlab.sandbox.core.data.repository.AppStealthPolicyRepository
import com.modlab.sandbox.core.data.repository.UserPreferencesRepository
import com.modlab.sandbox.core.error.AppResult
import com.modlab.sandbox.core.model.AppStealthMode
import com.modlab.sandbox.core.model.AppStealthPolicyOverride
import com.modlab.sandbox.core.model.StealthPolicy
import com.modlab.sandbox.core.testing.FakeSandboxAppController
import com.modlab.sandbox.core.testing.TestDispatcherProvider
import com.modlab.sandbox.core.testing.TestFixtures
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

@OptIn(ExperimentalCoroutinesApi::class)
class AppsStealthPolicyViewModelTest {
    private class FakeAppStealthPolicyRepository : AppStealthPolicyRepository {
        private val state = MutableStateFlow<Map<Pair<String, Int>, AppStealthPolicyOverride>>(emptyMap())

        override fun observeAllOverrides(): Flow<AppResult<List<AppStealthPolicyOverride>>> =
            state.map { AppResult.Success(it.values.toList()) }

        override fun observeOverrideForApp(
            packageName: String,
            userId: Int,
        ): Flow<AppResult<AppStealthPolicyOverride?>> = state.map { AppResult.Success(it[packageName to userId]) }

        override suspend fun getOverrideForApp(
            packageName: String,
            userId: Int,
        ): AppResult<AppStealthPolicyOverride?> = AppResult.Success(state.value[packageName to userId])

        override suspend fun saveOverride(override: AppStealthPolicyOverride): AppResult<Unit> {
            state.value = state.value + ((override.packageName to override.userId) to override)
            return AppResult.Success(Unit)
        }

        override suspend fun clearOverride(packageName: String, userId: Int): AppResult<Boolean> {
            val existed = (packageName to userId) in state.value
            state.value = state.value - (packageName to userId)
            return AppResult.Success(existed)
        }
    }

    @Test
    fun `opens per-app stealth sheet, saves custom override, and reverts to FOLLOW_GLOBAL`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val app = TestFixtures.virtualApp(packageName = "com.example.bank", label = "Bank")
        val prefsRepo = mockk<UserPreferencesRepository>(relaxed = true)
        every { prefsRepo.observePreferences() } returns flowOf(
            AppResult.Success(UserPreferences(stealthPolicy = StealthPolicy(enabled = false))),
        )
        val stealthRepo = FakeAppStealthPolicyRepository()
        val viewModel = AppsViewModel(
            sandboxAppController = FakeSandboxAppController(initialApps = listOf(app)),
            userPreferencesRepository = prefsRepo,
            dispatchers = TestDispatcherProvider(dispatcher),
            appStealthPolicyRepository = stealthRepo,
        )
        advanceUntilIdle()

        viewModel.onEvent(AppsUiEvent.OpenStealthPolicySheet(app))
        val initialSheet = viewModel.uiState.value.stealthSheet
        assertNotNull(initialSheet)
        assertEquals(AppStealthMode.FOLLOW_GLOBAL, initialSheet?.mode)

        viewModel.onEvent(AppsUiEvent.SelectAppStealthMode(AppStealthMode.CUSTOM))
        advanceUntilIdle()
        assertEquals(AppStealthMode.CUSTOM, viewModel.uiState.value.stealthSheet?.mode)
        assertTrue(viewModel.uiState.value.stealthSheet?.customPolicy?.enabled == true)
        assertEquals(
            AppStealthMode.CUSTOM,
            viewModel.uiState.value.customStealthOverrides[app.instanceKey]?.mode,
        )

        viewModel.onEvent(AppsUiEvent.UpdateAppStealthPolicy { it.copy(spoofProcessAndCodePath = false) })
        advanceUntilIdle()
        assertFalse(viewModel.uiState.value.customStealthOverrides[app.instanceKey]!!.policy.spoofProcessAndCodePath)

        viewModel.onEvent(AppsUiEvent.SelectAppStealthMode(AppStealthMode.FOLLOW_GLOBAL))
        advanceUntilIdle()
        assertNull(viewModel.uiState.value.customStealthOverrides[app.instanceKey])

        viewModel.onEvent(AppsUiEvent.DismissStealthPolicySheet)
        assertNull(viewModel.uiState.value.stealthSheet)
    }
}
