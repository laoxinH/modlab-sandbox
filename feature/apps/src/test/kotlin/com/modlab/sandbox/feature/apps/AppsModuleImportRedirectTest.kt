package com.modlab.sandbox.feature.apps

import com.modlab.sandbox.core.error.AppResult
import com.modlab.sandbox.core.model.ApkSignatureStatus
import com.modlab.sandbox.core.model.ModuleSource
import com.modlab.sandbox.core.model.SandboxApkPreview
import com.modlab.sandbox.core.model.VirtualApp
import com.modlab.sandbox.core.testing.FakeSandboxAppController
import com.modlab.sandbox.core.testing.FakeXposedModuleController
import com.modlab.sandbox.core.testing.TestDispatcherProvider
import com.modlab.sandbox.core.testing.TestFixtures
import com.modlab.sandbox.engine.api.SandboxAppController
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

class AppsModuleImportRedirectTest {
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
    fun `importing known Xposed module APK shows recognized redirect dialog and does not install`() =
        runTest(testDispatcher) {
            val modulePkg = "com.example.xposed.manager"
            val preview = SandboxApkPreview(
                packageName = modulePkg,
                label = "Example Module Manager",
                versionName = "2.1.0",
                versionCode = 210L,
                sourceApkPath = "/cache/example_mod.apk",
                signatureStatus = ApkSignatureStatus.UNKNOWN,
            )
            val appController = PreviewOnlyAppController(preview)
            val moduleController = FakeXposedModuleController(
                initialModules = listOf(
                    TestFixtures.xposedModule(
                        modulePkg,
                        "Example Module Manager",
                        source = ModuleSource.HOST_INSTALLED,
                    ),
                ),
            )
            val viewModel = AppsViewModel(
                sandboxAppController = appController,
                userPreferencesRepository = FakeAppsPreferencesRepository(),
                appStealthPolicyRepository = null,
                dispatchers = dispatchers,
                modulePackagesFlow = moduleController.observeModules().map { list ->
                    list.mapTo(linkedSetOf()) { it.packageName }
                },
            )
            advanceUntilIdle()

            viewModel.onEvent(AppsUiEvent.ImportApkPath("/cache/example_mod.apk"))
            advanceUntilIdle()

            assertFalse(appController.installCalled)
            assertFalse(viewModel.uiState.value.isImporting)
            val redirect = viewModel.uiState.value.pendingModuleRedirect
            assertNotNull(redirect)
            assertEquals(modulePkg, redirect?.packageName)
            assertEquals(true, redirect?.alreadyRecognizedInModules)
            assertTrue(viewModel.uiState.value.apps.isEmpty())

            viewModel.onEvent(AppsUiEvent.DismissModuleRedirect)
            assertNull(viewModel.uiState.value.pendingModuleRedirect)
        }

    @Test
    fun `importing offline unimported Xposed module APK shows offline redirect dialog and does not install`() =
        runTest(testDispatcher) {
            val preview = SandboxApkPreview(
                packageName = "com.example.offline.xposed",
                label = "Offline Hook",
                versionName = "1.0.0",
                versionCode = 1L,
                sourceApkPath = "/cache/offline_hook.apk",
                isXposedModule = true,
            )
            val appController = PreviewOnlyAppController(preview)
            val viewModel = AppsViewModel(
                sandboxAppController = appController,
                userPreferencesRepository = FakeAppsPreferencesRepository(),
                appStealthPolicyRepository = null,
                dispatchers = dispatchers,
                modulePackagesFlow = emptyFlow(),
            )
            advanceUntilIdle()

            viewModel.onEvent(AppsUiEvent.ImportApkPath("/cache/offline_hook.apk"))
            advanceUntilIdle()

            assertFalse(appController.installCalled)
            val redirect = viewModel.uiState.value.pendingModuleRedirect
            assertNotNull(redirect)
            assertEquals("com.example.offline.xposed", redirect?.packageName)
            assertEquals(false, redirect?.alreadyRecognizedInModules)

            viewModel.onEvent(AppsUiEvent.DismissModuleRedirect)
            assertNull(viewModel.uiState.value.pendingModuleRedirect)
        }

    @Test
    fun `importing known Xposed module APK with existing hosted copy still redirects and skips manual update`() =
        runTest(testDispatcher) {
            val modulePkg = "com.example.xposed.hosted"
            val existingHosted = TestFixtures.virtualApp(
                packageName = modulePkg,
                label = "Hosted Module",
                versionName = "1.0.0",
                versionCode = 100L,
            )
            val preview = SandboxApkPreview(
                packageName = modulePkg,
                label = "Hosted Module",
                versionName = "2.0.0",
                versionCode = 200L,
                sourceApkPath = "/cache/hosted_mod_v2.apk",
                signatureStatus = ApkSignatureStatus.MATCHED,
                isXposedModule = true,
            )
            val appController = PreviewOnlyAppController(
                preview = preview,
                delegate = FakeSandboxAppController(initialApps = listOf(existingHosted)),
            )
            val moduleController = FakeXposedModuleController(
                initialModules = listOf(
                    TestFixtures.xposedModule(
                        modulePkg,
                        "Hosted Module",
                        source = ModuleSource.HOST_INSTALLED,
                    ),
                ),
            )
            val viewModel = AppsViewModel(
                sandboxAppController = appController,
                userPreferencesRepository = FakeAppsPreferencesRepository(),
                appStealthPolicyRepository = null,
                dispatchers = dispatchers,
                modulePackagesFlow = moduleController.observeModules().map { list ->
                    list.mapTo(linkedSetOf()) { it.packageName }
                },
            )
            advanceUntilIdle()

            viewModel.onEvent(AppsUiEvent.ImportApkPath("/cache/hosted_mod_v2.apk"))
            advanceUntilIdle()

            assertFalse(appController.installCalled)
            assertNull(viewModel.uiState.value.pendingManualUpdate)
            val redirect = viewModel.uiState.value.pendingModuleRedirect
            assertNotNull(redirect)
            assertEquals(modulePkg, redirect?.packageName)
            assertEquals(true, redirect?.alreadyRecognizedInModules)
        }
}

private class PreviewOnlyAppController(
    private val preview: SandboxApkPreview,
    private val delegate: FakeSandboxAppController = FakeSandboxAppController(),
) : SandboxAppController by delegate {
    var installCalled = false

    override suspend fun inspectApkForInstall(
        apkPath: String,
        userId: Int,
        explicitSplitPaths: List<String>,
    ): AppResult<SandboxApkPreview> = AppResult.Success(preview)

    override suspend fun installFromApkPath(apkPath: String, userId: Int): AppResult<VirtualApp> {
        installCalled = true
        return delegate.installFromApkPath(apkPath, userId)
    }
}
