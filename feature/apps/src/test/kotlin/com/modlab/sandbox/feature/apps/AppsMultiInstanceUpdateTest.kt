package com.modlab.sandbox.feature.apps

import com.modlab.sandbox.core.model.ApkSignatureStatus
import com.modlab.sandbox.core.model.HostInstalledApp
import com.modlab.sandbox.core.model.VirtualApp
import com.modlab.sandbox.core.testing.FakeSandboxAppController
import com.modlab.sandbox.core.testing.SandboxAppOperation
import com.modlab.sandbox.core.testing.TestDispatcherProvider
import com.modlab.sandbox.core.testing.TestFixtures
import kotlinx.coroutines.Dispatchers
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

class AppsMultiInstanceUpdateTest {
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

    @Test
    fun `manual SAF import when only clone u1 exists updates u1 in place without creating u0`() =
        runTest(testDispatcher) {
            val cloneOnly = TestFixtures.virtualApp(
                packageName = "com.example.demo",
                label = "Demo",
                userId = 1,
                displayAlias = "工作号",
            ).copy(versionName = "1.0.0", versionCode = 10L)
            val controller = FakeSandboxAppController(
                initialApps = listOf(cloneOnly),
                apkInstaller = { _, uid ->
                    VirtualApp(
                        packageName = "com.example.demo",
                        label = "Demo",
                        versionName = "2.0.0",
                        versionCode = 20L,
                        userId = uid,
                        displayAlias = if (uid == 1) "工作号" else null,
                    )
                },
            )
            val viewModel = AppsViewModel(controller, preferencesRepository, dispatchers)
            advanceUntilIdle()

            viewModel.onEvent(AppsUiEvent.ImportApkPath("/cache/demo-v2.apk"))
            advanceUntilIdle()

            val pending = viewModel.uiState.value.pendingManualUpdate
            assertNotNull(pending)
            assertFalse(pending!!.isMultiInstance)
            assertEquals(setOf(1), pending.selectedUserIds)

            viewModel.onEvent(AppsUiEvent.ConfirmManualUpdate)
            advanceUntilIdle()

            assertNull(viewModel.uiState.value.pendingManualUpdate)
            assertEquals(listOf("com.example.demo:1"), viewModel.uiState.value.apps.map { it.instanceKey })
            assertEquals(20L, viewModel.uiState.value.apps.single().versionCode)
            val installCalls = controller.recordedCalls.filter { it.operation == SandboxAppOperation.INSTALL }
            assertEquals(listOf(1), installCalls.map { it.userId })
        }

    @Test
    fun `manual SAF import with u0 and u1 selects all by default and supports partial clone update`() =
        runTest(testDispatcher) {
            val mainApp = TestFixtures.virtualApp("com.example.demo", "Demo", userId = 0)
                .copy(versionName = "1.0.0", versionCode = 10L)
            val cloneApp = TestFixtures.virtualApp("com.example.demo", "Demo", userId = 1, displayAlias = "小号")
                .copy(versionName = "1.0.0", versionCode = 10L)
            val controller = FakeSandboxAppController(
                initialApps = listOf(mainApp, cloneApp),
                apkInstaller = { _, uid ->
                    VirtualApp(
                        packageName = "com.example.demo",
                        label = "Demo",
                        versionName = "2.0.0",
                        versionCode = 20L,
                        userId = uid,
                        displayAlias = if (uid == 1) "小号" else null,
                    )
                },
            )
            val viewModel = AppsViewModel(controller, preferencesRepository, dispatchers)
            advanceUntilIdle()

            viewModel.onEvent(AppsUiEvent.ImportApkPath("/cache/demo-v2.apk"))
            advanceUntilIdle()

            val pending = viewModel.uiState.value.pendingManualUpdate!!
            assertTrue(pending.isMultiInstance)
            assertTrue(pending.allSelected)
            assertEquals(setOf(0, 1), pending.selectedUserIds)

            // Uncheck u0 so only clone u1 is updated
            viewModel.onEvent(AppsUiEvent.ToggleManualUpdateTarget(0))
            assertEquals(setOf(1), viewModel.uiState.value.pendingManualUpdate!!.selectedUserIds)
            assertFalse(viewModel.uiState.value.pendingManualUpdate!!.allSelected)

            viewModel.onEvent(AppsUiEvent.ConfirmManualUpdate)
            advanceUntilIdle()

            val byUser = viewModel.uiState.value.apps.associateBy { it.userId }
            assertEquals(10L, byUser[0]!!.versionCode)
            assertEquals(20L, byUser[1]!!.versionCode)
            val installCalls = controller.recordedCalls.filter { it.operation == SandboxAppOperation.INSTALL }
            assertEquals(listOf(1), installCalls.map { it.userId })
        }

