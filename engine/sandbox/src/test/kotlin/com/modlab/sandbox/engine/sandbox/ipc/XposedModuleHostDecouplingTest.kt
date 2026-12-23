package com.modlab.sandbox.engine.sandbox.ipc

import android.content.ComponentName
import android.content.Intent
import android.os.IBinder
import com.modlab.sandbox.core.error.AppResult
import com.modlab.sandbox.core.model.ModuleHostingMode
import com.modlab.sandbox.core.model.ModuleScope
import com.modlab.sandbox.core.model.ModuleSource
import com.modlab.sandbox.core.model.StealthPolicy
import com.modlab.sandbox.core.model.VirtualApp
import com.modlab.sandbox.core.model.XposedModule
import com.modlab.sandbox.engine.sandbox.bootstrap.GuestBootstrapRequest
import com.modlab.sandbox.engine.sandbox.bootstrap.GuestSlotProcessRouter
import com.modlab.sandbox.engine.sandbox.controller.SandboxPackageInstaller
import com.modlab.sandbox.engine.sandbox.path.SandboxPathLayout
import com.modlab.sandbox.engine.sandbox.persistence.InMemorySandboxPersistenceAdapter
import com.modlab.sandbox.engine.sandbox.persistence.StealthPolicyProvider
import com.modlab.sandbox.engine.sandbox.pkg.VirtualComponentKind
import com.modlab.sandbox.engine.sandbox.pkg.VirtualComponentRecord
import com.modlab.sandbox.engine.sandbox.pkg.VirtualComponentResolver
import com.modlab.sandbox.engine.sandbox.pkg.VirtualPackageRecord
import com.modlab.sandbox.engine.sandbox.pkg.VirtualPackageStore
import com.modlab.sandbox.engine.sandbox.process.ProcessSlotPool
import com.modlab.sandbox.engine.sandbox.process.SandboxCoreCoordinator
import com.modlab.sandbox.engine.sandbox.process.StubIntentRewriter
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

class XposedModuleHostDecouplingTest {
    @TempDir
    lateinit var tempDir: File

    @Test
    fun `host-installed Xposed module is excluded from sandboxPackageNames and passes through providers`() = runTest {
        val layout = SandboxPathLayout(File(tempDir, "sandbox").absolutePath)
        val guestRecord = sampleRecord("com.example.guest")
        val hostModuleRecord = sampleRecord(
            packageName = "com.example.host.xposedmod",
            providerAuthority = "com.example.host.xposedmod.admission",
        )
        val persistence = InMemorySandboxPersistenceAdapter().apply {
            upsertApp(VirtualApp(guestRecord.packageName, guestRecord.label, "1.0", 1L))
            upsertApp(VirtualApp(hostModuleRecord.packageName, hostModuleRecord.label, "1.0", 1L))
            upsertModule(
                XposedModule(
                    packageName = hostModuleRecord.packageName,
                    name = "Host Module",
                    versionName = "1.0",
                    apiVersion = 102,
                    source = ModuleSource.HOST_INSTALLED,
                    apkPath = hostModuleRecord.baseApkPath,
                    isEnabled = true,
                ),
            )
        }
        val store = VirtualPackageStore().apply {
            put(guestRecord)
            put(hostModuleRecord)
        }
        val bridge = createBridge(layout, store, persistence, StealthPolicy(enabled = true, interceptRawSyscall = true))

        val guestBundle = (
            bridge.prepareAndFetchLaunchBundle(guestRecord.packageName, VirtualApp.DEFAULT_USER_ID, slotIndex = 0)
                as AppResult.Success
            ).data
        assertTrue(guestRecord.packageName in guestBundle.sandboxPackageNames)
        assertFalse(hostModuleRecord.packageName in guestBundle.sandboxPackageNames)
        assertEquals(listOf(hostModuleRecord.packageName), guestBundle.hostInstalledModulePackages)

        val providerResolution = bridge.handleResolveProviderAuthorityJson(
            authority = "com.example.host.xposedmod.admission",
            userId = VirtualApp.DEFAULT_USER_ID,
        )
        assertInstanceOf(AppResult.Failure::class.java, providerResolution)
    }

