package com.modlab.sandbox.feature.apps

import app.cash.turbine.test
import com.modlab.sandbox.core.error.AppError
import com.modlab.sandbox.core.error.EngineError
import com.modlab.sandbox.core.model.IconBadgePolicy
import com.modlab.sandbox.core.model.IconBadgePosition
import com.modlab.sandbox.core.testing.FakeSandboxAppController
import com.modlab.sandbox.core.testing.SandboxAppOperation
import com.modlab.sandbox.core.testing.TestDispatcherProvider
import com.modlab.sandbox.core.testing.TestFixtures
import com.modlab.sandbox.engine.api.SandboxAppController
import kotlinx.coroutines.Dispatchers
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
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

class AppsViewModelTest {
    private val testDispatcher = StandardTestDispatcher()
    private val dispatchers = TestDispatcherProvider(testDispatcher)
    private lateinit var preferencesRepository: FakeAppsPreferencesRepository

    @BeforeEach
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
        preferencesRepository = FakeAppsPreferencesRepository()
    }

    @AfterEach
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun createViewModel(controller: SandboxAppController = FakeSandboxAppController()): AppsViewModel =
        AppsViewModel(controller, preferencesRepository, dispatchers)

    @Test
    fun `emits empty non-loading state when no sandbox apps are installed`() = runTest(testDispatcher) {
        val viewModel = createViewModel()

        viewModel.uiState.test {
            val initial = awaitItem()
            assertTrue(initial.isLoading)

            val loaded = awaitItem()
            assertFalse(loaded.isLoading)
            assertTrue(loaded.apps.isEmpty())
            assertTrue(loaded.filteredApps.isEmpty())
            assertNull(loaded.bannerError)
            assertNull(loaded.snackbar)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `sorts running apps first and filters by running and stopped states`() = runTest(testDispatcher) {
        val stoppedBeta = TestFixtures.virtualApp(packageName = "com.b", label = "Beta", isRunning = false)
        val runningAlpha = TestFixtures.virtualApp(packageName = "com.a", label = "Alpha", isRunning = true)
        val stoppedAlpha = TestFixtures.virtualApp(packageName = "com.c", label = "AA Stopped", isRunning = false)
        val controller = FakeSandboxAppController(initialApps = listOf(stoppedBeta, runningAlpha, stoppedAlpha))
        val viewModel = createViewModel(controller)

        advanceUntilIdle()
        assertEquals(listOf("com.a", "com.c", "com.b"), viewModel.uiState.value.apps.map { it.packageName })
        assertEquals(1, viewModel.uiState.value.runningCount)
        assertEquals(2, viewModel.uiState.value.stoppedCount)

        viewModel.onEvent(AppsUiEvent.SelectFilter(AppFilter.RUNNING))
        assertEquals(listOf("com.a"), viewModel.uiState.value.filteredApps.map { it.packageName })

        viewModel.onEvent(AppsUiEvent.SelectFilter(AppFilter.STOPPED))
        assertEquals(listOf("com.c", "com.b"), viewModel.uiState.value.filteredApps.map { it.packageName })

        viewModel.onEvent(AppsUiEvent.SelectFilter(AppFilter.ALL))
        assertEquals(3, viewModel.uiState.value.filteredApps.size)
    }

    @Test
    fun `imports APK successfully and emits info snackbar`() = runTest(testDispatcher) {
        val viewModel = createViewModel()
        advanceUntilIdle()

        viewModel.uiState.test {
            awaitItem()
            viewModel.onEvent(AppsUiEvent.ImportApkPath("/cache/staged/DemoGuest.apk"))
            advanceUntilIdle()

            val latest = expectMostRecentItem()
            assertFalse(latest.isImporting)
            assertEquals(1, latest.apps.size)
            assertEquals("com.example.demoguest", latest.apps.single().packageName)
            val snackbar = assertInstanceOf(AppsSnackbar.Info::class.java, latest.snackbar)
            assertTrue(snackbar.message.contains("DemoGuest"))
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `maps recoverable package and storage errors to snackbar without triggering banner`() =
        runTest(testDispatcher) {
            val controller = FakeSandboxAppController()
            val viewModel = createViewModel(controller)
            advanceUntilIdle()

            viewModel.onEvent(AppsUiEvent.ImportApkPath(" "))
            advanceUntilIdle()
            val validationSnack = assertInstanceOf(
                AppsSnackbar.RecoverableError::class.java,
                viewModel.uiState.value.snackbar,
            )
            assertInstanceOf(AppError.Validation::class.java, validationSnack.error)
            assertNull(viewModel.uiState.value.bannerError)

            viewModel.onEvent(AppsUiEvent.DismissSnackbar)
            assertNull(viewModel.uiState.value.snackbar)

            val packageError = EngineError.Package(
                packageName = "com.broken.apk",
                code = "ENG_PKG_ABI_001",
                message = "Unsupported 32-bit APK",
            )
            controller.failNextOperation(packageError)
            viewModel.onEvent(AppsUiEvent.ImportApkPath("/cache/broken.apk"))
            advanceUntilIdle()

            val pkgSnack = assertInstanceOf(
                AppsSnackbar.RecoverableError::class.java,
                viewModel.uiState.value.snackbar,
            )
            assertEquals(packageError, pkgSnack.error)
            assertNull(viewModel.uiState.value.bannerError)

            val safError = TestFixtures.storageError(location = "content://apk/1", message = "SAF unreadable")
            viewModel.onEvent(AppsUiEvent.ImportFailed(safError))
            val safSnack = assertInstanceOf(
                AppsSnackbar.RecoverableError::class.java,
                viewModel.uiState.value.snackbar,
            )
            assertEquals(safError, safSnack.error)
        }

    @Test
    fun `launches and force stops installed app updating running state`() = runTest(testDispatcher) {
        val app = TestFixtures.virtualApp(packageName = "com.example.guest", isRunning = false)
        val controller = FakeSandboxAppController(initialApps = listOf(app))
        val viewModel = createViewModel(controller)
        advanceUntilIdle()

        viewModel.onEvent(AppsUiEvent.LaunchApp(app.packageName))
        advanceUntilIdle()
        assertTrue(viewModel.uiState.value.apps.single().isRunning)
        assertTrue(viewModel.uiState.value.busyInstances.isEmpty())
        assertInstanceOf(AppsSnackbar.Info::class.java, viewModel.uiState.value.snackbar)

        viewModel.onEvent(AppsUiEvent.ForceStopApp(app.packageName))
        advanceUntilIdle()
        assertFalse(viewModel.uiState.value.apps.single().isRunning)
        assertTrue(viewModel.uiState.value.busyInstances.isEmpty())
    }

    @Test
    fun `handles uninstall confirmation and cancellation flows`() = runTest(testDispatcher) {
        val app = TestFixtures.virtualApp(packageName = "com.example.guest", label = "Guest")
        val controller = FakeSandboxAppController(initialApps = listOf(app))
        val viewModel = createViewModel(controller)
        advanceUntilIdle()

        viewModel.onEvent(AppsUiEvent.RequestUninstall(app))
        assertEquals(app, viewModel.uiState.value.pendingUninstallApp)

        viewModel.onEvent(AppsUiEvent.CancelUninstall)
        assertNull(viewModel.uiState.value.pendingUninstallApp)
        assertEquals(1, viewModel.uiState.value.apps.size)

        viewModel.onEvent(AppsUiEvent.RequestUninstall(app))
        viewModel.onEvent(AppsUiEvent.ConfirmUninstall)
        advanceUntilIdle()

        assertNull(viewModel.uiState.value.pendingUninstallApp)
        assertTrue(viewModel.uiState.value.apps.isEmpty())
        val snackbar = assertInstanceOf(AppsSnackbar.Info::class.java, viewModel.uiState.value.snackbar)
        assertTrue(snackbar.message.contains("Guest"))
    }

    @Test
    fun `maps severe engine errors to persistent banner and supports dismissal`() = runTest(testDispatcher) {
        val app = TestFixtures.virtualApp(packageName = "com.example.guest")
        val controller = FakeSandboxAppController(initialApps = listOf(app))
        val viewModel = createViewModel(controller)
        advanceUntilIdle()

        val binderError = TestFixtures.binderError(message = "AMS proxy detached")
        controller.setOperationError(SandboxAppOperation.LAUNCH, binderError)
        viewModel.onEvent(AppsUiEvent.LaunchApp(app.packageName))
        advanceUntilIdle()

        assertEquals(binderError, viewModel.uiState.value.bannerError)

        viewModel.onEvent(AppsUiEvent.DismissErrorBanner)
        assertNull(viewModel.uiState.value.bannerError)

        val processError = EngineError.Process(
            slotIndex = null,
            packageName = app.packageName,
            code = "ENG_PROC_SLOTS_FULL",
            message = "All 16 slots are occupied",
        )
        controller.setOperationError(SandboxAppOperation.LAUNCH, processError)
        viewModel.onEvent(AppsUiEvent.LaunchApp(app.packageName))
        advanceUntilIdle()

        assertEquals(processError, viewModel.uiState.value.bannerError)
    }

    @Test
    fun `catches upstream flow exception into unexpected recoverable error`() = runTest(testDispatcher) {
        val viewModel = createViewModel(FailingObserveAppsController())
        advanceUntilIdle()

        assertFalse(viewModel.uiState.value.isLoading)
        val errorSnack = assertInstanceOf(
            AppsSnackbar.RecoverableError::class.java,
            viewModel.uiState.value.snackbar,
        )
        assertInstanceOf(AppError.Unexpected::class.java, errorSnack.error)
        assertEquals(AppsViewModel.CODE_OBSERVE_APPS_FAILED, errorSnack.error.code)
    }

    @Test
    fun `host app picker loads, searches, toggles system apps, and imports host package`() = runTest(testDispatcher) {
        val controller = FakeSandboxAppController(initialHostApps = sampleHostApps())
        val viewModel = createViewModel(controller)
        advanceUntilIdle()

        viewModel.onEvent(AppsUiEvent.OpenImportSourceChooser)
        assertTrue(viewModel.uiState.value.isImportSourceSheetOpen)

        viewModel.onEvent(AppsUiEvent.OpenHostAppPicker)
        advanceUntilIdle()
        assertFalse(viewModel.uiState.value.isImportSourceSheetOpen)
        assertTrue(viewModel.uiState.value.hostPicker.isOpen)
        assertEquals(2, viewModel.uiState.value.hostPicker.filteredApps.size)

        viewModel.onEvent(AppsUiEvent.UpdateHostSearchQuery("zarchiver"))
        assertEquals(
            listOf("ru.zdevs.zarchiver.pro"),
            viewModel.uiState.value.hostPicker.filteredApps.map { it.packageName },
        )

        viewModel.onEvent(AppsUiEvent.UpdateHostSearchQuery(""))
        viewModel.onEvent(AppsUiEvent.ToggleIncludeSystemApps(true))
        advanceUntilIdle()
        assertEquals(3, viewModel.uiState.value.hostPicker.apps.size)

        viewModel.onEvent(AppsUiEvent.ImportHostPackage("ru.zdevs.zarchiver.pro"))
        advanceUntilIdle()
        assertEquals(1, viewModel.uiState.value.apps.size)
        assertTrue(
            viewModel.uiState.value.hostPicker.apps
                .first { it.packageName == "ru.zdevs.zarchiver.pro" }
                .isAlreadyInSandbox,
        )
        val snackbar = assertInstanceOf(AppsSnackbar.Info::class.java, viewModel.uiState.value.snackbar)
        assertTrue(snackbar.message.contains("ZArchiver Pro"))
    }

    @Test
    fun `host app picker surfaces scan and host package import failures cleanly`() = runTest(testDispatcher) {
        val controller = FakeSandboxAppController()
        val viewModel = createViewModel(controller)
        advanceUntilIdle()

        val scanError = EngineError.Package(
            packageName = "com.modlab.sandbox",
            code = "ENG_PKG_HOST_SCAN",
            message = "PackageManager query blocked",
        )
        controller.setOperationError(SandboxAppOperation.LIST_HOST_APPS, scanError)
        viewModel.onEvent(AppsUiEvent.OpenHostAppPicker)
        advanceUntilIdle()

        assertEquals(scanError, viewModel.uiState.value.hostPicker.error)
        assertInstanceOf(AppsSnackbar.RecoverableError::class.java, viewModel.uiState.value.snackbar)

        controller.clearErrors()
        viewModel.onEvent(AppsUiEvent.ImportHostPackage("com.missing.app"))
        advanceUntilIdle()

        val importErr = assertInstanceOf(EngineError.Package::class.java, viewModel.uiState.value.hostPicker.error)
        assertEquals("ENG_PKG_HOST_NOT_FOUND", importErr.code)
        assertFalse(viewModel.uiState.value.isImporting)
    }

    @Test
    fun `creates multi-instance clone and runs export and restore backup flows`() = runTest(testDispatcher) {
        val primary = TestFixtures.virtualApp(packageName = "com.guest.demo", label = "Demo", userId = 0)
        val controller = FakeSandboxAppController(initialApps = listOf(primary))
        val viewModel = createViewModel(controller)
        advanceUntilIdle()

        viewModel.onEvent(AppsUiEvent.RequestCreateClone(primary))
        assertEquals(primary, viewModel.uiState.value.pendingCloneSourceApp)
        viewModel.onEvent(AppsUiEvent.ConfirmCreateClone(displayAlias = "工作号"))
        advanceUntilIdle()

        assertNull(viewModel.uiState.value.pendingCloneSourceApp)
        assertEquals(2, viewModel.uiState.value.apps.size)
        val clone = viewModel.uiState.value.apps.first { it.userId == 1 }
        assertEquals("工作号", clone.displayAlias)

        viewModel.onEvent(AppsUiEvent.LaunchApp(clone.packageName, clone.userId))
        advanceUntilIdle()
        assertTrue(viewModel.uiState.value.apps.first { it.userId == 1 }.isRunning)
        assertFalse(viewModel.uiState.value.apps.first { it.userId == 0 }.isRunning)

        viewModel.onEvent(AppsUiEvent.ExportAppData(clone, "/tmp/demo_u1.zip"))
        advanceUntilIdle()
        assertNull(viewModel.uiState.value.backupProgress)
        val exportSnack = assertInstanceOf(AppsSnackbar.Info::class.java, viewModel.uiState.value.snackbar)
        assertTrue(exportSnack.message.contains("已备份"))

        viewModel.onEvent(AppsUiEvent.RequestRestoreBackup(primary))
        assertEquals(primary, viewModel.uiState.value.pendingRestoreConfirmApp)
        viewModel.onEvent(AppsUiEvent.RestoreAppData(primary, "/tmp/demo_u1.zip"))
        advanceUntilIdle()
        assertNull(viewModel.uiState.value.pendingRestoreConfirmApp)
        val restoreSnack = assertInstanceOf(AppsSnackbar.Info::class.java, viewModel.uiState.value.snackbar)
        assertTrue(restoreSnack.message.contains("已恢复"))
    }

    @Test
    fun `searches apps by label, displayAlias, and packageName and restores list on clear`() = runTest(testDispatcher) {
        val apps = listOf(
            TestFixtures.virtualApp(packageName = "com.chat.messenger", label = "Messenger", isRunning = true),
            TestFixtures.virtualApp(
                packageName = "com.chat.messenger",
                label = "Messenger",
                userId = 1,
                displayAlias = "工作号",
                isRunning = false,
            ),
            TestFixtures.virtualApp(packageName = "io.tools.notes", label = "Quick Notes", isRunning = true),
        )
        val viewModel = createViewModel(FakeSandboxAppController(initialApps = apps))
        advanceUntilIdle()

        assertFalse(viewModel.uiState.value.isSearchActive)
        assertEquals(3, viewModel.uiState.value.filteredApps.size)

        viewModel.onEvent(AppsUiEvent.UpdateSearchQuery("quick"))
        assertTrue(viewModel.uiState.value.isSearchActive)
        assertEquals(listOf("io.tools.notes:0"), viewModel.uiState.value.filteredApps.map { it.instanceKey })

        viewModel.onEvent(AppsUiEvent.UpdateSearchQuery("工作号"))
        assertEquals(listOf("com.chat.messenger:1"), viewModel.uiState.value.filteredApps.map { it.instanceKey })

        viewModel.onEvent(AppsUiEvent.UpdateSearchQuery("COM.CHAT.MESSENGER"))
        assertEquals(2, viewModel.uiState.value.filteredApps.size)

        viewModel.onEvent(AppsUiEvent.UpdateSearchQuery(""))
        assertFalse(viewModel.uiState.value.isSearchActive)
        assertEquals(3, viewModel.uiState.value.filteredApps.size)
    }

    @Test
    fun `combines live search query with running filter and handles no-match queries`() = runTest(testDispatcher) {
        val apps = listOf(
            TestFixtures.virtualApp(packageName = "com.chat.app", label = "Chat", userId = 0, isRunning = true),
            TestFixtures.virtualApp(
                packageName = "com.chat.app",
                label = "Chat",
                userId = 1,
                displayAlias = "测试号",
                isRunning = false,
            ),
            TestFixtures.virtualApp(packageName = "com.media.player", label = "Player", isRunning = true),
        )
        val viewModel = createViewModel(FakeSandboxAppController(initialApps = apps))
        advanceUntilIdle()

        viewModel.onEvent(AppsUiEvent.SelectFilter(AppFilter.RUNNING))
        viewModel.onEvent(AppsUiEvent.UpdateSearchQuery("chat"))
        assertEquals(listOf("com.chat.app:0"), viewModel.uiState.value.filteredApps.map { it.instanceKey })

        viewModel.onEvent(AppsUiEvent.UpdateSearchQuery("测试号"))
        assertTrue(viewModel.uiState.value.isSearchActive)
        assertTrue(viewModel.uiState.value.filteredApps.isEmpty())

        viewModel.onEvent(AppsUiEvent.UpdateSearchQuery("   "))
        assertFalse(viewModel.uiState.value.isSearchActive)
        assertEquals(2, viewModel.uiState.value.filteredApps.size)
    }

    @Test
    fun `updates iconBadgePolicy reactively from UserPreferencesRepository`() = runTest(testDispatcher) {
        val viewModel = createViewModel()
        advanceUntilIdle()

        assertEquals(IconBadgePolicy(), viewModel.uiState.value.iconBadgePolicy)

        val bottomStartPolicy = IconBadgePolicy(enabled = true, position = IconBadgePosition.BOTTOM_START)
        preferencesRepository.emitIconBadgePolicy(bottomStartPolicy)
        advanceUntilIdle()
        assertEquals(bottomStartPolicy, viewModel.uiState.value.iconBadgePolicy)

        val disabledPolicy = IconBadgePolicy(enabled = false, position = IconBadgePosition.BOTTOM_START)
        preferencesRepository.emitIconBadgePolicy(disabledPolicy)
        advanceUntilIdle()
        assertEquals(disabledPolicy, viewModel.uiState.value.iconBadgePolicy)
    }

    @Test
    fun `renames primary app instance and clears custom display alias back to default`() = runTest(testDispatcher) {
        val primary = TestFixtures.virtualApp(packageName = "tv.danmaku.bili", label = "哔哩哔哩", userId = 0)
        val controller = FakeSandboxAppController(initialApps = listOf(primary))
        val viewModel = createViewModel(controller)
        advanceUntilIdle()

        viewModel.onEvent(AppsUiEvent.RequestRenameApp(primary))
        assertEquals(primary, viewModel.uiState.value.pendingRenameApp)

        viewModel.onEvent(AppsUiEvent.ConfirmRenameApp("B站测试"))
        advanceUntilIdle()
        assertNull(viewModel.uiState.value.pendingRenameApp)
        assertEquals("B站测试", viewModel.uiState.value.apps.first().displayTitle)

        viewModel.onEvent(AppsUiEvent.RequestRenameApp(viewModel.uiState.value.apps.first()))
        viewModel.onEvent(AppsUiEvent.ConfirmRenameApp(null))
        advanceUntilIdle()
        assertNull(viewModel.uiState.value.apps.first().displayAlias)
        assertEquals("哔哩哔哩", viewModel.uiState.value.apps.first().displayTitle)
    }

    @Test
    fun `hides sandboxed Xposed modules by default and toggles visibility via persisted preference`() =
        runTest(testDispatcher) {
            val guestApp = TestFixtures.virtualApp(packageName = "com.guest.app", label = "Guest", isRunning = false)
            val moduleApp = TestFixtures.virtualApp(packageName = "com.xp.mod", label = "Module", isRunning = true)
            val controller = FakeSandboxAppController(initialApps = listOf(guestApp, moduleApp))
            val moduleController = com.modlab.sandbox.core.testing.FakeXposedModuleController(
                initialModules = listOf(TestFixtures.xposedModule(packageName = "com.xp.mod", name = "Module")),
            )
            val viewModel = AppsViewModel(
                sandboxAppController = controller,
                userPreferencesRepository = preferencesRepository,
                appStealthPolicyRepository = null,
                dispatchers = dispatchers,
                modulePackagesFlow = moduleController.observeModules().map { list ->
                    list.mapTo(linkedSetOf()) { it.packageName }
                },
            )
            advanceUntilIdle()

            assertFalse(viewModel.uiState.value.showModulesInAppList)
            assertEquals(1, viewModel.uiState.value.sandboxedModuleCount)
            assertEquals(1, viewModel.uiState.value.visibleAppCount)
            assertEquals(0, viewModel.uiState.value.runningCount)
            assertEquals(listOf("com.guest.app"), viewModel.uiState.value.filteredApps.map { it.packageName })

            viewModel.onEvent(AppsUiEvent.ToggleShowModulesInAppList(true))
            advanceUntilIdle()
            assertTrue(viewModel.uiState.value.showModulesInAppList)
            assertEquals(2, viewModel.uiState.value.visibleAppCount)
            assertEquals(1, viewModel.uiState.value.runningCount)
            assertEquals(
                listOf("com.xp.mod", "com.guest.app"),
                viewModel.uiState.value.filteredApps.map { it.packageName },
            )
        }

    @Test
    fun `loads storage stats, clears cache, and requires two-step confirmation for clearing data`() =
        runTest(testDispatcher) {
            val app = TestFixtures.virtualApp(packageName = "com.example.media", label = "Media", isRunning = true)
            val controller = FakeSandboxAppController(initialApps = listOf(app))
            controller.setStorageStats(
                com.modlab.sandbox.core.model.SandboxAppStorageStats(
                    packageName = app.packageName,
                    userId = app.userId,
                    dataBytes = 2048L,
                    cacheBytes = 4096L,
                    externalBytes = 1024L,
                ),
            )
            val viewModel = createViewModel(controller)
            advanceUntilIdle()

            viewModel.onEvent(AppsUiEvent.OpenStorageDialog(app))
            advanceUntilIdle()
            val opened = viewModel.uiState.value.storageDialog
            assertEquals(6144L, opened?.stats?.totalBytes)
            assertFalse(opened?.isLoading ?: true)

            viewModel.onEvent(AppsUiEvent.ClearAppCache)
            advanceUntilIdle()
            assertEquals(0L, viewModel.uiState.value.storageDialog?.stats?.cacheBytes)
            assertEquals(2048L, viewModel.uiState.value.storageDialog?.stats?.dataBytes)

            viewModel.onEvent(AppsUiEvent.RequestClearAppData)
            assertTrue(viewModel.uiState.value.storageDialog?.confirmClearData == true)
            viewModel.onEvent(AppsUiEvent.ConfirmClearAppData)
            advanceUntilIdle()
            assertEquals(0L, viewModel.uiState.value.storageDialog?.stats?.totalBytes)
            assertFalse(viewModel.uiState.value.apps.first().isRunning)
            assertTrue(controller.recordedCalls.any { it.operation == SandboxAppOperation.CLEAR_DATA })
        }
}
