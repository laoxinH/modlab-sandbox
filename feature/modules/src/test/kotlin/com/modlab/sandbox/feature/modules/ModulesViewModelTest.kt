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
    fun `separates host and local modules and filters by source and status`() = runTest(testDispatcher) {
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

        assertNull(viewModel.uiState.value.statusFilter)
        assertEquals(1, viewModel.uiState.value.sourceEnabledCount)
        assertEquals(1, viewModel.uiState.value.sourceDisabledCount)
        assertEquals(listOf("com.xp.host"), viewModel.uiState.value.visibleHostModules.map { it.packageName })
        assertEquals(listOf("com.xp.local"), viewModel.uiState.value.visibleLocalModules.map { it.packageName })
        assertEquals(1, viewModel.uiState.value.enabledCount)

        viewModel.onEvent(ModulesUiEvent.ToggleStatusFilter(ModuleStatusFilter.ENABLED))
        assertEquals(ModuleStatusFilter.ENABLED, viewModel.uiState.value.statusFilter)
        assertEquals(listOf("com.xp.host"), viewModel.uiState.value.visibleHostModules.map { it.packageName })
        assertTrue(viewModel.uiState.value.visibleLocalModules.isEmpty())

        viewModel.onEvent(ModulesUiEvent.ToggleStatusFilter(ModuleStatusFilter.ENABLED))
        assertNull(viewModel.uiState.value.statusFilter)
        assertEquals(2, viewModel.uiState.value.visibleModules.size)

        viewModel.onEvent(ModulesUiEvent.ToggleStatusFilter(ModuleStatusFilter.DISABLED))
        assertTrue(viewModel.uiState.value.visibleHostModules.isEmpty())
        assertEquals(listOf("com.xp.local"), viewModel.uiState.value.visibleLocalModules.map { it.packageName })

        viewModel.onEvent(ModulesUiEvent.SelectSourceFilter(ModuleSourceFilter.HOST_INSTALLED))
        assertEquals(1, viewModel.uiState.value.sourceEnabledCount)
        assertEquals(0, viewModel.uiState.value.sourceDisabledCount)
        assertTrue(viewModel.uiState.value.visibleModules.isEmpty())

        viewModel.onEvent(ModulesUiEvent.SelectSourceFilter(ModuleSourceFilter.LOCAL_IMPORTED))
        assertEquals(0, viewModel.uiState.value.sourceEnabledCount)
        assertEquals(1, viewModel.uiState.value.sourceDisabledCount)
        assertEquals(1, viewModel.uiState.value.visibleLocalModules.size)
    }

    @Test
    fun `moves toggled module immediately between enabled and disabled lists in stable order`() =
        runTest(testDispatcher) {
            val alpha = TestFixtures.xposedModule("com.xp.alpha", "Alpha", isEnabled = false)
            val beta = TestFixtures.xposedModule("com.xp.beta", "Beta", isEnabled = false)
            val gamma = TestFixtures.xposedModule("com.xp.gamma", "Gamma", isEnabled = true)
            val moduleController = FakeXposedModuleController(initialModules = listOf(gamma, beta, alpha))
            val viewModel = ModulesViewModel(
                moduleController,
                FakeSandboxAppController(),
                FakeScopeRepository(moduleController),
                dispatchers,
            )
            advanceUntilIdle()

            // Default null filter keeps all 3 modules in stable alphabetical order with zero jump on toggle
            assertNull(viewModel.uiState.value.statusFilter)
            assertEquals(
                listOf("com.xp.alpha", "com.xp.beta", "com.xp.gamma"),
                viewModel.uiState.value.visibleModules.map { it.packageName },
            )
            viewModel.onEvent(ModulesUiEvent.ToggleModuleEnabled("com.xp.gamma", enabled = false))
            advanceUntilIdle()
            assertEquals(0, viewModel.uiState.value.sourceEnabledCount)
            assertEquals(3, viewModel.uiState.value.sourceDisabledCount)
            assertEquals(
                listOf("com.xp.alpha", "com.xp.beta", "com.xp.gamma"),
                viewModel.uiState.value.visibleModules.map { it.packageName },
            )

            // When filtered to DISABLED, enabling Alpha immediately removes it and syncs counts
            viewModel.onEvent(ModulesUiEvent.ToggleStatusFilter(ModuleStatusFilter.DISABLED))
            assertEquals(
                listOf("com.xp.alpha", "com.xp.beta", "com.xp.gamma"),
                viewModel.uiState.value.visibleModules.map { it.packageName },
            )

            viewModel.onEvent(ModulesUiEvent.ToggleModuleEnabled("com.xp.alpha", enabled = true))
            advanceUntilIdle()
            assertEquals(1, viewModel.uiState.value.sourceEnabledCount)
            assertEquals(2, viewModel.uiState.value.sourceDisabledCount)
            assertEquals(
                listOf("com.xp.beta", "com.xp.gamma"),
                viewModel.uiState.value.visibleModules.map { it.packageName },
            )

            viewModel.onEvent(ModulesUiEvent.ToggleStatusFilter(ModuleStatusFilter.ENABLED))
            assertEquals(listOf("com.xp.alpha"), viewModel.uiState.value.visibleModules.map { it.packageName })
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
        val appA = TestFixtures.virtualApp(packageName = "com.guest.alpha", label = "Alpha", userId = 0)
        val appAClone = TestFixtures.virtualApp("com.guest.alpha", "Alpha", userId = 1, displayAlias = "Work")
        val appB = TestFixtures.virtualApp(packageName = "com.guest.beta", label = "Beta", userId = 0)
        val moduleController = FakeXposedModuleController(
            initialModules = listOf(mod),
            initialScopes = mapOf(
                mod.packageName to listOf(TestFixtures.moduleScope(mod.packageName, appA.packageName)),
            ),
        )
        val appController = FakeSandboxAppController(initialApps = listOf(appB, appAClone, appA))
        val viewModel =
            ModulesViewModel(moduleController, appController, FakeScopeRepository(moduleController), dispatchers)
        advanceUntilIdle()

        assertEquals(
            listOf("com.guest.alpha:0", "com.guest.alpha:1", "com.guest.beta:0"),
            viewModel.uiState.value.installedApps.map { it.instanceKey },
        )

        viewModel.onEvent(ModulesUiEvent.OpenScopeEditor(mod))
        advanceUntilIdle()
        assertEquals(setOf(ScopeTargetKey("com.guest.alpha", 0)), viewModel.uiState.value.scopeEditor?.selectedTargets)

        viewModel.onEvent(ModulesUiEvent.ToggleScopeTarget(ScopeTargetKey("com.guest.alpha", 1)))
        viewModel.onEvent(ModulesUiEvent.ToggleScopeTarget(ScopeTargetKey("com.guest.alpha", 0)))
        assertEquals(setOf(ScopeTargetKey("com.guest.alpha", 1)), viewModel.uiState.value.scopeEditor?.selectedTargets)

        viewModel.onEvent(ModulesUiEvent.ClearAllScopeTargets)
        assertTrue(viewModel.uiState.value.scopeEditor?.selectedTargets?.isEmpty() == true)

        viewModel.onEvent(ModulesUiEvent.SelectAllScopeTargets)
        viewModel.onEvent(ModulesUiEvent.ToggleScopeTarget(ScopeTargetKey("com.guest.alpha", 0)))
        viewModel.onEvent(ModulesUiEvent.SaveScopes)
        advanceUntilIdle()

        assertNull(viewModel.uiState.value.scopeEditor)
        assertEquals(2, viewModel.uiState.value.scopeCounts[mod.packageName])
        assertEquals(
            listOf("com.guest.alpha:1", "com.guest.beta:0"),
            moduleController.scopesFor(mod.packageName).map { "${it.targetPackageName}:${it.userId}" },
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
        viewModel.onEvent(ModulesUiEvent.ToggleScopeTarget(ScopeTargetKey(app.packageName, app.userId)))
        viewModel.onEvent(ModulesUiEvent.SaveScopes)
        advanceUntilIdle()

        assertNotNull(viewModel.uiState.value.scopeEditor)
        assertFalse(viewModel.uiState.value.scopeEditor!!.isSaving)
        assertEquals(saveError, viewModel.uiState.value.bannerError)

        viewModel.onEvent(ModulesUiEvent.DismissScopeEditor)
        assertNull(viewModel.uiState.value.scopeEditor)
    }

    @Test
    fun `filters modules by real-time search query`() = runTest(testDispatcher) {
        val hostMod = TestFixtures.xposedModule(
            "com.xp.bilihelper",
            "Bili Helper",
            source = ModuleSource.HOST_INSTALLED,
        )
        val localMod = TestFixtures.xposedModule(
            "com.modlab.sample.xposed",
            "Demo Hook",
            source = ModuleSource.LOCAL_IMPORTED,
        )
        val moduleController = FakeXposedModuleController(initialModules = listOf(hostMod, localMod))
        val viewModel =
            ModulesViewModel(
                moduleController,
                FakeSandboxAppController(),
                FakeScopeRepository(moduleController),
                dispatchers,
            )
        advanceUntilIdle()

        viewModel.onEvent(ModulesUiEvent.UpdateSearchQuery("bili"))
        assertTrue(viewModel.uiState.value.isSearchActive)
        assertEquals(listOf("com.xp.bilihelper"), viewModel.uiState.value.visibleHostModules.map { it.packageName })
        assertTrue(viewModel.uiState.value.visibleLocalModules.isEmpty())

        viewModel.onEvent(ModulesUiEvent.UpdateSearchQuery("sample.xposed"))
        assertEquals(
            listOf("com.modlab.sample.xposed"),
            viewModel.uiState.value.visibleLocalModules.map {
                it.packageName
            },
        )

        viewModel.onEvent(ModulesUiEvent.UpdateSearchQuery(""))
        assertFalse(viewModel.uiState.value.isSearchActive)
        assertEquals(1, viewModel.uiState.value.visibleHostModules.size)
        assertEquals(1, viewModel.uiState.value.visibleLocalModules.size)
    }

    @Test
    fun `filters scope editor targets by label alias and packageName`() = runTest(testDispatcher) {
        val localMod = TestFixtures.xposedModule(
            "com.modlab.sample.xposed",
            "Demo Hook",
            source = ModuleSource.LOCAL_IMPORTED,
        )
        val appA = TestFixtures.virtualApp("tv.danmaku.bili", "哔哩哔哩", userId = 0)
        val appAClone = TestFixtures.virtualApp("tv.danmaku.bili", "哔哩哔哩", userId = 1, displayAlias = "工作号")
        val appB = TestFixtures.virtualApp("com.modlab.sample.guest", "ModLab Guest Demo", userId = 0)
        val moduleController = FakeXposedModuleController(initialModules = listOf(localMod))
        val appController = FakeSandboxAppController(initialApps = listOf(appA, appAClone, appB))
        val viewModel =
            ModulesViewModel(moduleController, appController, FakeScopeRepository(moduleController), dispatchers)
        advanceUntilIdle()

        viewModel.onEvent(ModulesUiEvent.OpenScopeEditor(localMod))
        advanceUntilIdle()
        viewModel.onEvent(ModulesUiEvent.UpdateScopeSearchQuery("工作号"))
        val aliasMatches = viewModel.uiState.value.scopeEditor!!.filterApps(viewModel.uiState.value.installedApps)
        assertEquals(listOf("tv.danmaku.bili:1"), aliasMatches.map { it.instanceKey })

        viewModel.onEvent(ModulesUiEvent.UpdateScopeSearchQuery("guest"))
        val pkgMatches = viewModel.uiState.value.scopeEditor!!.filterApps(viewModel.uiState.value.installedApps)
        assertEquals(listOf("com.modlab.sample.guest:0"), pkgMatches.map { it.instanceKey })
    }

    @Test
    fun `applies recommended scopes matching imported sandbox apps`() = runTest(testDispatcher) {
        val hostMod = TestFixtures.xposedModule(
            "com.xp.helper",
            "Helper",
            source = ModuleSource.HOST_INSTALLED,
        ).copy(
            defaultScopes = listOf("tv.danmaku.bili", "com.unimported.app"),
            staticScope = true,
        )
        val appA = TestFixtures.virtualApp("tv.danmaku.bili", "哔哩哔哩", userId = 0)
        val appAClone = TestFixtures.virtualApp("tv.danmaku.bili", "哔哩哔哩", userId = 1)
        val appB = TestFixtures.virtualApp("com.modlab.sample.guest", "Guest Demo", userId = 0)
        val moduleController = FakeXposedModuleController(initialModules = listOf(hostMod))
        val appController = FakeSandboxAppController(initialApps = listOf(appA, appAClone, appB))
        val viewModel =
            ModulesViewModel(moduleController, appController, FakeScopeRepository(moduleController), dispatchers)
        advanceUntilIdle()

        viewModel.onEvent(ModulesUiEvent.OpenScopeEditor(hostMod))
        advanceUntilIdle()
        viewModel.onEvent(ModulesUiEvent.ApplyRecommendedScopes)

        assertEquals(
            setOf(ScopeTargetKey("tv.danmaku.bili", 0), ScopeTargetKey("tv.danmaku.bili", 1)),
            viewModel.uiState.value.scopeEditor!!.selectedTargets,
        )
    }

    @Test
    fun `imports host module into sandbox and exposes it in sandboxInstalledPackages`() = runTest(testDispatcher) {
        val hostMod = TestFixtures.xposedModule(
            "com.xp.modern",
            "Modern Module",
            source = ModuleSource.HOST_INSTALLED,
        ).copy(hasXposedServiceProvider = true)
        val moduleController = FakeXposedModuleController(initialModules = listOf(hostMod))
        val appController = FakeSandboxAppController(
            initialHostApps = listOf(
                com.modlab.sandbox.core.model.HostInstalledApp(
                    packageName = hostMod.packageName,
                    label = hostMod.name,
                    versionName = hostMod.versionName,
                    versionCode = 1L,
                    sourceApkPath = hostMod.apkPath,
                ),
            ),
        )
        val viewModel =
            ModulesViewModel(moduleController, appController, FakeScopeRepository(moduleController), dispatchers)
        advanceUntilIdle()
        assertFalse(hostMod.packageName in viewModel.uiState.value.sandboxInstalledPackages)

        viewModel.onEvent(ModulesUiEvent.ImportModuleToSandbox(hostMod))
        advanceUntilIdle()

        assertTrue(hostMod.packageName in viewModel.uiState.value.sandboxInstalledPackages)
        assertNotNull(viewModel.uiState.value.findSandboxApp(hostMod.packageName))
        assertInstanceOf(ModulesSnackbar.Info::class.java, viewModel.uiState.value.snackbar)
    }

    @Test
    fun `auto installs locally imported module with settings UI or XposedProvider into sandbox`() =
        runTest(testDispatcher) {
            val moduleController = FakeXposedModuleController(
                moduleImporter = { path ->
                    TestFixtures.xposedModule(
                        packageName = "com.modlab.sample.xposedmodule",
                        name = "ModLab Demo Module",
                        source = ModuleSource.LOCAL_IMPORTED,
                    ).copy(
                        apkPath = path,
                        settingsActivityClassName = "com.modlab.sample.xposedmodule.DemoSettingsActivity",
                        hasXposedServiceProvider = true,
                    )
                },
            )
            val appController = FakeSandboxAppController(
                apkInstaller = { _, userId ->
                    TestFixtures.virtualApp(
                        packageName = "com.modlab.sample.xposedmodule",
                        label = "ModLab Demo Module",
                        userId = userId,
                    )
                },
            )
            val viewModel =
                ModulesViewModel(moduleController, appController, FakeScopeRepository(moduleController), dispatchers)
            advanceUntilIdle()

            viewModel.onEvent(ModulesUiEvent.ImportLocalModulePath("/sandbox/modules/demo/base.apk"))
            advanceUntilIdle()

            assertTrue("com.modlab.sample.xposedmodule" in viewModel.uiState.value.sandboxInstalledPackages)
            assertNotNull(viewModel.uiState.value.findSandboxApp("com.modlab.sample.xposedmodule"))
        }

    @Test
    fun `skips auto sandbox install when imported module is already installed on host`() = runTest(testDispatcher) {
        val moduleController = FakeXposedModuleController(
            installedHostPackages = setOf("com.example.host.module"),
            moduleImporter = { path ->
                TestFixtures.xposedModule(
                    packageName = "com.example.host.module",
                    name = "Host Module",
                    source = ModuleSource.LOCAL_IMPORTED,
                ).copy(
                    apkPath = path,
                    settingsActivityClassName = "com.example.host.module.SettingsActivity",
                    hasXposedServiceProvider = true,
                )
            },
        )
        val appController = FakeSandboxAppController()
        val viewModel =
            ModulesViewModel(moduleController, appController, FakeScopeRepository(moduleController), dispatchers)
        advanceUntilIdle()

        viewModel.onEvent(ModulesUiEvent.ImportLocalModulePath("/sandbox/modules/hostmod/base.apk"))
        advanceUntilIdle()

        assertNotNull(viewModel.uiState.value.pendingDuplicateHostImport)
        assertFalse("com.example.host.module" in viewModel.uiState.value.sandboxInstalledPackages)

        viewModel.onEvent(ModulesUiEvent.ConfirmForceImportDuplicateLocalModule)
        advanceUntilIdle()

        assertFalse("com.example.host.module" in viewModel.uiState.value.sandboxInstalledPackages)
    }

    @Test
    fun `scope editor target list excludes known Xposed module packages and removeFromSandbox uninstalls copy`() =
        runTest(testDispatcher) {
            val hostMod = TestFixtures.xposedModule(
                "com.example.mod.manager",
                "Module Manager",
                source = ModuleSource.HOST_INSTALLED,
            )
            val guestApp = TestFixtures.virtualApp("com.example.guest", "Guest App", userId = 0)
            val staleModuleClone = TestFixtures.virtualApp("com.example.mod.manager", "Module Manager", userId = 0)
            val moduleController = FakeXposedModuleController(initialModules = listOf(hostMod))
            val appController = FakeSandboxAppController(initialApps = listOf(guestApp, staleModuleClone))
            val viewModel =
                ModulesViewModel(moduleController, appController, FakeScopeRepository(moduleController), dispatchers)
            advanceUntilIdle()

            assertEquals(listOf("com.example.guest"), viewModel.uiState.value.scopeTargetApps.map { it.packageName })

            viewModel.onEvent(ModulesUiEvent.OpenScopeEditor(hostMod))
            advanceUntilIdle()
            viewModel.onEvent(ModulesUiEvent.SelectAllScopeTargets)
            assertEquals(
                setOf(ScopeTargetKey("com.example.guest", 0)),
                viewModel.uiState.value.scopeEditor!!.selectedTargets,
            )

            viewModel.onEvent(ModulesUiEvent.RemoveModuleFromSandbox(hostMod))
            advanceUntilIdle()
            assertFalse("com.example.mod.manager" in viewModel.uiState.value.sandboxInstalledPackages)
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

    override fun observeAllScopesForModule(modulePackageName: String): Flow<AppResult<List<ModuleScope>>> =
        observeScopesForModule(modulePackageName, 0)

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