    @Test
    fun `known Xposed module hosted in sandbox forces StealthPolicy DISABLED and empty moduleCandidates`() = runTest {
        val layout = SandboxPathLayout(File(tempDir, "sandbox_light").absolutePath)
        val localModRecord = sampleRecord("com.example.local.xposedmod")
        val otherMod = XposedModule(
            packageName = "com.example.other.mod",
            name = "Other Mod",
            versionName = "1.0",
            apiVersion = 102,
            source = ModuleSource.HOST_INSTALLED,
            apkPath = File(tempDir, "other.apk").apply { writeBytes(byteArrayOf(1)) }.absolutePath,
            isEnabled = true,
        )
        val persistence = InMemorySandboxPersistenceAdapter().apply {
            upsertApp(VirtualApp(localModRecord.packageName, localModRecord.label, "1.0", 1L))
            upsertModules(
                listOf(
                    XposedModule(
                        packageName = localModRecord.packageName,
                        name = "Local Mod",
                        versionName = "1.0",
                        apiVersion = 102,
                        source = ModuleSource.LOCAL_IMPORTED,
                        apkPath = localModRecord.baseApkPath,
                        isEnabled = true,
                    ),
                    otherMod,
                ),
            )
            replaceAllScopesForModule(
                otherMod.packageName,
                listOf(ModuleScope(otherMod.packageName, localModRecord.packageName, VirtualApp.DEFAULT_USER_ID)),
            )
        }
        val store = VirtualPackageStore().apply { put(localModRecord) }
        val bridge = createBridge(layout, store, persistence, StealthPolicy(enabled = true, interceptRawSyscall = true))

        val modBundle = (
            bridge.prepareAndFetchLaunchBundle(localModRecord.packageName, VirtualApp.DEFAULT_USER_ID, slotIndex = 0)
                as AppResult.Success
            ).data
        assertEquals(StealthPolicy.DISABLED.toDto(), modBundle.stealthPolicy)
        assertTrue(modBundle.moduleCandidates.isEmpty())
        assertTrue(modBundle.explicitScopes.isEmpty())
        assertTrue(modBundle.hiddenPackageNames.isEmpty())
        assertTrue(modBundle.activeModulePackages.isEmpty())
    }

    @Test
    fun `GuestSlotProcessRouter passes through provider broadcast and activity intents for host modules`() = runTest {
        val guestRecord = sampleRecord("com.example.guest")
        val hostModuleRecord = sampleRecord(
            packageName = "com.example.host.xposedmod",
            providerAuthority = "com.example.host.xposedmod.admission",
        )
        val store = VirtualPackageStore().apply {
            put(guestRecord)
            put(hostModuleRecord)
        }
        val router = GuestSlotProcessRouter(
            request = GuestBootstrapRequest(
                hostPackageName = "com.modlab.sandbox",
                packageRecord = guestRecord,
                slotIndex = 0,
                sandboxRoot = tempDir.absolutePath,
                hostInstalledModulePackages = setOf(hostModuleRecord.packageName),
                sandboxPackageNames = setOf(guestRecord.packageName),
            ),
            packageStore = store,
            componentResolver = VirtualComponentResolver(store),
            intentRewriter = StubIntentRewriter("com.modlab.sandbox"),
        )

        assertNull(router.resolveStubProvider("com.example.host.xposedmod.admission"))
        assertFalse(router.isSiblingVirtualBroadcastTarget(hostModuleRecord.packageName))

        val hostModActivityIntent = mockk<Intent>(relaxed = true).apply {
            val comp = mockk<ComponentName>(relaxed = true).apply {
                every { packageName } returns hostModuleRecord.packageName
                every { className } returns "${hostModuleRecord.packageName}.ManagerActivity"
            }
            every { component } returns comp
        }
        assertNull(router.createStartActivityDelegate().rewriteStartIntent("startActivity", hostModActivityIntent))
    }

    @Test
    fun `HostXposedServiceHandshakeClient delivers SendBinder and degrades gracefully on SecurityException`() {
        val fakeBinder = mockk<IBinder>(relaxed = true)
        var capturedAuthority: String? = null
        var capturedBinder: IBinder? = null
        val okClient = HostXposedServiceHandshakeClient(
            hostPackageInstalledChecker = { true },
            providerAuthorityResolver = { pkg -> "$pkg.XposedService" },
            serviceBinderProvider = { AppResult.Success(fakeBinder) },
            providerCaller = { authority, binder ->
                capturedAuthority = authority
                capturedBinder = binder
                true
            },
        )
        val okResult = okClient.deliverBinderToHostModule("com.example.host.xposedmod")
        assertEquals(AppResult.Success(true), okResult)
        assertEquals("com.example.host.xposedmod.XposedService", capturedAuthority)
        assertEquals(fakeBinder, capturedBinder)

        val deniedClient = HostXposedServiceHandshakeClient(
            hostPackageInstalledChecker = { true },
            providerAuthorityResolver = { pkg -> "$pkg.XposedService" },
            serviceBinderProvider = { AppResult.Success(fakeBinder) },
            providerCaller = { _, _ -> throw SecurityException("Permission Denial") },
        )
        assertEquals(AppResult.Success(false), deniedClient.deliverBinderToHostModule("com.example.host.xposedmod"))
    }