    @Test
    fun `host picker detects outdated u1 clone and syncs both u0 and u1 when confirmed`() = runTest(testDispatcher) {
        val mainApp = TestFixtures.virtualApp("com.example.chat", "Chat", userId = 0)
            .copy(versionName = "2.0.0", versionCode = 20L)
        val outdatedClone = TestFixtures.virtualApp("com.example.chat", "Chat", userId = 1, displayAlias = "工作")
            .copy(versionName = "1.0.0", versionCode = 10L)
        val hostApp = HostInstalledApp(
            packageName = "com.example.chat",
            label = "Chat",
            versionName = "2.0.0",
            versionCode = 20L,
            sourceApkPath = "/data/app/chat/base.apk",
        )
        val controller = FakeSandboxAppController(
            initialApps = listOf(mainApp, outdatedClone),
            initialHostApps = listOf(hostApp),
        )
        val viewModel = AppsViewModel(controller, preferencesRepository, dispatchers)
        advanceUntilIdle()

        viewModel.onEvent(AppsUiEvent.OpenHostAppPicker)
        advanceUntilIdle()

        val hostEntry = viewModel.uiState.value.hostPicker.apps.single()
        assertTrue(hostEntry.isAlreadyInSandbox)
        assertEquals(10L, hostEntry.sandboxVersionCode)
        assertTrue(hostEntry.hasUpdate)

        viewModel.onEvent(AppsUiEvent.ImportHostPackage("com.example.chat"))
        advanceUntilIdle()
        val pending = viewModel.uiState.value.pendingManualUpdate!!
        assertEquals(setOf(0, 1), pending.selectedUserIds)

        viewModel.onEvent(AppsUiEvent.ConfirmManualUpdate)
        advanceUntilIdle()

        val byUser = viewModel.uiState.value.apps.associateBy { it.userId }
        assertEquals(20L, byUser[0]!!.versionCode)
        assertEquals(20L, byUser[1]!!.versionCode)
        val hostInstallCalls = controller.recordedCalls.filter {
            it.operation == SandboxAppOperation.INSTALL_HOST_PACKAGE
        }
        assertEquals(listOf(0, 1), hostInstallCalls.map { it.userId })
    }

    @Test
    fun `changeKindFor classifies upgrade same-version and downgrade accurately`() {
        val older = TestFixtures.virtualApp("com.example.app", "App", userId = 0)
            .copy(versionName = "1.0.0", versionCode = 10L)
        val same = TestFixtures.virtualApp("com.example.app", "App", userId = 1)
            .copy(versionName = "2.0.0", versionCode = 20L)
        val newer = TestFixtures.virtualApp("com.example.app", "App", userId = 2)
            .copy(versionName = "3.0.0", versionCode = 30L)
        val pending = PendingManualUpdateState(
            source = ManualUpdateSource.ApkFile("/cache/app-v2.apk"),
            packageName = "com.example.app",
            label = "App",
            targetVersionName = "2.0.0",
            targetVersionCode = 20L,
            instances = listOf(older, same, newer),
            signatureStatus = ApkSignatureStatus.MATCHED,
        )

        assertEquals(ManualUpdateChangeKind.UPGRADE, pending.changeKindFor(older))
        assertEquals(ManualUpdateChangeKind.SAME_VERSION, pending.changeKindFor(same))
        assertEquals(ManualUpdateChangeKind.DOWNGRADE, pending.changeKindFor(newer))
    }

    @Test
    fun `propagates APK signatureStatus while keeping host package update null`() = runTest(testDispatcher) {
        val installed = TestFixtures.virtualApp("com.example.sig", "SigApp", userId = 0)
            .copy(versionName = "1.0.0", versionCode = 10L)
        val hostApp = HostInstalledApp(
            packageName = "com.example.sig",
            label = "SigApp",
            versionName = "2.0.0",
            versionCode = 20L,
            sourceApkPath = "/data/app/sig/base.apk",
        )
        val controller = FakeSandboxAppController(
            initialApps = listOf(installed),
            initialHostApps = listOf(hostApp),
            apkInstaller = { _, uid ->
                VirtualApp(
                    packageName = "com.example.sig",
                    label = "SigApp",
                    versionName = "2.0.0",
                    versionCode = 20L,
                    userId = uid,
                )
            },
        )
        val viewModel = AppsViewModel(controller, preferencesRepository, dispatchers)
        advanceUntilIdle()

        viewModel.onEvent(AppsUiEvent.ImportApkPath("/cache/sig-v2.apk"))
        advanceUntilIdle()
        val apkPending = viewModel.uiState.value.pendingManualUpdate!!
        assertEquals(ApkSignatureStatus.MATCHED, apkPending.signatureStatus)
        assertFalse(apkPending.isSignatureMismatched)
        viewModel.onEvent(AppsUiEvent.DismissManualUpdate)

        viewModel.onEvent(AppsUiEvent.OpenHostAppPicker)
        advanceUntilIdle()
        viewModel.onEvent(AppsUiEvent.ImportHostPackage("com.example.sig"))
        advanceUntilIdle()
        val hostPending = viewModel.uiState.value.pendingManualUpdate!!
        assertNull(hostPending.signatureStatus)
        assertFalse(hostPending.isSignatureMismatched)
    }
}
