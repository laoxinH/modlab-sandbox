package com.modlab.sandbox.feature.modules

import com.modlab.sandbox.core.data.repository.XposedModuleRepository
import com.modlab.sandbox.core.error.AppResult
import com.modlab.sandbox.core.model.ModuleDiscoveryFailure
import com.modlab.sandbox.core.model.ModuleScope
import com.modlab.sandbox.core.model.XposedModule
import com.modlab.sandbox.core.testing.FakeSandboxAppController
import com.modlab.sandbox.core.testing.FakeXposedModuleController
import com.modlab.sandbox.core.testing.TestDispatcherProvider
import com.modlab.sandbox.core.testing.TestFixtures
import com.modlab.sandbox.core.testing.XposedModuleOperation
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

class ModulesLifecycleAndBadgeTest {
    private val testDispatcher = StandardTestDispatcher()
    private val dispatchers = TestDispatcherProvider(testDispatcher)

    @BeforeEach
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
    }

    @AfterEach
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun `hydrates scope counts and resolves three-state scope badges`() = runTest(testDispatcher) {
        val modWithExplicit = TestFixtures.xposedModule("com.xp.explicit", "Explicit")
        val modWithDefault = TestFixtures.xposedModule("com.xp.default", "Default").copy(
            defaultScopes = listOf("com.guest.one", "com.guest.two"),
        )
        val modEmpty = TestFixtures.xposedModule("com.xp.empty", "Empty")
        val controller = FakeXposedModuleController(
            initialModules = listOf(modWithExplicit, modWithDefault, modEmpty),
            initialScopes = mapOf(
                modWithExplicit.packageName to listOf(
                    TestFixtures.moduleScope(modWithExplicit.packageName, "com.guest.one"),
                ),
            ),
        )
        val viewModel = ModulesViewModel(
            moduleController = controller,
            appController = FakeSandboxAppController(),
            moduleRepository = ScopeReadRepository(controller),
            dispatchers = dispatchers,
        )
        advanceUntilIdle()

        val counts = viewModel.uiState.value.scopeCounts
        assertEquals(
            ModuleScopeBadge(ModuleScopeBadgeKind.EXPLICIT, "作用域 1"),
            ModulesScopeStateReducer.resolveScopeBadge(modWithExplicit, counts[modWithExplicit.packageName]),
        )
        assertEquals(
            ModuleScopeBadge(ModuleScopeBadgeKind.DEFAULT_FALLBACK, "默认作用域 2"),
            ModulesScopeStateReducer.resolveScopeBadge(modWithDefault, counts[modWithDefault.packageName]),
        )
        assertEquals(
            ModuleScopeBadge(ModuleScopeBadgeKind.NONE, "无作用域 · 未生效"),
            ModulesScopeStateReducer.resolveScopeBadge(modEmpty, counts[modEmpty.packageName]),
        )
    }

    @Test
    fun `debounces silent resume sync and exposes discovery failure inspection`() = runTest(testDispatcher) {
        var nowMs = 10_000L
        val mod = TestFixtures.xposedModule("com.xp.flaky", "Flaky")
        val failure = ModuleDiscoveryFailure(
            packageName = mod.packageName,
            errorCode = "ENG_XP_APK_CORRUPT",
            reason = "Archive broken",
        )
        val controller = FakeXposedModuleController(initialModules = listOf(mod)).apply {
            setDiscoveryFailures(mapOf(mod.packageName to failure))
        }
        val viewModel = ModulesViewModel(
            moduleController = controller,
            appController = FakeSandboxAppController(),
            moduleRepository = ScopeReadRepository(controller),
            dispatchers = dispatchers,
            clock = { nowMs },
        )
        advanceUntilIdle()

        assertEquals(failure, viewModel.uiState.value.discoveryFailures[mod.packageName])
        viewModel.onEvent(ModulesUiEvent.InspectDiscoveryFailure(failure))
        assertEquals(failure, viewModel.uiState.value.inspectedFailure)
        viewModel.onEvent(ModulesUiEvent.DismissDiscoveryFailureDialog)
        assertNull(viewModel.uiState.value.inspectedFailure)

        viewModel.onEvent(ModulesUiEvent.SilentResumeSyncHostModules)
        advanceUntilIdle()
        assertEquals(1, controller.recordedOperations.count { it == XposedModuleOperation.REFRESH_HOST })
        assertNull(viewModel.uiState.value.snackbar)

        nowMs += 1_000L
        viewModel.onEvent(ModulesUiEvent.SilentResumeSyncHostModules)
        advanceUntilIdle()
        assertEquals(1, controller.recordedOperations.count { it == XposedModuleOperation.REFRESH_HOST })

        nowMs += ModulesViewModel.RESUME_SYNC_DEBOUNCE_MS
        viewModel.onEvent(ModulesUiEvent.SilentResumeSyncHostModules)
        advanceUntilIdle()
        assertEquals(2, controller.recordedOperations.count { it == XposedModuleOperation.REFRESH_HOST })
    }
}

private class ScopeReadRepository(private val controller: FakeXposedModuleController) : XposedModuleRepository {
    override fun observeModules(): Flow<AppResult<List<XposedModule>>> =
        controller.observeModules().map { AppResult.Success(it) }

    override fun observeScopesForModule(modulePackageName: String, userId: Int): Flow<AppResult<List<ModuleScope>>> =
        controller.observeScopes(modulePackageName).map { AppResult.Success(it) }

    override fun observeAllScopesForModule(modulePackageName: String): Flow<AppResult<List<ModuleScope>>> =
        observeScopesForModule(modulePackageName, 0)

    override fun observeScopesForTarget(targetPackageName: String, userId: Int): Flow<AppResult<List<ModuleScope>>> =
        flowOf(AppResult.Success(emptyList()))

    override suspend fun getModule(packageName: String): AppResult<XposedModule?> = AppResult.Success(null)

    override suspend fun upsertModule(module: XposedModule): AppResult<Unit> = AppResult.Success(Unit)

    override suspend fun upsertModules(modules: List<XposedModule>): AppResult<Unit> = AppResult.Success(Unit)

    override suspend fun setModuleEnabled(packageName: String, enabled: Boolean): AppResult<Boolean> =
        AppResult.Success(true)

    override suspend fun deleteModule(packageName: String): AppResult<Boolean> = AppResult.Success(true)

    override suspend fun replaceScopes(
        modulePackageName: String,
        scopes: List<ModuleScope>,
        userId: Int,
    ): AppResult<Unit> = AppResult.Success(Unit)

    override suspend fun replaceAllScopesForModule(
        modulePackageName: String,
        scopes: List<ModuleScope>,
    ): AppResult<Unit> = AppResult.Success(Unit)

    override suspend fun getEnabledModulesForTarget(targetPackageName: String, userId: Int): AppResult<List<String>> =
        AppResult.Success(emptyList())
}
