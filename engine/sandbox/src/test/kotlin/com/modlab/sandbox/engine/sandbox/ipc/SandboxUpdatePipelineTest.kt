package com.modlab.sandbox.engine.sandbox.ipc

import android.content.Intent
import com.modlab.sandbox.core.error.AppResult
import com.modlab.sandbox.core.model.VirtualApp
import com.modlab.sandbox.engine.sandbox.bootstrap.DefaultBinderProxyBootstrapStep
import com.modlab.sandbox.engine.sandbox.bootstrap.GuestBootstrapRequest
import com.modlab.sandbox.engine.sandbox.bootstrap.GuestPackageInstallInterceptor
import com.modlab.sandbox.engine.sandbox.bootstrap.GuestSlotProcessRouter
import com.modlab.sandbox.engine.sandbox.controller.SandboxPackageInstaller
import com.modlab.sandbox.engine.sandbox.diagnostics.ModLabEngineDiagnosticsProvider
import com.modlab.sandbox.engine.sandbox.path.SandboxPathLayout
import com.modlab.sandbox.engine.sandbox.persistence.InMemorySandboxPersistenceAdapter
import com.modlab.sandbox.engine.sandbox.pkg.VirtualComponentResolver
import com.modlab.sandbox.engine.sandbox.pkg.VirtualPackageRecord
import com.modlab.sandbox.engine.sandbox.pkg.VirtualPackageStore
import com.modlab.sandbox.engine.sandbox.process.GuestProcessLauncher
import com.modlab.sandbox.engine.sandbox.process.ProcessSlotPool
import com.modlab.sandbox.engine.sandbox.process.SandboxCoreCoordinator
import com.modlab.sandbox.engine.sandbox.process.SandboxInstallContract
import com.modlab.sandbox.engine.sandbox.process.StubIntentRewriter
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

class SandboxUpdatePipelineTest {
    @TempDir
    lateinit var tempDir: File

    @Test
    fun `buildLaunchBundle clears realInstall paths when host APK version or size differs from sandbox upgrade`() =
        runTest {
            val layout = SandboxPathLayout(File(tempDir, "sandbox").absolutePath)
            val hostApkV1 = File(tempDir, "host_v1.apk").apply { writeBytes(ByteArray(128) { 1 }) }
            val sandboxApkV2 = File(tempDir, "sandbox_v2.apk").apply { writeBytes(ByteArray(256) { 2 }) }
            val hostLibDir = File(tempDir, "host_lib").apply { mkdirs() }
            val pkg = VirtualPackageRecord(
                packageName = "com.example.upgraded",
                label = "Upgraded",
                versionName = "2.0.0",
                versionCode = 2L,
                baseApkPath = sandboxApkV2.absolutePath,
                nativeLibDir = File(tempDir, "sandbox_lib").absolutePath,
            )
            val bridge = createBridgeWithHostResolver(layout, pkg) { _, _ ->
                RealInstallPaths(
                    sourceDir = hostApkV1.absolutePath,
                    nativeLibraryDir = hostLibDir.absolutePath,
                    versionCode = 1L,
                )
            }

            val result = bridge.prepareAndFetchLaunchBundle(pkg.packageName, VirtualApp.DEFAULT_USER_ID, slotIndex = 0)
            val bundle = assertInstanceOf(AppResult.Success::class.java, result).data as GuestLaunchBundle
            assertEquals("", bundle.realInstallSourceDir)
            assertTrue(bundle.realInstallSplitDirs.isEmpty())
            assertEquals("", bundle.realInstallNativeLibDir)
            assertNull(bundle.realInstallNativeLibDirSafe)
            assertEquals(sandboxApkV2.absolutePath, bundle.packageRecord.baseApkPath)
        }

    @Test
    fun `buildLaunchBundle keeps realInstall paths only when versionCode, base size, and split count all match`() =
        runTest {
            val layout = SandboxPathLayout(File(tempDir, "sandbox_match").absolutePath)
            val hostApk = File(tempDir, "host_same.apk").apply { writeBytes(ByteArray(320) { 7 }) }
            val sandboxApk = File(tempDir, "sandbox_same.apk").apply { writeBytes(ByteArray(320) { 7 }) }
            val splitA = File(tempDir, "split_a.apk").apply { writeBytes(ByteArray(32)) }
            val hostLibDir = File(tempDir, "host_lib_match").apply { mkdirs() }
            val pkg = matchedPackageRecord(sandboxApk, listOf(splitA.absolutePath))

            val matched = fetchBundle(layout, pkg, hostApk, listOf(splitA.absolutePath), hostLibDir, versionCode = 2L)
            assertEquals(hostApk.absolutePath, matched.realInstallSourceDir)
            assertEquals(listOf(splitA.absolutePath), matched.realInstallSplitDirs)
            assertEquals(hostLibDir.absolutePath, matched.realInstallNativeLibDir)

            val hostRebuilt = File(tempDir, "host_rebuilt.apk").apply { writeBytes(ByteArray(321) { 9 }) }
            val cleared = fetchBundle(layout, pkg, hostRebuilt, listOf(splitA.absolutePath), hostLibDir, 2L)
            assertEquals("", cleared.realInstallSourceDir)
            assertTrue(cleared.realInstallSplitDirs.isEmpty())
            assertEquals("", cleared.realInstallNativeLibDir)
        }