    @Test
    fun `SANDBOX_SAME_UID routes only opted-in module to sandbox while preserving guest stealth and HOST_DIRECT`() =
        runTest {
            val layout = SandboxPathLayout(File(tempDir, "sandbox_same_uid").absolutePath)
            val store = VirtualPackageStore()
            val persistence = InMemorySandboxPersistenceAdapter()
            val guestRecord = sampleRecord("com.example.guest")
            val directModRecord = sampleRecord("com.example.direct.mod", "com.example.direct.mod.provider")
            val sameUidModRecord = sampleRecord("com.example.sameuid.mod", "com.example.sameuid.mod.admission")
            listOf(guestRecord, directModRecord, sameUidModRecord).forEach { rec ->
                store.put(rec)
                persistence.upsertApp(VirtualApp(rec.packageName, rec.packageName, "1.0", 1L))
            }
            persistence.upsertModule(sampleModule(directModRecord.packageName, apkPath = directModRecord.baseApkPath))
            persistence.upsertModule(
                sampleModule(
                    sameUidModRecord.packageName,
                    apkPath = sameUidModRecord.baseApkPath,
                    hostingMode = ModuleHostingMode.SANDBOX_SAME_UID,
                    advertiseSystemCapCompat = true,
                ),
            )
            val guestStealth =
                StealthPolicy(enabled = true, hideProcMapsAndMountInfo = true, interceptRawSyscall = true)
            val bridge = createBridge(layout, store, persistence, guestStealth)

            val guestBundle = assertInstanceOf(
                AppResult.Success::class.java,
                bridge.prepareAndFetchLaunchBundle(guestRecord.packageName, 0, slotIndex = 0),
            ).data as GuestLaunchBundle
            assertTrue(sameUidModRecord.packageName in guestBundle.sandboxPackageNames)
            assertFalse(directModRecord.packageName in guestBundle.sandboxPackageNames)
            assertTrue(directModRecord.packageName in guestBundle.hostInstalledModulePackages)
            assertFalse(sameUidModRecord.packageName in guestBundle.hostInstalledModulePackages)
            assertTrue(guestBundle.stealthPolicy.enabled && guestBundle.stealthPolicy.interceptRawSyscall)

            assertInstanceOf(
                AppResult.Failure::class.java,
                bridge.handleResolveProviderAuthorityJson("com.example.direct.mod.provider", 0),
            )
            assertInstanceOf(
                AppResult.Success::class.java,
                bridge.handleResolveProviderAuthorityJson("com.example.sameuid.mod.admission", 0),
            )

            val hostedModBundle = assertInstanceOf(
                AppResult.Success::class.java,
                bridge.prepareAndFetchLaunchBundle(sameUidModRecord.packageName, 0, slotIndex = 1),
            ).data as GuestLaunchBundle
            assertFalse(hostedModBundle.stealthPolicy.enabled)
            assertTrue(hostedModBundle.moduleCandidates.isEmpty())
        }

