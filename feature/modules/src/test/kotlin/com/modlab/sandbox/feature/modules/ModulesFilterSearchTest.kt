package com.modlab.sandbox.feature.modules

import com.modlab.sandbox.core.data.repository.XposedModuleRepository
import com.modlab.sandbox.core.error.AppResult
import com.modlab.sandbox.core.model.ModuleScope
import com.modlab.sandbox.core.model.ModuleSource
import com.modlab.sandbox.core.model.XposedModule
import com.modlab.sandbox.core.testing.FakeSandboxAppController
import com.modlab.sandbox.core.testing.FakeXposedModuleController
import com.modlab.sandbox.core.testing.TestDispatcherProvider
import com.modlab.sandbox.core.testing.TestFixtures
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
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

class ModulesFilterSearchTest {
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
    fun `searches across enabled and disabled modules and restores status filter when cleared`() =
        runTest(testDispatcher) {
            val enabledHost = TestFixtures.xposedModule(
                packageName = "com.xp.enabled",
                name = "Enabled Mod",
                source = ModuleSource.HOST_INSTALLED,
                isEnabled = true,
            )
            val disabledHost = TestFixtures.xposedModule(
                packageName = "com.xp.disabled.target",
                name = "Hidden Target",
                source = ModuleSource.HOST_INSTALLED,
                isEnabled = false,
            )
            val disabledLocal = TestFixtures.xposedModule(
                packageName = "com.xp.local.target",
                name = "Local Target",
                source = ModuleSource.LOCAL_IMPORTED,
                isEnabled = false,
            )
            val moduleController = FakeXposedModuleController(
                initialModules = listOf(enabledHost, disabledHost, disabledLocal),
            )
            val viewModel = ModulesViewModel(
                moduleController,
                FakeSandboxAppController(),
                NoOpModuleRepository(moduleController),
                dispatchers,
            )
            advanceUntilIdle()

            assertEquals(null, viewModel.uiState.value.statusFilter)
            assertEquals(
                listOf("com.xp.enabled", "com.xp.disabled.target", "com.xp.local.target"),
                viewModel.uiState.value.visibleModules.map { it.packageName },
            )

            viewModel.onEvent(ModulesUiEvent.ToggleStatusFilter(ModuleStatusFilter.ENABLED))
            assertEquals(listOf("com.xp.enabled"), viewModel.uiState.value.visibleModules.map { it.packageName })

            viewModel.onEvent(ModulesUiEvent.UpdateSearchQuery("target"))
            assertEquals(
                listOf("com.xp.disabled.target", "com.xp.local.target"),
                viewModel.uiState.value.visibleModules.map { it.packageName },
            )

            viewModel.onEvent(ModulesUiEvent.SelectSourceFilter(ModuleSourceFilter.HOST_INSTALLED))
            assertEquals(
                listOf("com.xp.disabled.target"),
                viewModel.uiState.value.visibleModules.map { it.packageName },
            )

            viewModel.onEvent(ModulesUiEvent.UpdateSearchQuery(""))
            assertEquals(listOf("com.xp.enabled"), viewModel.uiState.value.visibleModules.map { it.packageName })
        }
}

private class NoOpModuleRepository(private val controller: FakeXposedModuleController) : XposedModuleRepository {
    override fun observeModules(): Flow<AppResult<List<XposedModule>>> =
        controller.observeModules().map { AppResult.Success(it) }

    override fun observeScopesForModule(modulePackageName: String, userId: Int): Flow<AppResult<List<ModuleScope>>> =
        flowOf(AppResult.Success(emptyList()))

    override fun observeAllScopesForModule(modulePackageName: String): Flow<AppResult<List<ModuleScope>>> =
        flowOf(AppResult.Success(emptyList()))

    override suspend fun replaceAllScopesForModule(
        modulePackageName: String,
        scopes: List<ModuleScope>,
    ): AppResult<Unit> = AppResult.Success(Unit)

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

    override suspend fun getEnabledModulesForTarget(targetPackageName: String, userId: Int): AppResult<List<String>> =
        AppResult.Success(emptyList())
}