    @Test
    fun `SandboxLaunchSnapshotStore clearByPackage removes only matching package and userId snapshots`() = runTest {
        val layout = SandboxPathLayout(File(tempDir, "sandbox_snap").absolutePath)
        val snapshotStore = SandboxLaunchSnapshotStore(layout)
        val pkgAUser0 = VirtualPackageRecord(
            packageName = "com.example.alpha",
            label = "Alpha",
            versionName = "1.0",
            versionCode = 1L,
            userId = 0,
            baseApkPath = File(tempDir, "a0.apk").absolutePath,
            nativeLibDir = File(tempDir, "lib_a0").absolutePath,
        )
        val pkgAUser1 = pkgAUser0.copy(userId = 1)
        val pkgBUser0 = pkgAUser0.copy(packageName = "com.example.beta")

        snapshotStore.write(sampleBundle(slotIndex = 0, record = pkgAUser0))
        snapshotStore.write(sampleBundle(slotIndex = 1, record = pkgAUser1))
        snapshotStore.write(sampleBundle(slotIndex = 2, record = pkgBUser0))

        val removed = snapshotStore.clearByPackage("com.example.alpha", userId = 0)
        assertEquals(1, removed)
        assertNull((snapshotStore.read(0) as AppResult.Success).data)
        assertNotNull((snapshotStore.read(1) as AppResult.Success).data)
        assertNotNull((snapshotStore.read(2) as AppResult.Success).data)
    }

    @Test
    fun `createGuardedStartActivityDelegate forwards hasResultTo and resolvedType without swallowing overloads`() {
        val apkFile = File(tempDir, "no_suffix_payload").apply {
            writeBytes(byteArrayOf(0x50, 0x4B, 0x03, 0x04, 0x10, 0x20))
        }
        var capturedHasResultTo: Boolean? = null
        var capturedResolvedType: String? = null
        val stubRewritten = mockk<Intent>(relaxed = true)
        val innerDelegate = object : com.modlab.sandbox.engine.binder.proxies.ActivityStartIntentDelegate {
            override fun rewriteStartIntent(methodName: String, intent: Intent): Intent? = null

            override fun rewriteStartIntent(
                methodName: String,
                intent: Intent,
                hasResultTo: Boolean,
                resolvedType: String?,
            ): Intent {
                capturedHasResultTo = hasResultTo
                capturedResolvedType = resolvedType
                return stubRewritten
            }
        }
        val mockRouter = mockk<GuestSlotProcessRouter> {
            every { createStartActivityDelegate() } returns innerDelegate
        }
        val store = VirtualPackageStore()
        val step = DefaultBinderProxyBootstrapStep(
            packageStore = store,
            componentResolver = VirtualComponentResolver(store),
            intentRewriter = StubIntentRewriter("com.modlab.sandbox"),
        )
        val result = step.createGuardedStartActivityDelegate(mockRouter).rewriteStartIntent(
            methodName = "startActivity",
            intent = mockSuffixLessFileViewIntent(apkFile),
            hasResultTo = true,
            resolvedType = SandboxInstallContract.APK_MIME_TYPE,
        )
        assertEquals(stubRewritten, result)
        assertEquals(true, capturedHasResultTo)
        assertEquals(SandboxInstallContract.APK_MIME_TYPE, capturedResolvedType)
    }