    @Test
    fun `XposedServiceHostRegistry enforces per-module compat caps and ignores system scopes`() = runTest {
        val layout = SandboxPathLayout(File(tempDir, "sandbox_svc_caps").absolutePath)
        val store = VirtualPackageStore()
        val persistence = InMemorySandboxPersistenceAdapter()
        persistence.upsertModule(sampleModule("com.example.default.mod", advertiseSystemCapCompat = false))
        persistence.upsertModule(sampleModule("com.example.compat.mod", advertiseSystemCapCompat = true))
        val coordinator = SandboxCoreCoordinator(
            packageStore = store,
            componentResolver = VirtualComponentResolver(store),
            slotPool = ProcessSlotPool(),
            intentRewriter = StubIntentRewriter("com.modlab.sandbox"),
            processLauncher = mockk(relaxed = true),
        )
        val registry = XposedServiceHostRegistry(layout, persistence, coordinator, hostUid = 10426)

        val defaultHandler = com.modlab.sandbox.engine.xposed.ModLabXposedServiceHandler(
            modulePackage = "com.example.default.mod",
            remoteStorage = com.modlab.sandbox.engine.xposed.ModuleRemoteStorage(File(tempDir, "s1")),
            backend = registry.backend,
        )
        val compatHandler = com.modlab.sandbox.engine.xposed.ModLabXposedServiceHandler(
            modulePackage = "com.example.compat.mod",
            remoteStorage = com.modlab.sandbox.engine.xposed.ModuleRemoteStorage(File(tempDir, "s2")),
            backend = registry.backend,
        )

        assertEquals(
            io.github.libxposed.service.IXposedService.PROP_CAP_REMOTE,
            defaultHandler.getFrameworkProperties(),
        )
        assertEquals(
            io.github.libxposed.service.IXposedService.PROP_CAP_REMOTE or
                io.github.libxposed.service.IXposedService.PROP_CAP_SYSTEM,
            compatHandler.getFrameworkProperties(),
        )
        compatHandler.requestScope(listOf("android", "system", "com.example.guest"), null)
        assertEquals(listOf("com.example.guest"), compatHandler.getScope())
    }

    @Test
    fun `refreshHostModules prunes uninstalled host modules while preserving local modules and compat options`() =
        runTest {
            val layout = SandboxPathLayout(File(tempDir, "sandbox_refresh").absolutePath)
            val persistence = InMemorySandboxPersistenceAdapter()
            persistence.upsertModule(
                sampleModule(
                    "com.example.kept.host",
                    hostingMode = ModuleHostingMode.SANDBOX_SAME_UID,
                    advertiseSystemCapCompat = true,
                ),
            )
            persistence.upsertModule(sampleModule("com.example.uninstalled.host"))
            persistence.upsertModule(sampleModule("com.example.local.mod", source = ModuleSource.LOCAL_IMPORTED))

            val loader = mockk<com.modlab.sandbox.engine.xposed.DualSourceModuleLoader>()
            every { loader.discoverHostModules() } returns AppResult.Success(
                com.modlab.sandbox.engine.xposed.HostModuleDiscoveryReport(
                    discovered = listOf(
                        com.modlab.sandbox.engine.xposed.DiscoveredXposedModule(
                            module = sampleModule("com.example.kept.host", isEnabled = false),
                            metadata = mockk(relaxed = true),
                        ),
                    ),
                    installedHostPackages = setOf("com.example.kept.host"),
                    parseFailures = emptyList(),
                ),
            )
            val controller = com.modlab.sandbox.engine.sandbox.controller.ModLabXposedModuleController(
                persistence = persistence,
                moduleLoader = loader,
                pathLayout = layout,
                apkPackageParser = mockk(relaxed = true),
            )

            @Suppress("UNCHECKED_CAST")
            val keptList = assertInstanceOf(
                AppResult.Success::class.java,
                controller.refreshHostModules(),
            ).data as List<XposedModule>
            assertEquals(1, keptList.size)
            assertTrue(keptList[0].isEnabled && keptList[0].advertiseSystemCapCompat)
            assertEquals(ModuleHostingMode.SANDBOX_SAME_UID, keptList[0].hostingMode)
            assertNull((persistence.getModule("com.example.uninstalled.host") as AppResult.Success).data)
            assertEquals(
                "com.example.local.mod",
                (persistence.getModule("com.example.local.mod") as AppResult.Success).data?.packageName,
            )
        }

