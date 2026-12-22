package com.modlab.sandbox.feature.modules

import com.modlab.sandbox.core.data.repository.XposedModuleRepository
import com.modlab.sandbox.core.error.AppResult
import com.modlab.sandbox.core.model.HostInstalledApp
import com.modlab.sandbox.core.model.ModuleHostingMode
import com.modlab.sandbox.core.model.ModuleScope
import com.modlab.sandbox.core.model.ModuleSource
import com.modlab.sandbox.core.model.XposedModule
import com.modlab.sandbox.core.testing.FakeSandboxAppController
import com.modlab.sandbox.core.testing.FakeXposedModuleController
import com.modlab.sandbox.core.testing.TestDispatcherProvider
import com.modlab.sandbox.core.testing.TestFixtures
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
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
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ModulesCompatOptionsTest {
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
    fun `local module static Manifest routing skips pure hook and auto-hosts custom provider when absent on host`() =
        runTest(testDispatcher) {
            val moduleController = FakeXposedModuleController(
                moduleImporter = { path ->
                    if (path.contains("pure")) {
                        TestFixtures.xposedModule(
                            packageName = "com.example.pure.hook",
                            name = "Pure Hook",
                            source = ModuleSource.LOCAL_IMPORTED,
                        ).copy(apkPath = path)
                    } else {
                        TestFixtures.xposedModule(
                            packageName = "com.example.custom.provider.mod",
                            name = "Custom Provider Mod",
                            source = ModuleSource.LOCAL_IMPORTED,
                        ).copy(apkPath = path, hasCustomContentProvider = true)
                    }
                },
            )
            val appController = FakeSandboxAppController(
                apkInstaller = { path, uid ->
                    val pkg = if (path.contains("pure")) {
                        "com.example.pure.hook"
                    } else {
                        "com.example.custom.provider.mod"
                    }
                    TestFixtures.virtualApp(packageName = pkg, userId = uid)
                },
            )
            val viewModel = ModulesViewModel(
                moduleController,
                appController,
                StubModuleRepo(moduleController),
                dispatchers,
            )
            advanceUntilIdle()

            viewModel.onEvent(ModulesUiEvent.ImportLocalModulePath("/tmp/pure_hook.apk"))
            advanceUntilIdle()
            assertFalse("com.example.pure.hook" in viewModel.uiState.value.sandboxInstalledPackages)
            val pureMod = viewModel.uiState.value.modules.first { it.packageName == "com.example.pure.hook" }
            assertEquals(ModuleHostingMode.HOST_DIRECT, pureMod.hostingMode)

            viewModel.onEvent(ModulesUiEvent.ImportLocalModulePath("/tmp/custom_provider.apk"))
            advanceUntilIdle()
            assertTrue("com.example.custom.provider.mod" in viewModel.uiState.value.sandboxInstalledPackages)
            val hostedMod = viewModel.uiState.value.modules.first {
                it.packageName == "com.example.custom.provider.mod"
            }
            assertEquals(ModuleHostingMode.SANDBOX_SAME_UID, hostedMod.hostingMode)
        }

    @Test
    fun `toggling SANDBOX_SAME_UID deploys host module and toggling back to HOST_DIRECT cleans sandbox copy`() =
        runTest(testDispatcher) {
            val hostMod = TestFixtures.xposedModule(
                packageName = "com.example.host.compatmod",
                name = "Compat Mod",
                source = ModuleSource.HOST_INSTALLED,
            )
            val moduleController = FakeXposedModuleController(initialModules = listOf(hostMod))
            val appController = FakeSandboxAppController(
                initialHostApps = listOf(
                    HostInstalledApp(
                        packageName = hostMod.packageName,
                        label = hostMod.name,
                        versionName = hostMod.versionName,
                        versionCode = 1L,
                        sourceApkPath = hostMod.apkPath,
                        isSystemApp = false,
                    ),
                ),
            )
            val viewModel = ModulesViewModel(
                moduleController,
                appController,
                StubModuleRepo(moduleController),
                dispatchers,
            )
            advanceUntilIdle()

            viewModel.onEvent(ModulesUiEvent.SetSandboxSameUidHosting(hostMod, true))
            advanceUntilIdle()
            assertTrue("com.example.host.compatmod" in viewModel.uiState.value.sandboxInstalledPackages)
            val hosted = viewModel.uiState.value.modules.first { it.packageName == hostMod.packageName }
            assertEquals(ModuleHostingMode.SANDBOX_SAME_UID, hosted.hostingMode)

            viewModel.onEvent(ModulesUiEvent.SetSystemCapCompat(hosted, true))
            advanceUntilIdle()
            val withCap = viewModel.uiState.value.modules.first { it.packageName == hostMod.packageName }
            assertTrue(withCap.advertiseSystemCapCompat)

            viewModel.onEvent(ModulesUiEvent.SetSandboxSameUidHosting(withCap, false))
            advanceUntilIdle()
            assertFalse("com.example.host.compatmod" in viewModel.uiState.value.sandboxInstalledPackages)
            val reverted = viewModel.uiState.value.modules.first { it.packageName == hostMod.packageName }
            assertEquals(ModuleHostingMode.HOST_DIRECT, reverted.hostingMode)
            assertTrue(reverted.advertiseSystemCapCompat)
        }
}

private class StubModuleRepo(private val controller: FakeXposedModuleController) : XposedModuleRepository {
    override fun observeModules(): Flow<AppResult<List<XposedModule>>> =
        controller.observeModules().map { AppResult.Success(it) }

    override fun observeScopesForModule(modulePackageName: String, userId: Int): Flow<AppResult<List<ModuleScope>>> =
        flowOf(AppResult.Success(emptyList()))

    override fun observeAllScopesForModule(modulePackageName: String): Flow<AppResult<List<ModuleScope>>> =
        flowOf(AppResult.Success(emptyList()))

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
