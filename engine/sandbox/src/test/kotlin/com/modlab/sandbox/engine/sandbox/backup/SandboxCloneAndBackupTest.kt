package com.modlab.sandbox.engine.sandbox.backup

import android.content.Intent
import com.modlab.sandbox.core.error.AppError
import com.modlab.sandbox.core.error.AppResult
import com.modlab.sandbox.core.model.ModuleScope
import com.modlab.sandbox.core.model.ModuleSource
import com.modlab.sandbox.core.model.SharedPublicDirectory
import com.modlab.sandbox.core.model.VirtualApp
import com.modlab.sandbox.core.model.XposedModule
import com.modlab.sandbox.engine.nativeio.IoRuleSnapshot
import com.modlab.sandbox.engine.nativeio.NativeIoStatus
import com.modlab.sandbox.engine.sandbox.bootstrap.BootstrapTelemetrySink
import com.modlab.sandbox.engine.sandbox.bootstrap.DefaultNativeIoBootstrapStep
import com.modlab.sandbox.engine.sandbox.bootstrap.GuestBootstrapRequest
import com.modlab.sandbox.engine.sandbox.bootstrap.NativeIoEngineClient
import com.modlab.sandbox.engine.sandbox.controller.ModLabSandboxAppController
import com.modlab.sandbox.engine.sandbox.controller.SandboxPackageInstaller
import com.modlab.sandbox.engine.sandbox.ipc.SandboxHostIpcBridge
import com.modlab.sandbox.engine.sandbox.ipc.SandboxLaunchSnapshotStore
import com.modlab.sandbox.engine.sandbox.path.SandboxPathLayout
import com.modlab.sandbox.engine.sandbox.persistence.InMemorySandboxPersistenceAdapter
import com.modlab.sandbox.engine.sandbox.pkg.ApkPackageParser
import com.modlab.sandbox.engine.sandbox.pkg.VirtualComponentResolver
import com.modlab.sandbox.engine.sandbox.pkg.VirtualPackageRecord
import com.modlab.sandbox.engine.sandbox.pkg.VirtualPackageStore
import com.modlab.sandbox.engine.sandbox.process.GuestProcessLauncher
import com.modlab.sandbox.engine.sandbox.process.ProcessSlotPool
import com.modlab.sandbox.engine.sandbox.process.SandboxCoreCoordinator
import com.modlab.sandbox.engine.sandbox.process.StubIntentRewriter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.io.FileOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class SandboxCloneAndBackupTest {
    @Test
    fun `hardlink clone survives uninstall of primary user and isolates data`(@TempDir tempDir: File) {
        val layout = SandboxPathLayout(File(tempDir, "sandbox").absolutePath)
        val fakeApk = createFakeApk(File(tempDir, "demo.apk"))
        val installer = SandboxPackageInstaller(layout, stubParser("com.demo.app"))

        val installed = assertInstanceOf(
            AppResult.Success::class.java,
            installer.stageAndInstall(fakeApk.absolutePath, userId = 0),
        ).data as VirtualPackageRecord
        val soFile = File(installed.nativeLibDir, "libdemo.so").apply { writeText("ELF_PAYLOAD") }
        File(layout.dataDir(0, "com.demo.app"), "prefs.xml").writeText("user0-data")

        val cloned = assertInstanceOf(
            AppResult.Success::class.java,
            installer.cloneInstalledPackage("com.demo.app", sourceUserId = 0, targetUserId = 1),
        ).data as VirtualPackageRecord

        assertEquals(1, cloned.userId)
        assertTrue(File(cloned.baseApkPath).isFile)
        assertEquals("ELF_PAYLOAD", File(cloned.nativeLibDir, soFile.name).readText())
        assertFalse(File(layout.dataDir(1, "com.demo.app"), "prefs.xml").exists())

        assertInstanceOf(AppResult.Success::class.java, installer.cleanupPackageFiles("com.demo.app", userId = 0))
        assertFalse(File(installed.baseApkPath).exists())
        assertTrue(File(cloned.baseApkPath).isFile)
        assertEquals("ELF_PAYLOAD", File(cloned.nativeLibDir, soFile.name).readText())
    }

    @Test
    fun `backup export and cross-clone restore preserves data while skipping code_cache`(@TempDir tempDir: File) {
        val layout = SandboxPathLayout(File(tempDir, "sandbox").absolutePath)
        val manager = SandboxDataBackupManager(layout)
        seedUser0SampleFiles(layout)

        val zipFile = File(tempDir, "backup.zip")
        val exported = assertInstanceOf(
            AppResult.Success::class.java,
            manager.exportBackup("com.demo.app", 0, zipFile),
        ).data as com.modlab.sandbox.core.model.SandboxBackupSummary
        assertEquals(2, exported.fileCount)

        val restored = assertInstanceOf(
            AppResult.Success::class.java,
            manager.restoreBackup("com.demo.app", 1, zipFile),
        ).data as com.modlab.sandbox.core.model.SandboxRestoreSummary
        assertEquals(0, restored.sourceUserId)
        assertEquals(1, restored.targetUserId)
        assertEquals(2, restored.restoredFileCount)
        assertEquals(
            "<map><string name=\"k\">v0</string></map>",
            File(layout.dataDir(1, "com.demo.app"), "shared_prefs/main.xml").readText(),
        )
        assertEquals(
            "external-note",
            File(layout.externalDataDir(1, "com.demo.app"), "files/note.txt").readText(),
        )
    }

    @Test
    fun `restore rejects package mismatch and blocks zip slip without touching existing data`(@TempDir tempDir: File) {
        val layout = SandboxPathLayout(File(tempDir, "sandbox").absolutePath)
        val manager = SandboxDataBackupManager(layout)
        seedUser0SampleFiles(layout)

        val zipFile = File(tempDir, "backup.zip")
        assertInstanceOf(AppResult.Success::class.java, manager.exportBackup("com.demo.app", 0, zipFile))
        assertInstanceOf(AppResult.Success::class.java, manager.restoreBackup("com.demo.app", 1, zipFile))

        val mismatch = assertInstanceOf(
            AppResult.Failure::class.java,
            manager.restoreBackup("com.other.app", 0, zipFile),
        )
        assertEquals(SandboxDataBackupManager.CODE_PACKAGE_MISMATCH, mismatch.error.code)

        val maliciousZip = createZipSlipArchive(File(tempDir, "evil.zip"))
        val blocked = assertInstanceOf(
            AppResult.Failure::class.java,
            manager.restoreBackup("com.demo.app", 1, maliciousZip),
        )
        assertEquals(SandboxDataBackupManager.CODE_ZIP_SLIP_BLOCKED, (blocked.error as AppError.Validation).code)
        assertEquals(
            "<map><string name=\"k\">v0</string></map>",
            File(layout.dataDir(1, "com.demo.app"), "shared_prefs/main.xml").readText(),
        )
    }

    @Test
    fun `controller creates clone and stops running instance before backup`(@TempDir tempDir: File) = runTest {
        val fixture = createControllerFixture(tempDir)
        val apk = createFakeApk(File(tempDir, "demo.apk"))
        assertInstanceOf(AppResult.Success::class.java, fixture.controller.installFromApkPath(apk.absolutePath, 0))

        val clone = assertInstanceOf(
            AppResult.Success::class.java,
            fixture.controller.createAppClone("com.demo.app", sourceUserId = 0, displayAlias = "Work"),
        ).data as VirtualApp
        assertEquals(1, clone.userId)
        assertEquals("Work", clone.displayAlias)
        assertEquals(2, fixture.controller.observeAllInstalledApps().first().size)

        fixture.slotPool.acquireSlot("com.demo.app", userId = 1)
        assertTrue(fixture.coordinator.isPackageRunning("com.demo.app", userId = 1))
        val zipOut = File(tempDir, "u1.zip")
        assertInstanceOf(
            AppResult.Success::class.java,
            fixture.controller.exportAppDataBackup("com.demo.app", userId = 1, outputZipPath = zipOut.absolutePath),
        )
        assertFalse(fixture.coordinator.isPackageRunning("com.demo.app", userId = 1))
    }

    @Test
    fun `IPC launch bundle passes shared public dirs and isolates Xposed scopes per userId`(@TempDir tempDir: File) =
        runTest {
            val fixture = createControllerFixture(tempDir)
            val apk = createFakeApk(File(tempDir, "demo.apk"))
            assertInstanceOf(AppResult.Success::class.java, fixture.controller.installFromApkPath(apk.absolutePath, 0))
            assertInstanceOf(AppResult.Success::class.java, fixture.controller.createAppClone("com.demo.app", 0))

            fixture.persistence.upsertModule(
                XposedModule("com.mod.x", "ModX", "1.0", 102, ModuleSource.LOCAL_IMPORTED, "/tmp/m.apk", true),
            )
            fixture.persistence.replaceAllScopesForModule(
                "com.mod.x",
                listOf(ModuleScope("com.mod.x", "com.demo.app", 1)),
            )
            val ipc = SandboxHostIpcBridge(
                hostPackageName = "com.modlab.sandbox",
                hostUid = 10421,
                pathLayout = fixture.layout,
                packageStore = fixture.store,
                packageInstaller = fixture.installer,
                persistence = fixture.persistence,
                coreCoordinator = fixture.coordinator,
                telemetrySink = object : BootstrapTelemetrySink {},
                snapshotStore = SandboxLaunchSnapshotStore(fixture.layout),
                sharedPublicDirsProvider = { setOf(SharedPublicDirectory.DOWNLOAD) },
            )
            val bundle0 = (ipc.prepareAndFetchLaunchBundle("com.demo.app", 0, 0) as AppResult.Success).data
            val bundle1 = (ipc.prepareAndFetchLaunchBundle("com.demo.app", 1, 1) as AppResult.Success).data
            assertTrue(bundle0.moduleCandidates.isEmpty())
            assertEquals(listOf("com.mod.x"), bundle1.moduleCandidates.map { it.packageName })
            assertTrue("/sdcard/Download" in bundle1.exemptIoPrefixes)
            assertTrue("/storage/emulated/1/Download" in bundle1.exemptIoPrefixes)
        }

    @Test
    fun `native IO bootstrap creates external mountpoint stubs for exempt shared public dirs`(@TempDir tempDir: File) {
        val sandboxRoot = File(tempDir, "sandbox").absolutePath
        val layout = SandboxPathLayout(sandboxRoot)
        val step = DefaultNativeIoBootstrapStep(
            nativeIoClient = object : NativeIoEngineClient {
                override fun initialize(debug: Boolean) = AppResult.Success(Unit)

                override fun syncRules(snapshot: IoRuleSnapshot) = AppResult.Success(Unit)

                override fun enableInterception() = AppResult.Success(Unit)

                override fun status() = NativeIoStatus(true, true, true, "BYTEHOOK", 1, 1)
            },
        )
        step.ensureGuestDirectoriesExist(
            layout = layout,
            userId = 0,
            packageName = "com.demo.app",
            exemptPrefixes = setOf("/sdcard/Download", "/storage/emulated/0/DCIM", "/sdcard/Android/data/evil"),
        )
        assertTrue(File(layout.externalStorageDir(0), "Download").isDirectory)
        assertTrue(File(layout.externalStorageDir(0), "DCIM").isDirectory)
        assertFalse(File(layout.externalStorageDir(0), "Android/data/evil").exists())
    }

    private fun seedUser0SampleFiles(layout: SandboxPathLayout) {
        val dataDir0 = File(layout.dataDir(0, "com.demo.app")).apply { mkdirs() }
        val extDir0 = File(layout.externalDataDir(0, "com.demo.app")).apply { mkdirs() }
        File(dataDir0, "shared_prefs/main.xml").apply {
            parentFile?.mkdirs()
            writeText("<map><string name=\"k\">v0</string></map>")
        }
        File(dataDir0, "code_cache/temp.dex").apply {
            parentFile?.mkdirs()
            writeText("skip-me")
        }
        File(extDir0, "files/note.txt").apply {
            parentFile?.mkdirs()
            writeText("external-note")
        }
    }

    private data class ControllerFixture(
        val layout: SandboxPathLayout,
        val persistence: InMemorySandboxPersistenceAdapter,
        val store: VirtualPackageStore,
        val installer: SandboxPackageInstaller,
        val slotPool: ProcessSlotPool,
        val coordinator: SandboxCoreCoordinator,
        val controller: ModLabSandboxAppController,
    )

    private fun createControllerFixture(tempDir: File): ControllerFixture {
        val layout = SandboxPathLayout(File(tempDir, "sandbox").absolutePath)
        val persistence = InMemorySandboxPersistenceAdapter()
        val store = VirtualPackageStore()
        val installer = SandboxPackageInstaller(layout, stubParser("com.demo.app"))
        val slotPool = ProcessSlotPool()
        val coordinator = SandboxCoreCoordinator(
            packageStore = store,
            componentResolver = VirtualComponentResolver(store),
            slotPool = slotPool,
            intentRewriter = StubIntentRewriter("com.modlab.sandbox"),
            processLauncher = NoOpLauncher,
        )
        val controller = ModLabSandboxAppController(persistence, installer, store, coordinator)
        return ControllerFixture(layout, persistence, store, installer, slotPool, coordinator, controller)
    }

    private fun stubParser(pkg: String): ApkPackageParser = object : ApkPackageParser {
        override fun parseArchive(
            apkPath: String,
            splitApkPaths: List<String>,
            userId: Int,
        ): AppResult<VirtualPackageRecord> = AppResult.Success(
            VirtualPackageRecord(
                packageName = pkg,
                label = "Demo",
                versionName = "1.0",
                versionCode = 1L,
                userId = userId,
                baseApkPath = apkPath,
                splitApkPaths = splitApkPaths,
                nativeLibDir = File(apkPath).parent.orEmpty(),
            ),
        )
    }

    private fun createFakeApk(file: File): File {
        ZipOutputStream(FileOutputStream(file)).use { zip ->
            zip.putNextEntry(ZipEntry("AndroidManifest.xml"))
            zip.write("stub".toByteArray())
            zip.closeEntry()
        }
        return file
    }

    private fun createZipSlipArchive(file: File): File {
        ZipOutputStream(FileOutputStream(file)).use { zip ->
            zip.putNextEntry(ZipEntry(SandboxBackupManifest.ENTRY_NAME))
            zip.write(
                """{"schemaVersion":1,"packageName":"com.demo.app","sourceUserId":0,"exportedAtMs":1}""".toByteArray(),
            )
            zip.closeEntry()
            zip.putNextEntry(ZipEntry("data/../../pwned.txt"))
            zip.write("evil".toByteArray())
            zip.closeEntry()
        }
        return file
    }

    private object NoOpLauncher : GuestProcessLauncher {
        override fun createTargetActivityIntent(packageName: String, className: String): Intent = Intent()

        override fun startStubActivity(stubIntent: Intent, slotIndex: Int): AppResult<Unit> = AppResult.Success(Unit)

        override fun terminateSlotProcess(slotIndex: Int, pid: Int?): AppResult<Unit> = AppResult.Success(Unit)
    }
}