    @Test
    fun `GuestSlotProcessRouter forwards resolvedType into GuestPackageInstallInterceptor`() {
        val layout = SandboxPathLayout(File(tempDir, "sandbox_router").absolutePath)
        val apkFile = File(tempDir, "router_payload").apply {
            writeBytes(byteArrayOf(0x50, 0x4B, 0x03, 0x04, 0x10, 0x20))
        }
        val stubRewritten = mockk<Intent>(relaxed = true)
        val installIntent = mockSuffixLessFileViewIntent(apkFile)
        val interceptor = mockk<GuestPackageInstallInterceptor> {
            every { interceptIfPackageInstall(installIntent, SandboxInstallContract.APK_MIME_TYPE) } returns
                stubRewritten
        }
        val store = VirtualPackageStore()
        val router = GuestSlotProcessRouter(
            request = GuestBootstrapRequest(
                slotIndex = 0,
                sandboxRoot = layout.sandboxRoot,
                hostPackageName = "com.modlab.sandbox",
                hostUid = 10200,
                packageRecord = matchedPackageRecord(apkFile, emptyList()),
            ),
            packageStore = store,
            componentResolver = VirtualComponentResolver(store),
            intentRewriter = StubIntentRewriter("com.modlab.sandbox"),
            packageInstallInterceptor = interceptor,
        )
        val result = router.createStartActivityDelegate().rewriteStartIntent(
            methodName = "startActivity",
            intent = installIntent,
            hasResultTo = true,
            resolvedType = SandboxInstallContract.APK_MIME_TYPE,
        )
        assertEquals(stubRewritten, result)
    }

    private fun matchedPackageRecord(sandboxApk: File, splits: List<String>) = VirtualPackageRecord(
        packageName = "com.example.matched",
        label = "Matched",
        versionName = "2.0.0",
        versionCode = 2L,
        baseApkPath = sandboxApk.absolutePath,
        splitApkPaths = splits,
        nativeLibDir = File(tempDir, "sandbox_lib_match").absolutePath,
    )

    private suspend fun fetchBundle(
        layout: SandboxPathLayout,
        pkg: VirtualPackageRecord,
        hostApk: File,
        splits: List<String>,
        hostLibDir: File,
        versionCode: Long,
    ): GuestLaunchBundle {
        val bridge = createBridgeWithHostResolver(layout, pkg) { _, _ ->
            RealInstallPaths(hostApk.absolutePath, splits, hostLibDir.absolutePath, versionCode)
        }
        val res = bridge.prepareAndFetchLaunchBundle(pkg.packageName, VirtualApp.DEFAULT_USER_ID, slotIndex = 1)
        return assertInstanceOf(AppResult.Success::class.java, res).data as GuestLaunchBundle
    }

    private fun mockSuffixLessFileViewIntent(apkFile: File): Intent {
        val uri = mockk<android.net.Uri>(relaxed = true) {
            every { scheme } returns "file"
            every { path } returns apkFile.absolutePath
            every { lastPathSegment } returns apkFile.name
        }
        return mockk(relaxed = true) {
            every { action } returns Intent.ACTION_VIEW
            every { type } returns null
            every { data } returns uri
            every { clipData } returns null
            every { component } returns null
        }
    }

    private suspend fun createBridgeWithHostResolver(
        layout: SandboxPathLayout,
        pkg: VirtualPackageRecord,
        resolver: (String, Int) -> RealInstallPaths?,
    ): SandboxHostIpcBridge {
        val store = VirtualPackageStore().apply { put(pkg) }
        val slotPool = ProcessSlotPool()
        val launcher = object : GuestProcessLauncher {
            override fun createTargetActivityIntent(packageName: String, className: String): Intent =
                mockk(relaxed = true)

            override fun startStubActivity(stubIntent: Intent, slotIndex: Int): AppResult<Unit> =
                AppResult.Success(Unit)

            override fun terminateSlotProcess(slotIndex: Int, pid: Int?): AppResult<Unit> = AppResult.Success(Unit)
        }
        val coordinator = SandboxCoreCoordinator(
            packageStore = store,
            componentResolver = VirtualComponentResolver(store),
            slotPool = slotPool,
            intentRewriter = StubIntentRewriter("com.modlab.sandbox"),
            processLauncher = launcher,
        )
        return SandboxHostIpcBridge(
            hostPackageName = "com.modlab.sandbox",
            hostUid = 10200,
            pathLayout = layout,
            packageStore = store,
            packageInstaller = SandboxPackageInstaller(layout, mockk(relaxed = true)),
            persistence = InMemorySandboxPersistenceAdapter(),
            coreCoordinator = coordinator,
            telemetrySink = ModLabEngineDiagnosticsProvider(slotPool = slotPool),
            snapshotStore = SandboxLaunchSnapshotStore(layout),
            realInstallPathResolver = resolver,
        )
    }

    private fun sampleBundle(slotIndex: Int, record: VirtualPackageRecord): GuestLaunchBundle = GuestLaunchBundle(
        slotIndex = slotIndex,
        sandboxRoot = tempDir.absolutePath,
        hostPackageName = "com.modlab.sandbox",
        hostUid = 10200,
        packageRecord = record.toDto(),
    )
}
