package com.modlab.sandbox.engine.sandbox.controller

import android.content.Intent
import android.os.IBinder
import app.cash.turbine.test
import com.modlab.sandbox.core.common.DispatcherProvider
import com.modlab.sandbox.core.error.AppResult
import com.modlab.sandbox.core.model.VirtualApp
import com.modlab.sandbox.engine.sandbox.diagnostics.ModLabEngineDiagnosticsProvider
import com.modlab.sandbox.engine.sandbox.ipc.SandboxHostIpcBridge
import com.modlab.sandbox.engine.sandbox.ipc.SandboxLaunchSnapshotStore
import com.modlab.sandbox.engine.sandbox.ipc.SlotDeathMonitor
import com.modlab.sandbox.engine.sandbox.ipc.SlotHeartbeatPayload
import com.modlab.sandbox.engine.sandbox.path.SandboxPathLayout
import com.modlab.sandbox.engine.sandbox.path.appIconFile
import com.modlab.sandbox.engine.sandbox.persistence.InMemorySandboxPersistenceAdapter
import com.modlab.sandbox.engine.sandbox.pkg.ApkPackageParser
import com.modlab.sandbox.engine.sandbox.pkg.AppIconExtractor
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
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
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

class VirtualAppIconHydratorTest {
    @Test
    fun `installer extracts icon on install and copies icon on clone`(@TempDir tempDir: File) = runTest {
        val layout = SandboxPathLayout(File(tempDir, "sandbox").absolutePath)
        val sourceApk = File(tempDir, "demo.apk").also(::createMinimalApkZip)
        val extractor = AppIconExtractor { _, targetIconFile, _ ->
            targetIconFile.parentFile?.mkdirs()
            targetIconFile.writeBytes(byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47))
            targetIconFile.absolutePath
        }
        val installer = SandboxPackageInstaller(
            pathLayout = layout,
            apkPackageParser = fakeApkParser("com.example.demo", "Demo App", layout),
            iconExtractor = extractor,
        )

        val installed = assertInstanceOf(
            AppResult.Success::class.java,
            installer.stageAndInstall(sourceApk.absolutePath),
        ).data as VirtualPackageRecord
        val primaryIcon = layout.appIconFile(0, "com.example.demo")
        assertEquals(primaryIcon.absolutePath, installed.iconPath)
        assertEquals(primaryIcon.absolutePath, installed.toVirtualApp().iconPath)
        assertTrue(primaryIcon.isFile)

