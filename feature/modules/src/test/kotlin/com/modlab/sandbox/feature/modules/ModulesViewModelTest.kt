package com.modlab.sandbox.feature.modules

import app.cash.turbine.test
import com.modlab.sandbox.core.data.repository.XposedModuleRepository
import com.modlab.sandbox.core.error.AppError
import com.modlab.sandbox.core.error.AppResult
import com.modlab.sandbox.core.error.ModLabError
import com.modlab.sandbox.core.model.ModuleScope
import com.modlab.sandbox.core.model.ModuleSource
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
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

class ModulesViewModelTest {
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
    fun `emits empty non-loading state when no modules are discovered`() = runTest(testDispatcher) {
        val moduleController = FakeXposedModuleController()
        val appController = FakeSandboxAppController()
        val repository = FakeScopeRepository(moduleController)
        val viewModel = ModulesViewModel(moduleController, appController, repository, dispatchers)

        viewModel.uiState.test {
            val initial = awaitItem()
            assertTrue(initial.isLoading)

            val loaded = awaitItem()
            assertFalse(loaded.isLoading)
            assertTrue(loaded.modules.isEmpty())
            assertFalse(loaded.hasVisibleModules)
            assertNull(loaded.bannerError)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `separates host and local modules and filters by source`() = runTest(testDispatcher) {
        val hostMod = TestFixtures.xposedModule(
            packageName = "com.xp.host",
            name = "Host Logger",
            source = ModuleSource.HOST_INSTALLED,
            isEnabled = true,
        )
        val localMod = TestFixtures.xposedModule(
            packageName = "com.xp.local",
            name = "Local Patch",
            source = ModuleSource.LOCAL_IMPORTED,
            isEnabled = false,
        )
        val moduleController = FakeXposedModuleController(initialModules = listOf(localMod, hostMod))
        val appController = FakeSandboxAppController()
        val repository = FakeScopeRepository(moduleController)
        val viewModel = ModulesViewModel(moduleController, appController, repository, dispatchers)
        advanceUntilIdle()

        assertEquals(listOf("com.xp.host"), viewModel.uiState.value.visibleHostModules.map { it.packageName })
        assertEquals(listOf("com.xp.local"), viewModel.uiState.value.visibleLocalModules.map { it.packageName })
        assertEquals(1, viewModel.uiState.value.enabledCount)

        viewModel.onEvent(ModulesUiEvent.SelectSourceFilter(ModuleSourceFilter.HOST_INSTALLED))
        assertEquals(1, viewModel.uiState.value.visibleHostModules.size)
        assertTrue(viewModel.uiState.value.visibleLocalModules.isEmpty())

        viewModel.onEvent(ModulesUiEvent.SelectSourceFilter(ModuleSourceFilter.LOCAL_IMPORTED))
        assertTrue(viewModel.uiState.value.visibleHostModules.isEmpty())
        assertEquals(1, viewModel.uiState.value.visibleLocalModules.size)
    }

    @Test
    fun `refreshes host modules and imports local module APK`() = runTest(testDispatcher) {
        val discoveredHost = TestFixtures.xposedModule(
            packageName = "com.xp.host.discovered",
            name = "Host Inspector",
            source = ModuleSource.HOST_INSTALLED,
            isEnabled = false,
        )
        val moduleController = FakeXposedModuleController(initialHostModules = listOf(discoveredHost))
        val appController = FakeSandboxAppController()
        val repository = FakeScopeRepository(moduleController)
        val viewModel = ModulesViewModel(moduleController, appController, repository, dispatchers)
        advanceUntilIdle()

        viewModel.onEvent(ModulesUiEvent.RefreshHostModules)
        advanceUntilIdle()
        assertFalse(viewModel.uiState.value.isRefreshingHost)
        assertEquals(listOf(discoveredHost.packageName), viewModel.uiState.value.hostModules.map { it.packageName })
        assertInstanceOf(ModulesSnackbar.Info::class.java, viewModel.uiState.value.snackbar)

        viewModel.onEvent(ModulesUiEvent.ImportLocalModulePath("/cache/staged/CustomHook.apk"))
        advanceUntilIdle()
        assertFalse(viewModel.uiState.value.isImporting)
        assertEquals(1, viewModel.uiState.value.localModules.size)
        assertEquals("com.example.xposed.customhook", viewModel.uiState.value.localModules.single().packageName)
    }

    @Test
    fun `toggles module enablement and maps xposed engine error to banner`() = runTest(testDispatcher) {
        val hostMod = TestFixtures.xposedModule(
            packageName = "com.xp.host",
            source = ModuleSource.HOST_INSTALLED,
            isEnabled = false,
        )
        val moduleController = FakeXposedModuleController(initialModules = listOf(hostMod))
        val appController = FakeSandboxAppController()
        val repository = FakeScopeRepository(moduleController)
        val viewModel = ModulesViewModel(moduleController, appController, repository, dispatchers)
        advanceUntilIdle()

        viewModel.onEvent(ModulesUiEvent.ToggleModuleEnabled(hostMod.packageName, enabled = true))
        advanceUntilIdle()
        assertTrue(viewModel.uiState.value.modules.single().isEnabled)
        assertTrue(viewModel.uiState.value.busyModules.isEmpty())

        val xposedError = TestFixtures.xposedError(
            modulePackage = hostMod.packageName,
            message = "LSPlant init failed",
        )
        moduleController.setOperationError(XposedModuleOperation.SET_ENABLED, xposedError)
        viewModel.onEvent(ModulesUiEvent.ToggleModuleEnabled(hostMod.packageName, enabled = false))
        advanceUntilIdle()

        assertEquals(xposedError, viewModel.uiState.value.bannerError)
        viewModel.onEvent(ModulesUiEvent.DismissErrorBanner)
        assertNull(viewModel.uiState.value.bannerError)
    }

    @Test
    fun `loads existing scopes edits selection and saves updated scopes`() = runTest(testDispatcher) {
        val mod = TestFixtures.xposedModule(packageName = "com.xp.demo", name = "Demo Hook")
        val appA = TestFixtures.virtualApp(packageName = "com.guest.alpha", label = "Alpha")
        val appB = TestFixtures.virtualApp(packageName = "com.guest.beta", label = "Beta")
        val initialScopes = mapOf(
            mod.packageName to listOf(TestFixtures.moduleScope(mod.packageName, appA.packageName)),
        )
        val moduleController = FakeXposedModuleController(
            initialModules = listOf(mod),
            initialScopes = initialScopes,
        )
        val appController = FakeSandboxAppController(initialApps = listOf(appB, appA))
        val repository = FakeScopeRepository(moduleController)
        val viewModel = ModulesViewModel(moduleController, appController, repository, dispatchers)
        advanceUntilIdle()

        assertEquals(
            listOf("com.guest.alpha", "com.guest.beta"),
            viewModel.uiState.value.installedApps.map {
                it.packageName
            },
        )

        viewModel.onEvent(ModulesUiEvent.OpenScopeEditor(mod))
        advanceUntilIdle()
        val openedEditor = viewModel.uiState.value.scopeEditor
        assertNotNull(openedEditor)
        assertFalse(openedEditor!!.isLoadingScopes)
        assertEquals(setOf("com.guest.alpha"), openedEditor.selectedPackages)

        viewModel.onEvent(ModulesUiEvent.ToggleScopeTarget("com.guest.beta"))
        assertEquals(setOf("com.guest.alpha", "com.guest.beta"), viewModel.uiState.value.scopeEditor?.selectedPackages)

        viewModel.onEvent(ModulesUiEvent.ClearAllScopeTargets)
        assertTrue(viewModel.uiState.value.scopeEditor?.selectedPackages?.isEmpty() == true)

        viewModel.onEvent(ModulesUiEvent.SelectAllScopeTargets)
        assertEquals(setOf("com.guest.alpha", "com.guest.beta"), viewModel.uiState.value.scopeEditor?.selectedPackages)

        viewModel.onEvent(ModulesUiEvent.SaveScopes)
        advanceUntilIdle()

        assertNull(viewModel.uiState.value.scopeEditor)
        assertEquals(2, viewModel.uiState.value.scopeCounts[mod.packageName])
        assertEquals(
            listOf("com.guest.alpha", "com.guest.beta"),
            moduleController.scopesFor(mod.packageName).map { it.targetPackageName },
        )
        assertInstanceOf(ModulesSnackbar.Info::class.java, viewModel.uiState.value.snackbar)
    }

    @Test
    fun `handles validation storage and scope save errors cleanly`() = runTest(testDispatcher) {
        val mod = TestFixtures.xposedModule(packageName = "com.xp.demo")
        val app = TestFixtures.virtualApp(packageName = "com.guest.alpha")
        val moduleController = FakeXposedModuleController(initialModules = listOf(mod))
        val appController = FakeSandboxAppController(initialApps = listOf(app))
        val repository = FakeScopeRepository(moduleController)
        val viewModel = ModulesViewModel(moduleController, appController, repository, dispatchers)
        advanceUntilIdle()

        viewModel.onEvent(ModulesUiEvent.ImportLocalModulePath(" "))
        advanceUntilIdle()
        val validationSnack = assertInstanceOf(
            ModulesSnackbar.RecoverableError::class.java,
            viewModel.uiState.value.snackbar,
        )
        assertInstanceOf(AppError.Validation::class.java, validationSnack.error)
        viewModel.onEvent(ModulesUiEvent.DismissSnackbar)
        assertNull(viewModel.uiState.value.snackbar)

        val scopeReadError = TestFixtures.storageError(location = "room:module_scopes", message = "DB locked")
        repository.observeScopeError = scopeReadError
        viewModel.onEvent(ModulesUiEvent.OpenScopeEditor(mod))
        advanceUntilIdle()
        assertFalse(viewModel.uiState.value.scopeEditor!!.isLoadingScopes)
        val readSnack = assertInstanceOf(
            ModulesSnackbar.RecoverableError::class.java,
            viewModel.uiState.value.snackbar,
        )
        assertEquals(scopeReadError, readSnack.error)

        val saveError = TestFixtures.xposedError(modulePackage = mod.packageName, message = "scope write rejected")
        moduleController.setOperationError(XposedModuleOperation.UPDATE_SCOPES, saveError)
        viewModel.onEvent(ModulesUiEvent.ToggleScopeTarget(app.packageName))
        viewModel.onEvent(ModulesUiEvent.SaveScopes)
        advanceUntilIdle()

        assertNotNull(viewModel.uiState.value.scopeEditor)
        assertFalse(viewModel.uiState.value.scopeEditor!!.isSaving)
        assertEquals(saveError, viewModel.uiState.value.bannerError)

        viewModel.onEvent(ModulesUiEvent.DismissScopeEditor)
        assertNull(viewModel.uiState.value.scopeEditor)
    }
}

private class FakeScopeRepository(private val controller: FakeXposedModuleController) : XposedModuleRepository {
    var observeScopeError: ModLabError? = null

    override fun observeModules(): Flow<AppResult<List<XposedModule>>> =
        controller.observeModules().map { AppResult.Success(it) }

    override fun observeScopesForModule(modulePackageName: String, userId: Int): Flow<AppResult<List<ModuleScope>>> {
        val error = observeScopeError
        return if (error != null) {
            flowOf(AppResult.Failure(error))
        } else {
            controller.observeScopes(modulePackageName).map { AppResult.Success(it) }
        }
    }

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
