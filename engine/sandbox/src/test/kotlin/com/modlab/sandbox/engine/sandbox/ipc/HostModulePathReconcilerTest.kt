package com.modlab.sandbox.engine.sandbox.ipc

import com.modlab.sandbox.core.error.AppResult
import com.modlab.sandbox.core.error.EngineError
import com.modlab.sandbox.core.model.ModuleHostingMode
import com.modlab.sandbox.core.model.ModuleScope
import com.modlab.sandbox.core.model.ModuleSource
import com.modlab.sandbox.core.model.VirtualApp
import com.modlab.sandbox.core.model.XposedModule
import com.modlab.sandbox.engine.sandbox.controller.SandboxPackageInstaller
import com.modlab.sandbox.engine.sandbox.path.SandboxPathLayout
import com.modlab.sandbox.engine.sandbox.persistence.InMemorySandboxPersistenceAdapter
import com.modlab.sandbox.engine.sandbox.pkg.VirtualPackageRecord
import com.modlab.sandbox.engine.sandbox.pkg.VirtualPackageStore
import com.modlab.sandbox.engine.sandbox.process.ProcessSlotPool
import com.modlab.sandbox.engine.sandbox.process.SandboxCoreCoordinator
import com.modlab.sandbox.engine.sandbox.process.StubIntentRewriter
import com.modlab.sandbox.engine.xposed.XposedModuleMetadataParser
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class HostModulePathReconcilerTest {
    @TempDir
    lateinit var tempDir: File

    @Test
    fun `reconciles updated host sourceDir and versionName while preserving enabled and compat options`() = runTest {
        val oldApk = writeModuleApk("old.apk", name = "Mod Old", scopes = "com.example.target")
        val newApk = writeModuleApk("new.apk", name = "Mod New", scopes = "com.example.target\ncom.example.extra")
        val persistence = InMemorySandboxPersistenceAdapter()
        val existing = XposedModule(
            packageName = "com.example.hostmod",
            name = "Mod Old",
            versionName = "1.0.0",
            apiVersion = 102,
            source = ModuleSource.HOST_INSTALLED,
            apkPath = oldApk.absolutePath,
            isEnabled = true,
            defaultScopes = listOf("com.example.target"),
            hostingMode = ModuleHostingMode.SANDBOX_SAME_UID,
            advertiseSystemCapCompat = true,
        )
        persistence.upsertModule(existing)

        val reconciler = HostModulePathReconciler(
            persistence = persistence,
            packageLookup = HostModulePackageLookup {
                HostModulePackageState.Installed(
                    packageName = existing.packageName,
                    label = "Mod New",
                    versionName = "2.0.0",
                    sourceDir = newApk.absolutePath,
                    hasXposedServiceProvider = true,
                )
            },
        )

        val resolved = reconciler.reconcileForLaunch(listOf(existing), targetPackageName = "com.example.target")
        assertEquals(1, resolved.size)
        val updated = resolved.single()
        assertEquals(newApk.absolutePath, updated.apkPath)
        assertEquals("2.0.0", updated.versionName)
        assertEquals("Mod New", updated.name)
        assertEquals(listOf("com.example.target", "com.example.extra"), updated.defaultScopes)
        assertTrue(updated.isEnabled)
        assertEquals(ModuleHostingMode.SANDBOX_SAME_UID, updated.hostingMode)
        assertTrue(updated.advertiseSystemCapCompat)

        val persisted = (persistence.getModule(existing.packageName) as AppResult.Success).data!!
        assertEquals(newApk.absolutePath, persisted.apkPath)
        assertEquals("2.0.0", persisted.versionName)
        assertTrue(persisted.isEnabled && persisted.advertiseSystemCapCompat)
        assertEquals(ModuleHostingMode.SANDBOX_SAME_UID, persisted.hostingMode)
    }

    @Test
    fun `prunes uninstalled host module and records diagnostic without passing dead path`() = runTest {
        val persistence = InMemorySandboxPersistenceAdapter()
        val existing = XposedModule(
            packageName = "com.example.removedmod",
            name = "Removed",
            versionName = "1.0.0",
            apiVersion = 102,
            source = ModuleSource.HOST_INSTALLED,
            apkPath = File(tempDir, "deleted.apk").absolutePath,
            isEnabled = true,
        )
        persistence.upsertModule(existing)
        persistence.replaceAllScopesForModule(
            existing.packageName,
            listOf(ModuleScope(existing.packageName, "com.example.target", 0)),
        )
        val diagnostics = mutableListOf<EngineError.Xposed>()

        val reconciler = HostModulePathReconciler(
            persistence = persistence,
            packageLookup = HostModulePackageLookup { HostModulePackageState.NotInstalled },
            onDiagnostic = { _, err -> diagnostics.add(err) },
        )

        val resolved = reconciler.reconcileForLaunch(listOf(existing), targetPackageName = "com.example.target")
        assertTrue(resolved.isEmpty())
        assertEquals(1, diagnostics.size)
        assertEquals(HostModulePathReconciler.CODE_HOST_MODULE_UNINSTALLED, diagnostics.single().code)
        assertNull((persistence.getModule(existing.packageName) as AppResult.Success).data)
    }

    @Test
    fun `excludes corrupt apk from launch with diagnostic while keeping persisted module record`() = runTest {
        val corruptApk = File(tempDir, "corrupt.apk").apply { writeText("corrupted-zip") }
        val persistence = InMemorySandboxPersistenceAdapter()
        val existing = XposedModule(
            packageName = "com.example.corruptmod",
            name = "Corrupt",
            versionName = "1.0.0",
            apiVersion = 102,
            source = ModuleSource.HOST_INSTALLED,
            apkPath = File(tempDir, "old_missing.apk").absolutePath,
            isEnabled = true,
            hostingMode = ModuleHostingMode.SANDBOX_SAME_UID,
        )
        persistence.upsertModule(existing)
        val diagnostics = mutableListOf<EngineError.Xposed>()

        val reconciler = HostModulePathReconciler(
            persistence = persistence,
            packageLookup = HostModulePackageLookup {
                HostModulePackageState.Installed(
                    packageName = existing.packageName,
                    label = "Corrupt",
                    versionName = "1.1.0",
                    sourceDir = corruptApk.absolutePath,
                )
            },
            onDiagnostic = { _, err -> diagnostics.add(err) },
        )

        val resolved = reconciler.reconcileForLaunch(listOf(existing), targetPackageName = "com.example.target")
        assertTrue(resolved.isEmpty())
        assertEquals(1, diagnostics.size)
        assertEquals(XposedModuleMetadataParser.CODE_APK_CORRUPT, diagnostics.single().code)
        val retained = (persistence.getModule(existing.packageName) as AppResult.Success).data!!
        assertTrue(retained.isEnabled && retained.isSandboxSameUidHosted)
    }

    @Test
    fun `SandboxHostIpcBridge excludes unmatched modules from unrelated zero-module guest launch bundle`() = runTest {
        val guestApk = File(tempDir, "guest.apk").apply { writeBytes(byteArrayOf(1, 2, 3)) }
        val guestRecord = VirtualPackageRecord(
            packageName = "com.example.zero.probe",
            label = "Probe",
            versionName = "1.0",
            versionCode = 1L,
            baseApkPath = guestApk.absolutePath,
            nativeLibDir = File(tempDir, "lib").absolutePath,
        )
        val persistence = InMemorySandboxPersistenceAdapter().apply {
            upsertModule(sampleHostModule("com.mod.empty.scope", "m1.apk", defaultScopes = emptyList()))
            upsertModule(sampleHostModule("com.mod.other.default", "m2.apk", defaultScopes = listOf("com.other.app")))
        }
        val bridge = createMinimalBridge(guestRecord, persistence)

        val result = bridge.prepareAndFetchLaunchBundle(guestRecord.packageName, VirtualApp.DEFAULT_USER_ID, 0)
        val bundle = assertInstanceOf(AppResult.Success::class.java, result).data as GuestLaunchBundle
        assertTrue(bundle.moduleCandidates.isEmpty())
        assertTrue(bundle.activeModulePackages.isEmpty())
    }

    private fun sampleHostModule(pkg: String, apkName: String, defaultScopes: List<String>): XposedModule =
        XposedModule(
            packageName = pkg,
            name = pkg,
            versionName = "1.0",
            apiVersion = 102,
            source = ModuleSource.HOST_INSTALLED,
            apkPath = writeModuleApk(apkName, pkg, defaultScopes.joinToString("\n")).absolutePath,
            isEnabled = true,
            defaultScopes = defaultScopes,
        )

    private suspend fun createMinimalBridge(
        guestRecord: VirtualPackageRecord,
        persistence: InMemorySandboxPersistenceAdapter,
    ): SandboxHostIpcBridge {
        val layout = SandboxPathLayout(File(tempDir, "sandbox").absolutePath)
        val store = VirtualPackageStore().apply { put(guestRecord) }
        val coordinator = SandboxCoreCoordinator(
            packageStore = store,
            componentResolver = com.modlab.sandbox.engine.sandbox.pkg.VirtualComponentResolver(store),
            slotPool = ProcessSlotPool(),
            intentRewriter = StubIntentRewriter("com.modlab.sandbox"),
            processLauncher = mockk(relaxed = true),
        )
        return SandboxHostIpcBridge(
            hostPackageName = "com.modlab.sandbox",
            hostUid = 10426,
            pathLayout = layout,
            packageStore = store,
            packageInstaller = SandboxPackageInstaller(layout, mockk(relaxed = true)),
            persistence = persistence,
            coreCoordinator = coordinator,
            telemetrySink = mockk(relaxed = true),
            snapshotStore = SandboxLaunchSnapshotStore(layout),
        )
    }

    private fun writeModuleApk(fileName: String, name: String, scopes: String): File {
        val file = File(tempDir, fileName)
        ZipOutputStream(file.outputStream()).use { zos ->
            val entries = buildMap {
                put(XposedModuleMetadataParser.ENTRY_MODULE_PROP, "minApiVersion=102\nname=$name\nstaticScope=false")
                put(XposedModuleMetadataParser.ENTRY_JAVA_INIT, "com.example.mod.Entry")
                if (scopes.isNotBlank()) {
                    put(XposedModuleMetadataParser.ENTRY_SCOPE_LIST, scopes)
                }
            }
            for ((path, content) in entries) {
                zos.putNextEntry(ZipEntry(path))
                zos.write(content.toByteArray(Charsets.UTF_8))
                zos.closeEntry()
            }
        }
        return file
    }
}
