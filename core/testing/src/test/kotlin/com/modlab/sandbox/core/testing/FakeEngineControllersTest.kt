package com.modlab.sandbox.core.testing

import app.cash.turbine.test
import com.modlab.sandbox.core.common.logging.LogLevel
import com.modlab.sandbox.core.error.AppError
import com.modlab.sandbox.core.error.AppResult
import com.modlab.sandbox.core.error.EngineError
import com.modlab.sandbox.core.model.ModuleScope
import com.modlab.sandbox.core.model.ModuleSource
import com.modlab.sandbox.core.model.XposedLogLevel
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class FakeEngineControllersTest {
    @Test
    fun `TestDispatcherProvider and FakeModLabLogger wire test doubles cleanly`() {
        val standard = TestDispatcherProvider(StandardTestDispatcher())
        assertSame(standard.testDispatcher, standard.io)
        assertSame(standard.testDispatcher, standard.default)
        assertSame(standard.testDispatcher, standard.main)

        val unconfined = TestDispatcherProvider.unconfined()
        assertSame(unconfined.testDispatcher, unconfined.io)

        val logger = FakeModLabLogger()
        logger.i("Binder", "attached", mapOf("service" to "activity"))
        logger.e("Xposed", "hook failed")
        assertEquals(2, logger.records.size)
        assertEquals(LogLevel.INFO, logger.recordsForTag("Binder").single().level)
        logger.clear()
        assertTrue(logger.records.isEmpty())
    }

    @Test
    fun `FakeSandboxAppController manages lifecycle per userId and supports error injection`() = runTest {
        val controller = FakeSandboxAppController()

        controller.observeInstalledApps(userId = 0).test {
            assertEquals(emptyList<Any>(), awaitItem())

            val installed = (controller.installFromApkPath("/sdcard/DemoApp.apk") as AppResult.Success).data
            assertEquals("com.example.demoapp", installed.packageName)
            assertEquals(listOf(installed), awaitItem())

            assertEquals(AppResult.Success(Unit), controller.launchApp(installed.packageName))
            assertTrue(awaitItem().single().isRunning)

            assertEquals(AppResult.Success(Unit), controller.forceStopApp(installed.packageName))
            assertFalse(awaitItem().single().isRunning)

            val injected = TestFixtures.binderError()
            controller.failNextOperation(injected)
            assertEquals(AppResult.Failure(injected), controller.uninstallApp(installed.packageName))

            assertEquals(AppResult.Success(Unit), controller.uninstallApp(installed.packageName))
            assertEquals(emptyList<Any>(), awaitItem())
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `FakeSandboxAppController reports missing apps validation and operation errors`() = runTest {
        val controller = FakeSandboxAppController(
            initialApps = listOf(TestFixtures.virtualApp(packageName = "com.user1.app", userId = 1)),
        )

        val blankInstall = controller.installFromApkPath(" ")
        assertInstanceOf(AppError.Validation::class.java, (blankInstall as AppResult.Failure).error)

        val missingLaunch = controller.launchApp("com.user1.app", userId = 0)
        assertInstanceOf(EngineError.Process::class.java, (missingLaunch as AppResult.Failure).error)

        val opError = TestFixtures.storageError()
        controller.setOperationError(SandboxAppOperation.LAUNCH, opError)
        assertEquals(AppResult.Failure(opError), controller.launchApp("com.user1.app", userId = 1))

        controller.clearErrors()
        assertEquals(AppResult.Success(Unit), controller.launchApp("com.user1.app", userId = 1))
        assertEquals(4, controller.recordedCalls.size)

        controller.reset()
        assertTrue(controller.recordedCalls.isEmpty())
    }

    @Test
    fun `FakeXposedModuleController handles host refresh local import toggle scopes and errors`() = runTest {
        val hostMod = TestFixtures.xposedModule(
            packageName = "com.xp.host",
            source = ModuleSource.HOST_INSTALLED,
            isEnabled = false,
        )
        val controller = FakeXposedModuleController(initialHostModules = listOf(hostMod))

        controller.observeModules().test {
            assertEquals(emptyList<Any>(), awaitItem())

            assertEquals(AppResult.Success(listOf(hostMod)), controller.refreshHostModules())
            assertEquals(listOf(hostMod), awaitItem())

            assertEquals(AppResult.Success(Unit), controller.setModuleEnabled("com.xp.host", true))
            assertTrue(awaitItem().single().isEnabled)

            val imported = (controller.importLocalModule("/tmp/CustomHook.apk") as AppResult.Success).data
            assertEquals(2, awaitItem().size)

            val scopes = listOf(ModuleScope(imported.packageName, "com.guest.app"))
            assertEquals(AppResult.Success(Unit), controller.updateScopes(imported.packageName, scopes))
            assertEquals(scopes, controller.scopesFor(imported.packageName))

            val injected = TestFixtures.xposedError()
            controller.setOperationError(XposedModuleOperation.SET_ENABLED, injected)
            assertEquals(AppResult.Failure(injected), controller.setModuleEnabled("com.xp.host", false))
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `FakeEngineDiagnosticsProvider emits health snapshots and controls export outcomes`() = runTest {
        val provider = FakeEngineDiagnosticsProvider()

        provider.health.test {
            val initial = awaitItem()
            assertTrue(initial.isPageSize16KbAligned)
            assertEquals("LSPLT", initial.nativeIoBackend)
            assertFalse(initial.xposedLazySkipped)

            provider.updateHealth {
                it.copy(
                    activeSlotCount = 3,
                    isXposedReady = false,
                    nativeIoBackend = "BYTEHOOK",
                    xposedLazySkipped = true,
                )
            }
            val updated = awaitItem()
            assertEquals(3, updated.activeSlotCount)
            assertFalse(updated.isXposedReady)
            assertEquals("BYTEHOOK", updated.nativeIoBackend)
            assertTrue(updated.xposedLazySkipped)

            val json = (provider.exportDiagnosticJson() as AppResult.Success).data
            assertTrue(json.contains("\"activeSlotCount\":3"))
            assertTrue(json.contains("\"isXposedReady\":false"))
            assertTrue(json.contains(""""nativeIoBackend":"BYTEHOOK","""))
            assertTrue(json.contains("\"xposedLazySkipped\":true"))

            val fixtureDefault = TestFixtures.healthSnapshot()
            assertEquals("LSPLT", fixtureDefault.nativeIoBackend)
            assertFalse(fixtureDefault.xposedLazySkipped)
            val fixtureCustom = TestFixtures.healthSnapshot(nativeIoBackend = "BYTEHOOK", xposedLazySkipped = true)
            assertEquals("BYTEHOOK", fixtureCustom.nativeIoBackend)
            assertTrue(fixtureCustom.xposedLazySkipped)

            provider.setCustomDiagnosticJson("{\"custom\":true}")
            assertEquals(AppResult.Success("{\"custom\":true}"), provider.exportDiagnosticJson())

            val exportError = TestFixtures.storageError(message = "export failed")
            provider.failNextExport(exportError)
            assertEquals(AppResult.Failure(exportError), provider.exportDiagnosticJson())
            assertEquals(3, provider.exportCallCount)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `FakeEngineDiagnosticsProvider manages xposedLogs stream and clear helpers`() = runTest {
        val initial = TestFixtures.xposedLogEntry(id = 1L, message = "initial hook")
        val appended = TestFixtures.xposedLogEntry(
            id = 2L,
            level = XposedLogLevel.ERROR,
            slotIndex = 1,
            message = "hook fault",
            stackTrace = "java.lang.RuntimeException: sample",
        )
        val replaced = TestFixtures.xposedLogEntry(id = 3L, level = XposedLogLevel.WARN, message = "replaced")
        val provider = FakeEngineDiagnosticsProvider(initialXposedLogs = listOf(initial))

        provider.xposedLogs.test {
            assertEquals(listOf(initial), awaitItem())

            provider.appendXposedLog(appended)
            assertEquals(listOf(initial, appended), awaitItem())

            provider.setXposedLogs(listOf(replaced))
            assertEquals(listOf(replaced), awaitItem())

            provider.clearXposedLogs()
            assertEquals(emptyList<Any>(), awaitItem())
            assertEquals(1, provider.clearXposedLogsCallCount)
            cancelAndIgnoreRemainingEvents()
        }
    }
}