        val cloned = assertInstanceOf(
            AppResult.Success::class.java,
            installer.cloneInstalledPackage("com.example.demo", sourceUserId = 0, targetUserId = 1),
        ).data as VirtualPackageRecord
        val cloneIcon = layout.appIconFile(1, "com.example.demo")
        assertEquals(cloneIcon.absolutePath, cloned.iconPath)
        assertTrue(cloneIcon.isFile)
    }

    @Test
    fun `lazy hydrator extracts missing icon for pre-3B app and emits updated iconPath`(@TempDir tempDir: File) =
        runTest {
            val dispatchers = testDispatchers(StandardTestDispatcher(testScheduler))
            val layout = SandboxPathLayout(File(tempDir, "sandbox").absolutePath)
            val baseApk = File(layout.baseApkPath(0, "com.example.legacy"))
            baseApk.parentFile?.mkdirs()
            createMinimalApkZip(baseApk)

            val persistence = InMemorySandboxPersistenceAdapter()
            persistence.upsertApp(VirtualApp("com.example.legacy", "Legacy App", "1.0", 1L, iconPath = null))
            var extractionCount = 0
            val hydrator = VirtualAppIconHydrator(
                pathLayout = layout,
                iconExtractor = AppIconExtractor { _, targetIconFile, _ ->
                    extractionCount++
                    writeDummyIcon(targetIconFile)
                },
                dispatchers = dispatchers,
            )
            val controller = buildController(
                layout = layout,
                persistence = persistence,
                store = VirtualPackageStore(),
                slotPool = ProcessSlotPool(),
                dispatchers = dispatchers,
                hydrator = hydrator,
            )

            controller.observeAllInstalledApps().test {
                assertEquals(null, awaitItem().single().iconPath)
                advanceUntilIdle()
                assertEquals(layout.appIconFile(0, "com.example.legacy").absolutePath, awaitItem().single().iconPath)
                assertEquals(1, extractionCount)
                cancelAndIgnoreRemainingEvents()
            }
        }

    @Test
    fun `binderDied immediately releases slot and updates observed VirtualApp isRunning to false`(
        @TempDir tempDir: File,
    ) = runTest {
        val dispatchers = testDispatchers(StandardTestDispatcher(testScheduler))
        val layout = SandboxPathLayout(File(tempDir, "sandbox").absolutePath)
        val persistence = InMemorySandboxPersistenceAdapter()
        val store = VirtualPackageStore()
        val slotPool = ProcessSlotPool()
        val coordinator = createCoordinator(store, slotPool)
        val record = (
            fakeApkParser("com.example.demo", "Demo", layout).parseArchive("/tmp/a.apk", emptyList(), 0)
                as AppResult.Success
            ).data
        store.put(record)
        persistence.upsertApp(record.toVirtualApp())

        val bridge = createDeathBridge(layout, store, persistence, slotPool, coordinator, backgroundScope)
        val controller = buildController(layout, persistence, store, slotPool, dispatchers, coordinator = coordinator)
        val recipientSlot = slot<IBinder.DeathRecipient>()
        val token = mockk<IBinder>(relaxed = true).also {
            every { it.linkToDeath(capture(recipientSlot), 0) } returns Unit
        }

        controller.observeInstalledApps().test {
            assertFalse(awaitItem().single().isRunning)
            assertInstanceOf(AppResult.Success::class.java, controller.launchApp("com.example.demo"))
            assertTrue(awaitItem().single().isRunning)

            val hb = bridge.handleSlotHeartbeat(SlotHeartbeatPayload(0, "com.example.demo", pid = 7777), token)
            assertInstanceOf(AppResult.Success::class.java, hb)

            recipientSlot.captured.binderDied()
            advanceUntilIdle()
            assertFalse(awaitItem().single().isRunning)
            assertEquals(0, slotPool.activeSlotCount())
            cancelAndIgnoreRemainingEvents()
        }
    }

    private fun writeDummyIcon(targetIconFile: File): String {
        targetIconFile.parentFile?.mkdirs()
        targetIconFile.writeBytes(byteArrayOf(1, 2, 3, 4))
        return targetIconFile.absolutePath
    }

    private fun buildController(
        layout: SandboxPathLayout,
        persistence: InMemorySandboxPersistenceAdapter,
        store: VirtualPackageStore,
        slotPool: ProcessSlotPool,
        dispatchers: DispatcherProvider,
        hydrator: VirtualAppIconHydrator = VirtualAppIconHydrator.noOp(layout, dispatchers),
        coordinator: SandboxCoreCoordinator = createCoordinator(store, slotPool),
    ): ModLabSandboxAppController = ModLabSandboxAppController(
        persistence = persistence,
        packageInstaller = SandboxPackageInstaller(layout, fakeApkParser("com.example.demo", "Demo", layout)),
        packageStore = store,
        coreCoordinator = coordinator,
        dispatchers = dispatchers,
        iconHydrator = hydrator,
    )

    private fun createDeathBridge(
        layout: SandboxPathLayout,
        store: VirtualPackageStore,
        persistence: InMemorySandboxPersistenceAdapter,
        slotPool: ProcessSlotPool,
        coordinator: SandboxCoreCoordinator,
        scope: kotlinx.coroutines.CoroutineScope,
    ): SandboxHostIpcBridge = SandboxHostIpcBridge(
        hostPackageName = "com.modlab.sandbox",
        hostUid = 10200,
        pathLayout = layout,
        packageStore = store,
        packageInstaller = SandboxPackageInstaller(layout, fakeApkParser("com.example.demo", "Demo", layout)),
        persistence = persistence,
        coreCoordinator = coordinator,
        telemetrySink = ModLabEngineDiagnosticsProvider(slotPool = slotPool),
        snapshotStore = SandboxLaunchSnapshotStore(layout),
        slotDeathMonitor = SlotDeathMonitor(),
        deathCleanupScope = scope,
    )

    private fun createCoordinator(store: VirtualPackageStore, slotPool: ProcessSlotPool): SandboxCoreCoordinator =
        SandboxCoreCoordinator(
            packageStore = store,
            componentResolver = VirtualComponentResolver(store),
            slotPool = slotPool,
            intentRewriter = StubIntentRewriter("com.modlab.sandbox", fakeCarrier()),
            processLauncher = object : GuestProcessLauncher {
                override fun createTargetActivityIntent(packageName: String, className: String): Intent =
                    mockk(relaxed = true)

                override fun startStubActivity(stubIntent: Intent, slotIndex: Int) = AppResult.Success(Unit)

                override fun terminateSlotProcess(slotIndex: Int, pid: Int?) = AppResult.Success(Unit)
            },
        )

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
}
