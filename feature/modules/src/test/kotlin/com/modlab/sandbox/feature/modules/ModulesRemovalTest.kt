package com.modlab.sandbox.feature.modules

import com.modlab.sandbox.core.data.repository.XposedModuleRepository
import com.modlab.sandbox.core.error.AppResult
import com.modlab.sandbox.core.model.ModuleScope
import com.modlab.sandbox.core.model.ModuleSource
import com.modlab.sandbox.core.model.VirtualApp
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
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

class ModulesRemovalTest {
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
    fun `confirming local module removal uninstalls sandbox copy first and deletes module record`() =
        runTest(testDispatcher) {
            val localPkg = "com.xp.local.removable"
            val localMod = TestFixtures.xposedModule(
                packageName = localPkg,
                name = "Removable Local",
                source = ModuleSource.LOCAL_IMPORTED,
                isEnabled = true,
            )
            val sandboxCopy = VirtualApp(
                packageName = localPkg,
                label = "Removable Local",
                versionName = "1.0.0",
                versionCode = 1L,
            )
            val moduleController = FakeXposedModuleController(
                initialModules = listOf(localMod),
                initialScopes = mapOf(localPkg to listOf(ModuleScope(localPkg, "com.example.target"))),
            )
            val appController = FakeSandboxAppController(initialApps = listOf(sandboxCopy))
            val viewModel = ModulesViewModel(
                moduleController,
                appController,
                RemovalTestModuleRepository(moduleController),
                dispatchers,
            )
            advanceUntilIdle()

            viewModel.onEvent(ModulesUiEvent.RequestRemoveLocalModule(localMod))
            assertEquals(localMod, viewModel.uiState.value.pendingRemoveLocalModule)

            viewModel.onEvent(ModulesUiEvent.ConfirmRemoveLocalModule)
            advanceUntilIdle()

            assertNull(viewModel.uiState.value.pendingRemoveLocalModule)
            assertEquals(listOf(localPkg), moduleController.removedLocalPackages)
            assertTrue(viewModel.uiState.value.modules.isEmpty())
            assertFalse(localPkg in viewModel.uiState.value.sandboxInstalledPackages)
            val snackbar = viewModel.uiState.value.snackbar
            assertTrue(snackbar is ModulesSnackbar.Info && snackbar.message.contains("已移除本地模块"))
        }

    @Test
    fun `requesting removal of host-installed module is ignored`() = runTest(testDispatcher) {
        val hostMod = TestFixtures.xposedModule(
            packageName = "com.xp.host",
            name = "Host Module",
            source = ModuleSource.HOST_INSTALLED,
            isEnabled = true,
        )
        val moduleController = FakeXposedModuleController(initialModules = listOf(hostMod))
        val viewModel = ModulesViewModel(
            moduleController,
            FakeSandboxAppController(),
            RemovalTestModuleRepository(moduleController),
            dispatchers,
        )
        advanceUntilIdle()

        viewModel.onEvent(ModulesUiEvent.RequestRemoveLocalModule(hostMod))
        assertNull(viewModel.uiState.value.pendingRemoveLocalModule)
        assertTrue(moduleController.removedLocalPackages.isEmpty())
    }

    @Test
    fun `removing local override refreshes host module back to HOST_INSTALLED when host still installed`() =
        runTest(testDispatcher) {
            val pkg = "com.xp.override"
            val localOverride = TestFixtures.xposedModule(pkg, "Override", source = ModuleSource.LOCAL_IMPORTED)
            val hostOriginal = TestFixtures.xposedModule(pkg, "Override", source = ModuleSource.HOST_INSTALLED)
            val moduleController = FakeXposedModuleController(
                initialModules = listOf(localOverride),
                initialHostModules = listOf(hostOriginal),
                installedHostPackages = setOf(pkg),
            )
            val viewModel = ModulesViewModel(
                moduleController,
                FakeSandboxAppController(),
                RemovalTestModuleRepository(moduleController),
                dispatchers,
            )
            advanceUntilIdle()

            viewModel.onEvent(ModulesUiEvent.RequestRemoveLocalModule(localOverride))
            viewModel.onEvent(ModulesUiEvent.ConfirmRemoveLocalModule)
            advanceUntilIdle()

            assertEquals(ModuleSource.HOST_INSTALLED, viewModel.uiState.value.modules.single().source)
            val snackbar = viewModel.uiState.value.snackbar
            assertTrue(snackbar is ModulesSnackbar.Info && snackbar.message.contains("已恢复为本机直连"))
        }
}

private class RemovalTestModuleRepository(private val controller: FakeXposedModuleController) : XposedModuleRepository {
    override fun observeModules(): Flow<AppResult<List<XposedModule>>> =
        controller.observeModules().map { AppResult.Success(it) }

    override fun observeScopesForModule(modulePackageName: String, userId: Int): Flow<AppResult<List<ModuleScope>>> =
        flowOf(AppResult.Success(emptyList()))

    override fun observeAllScopesForModule(modulePackageName: String): Flow<AppResult<List<ModuleScope>>> =
        controller.observeScopes(modulePackageName).map { AppResult.Success(it) }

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
