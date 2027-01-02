package com.modlab.sandbox.feature.modules

import com.modlab.sandbox.core.data.repository.XposedModuleRepository
import com.modlab.sandbox.core.error.AppResult
import com.modlab.sandbox.core.error.EngineError
import com.modlab.sandbox.core.model.ModuleHostingMode
import com.modlab.sandbox.core.model.ModuleScope
import com.modlab.sandbox.core.model.ModuleSource
import com.modlab.sandbox.core.model.VirtualApp
import com.modlab.sandbox.core.model.XposedModule
import com.modlab.sandbox.core.testing.FakeSandboxAppController
import com.modlab.sandbox.core.testing.FakeXposedModuleController
import com.modlab.sandbox.core.testing.TestDispatcherProvider
import com.modlab.sandbox.core.testing.TestFixtures
import com.modlab.sandbox.core.testing.XposedModuleOperation
import com.modlab.sandbox.engine.api.ModuleVersionChangeKind
import com.modlab.sandbox.engine.api.SandboxAppController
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
            assertTrue(viewModel.uiState.value.importErrorDialog?.message?.contains("不是有效的 Xposed 模块") == true)
            viewModel.onEvent(ModulesUiEvent.DismissImportErrorDialog)

            moduleController.setOperationError(
                XposedModuleOperation.IMPORT_LOCAL,
                EngineError.Xposed("com.example.api100", "ENG_XP_UNSUPPORTED_API", "API 100 unsupported"),
            )
            viewModel.onEvent(ModulesUiEvent.ImportLocalModulePath("/cache/api100.apk"))
            advanceUntilIdle()
            assertNull(viewModel.uiState.value.bannerError)
            assertTrue(viewModel.uiState.value.importErrorDialog?.message?.contains("不支持纯 API 100 模块") == true)
        }

    @Test
    fun `case A host direct duplicate opens compat sheet and refreshes first when missing from list`() =
        runTest(testDispatcher) {
            val hostPkg = "com.example.host.module"
            val hostMod = TestFixtures.xposedModule(hostPkg, "Host Mod", source = ModuleSource.HOST_INSTALLED)
                .copy(apkPath = "/data/app/host_v1.apk", versionName = "1.0.0")
            val moduleController = FakeXposedModuleController(
                initialModules = emptyList(),
                initialHostModules = listOf(hostMod),
                installedHostPackages = setOf(hostPkg),
                moduleImporter = { path ->
                    hostMod.copy(source = ModuleSource.LOCAL_IMPORTED, apkPath = path, versionName = "1.2.0")
                },
            ).apply {
                setApkVersionCode("/data/app/host_v1.apk", 10L)
                setApkVersionCode("/cache/host_v2.apk", 12L)
            }
            val viewModel = ModulesViewModel(
                moduleController,
                FakeSandboxAppController(),
                GuardTestModuleRepository(moduleController),
                dispatchers,
            )
            advanceUntilIdle()

            viewModel.onEvent(ModulesUiEvent.ImportLocalModulePath("/cache/host_v2.apk"))
            advanceUntilIdle()
            val pending = viewModel.uiState.value.pendingLocalModuleImport
            assertEquals(LocalModuleImportPromptKind.HOST_DIRECT_DUPLICATE, pending?.kind)

            viewModel.onEvent(ModulesUiEvent.OpenCompatForPendingLocalModuleImport)
            advanceUntilIdle()
            assertNull(viewModel.uiState.value.pendingLocalModuleImport)
            assertTrue(XposedModuleOperation.REFRESH_HOST in moduleController.recordedOperations)
            assertEquals(hostPkg, viewModel.uiState.value.compatSheetModulePackage)
        }

    @Test
    fun `case B1 same version hosted module prompts already hosted without forcing update`() = runTest(testDispatcher) {
        val pkg = "com.example.hosted.same"
        val hosted = TestFixtures.xposedModule(pkg, "Hosted Mod", source = ModuleSource.HOST_INSTALLED)
            .copy(
                apkPath = "/data/app/mod_v1.apk",
                versionName = "1.0.0",
                hostingMode = ModuleHostingMode.SANDBOX_SAME_UID,
            )
        val moduleController = FakeXposedModuleController(
            initialModules = listOf(hosted),
            installedHostPackages = setOf(pkg),
            moduleImporter = { path -> hosted.copy(source = ModuleSource.LOCAL_IMPORTED, apkPath = path) },
        ).apply {
            setApkVersionCode("/data/app/mod_v1.apk", 100L)
            setApkVersionCode("/cache/mod_v1_copy.apk", 100L)
        }
        val appController = TrackingSandboxAppController(FakeSandboxAppController())
        val viewModel =
            ModulesViewModel(moduleController, appController, GuardTestModuleRepository(moduleController), dispatchers)
        advanceUntilIdle()

        viewModel.onEvent(ModulesUiEvent.ImportLocalModulePath("/cache/mod_v1_copy.apk"))
        advanceUntilIdle()
        assertEquals(
            LocalModuleImportPromptKind.HOST_SAME_UID_SAME_VERSION,
            viewModel.uiState.value.pendingLocalModuleImport?.kind,
        )
        viewModel.onEvent(ModulesUiEvent.OpenCompatForPendingLocalModuleImport)
        advanceUntilIdle()
        assertEquals(pkg, viewModel.uiState.value.compatSheetModulePackage)
        assertTrue(appController.updatedApkPaths.isEmpty())
    }

    @Test
    fun `case B2 different version hosted module converts to local and forces hosted copy sync`() =
        runTest(testDispatcher) {
            val pkg = "com.example.hosted.upd"
            val hosted = TestFixtures.xposedModule(pkg, "Hosted Mod", source = ModuleSource.HOST_INSTALLED).copy(
                apkPath = "/data/app/mod_v1.apk",
                versionName = "1.0.0",
                hostingMode = ModuleHostingMode.SANDBOX_SAME_UID,
                isEnabled = true,
            )
            val moduleController = FakeXposedModuleController(
                initialModules = listOf(hosted),
                installedHostPackages = setOf(pkg),
                moduleImporter = { path ->
                    hosted.copy(source = ModuleSource.LOCAL_IMPORTED, apkPath = path, versionName = "2.0.0")
                },
            ).apply {
                setApkVersionCode("/data/app/mod_v1.apk", 100L)
                setApkVersionCode("/cache/mod_v2.apk", 200L)
            }
            val appController = TrackingSandboxAppController(FakeSandboxAppController())
            val viewModel =
                ModulesViewModel(
                    moduleController,
                    appController,
                    GuardTestModuleRepository(moduleController),
                    dispatchers,
                )
            advanceUntilIdle()

            viewModel.onEvent(ModulesUiEvent.ImportLocalModulePath("/cache/mod_v2.apk"))
            advanceUntilIdle()
            val pending = viewModel.uiState.value.pendingLocalModuleImport
            assertEquals(LocalModuleImportPromptKind.HOST_SAME_UID_UPDATE, pending?.kind)
            assertEquals(ModuleVersionChangeKind.UPGRADE, pending?.preview?.versionChangeKind)

            viewModel.onEvent(ModulesUiEvent.ConfirmPendingLocalModuleImport)
            advanceUntilIdle()
            assertEquals(listOf("/cache/mod_v2.apk"), appController.updatedApkPaths)
            assertEquals(ModuleSource.LOCAL_IMPORTED, viewModel.uiState.value.modules.single().source)
        }

    @Test
    fun `case C existing local module upgrade syncs hosted copy`() = runTest(testDispatcher) {
        val pkg = "com.example.local.upd"
        val local = TestFixtures.xposedModule(pkg, "Local Mod", source = ModuleSource.LOCAL_IMPORTED).copy(
            apkPath = "/sandbox/modules/v2.apk",
            versionName = "2.0.0",
            hostingMode = ModuleHostingMode.SANDBOX_SAME_UID,
            isEnabled = true,
        )
        val moduleController = FakeXposedModuleController(
            initialModules = listOf(local),
            moduleImporter = { path -> local.copy(apkPath = path, versionName = "3.0.0") },
        ).apply {
            setApkVersionCode("/sandbox/modules/v2.apk", 200L)
            setApkVersionCode("/cache/v3.apk", 300L)
        }
        val appController = TrackingSandboxAppController(FakeSandboxAppController())
        val viewModel =
            ModulesViewModel(moduleController, appController, GuardTestModuleRepository(moduleController), dispatchers)
        advanceUntilIdle()

        viewModel.onEvent(ModulesUiEvent.ImportLocalModulePath("/cache/v3.apk"))
        advanceUntilIdle()
        assertEquals(LocalModuleImportPromptKind.LOCAL_UPDATE, viewModel.uiState.value.pendingLocalModuleImport?.kind)
        assertEquals(
            ModuleVersionChangeKind.UPGRADE,
            viewModel.uiState.value.pendingLocalModuleImport?.preview?.versionChangeKind,
        )
        viewModel.onEvent(ModulesUiEvent.ConfirmPendingLocalModuleImport)
        advanceUntilIdle()
        assertEquals(listOf("/cache/v3.apk"), appController.updatedApkPaths)
    }

    @Test
    fun `case C existing local module classifies downgrade and same-version overwrite`() = runTest(testDispatcher) {
        val pkg = "com.example.local.ver"
        val local = TestFixtures.xposedModule(pkg, "Local Mod", source = ModuleSource.LOCAL_IMPORTED).copy(
            apkPath = "/sandbox/modules/v2.apk",
            versionName = "2.0.0",
        )
        val versionMap = mapOf(
            "/sandbox/modules/v2.apk" to (200L to "2.0.0"),
            "/cache/v1.apk" to (100L to "1.0.0"),
            "/cache/v2_same.apk" to (200L to "2.0.0"),
        )
        val moduleController = FakeXposedModuleController(
            initialModules = listOf(local),
            moduleImporter = { path -> local.copy(apkPath = path, versionName = versionMap.getValue(path).second) },
        ).apply {
            versionMap.forEach { (path, pair) -> setApkVersionCode(path, pair.first) }
        }
        val viewModel = ModulesViewModel(
            moduleController,
            FakeSandboxAppController(),
            GuardTestModuleRepository(moduleController),
            dispatchers,
        )
        advanceUntilIdle()

        viewModel.onEvent(ModulesUiEvent.ImportLocalModulePath("/cache/v1.apk"))
        advanceUntilIdle()
        assertEquals(
            ModuleVersionChangeKind.DOWNGRADE,
            viewModel.uiState.value.pendingLocalModuleImport?.preview?.versionChangeKind,
        )
        viewModel.onEvent(ModulesUiEvent.DismissPendingLocalModuleImport)

        viewModel.onEvent(ModulesUiEvent.ImportLocalModulePath("/cache/v2_same.apk"))
        advanceUntilIdle()
        assertEquals(
            ModuleVersionChangeKind.SAME_VERSION,
            viewModel.uiState.value.pendingLocalModuleImport?.preview?.versionChangeKind,
        )
    }

    @Test
    fun `case D brand new pure local module imports directly without confirmation dialog`() = runTest(testDispatcher) {
        val moduleController = FakeXposedModuleController()
        val viewModel = ModulesViewModel(
            moduleController,
            FakeSandboxAppController(),
            GuardTestModuleRepository(moduleController),
            dispatchers,
        )
        advanceUntilIdle()

        viewModel.onEvent(ModulesUiEvent.ImportLocalModulePath("/cache/fresh_hook.apk"))
        advanceUntilIdle()
        assertNull(viewModel.uiState.value.pendingLocalModuleImport)
        assertNotNull(viewModel.uiState.value.modules.singleOrNull())
        assertEquals(1, viewModel.uiState.value.localModules.size)
    }
}

private class TrackingSandboxAppController(private val delegate: FakeSandboxAppController) :
    SandboxAppController by delegate {
    val updatedApkPaths = mutableListOf<String>()

    override suspend fun installOrUpdateFromApkPaths(
        apkPath: String,
        userId: Int,
        explicitSplitPaths: List<String>,
    ): AppResult<VirtualApp> {
        updatedApkPaths += apkPath
        return AppResult.Success(VirtualApp("com.example.synced", "Synced", "2.0.0", 200L, userId = userId))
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
