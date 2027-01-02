package com.modlab.sandbox.feature.modules

import com.modlab.sandbox.core.data.repository.XposedModuleRepository
import com.modlab.sandbox.core.error.AppResult
import com.modlab.sandbox.core.error.EngineError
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
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

class ModulesImportGuardTest {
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
    fun `importing non-Xposed APK or unsupported API shows friendly dialog without bannerError`() =
        runTest(testDispatcher) {
            val moduleController = FakeXposedModuleController()
            val viewModel = ModulesViewModel(
                moduleController,
                FakeSandboxAppController(),
                GuardTestModuleRepository(moduleController),
                dispatchers,
            )
            advanceUntilIdle()

            moduleController.setOperationError(
                XposedModuleOperation.IMPORT_LOCAL,
                EngineError.Xposed("com.example.normal", "ENG_XP_MISSING_MODULE_PROP", "missing module.prop"),
            )
            viewModel.onEvent(ModulesUiEvent.ImportLocalModulePath("/cache/normal.apk"))
            advanceUntilIdle()

            assertNull(viewModel.uiState.value.bannerError)
            val missingDialog = viewModel.uiState.value.importErrorDialog
            assertNotNull(missingDialog)
            assertEquals("ENG_XP_MISSING_MODULE_PROP", missingDialog?.errorCode)
            assertTrue(missingDialog?.message?.contains("不是有效的 Xposed 模块") == true)
            viewModel.onEvent(ModulesUiEvent.DismissImportErrorDialog)
            assertNull(viewModel.uiState.value.importErrorDialog)

            moduleController.setOperationError(
                XposedModuleOperation.IMPORT_LOCAL,
                EngineError.Xposed("com.example.api100", "ENG_XP_UNSUPPORTED_API", "API 100 unsupported"),
            )
            viewModel.onEvent(ModulesUiEvent.ImportLocalModulePath("/cache/api100.apk"))
            advanceUntilIdle()

            assertNull(viewModel.uiState.value.bannerError)
            val apiDialog = viewModel.uiState.value.importErrorDialog
            assertEquals("ENG_XP_UNSUPPORTED_API", apiDialog?.errorCode)
            assertTrue(apiDialog?.message?.contains("不支持纯 API 100 模块") == true)
        }

    @Test
    fun `re-importing host-installed module opens duplicate guard and redirects to compat sheet`() =
        runTest(testDispatcher) {
            val hostPkg = "com.example.host.module"
            val hostMod = TestFixtures.xposedModule(
                packageName = hostPkg,
                name = "Host Module",
                source = ModuleSource.HOST_INSTALLED,
                isEnabled = true,
            )
            val moduleController = FakeXposedModuleController(
                initialModules = listOf(hostMod),
                installedHostPackages = setOf(hostPkg),
                moduleImporter = { path ->
                    TestFixtures.xposedModule(hostPkg, "Host Module", source = ModuleSource.LOCAL_IMPORTED)
                        .copy(apkPath = path)
                },
            )
            val viewModel = ModulesViewModel(
                moduleController,
                FakeSandboxAppController(),
                GuardTestModuleRepository(moduleController),
                dispatchers,
            )
            advanceUntilIdle()

            viewModel.onEvent(ModulesUiEvent.ImportLocalModulePath("/cache/host_copy.apk"))
            advanceUntilIdle()

            assertNotNull(viewModel.uiState.value.pendingDuplicateHostImport)
            assertEquals(ModuleSource.HOST_INSTALLED, viewModel.uiState.value.modules.single().source)

            viewModel.onEvent(ModulesUiEvent.OpenCompatForDuplicateHostImport)
            advanceUntilIdle()

            assertNull(viewModel.uiState.value.pendingDuplicateHostImport)
            assertEquals(hostPkg, viewModel.uiState.value.compatSheetModulePackage)
            assertEquals(ModuleSource.HOST_INSTALLED, viewModel.uiState.value.modules.single().source)

            // Confirming force import overwrites only when explicitly chosen
            viewModel.onEvent(ModulesUiEvent.ImportLocalModulePath("/cache/host_copy.apk"))
            advanceUntilIdle()
            assertNotNull(viewModel.uiState.value.pendingDuplicateHostImport)
            viewModel.onEvent(ModulesUiEvent.ConfirmForceImportDuplicateLocalModule)
            advanceUntilIdle()
            assertNull(viewModel.uiState.value.pendingDuplicateHostImport)
            assertEquals(ModuleSource.LOCAL_IMPORTED, viewModel.uiState.value.modules.single().source)
        }
}

private class GuardTestModuleRepository(private val controller: FakeXposedModuleController) : XposedModuleRepository {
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