    @Test
    fun `refreshHostModules retains host module state and exposes failure on transient parse error`() = runTest {
        val layout = SandboxPathLayout(File(tempDir, "sandbox_transient_fail").absolutePath)
        val persistence = InMemorySandboxPersistenceAdapter()
        persistence.upsertModule(
            sampleModule(
                "com.example.flaky.host",
                isEnabled = true,
                hostingMode = ModuleHostingMode.SANDBOX_SAME_UID,
                advertiseSystemCapCompat = true,
            ),
        )

        val loader = mockk<com.modlab.sandbox.engine.xposed.DualSourceModuleLoader>()
        every { loader.discoverHostModules() } returns AppResult.Success(
            com.modlab.sandbox.engine.xposed.HostModuleDiscoveryReport(
                discovered = emptyList(),
                installedHostPackages = setOf("com.example.flaky.host"),
                parseFailures = listOf(
                    com.modlab.sandbox.core.model.ModuleDiscoveryFailure(
                        packageName = "com.example.flaky.host",
                        errorCode = "ENG_XP_APK_CORRUPT",
                        reason = "Transient ZIP read failure",
                        apkPath = "/data/app/flaky.apk",
                    ),
                ),
            ),
        )
        val controller = com.modlab.sandbox.engine.sandbox.controller.ModLabXposedModuleController(
            persistence = persistence,
            moduleLoader = loader,
            pathLayout = layout,
            apkPackageParser = mockk(relaxed = true),
        )

        val result = controller.refreshHostModules()
        assertInstanceOf(AppResult.Success::class.java, result)
        val retained = (persistence.getModule("com.example.flaky.host") as AppResult.Success).data!!
        assertTrue(retained.isEnabled && retained.advertiseSystemCapCompat)
        assertEquals(ModuleHostingMode.SANDBOX_SAME_UID, retained.hostingMode)
        val surfaced = controller.discoveryFailures.value["com.example.flaky.host"]
        assertEquals("ENG_XP_APK_CORRUPT", surfaced?.errorCode)
    }

    private fun sampleModule(
        packageName: String,
        source: ModuleSource = ModuleSource.HOST_INSTALLED,
        apkPath: String = "/tmp/$packageName.apk",
        isEnabled: Boolean = true,
        hostingMode: ModuleHostingMode = ModuleHostingMode.HOST_DIRECT,
        advertiseSystemCapCompat: Boolean = false,
    ): XposedModule = XposedModule(
        packageName = packageName,
        name = packageName,
        versionName = "1.0",
        apiVersion = 102,
        source = source,
        apkPath = apkPath,
        isEnabled = isEnabled,
        hostingMode = hostingMode,
        advertiseSystemCapCompat = advertiseSystemCapCompat,
    )

    private fun sampleRecord(packageName: String, providerAuthority: String? = null): VirtualPackageRecord {
        val apk = File(tempDir, "$packageName.apk").apply { writeBytes(byteArrayOf(1, 2, 3)) }
        val components = buildList {
            add(
                VirtualComponentRecord(
                    packageName = packageName,
                    className = "$packageName.ManagerActivity",
                    kind = VirtualComponentKind.ACTIVITY,
                    processName = packageName,
                    exported = true,
                ),
            )
            if (providerAuthority != null) {
                add(
                    VirtualComponentRecord(
                        packageName = packageName,
                        className = "$packageName.AdmissionProvider",
                        kind = VirtualComponentKind.PROVIDER,
                        processName = packageName,
                        exported = true,
                        authorities = listOf(providerAuthority),
                    ),
                )
            }
        }
        return VirtualPackageRecord(
            packageName = packageName,
            label = packageName,
            versionName = "1.0.0",
            versionCode = 1L,
            baseApkPath = apk.absolutePath,
            nativeLibDir = File(tempDir, "${packageName}_lib").absolutePath,
            components = components,
        )
    }

    private fun createBridge(
        layout: SandboxPathLayout,
        store: VirtualPackageStore,
        persistence: InMemorySandboxPersistenceAdapter,
        stealthPolicy: StealthPolicy,
    ): SandboxHostIpcBridge {
        val coordinator = SandboxCoreCoordinator(
            packageStore = store,
            componentResolver = VirtualComponentResolver(store),
            slotPool = ProcessSlotPool(),
            intentRewriter = StubIntentRewriter("com.modlab.sandbox"),
            processLauncher = mockk(relaxed = true),
        )
        val installer = SandboxPackageInstaller(
            pathLayout = layout,
            apkPackageParser = mockk(relaxed = true),
            nativeLibExtractor = mockk(relaxed = true),
        )
        return SandboxHostIpcBridge(
            hostPackageName = "com.modlab.sandbox",
            hostUid = 10426,
            pathLayout = layout,
            packageStore = store,
            packageInstaller = installer,
            persistence = persistence,
            coreCoordinator = coordinator,
            telemetrySink = mockk(relaxed = true),
            snapshotStore = SandboxLaunchSnapshotStore(layout),
            stealthPolicyProvider = StealthPolicyProvider { stealthPolicy },
        )
    }
}
