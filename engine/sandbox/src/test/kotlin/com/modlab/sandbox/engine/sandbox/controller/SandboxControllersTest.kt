package com.modlab.sandbox.engine.sandbox.controller

import android.content.Intent
import app.cash.turbine.test
import com.modlab.sandbox.core.common.DispatcherProvider
import com.modlab.sandbox.core.error.AppResult
import com.modlab.sandbox.core.error.EngineError
import com.modlab.sandbox.core.model.ModuleScope
import com.modlab.sandbox.core.model.ModuleSource
import com.modlab.sandbox.core.model.VirtualApp
import com.modlab.sandbox.core.model.XposedModule
import com.modlab.sandbox.engine.sandbox.path.SandboxPathLayout
import com.modlab.sandbox.engine.sandbox.persistence.InMemorySandboxPersistenceAdapter
import com.modlab.sandbox.engine.sandbox.pkg.ApkPackageParser
import com.modlab.sandbox.engine.sandbox.pkg.VirtualComponentKind
import com.modlab.sandbox.engine.sandbox.pkg.VirtualComponentRecord
import com.modlab.sandbox.engine.sandbox.pkg.VirtualComponentResolver
import com.modlab.sandbox.engine.sandbox.pkg.VirtualIntentFilter
import com.modlab.sandbox.engine.sandbox.pkg.VirtualPackageRecord
import com.modlab.sandbox.engine.sandbox.pkg.VirtualPackageStore
import com.modlab.sandbox.engine.sandbox.process.GuestProcessLauncher
import com.modlab.sandbox.engine.sandbox.process.IntentCarrierBridge
import com.modlab.sandbox.engine.sandbox.process.ProcessSlotPool
import com.modlab.sandbox.engine.sandbox.process.SandboxCoreCoordinator
import com.modlab.sandbox.engine.sandbox.process.StubIntentEnvelope
import com.modlab.sandbox.engine.sandbox.process.StubIntentRewriter
import com.modlab.sandbox.engine.sandbox.process.UnwrappedStubIntent
import com.modlab.sandbox.engine.xposed.DualSourceModuleLoader
import com.modlab.sandbox.engine.xposed.HostPackageProvider
import com.modlab.sandbox.engine.xposed.InstalledPackageRecord
import com.modlab.sandbox.engine.xposed.XposedModuleMetadataParser
import io.mockk.mockk
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class SandboxControllersTest {
    @Test
    fun `ModLabSandboxAppController installs launches force-stops and uninstalls guest app`(@TempDir tempDir: File) =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val dispatchers = testDispatchers(dispatcher)
            val persistence = InMemorySandboxPersistenceAdapter()
            val layout = SandboxPathLayout(File(tempDir, "sandbox").absolutePath)
            val sourceApk = File(tempDir, "demo.apk")
            createMinimalApkZip(sourceApk)

            val parser = fakeApkParser("com.example.demo", "Demo App", layout)
            val installer = SandboxPackageInstaller(layout, parser)
            val store = VirtualPackageStore()
            val slotPool = ProcessSlotPool()
            val launchedSlots = mutableListOf<Int>()
            val killedSlots = mutableListOf<Int>()
            val coordinator = SandboxCoreCoordinator(
                packageStore = store,
                componentResolver = VirtualComponentResolver(store),
                slotPool = slotPool,
                intentRewriter = StubIntentRewriter("com.modlab.sandbox", fakeCarrier()),
                processLauncher = object : GuestProcessLauncher {
                    override fun createTargetActivityIntent(packageName: String, className: String): Intent =
                        mockk(relaxed = true)

                    override fun startStubActivity(stubIntent: Intent, slotIndex: Int): AppResult<Unit> {
                        launchedSlots.add(slotIndex)
                        return AppResult.Success(Unit)
                    }

                    override fun terminateSlotProcess(slotIndex: Int, pid: Int?): AppResult<Unit> {
                        killedSlots.add(slotIndex)
                        return AppResult.Success(Unit)
                    }
                },
            )
            val controller = ModLabSandboxAppController(
                persistence = persistence,
                packageInstaller = installer,
                packageStore = store,
                coreCoordinator = coordinator,
                dispatchers = dispatchers,
            )

            controller.observeInstalledApps().test {
                assertEquals(emptyList<VirtualApp>(), awaitItem())

                val installResult = controller.installFromApkPath(sourceApk.absolutePath)
                val installed = assertInstanceOf(AppResult.Success::class.java, installResult).data as VirtualApp
                assertEquals("com.example.demo", installed.packageName)
                assertTrue(File(layout.baseApkPath(0, "com.example.demo")).isFile)

                val afterInstall = awaitItem()
                assertEquals(1, afterInstall.size)
                assertFalse(afterInstall.single().isRunning)

                assertInstanceOf(AppResult.Success::class.java, controller.launchApp("com.example.demo"))
                assertEquals(listOf(0), launchedSlots)
                assertTrue(awaitItem().single().isRunning)

                assertInstanceOf(AppResult.Success::class.java, controller.forceStopApp("com.example.demo"))
                assertEquals(listOf(0), killedSlots)
                assertFalse(awaitItem().single().isRunning)

                assertInstanceOf(AppResult.Success::class.java, controller.uninstallApp("com.example.demo"))
                assertEquals(emptyList<VirtualApp>(), awaitItem())
                assertFalse(File(layout.baseApkPath(0, "com.example.demo")).exists())
                cancelAndIgnoreRemainingEvents()
            }
        }

    @Test
    fun `ModLabXposedModuleController refreshes host modules imports local module and updates scopes`(
        @TempDir tempDir: File,
    ) = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val dispatchers = testDispatchers(dispatcher)
        val persistence = InMemorySandboxPersistenceAdapter()
        val layout = SandboxPathLayout(File(tempDir, "sandbox").absolutePath)

        val hostModApk = File(tempDir, "host_mod.apk")
        createXposedModuleApk(hostModApk, "HostMod", "com.example.hostmod.Entry")
        val localModApk = File(tempDir, "local_mod.apk")
        createXposedModuleApk(localModApk, "LocalMod", "com.example.localmod.Entry")

        val moduleLoader = DualSourceModuleLoader(
            hostPackageProvider = HostPackageProvider {
                AppResult.Success(
                    listOf(
                        InstalledPackageRecord(
                            packageName = "com.example.hostmod",
                            label = "HostMod",
                            versionName = "1.2.0",
                            apkPath = hostModApk.absolutePath,
                        ),
                    ),
                )
            },
        )
        val controller = ModLabXposedModuleController(
            persistence = persistence,
            moduleLoader = moduleLoader,
            pathLayout = layout,
            apkPackageParser = fakeApkParser("com.example.localmod", "LocalMod", layout),
            dispatchers = dispatchers,
        )

        val refreshed = assertInstanceOf(AppResult.Success::class.java, controller.refreshHostModules()).data
            as List<*>
        assertEquals(1, refreshed.size)
        assertInstanceOf(AppResult.Success::class.java, controller.setModuleEnabled("com.example.hostmod", true))

        // Refresh again preserves enabled flag
        val refreshedAgain = (controller.refreshHostModules() as AppResult.Success).data
        assertTrue(refreshedAgain.single().isEnabled)

        val imported = (controller.importLocalModule(localModApk.absolutePath) as AppResult.Success).data
        assertEquals("com.example.localmod", imported.packageName)
        assertEquals(ModuleSource.LOCAL_IMPORTED, imported.source)
        assertTrue(File(imported.apkPath).isFile)

        val scopes = listOf(ModuleScope("com.example.localmod", "com.example.demo"))
        assertInstanceOf(AppResult.Success::class.java, controller.updateScopes("com.example.localmod", scopes))
        val savedScopes = (persistence.getScopesForTarget("com.example.demo") as AppResult.Success).data
        assertEquals(scopes, savedScopes)

        val missing = controller.setModuleEnabled("com.example.nonexistent", true)
        val err = assertInstanceOf(EngineError.Xposed::class.java, (missing as AppResult.Failure).error)
        assertEquals(ModLabXposedModuleController.CODE_MODULE_NOT_FOUND, err.code)
    }

    @Test
    fun `staged guest and Xposed module APKs are read-only and allow re-import`(@TempDir tempDir: File) = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val dispatchers = testDispatchers(dispatcher)
        val layout = SandboxPathLayout(File(tempDir, "sandbox").absolutePath)
        val guestApk = File(tempDir, "guest.apk").also(::createMinimalApkZip)
        val moduleApk = File(tempDir, "mod.apk").also { createXposedModuleApk(it, "Mod", "com.example.mod.Entry") }

        val installer = SandboxPackageInstaller(layout, fakeApkParser("com.example.guest", "Guest", layout))
        val firstInstall =
            assertInstanceOf(AppResult.Success::class.java, installer.stageAndInstall(guestApk.absolutePath))
        val stagedGuest = File((firstInstall.data as VirtualPackageRecord).baseApkPath)
        assertTrue(stagedGuest.isFile)
        assertFalse(stagedGuest.canWrite(), "Staged guest APK must be read-only for Android 14+ PathClassLoader")
        assertInstanceOf(AppResult.Success::class.java, installer.stageAndInstall(guestApk.absolutePath))

        val moduleController = ModLabXposedModuleController(
            persistence = InMemorySandboxPersistenceAdapter(),
            moduleLoader = DualSourceModuleLoader(HostPackageProvider { AppResult.Success(emptyList()) }),
            pathLayout = layout,
            apkPackageParser = fakeApkParser("com.example.mod", "Mod", layout),
            dispatchers = dispatchers,
        )
        val imported = (moduleController.importLocalModule(moduleApk.absolutePath) as AppResult.Success).data
        val stagedModule = File(imported.apkPath)
        assertTrue(stagedModule.isFile)
        assertFalse(
            stagedModule.canWrite(),
            "Staged Xposed module APK must be read-only for Android 14+ PathClassLoader",
        )
        assertInstanceOf(AppResult.Success::class.java, moduleController.importLocalModule(moduleApk.absolutePath))
    }

    private fun testDispatchers(dispatcher: CoroutineDispatcher): DispatcherProvider = object : DispatcherProvider {
        override val io: CoroutineDispatcher = dispatcher
        override val default: CoroutineDispatcher = dispatcher
        override val main: CoroutineDispatcher = dispatcher
    }

    private fun fakeApkParser(pkgName: String, label: String, layout: SandboxPathLayout): ApkPackageParser =
        object : ApkPackageParser {
            override fun parseArchive(
                apkPath: String,
                splitApkPaths: List<String>,
                userId: Int,
            ): AppResult<VirtualPackageRecord> = AppResult.Success(
                VirtualPackageRecord(
                    packageName = pkgName,
                    label = label,
                    versionName = "1.0.0",
                    versionCode = 1L,
                    userId = userId,
                    baseApkPath = apkPath,
                    splitApkPaths = splitApkPaths,
                    nativeLibDir = layout.nativeLibDir(userId, pkgName),
                    components = listOf(
                        VirtualComponentRecord(
                            packageName = pkgName,
                            className = "$pkgName.MainActivity",
                            kind = VirtualComponentKind.ACTIVITY,
                            intentFilters = listOf(
                                VirtualIntentFilter(
                                    actions = setOf(VirtualComponentResolver.ACTION_MAIN),
                                    categories = setOf(VirtualComponentResolver.CATEGORY_LAUNCHER),
                                ),
                            ),
                        ),
                    ),
                ),
            )
        }

    private fun fakeCarrier(): IntentCarrierBridge = object : IntentCarrierBridge {
        override fun wrapIntoStubIntent(targetIntent: Intent, envelope: StubIntentEnvelope): Intent =
            mockk(relaxed = true)

        override fun unwrapFromStubIntent(stubIntent: Intent): UnwrappedStubIntent? = null

        override fun readTargetComponent(intent: Intent): Pair<String, String>? = null

        override fun readAction(intent: Intent): String? = null

        override fun readFlags(intent: Intent): Int = 0
    }

    private fun createMinimalApkZip(dest: File) {
        ZipOutputStream(dest.outputStream()).use { zos ->
            zos.putNextEntry(ZipEntry("classes.dex"))
            zos.write(byteArrayOf(0x64, 0x65, 0x78))
            zos.closeEntry()
        }
    }

    private fun createXposedModuleApk(dest: File, name: String, entryClass: String) {
        val propContent = """
            minApiVersion=102
            targetApiVersion=102
            name=$name
            version=1.0.0
        """.trimIndent()
        ZipOutputStream(dest.outputStream()).use { zos ->
            zos.putNextEntry(ZipEntry(XposedModuleMetadataParser.ENTRY_MODULE_PROP))
            zos.write(propContent.toByteArray())
            zos.closeEntry()
            zos.putNextEntry(ZipEntry(XposedModuleMetadataParser.ENTRY_JAVA_INIT))
            zos.write("$entryClass\n".toByteArray())
            zos.closeEntry()
        }
    }
}
