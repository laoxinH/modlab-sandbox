package com.modlab.sandbox.engine.sandbox.bootstrap

import android.app.Application
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import com.modlab.sandbox.core.error.AppResult
import com.modlab.sandbox.core.model.ModuleScope
import com.modlab.sandbox.core.model.ModuleSource
import com.modlab.sandbox.core.model.PackageSignatureSnapshot
import com.modlab.sandbox.core.model.StealthPolicy
import com.modlab.sandbox.core.model.VirtualApp
import com.modlab.sandbox.core.model.XposedModule
import com.modlab.sandbox.engine.binder.BinderHealthSnapshot
import com.modlab.sandbox.engine.binder.BinderInstallReport
import com.modlab.sandbox.engine.nativeio.IoRuleSnapshot
import com.modlab.sandbox.engine.nativeio.NativeIoStatus
import com.modlab.sandbox.engine.nativeio.ProcStealthConfig
import com.modlab.sandbox.engine.sandbox.ipc.GuestControlChannel
import com.modlab.sandbox.engine.sandbox.ipc.GuestLaunchBundle
import com.modlab.sandbox.engine.sandbox.ipc.GuestTelemetryPayload
import com.modlab.sandbox.engine.sandbox.ipc.SlotHeartbeatPayload
import com.modlab.sandbox.engine.sandbox.ipc.toDto
import com.modlab.sandbox.engine.sandbox.pkg.VirtualComponentResolver
import com.modlab.sandbox.engine.sandbox.pkg.VirtualPackageRecord
import com.modlab.sandbox.engine.sandbox.pkg.VirtualPackageStore
import com.modlab.sandbox.engine.sandbox.process.StubIntentRewriter
import com.modlab.sandbox.engine.stealth.path.StealthVirtualCodePath
import com.modlab.sandbox.engine.stealth.proc.StealthProcRuleBuilder
import com.modlab.sandbox.engine.xposed.ArtHookBackend
import com.modlab.sandbox.engine.xposed.DiscoveredXposedModule
import com.modlab.sandbox.engine.xposed.ModuleLoadReport
import com.modlab.sandbox.engine.xposed.XposedModuleMetadata
import com.modlab.sandbox.engine.xposed.XposedRuntimeEngine
import io.mockk.mockk
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.lang.reflect.Executable
import java.lang.reflect.Method

class StealthBootstrapStepsTest {

    @Test
    fun `DefaultXposedBootstrapStep skips LSPlant initialize when lazy Xposed active and zero modules match`() {
        val backend = CountingArtHookBackend()
        val engine = XposedRuntimeEngine(backend = backend)
        val step = DefaultXposedBootstrapStep(engine)

        val request = sampleRequest(
            stealthPolicy = StealthPolicy(enabled = false, lazyLoadXposedRuntime = true),
            moduleCandidates = listOf(discoveredModule("com.mod.other")),
            explicitScopes = listOf(ModuleScope("com.mod.other", "com.unrelated.app")),
        )

        val result = step.initializeAndLoadModules(request, sampleEnvironment(request.packageRecord))
        val report = assertInstanceOf(AppResult.Success::class.java, result).data as ModuleLoadReport

        assertEquals(0, backend.initializeCalls)
        assertFalse(engine.isInitialized())
        assertTrue(report.lazySkipped)
        assertTrue(report.loadedModulePackages.isEmpty())
        assertTrue(report.failures.isEmpty())
    }

    @Test
    fun `DefaultXposedBootstrapStep initializes LSPlant when lazy Xposed is disabled even with zero modules`() {
        val backend = CountingArtHookBackend()
        val engine = XposedRuntimeEngine(backend = backend)
        val step = DefaultXposedBootstrapStep(engine)

        val request = sampleRequest(
            stealthPolicy = StealthPolicy(enabled = false, lazyLoadXposedRuntime = false),
            moduleCandidates = emptyList(),
        )

        val result = step.initializeAndLoadModules(request, sampleEnvironment(request.packageRecord))
        val report = assertInstanceOf(AppResult.Success::class.java, result).data as ModuleLoadReport

        assertEquals(1, backend.initializeCalls)
        assertTrue(engine.isInitialized())
        assertFalse(report.lazySkipped)
    }

    @Test
    fun `DefaultNativeIoBootstrapStep configures ProcStealthConfig and virtual codePath extraRules before enable`() {
        val client = RecordingNativeIoClient()
        val step = DefaultNativeIoBootstrapStep(client)
        val stealthPolicy = StealthPolicy(
            enabled = true,
            hideProcMapsAndMountInfo = true,
            spoofProcessAndCodePath = true,
        )
        val request = sampleRequest(stealthPolicy = stealthPolicy)

        val result = step.initializeAndActivate(request)
        assertInstanceOf(AppResult.Success::class.java, result)

        assertEquals(
            listOf("init", "sync", "configureProcStealth", "setProcessShortName", "enable"),
            client.calls,
        )
        val expectedVirtualApp = StealthVirtualCodePath.virtualAppDir("com.example.target.longname", 0)
        val expectedVirtualLib = StealthVirtualCodePath.virtualNativeLibDir("com.example.target.longname", 0)
        val rules = client.lastSnapshot!!.rules
        assertTrue(rules.any { it.sourcePrefix == expectedVirtualApp })
        assertTrue(rules.any { it.sourcePrefix == expectedVirtualLib })

        val procConfig = client.lastProcConfig
        assertNotNull(procConfig)
        assertTrue(procConfig!!.hideTokens.contains("com.modlab.sandbox"))
        assertTrue(procConfig.hideTokens.contains("libmodlab_io"))
        assertEquals(
            StealthProcRuleBuilder.computeProcessShortName("com.example.target.longname"),
            client.lastProcessShortName,
        )
        assertTrue(procConfig.pathRewrites.any { it.second == expectedVirtualApp })
    }

    @Test
    fun `DefaultNativeIoBootstrapStep omits real appDir redirect and aligns proc rewrites with real install`() {
        val realAppDir = "/data/app/~~RealTok==/com.example.target.longname-RealPkg=="
        val realApk = "$realAppDir/base.apk"
        val realLib = "$realAppDir/lib/arm64"
        val client = RecordingNativeIoClient()
        val step = DefaultNativeIoBootstrapStep(
            nativeIoClient = client,
            fileExists = { it == realApk },
            dirHasNativeLibs = { it == realLib },
        )
        val request = sampleRequest(
            stealthPolicy = StealthPolicy(
                enabled = true,
                hideProcMapsAndMountInfo = true,
                spoofProcessAndCodePath = false,
            ),
        ).copy(
            realInstallSourceDir = realApk,
            realInstallNativeLibDir = realLib,
            realInstallNativeLibDirSafe = true,
        )

        val result = step.initializeAndActivate(request)
        assertInstanceOf(AppResult.Success::class.java, result)
        assertFalse(client.lastSnapshot!!.rules.any { it.sourcePrefix == realAppDir })
        assertFalse(client.lastSnapshot!!.rules.any { it.sourcePrefix == realLib })
        assertTrue(client.lastProcConfig!!.pathRewrites.any { it.second == realAppDir })
        assertTrue(client.lastProcConfig!!.pathRewrites.any { it.second == realLib })
    }

    @Test
    fun `DefaultNativeIoBootstrapStep redirects only synthetic nativeLibDir when realNativeLibDirSafe is false`() {
        val realAppDir = "/data/app/~~RealTok==/com.example.target.longname-RealPkg=="
        val realApk = "$realAppDir/base.apk"
        val realLib = "$realAppDir/lib/arm64"
        val client = RecordingNativeIoClient()
        val step = DefaultNativeIoBootstrapStep(
            nativeIoClient = client,
            fileExists = { it == realApk },
            dirHasNativeLibs = { true },
        )
        val request = sampleRequest(
            stealthPolicy = StealthPolicy(
                enabled = true,
                hideProcMapsAndMountInfo = true,
                spoofProcessAndCodePath = true,
            ),
        ).copy(
            realInstallSourceDir = realApk,
            realInstallNativeLibDir = realLib,
            realInstallNativeLibDirSafe = false,
        )

        val result = step.initializeAndActivate(request)
        assertInstanceOf(AppResult.Success::class.java, result)
        val expectedSynthLib = StealthVirtualCodePath.virtualNativeLibDir("com.example.target.longname", 0)
        assertFalse(client.lastSnapshot!!.rules.any { it.sourcePrefix == realAppDir })
        assertFalse(client.lastSnapshot!!.rules.any { it.sourcePrefix == realLib })
        assertTrue(client.lastSnapshot!!.rules.any { it.sourcePrefix == expectedSynthLib })
        assertTrue(client.lastProcConfig!!.pathRewrites.any { it.second == realAppDir })
        assertTrue(client.lastProcConfig!!.pathRewrites.any { it.second == expectedSynthLib })
    }

    @Test
    fun `DefaultNativeIoBootstrapStep clears ProcStealth and omits virtual codePath rules when stealth disabled`() {
        val client = RecordingNativeIoClient()
        val step = DefaultNativeIoBootstrapStep(client)
        val request = sampleRequest(stealthPolicy = StealthPolicy(enabled = false))

        val result = step.initializeAndActivate(request)
        assertInstanceOf(AppResult.Success::class.java, result)

        assertEquals(listOf("init", "sync", "clearProcStealth", "enable"), client.calls)
        assertNull(client.lastProcConfig)
        assertNull(client.lastProcessShortName)
        assertFalse(
            client.lastSnapshot!!.rules.any {
                it.sourcePrefix.startsWith(StealthVirtualCodePath.VIRTUAL_APP_ROOT)
            },
        )
    }

    @Test
    fun `GuestSlotRuntimeCoordinator forwards stealth bundle fields and reports lazySkipped telemetry`() {
        val record = sampleRecord()
        val telemetries = mutableListOf<GuestTelemetryPayload>()
        var capturedRequest: GuestBootstrapRequest? = null
        val stealthPolicy = StealthPolicy(enabled = true, lazyLoadXposedRuntime = true)
        val signature = PackageSignatureSnapshot(
            packageName = record.packageName,
            versionCode = record.versionCode,
            signerCertsBase64 = listOf("AQID"),
        )
        val bundle = GuestLaunchBundle(
            slotIndex = 1,
            sandboxRoot = SANDBOX_ROOT,
            hostPackageName = "com.modlab.sandbox",
            hostUid = 10421,
            packageRecord = record.toDto(),
            stealthPolicy = stealthPolicy.toDto(),
            packageSignature = signature.toDto(),
            hiddenPackageNames = listOf("com.xposed.mod"),
        )
        val coordinator = buildLazyCoordinator(record, bundle, telemetries) { capturedRequest = it }

        val res = coordinator.ensureBootstrapped(1, record.packageName, VirtualApp.DEFAULT_USER_ID)
        assertInstanceOf(AppResult.Success::class.java, res)
        assertEquals(stealthPolicy, capturedRequest?.stealthPolicy)
        assertEquals(signature, capturedRequest?.packageSignature)
        assertEquals(setOf("com.xposed.mod"), capturedRequest?.hiddenPackageNames)

        val telemetry = telemetries.single()
        assertEquals("LSPLT", telemetry.nativeIoBackend)
        assertTrue(telemetry.xposedLazySkipped)
        assertFalse(telemetry.xposedReady)
    }

    private fun buildLazyCoordinator(
        record: VirtualPackageRecord,
        bundle: GuestLaunchBundle,
        telemetries: MutableList<GuestTelemetryPayload>,
        onCaptureRequest: (GuestBootstrapRequest) -> Unit,
    ): GuestSlotRuntimeCoordinator {
        val store = VirtualPackageStore()
        val bootstrapper = GuestProcessBootstrapper(
            hiddenApiStep = { AppResult.Success(Unit) },
            nativeIoStep = { req ->
                onCaptureRequest(req)
                AppResult.Success(NativeIoStatus(true, true, true, "LSPLT", 33, 10))
            },
            binderStep = {
                AppResult.Success(
                    BinderInstallReport(
                        emptyMap(),
                        BinderHealthSnapshot(15, 15, 0, 0, 0L, 0L, emptyList()),
                    ),
                )
            },
            environmentBuilder = { AppResult.Success(sampleEnvironment(record)) },
            xposedStep = { _, _ -> AppResult.Success(ModuleLoadReport(emptyList(), emptyList(), lazySkipped = true)) },
            applicationLauncher = { _, _ -> AppResult.Success(GuestApplicationSession(mockk(relaxed = true), 0)) },
        )
        return GuestSlotRuntimeCoordinator(
            hostPackageName = "com.modlab.sandbox",
            hiddenApiStep = { AppResult.Success(Unit) },
            intentRewriter = StubIntentRewriter("com.modlab.sandbox"),
            packageStore = store,
            componentResolver = VirtualComponentResolver(store),
            bootstrapper = bootstrapper,
            controlChannel = fakeControlChannel(bundle, telemetries),
            pidProvider = { 5555 },
        )
    }

    private fun fakeControlChannel(
        bundle: GuestLaunchBundle,
        telemetries: MutableList<GuestTelemetryPayload>,
    ): GuestControlChannel = object : GuestControlChannel {
        override fun fetchLaunchBundle(
            targetPackageName: String,
            userId: Int,
            slotIndex: Int,
        ): AppResult<GuestLaunchBundle> = AppResult.Success(bundle)

        override fun reportSlotHeartbeat(payload: SlotHeartbeatPayload): AppResult<Unit> = AppResult.Success(Unit)

        override fun reportTelemetry(payload: GuestTelemetryPayload): AppResult<Unit> {
            telemetries.add(payload)
            return AppResult.Success(Unit)
        }
    }

    private fun sampleRecord(): VirtualPackageRecord = VirtualPackageRecord(
        packageName = "com.example.target.longname",
        label = "Target",
        versionName = "1.0.0",
        versionCode = 1L,
        baseApkPath = "$SANDBOX_ROOT/users/0/app/com.example.target.longname/base.apk",
        nativeLibDir = "$SANDBOX_ROOT/users/0/lib/arm64-v8a/com.example.target.longname",
    )

    private fun sampleRequest(
        stealthPolicy: StealthPolicy,
        moduleCandidates: List<DiscoveredXposedModule> = emptyList(),
        explicitScopes: List<ModuleScope> = emptyList(),
    ): GuestBootstrapRequest = GuestBootstrapRequest(
        hostPackageName = "com.modlab.sandbox",
        hostUid = 10421,
        packageRecord = sampleRecord(),
        slotIndex = 0,
        sandboxRoot = SANDBOX_ROOT,
        moduleCandidates = moduleCandidates,
        explicitScopes = explicitScopes,
        stealthPolicy = stealthPolicy,
    )

    private fun sampleEnvironment(record: VirtualPackageRecord): GuestEnvironment = GuestEnvironment(
        packageRecord = record,
        applicationInfo = ApplicationInfo().apply { packageName = record.packageName },
        classLoader = javaClass.classLoader!!,
        loadedApk = Any(),
        guestContext = mockk<Context>(relaxed = true),
    )

    private fun discoveredModule(pkg: String): DiscoveredXposedModule = DiscoveredXposedModule(
        module = XposedModule(
            packageName = pkg,
            name = "Mod",
            versionName = "1.0",
            apiVersion = 102,
            source = ModuleSource.LOCAL_IMPORTED,
            apkPath = "/tmp/$pkg.apk",
            isEnabled = true,
        ),
        metadata = XposedModuleMetadata(
            minApiVersion = 102,
            targetApiVersion = 102,
            staticScope = false,
            entryClasses = listOf("$pkg.Entry"),
            defaultScopes = emptyList(),
        ),
    )

    private class CountingArtHookBackend : ArtHookBackend {
        var initializeCalls: Int = 0

        override fun isAvailable(): Boolean = true

        override fun initialize(): AppResult<Unit> {
            initializeCalls++
            return AppResult.Success(Unit)
        }

        override fun hook(target: Executable, hookerObject: Any, callbackMethod: Method): AppResult<Executable> =
            throw UnsupportedOperationException("Not expected in lazy-skip test")

        override fun unhook(target: Executable): AppResult<Unit> = AppResult.Success(Unit)

        override fun deoptimize(target: Executable): AppResult<Unit> = AppResult.Success(Unit)

        override fun isHooked(target: Executable): Boolean = false
    }

    private class RecordingNativeIoClient : NativeIoEngineClient {
        val calls = mutableListOf<String>()
        var lastSnapshot: IoRuleSnapshot? = null
        var lastProcConfig: ProcStealthConfig? = null
        var lastProcessShortName: String? = null

        override fun initialize(debug: Boolean): AppResult<Unit> {
            calls.add("init")
            return AppResult.Success(Unit)
        }

        override fun syncRules(snapshot: IoRuleSnapshot): AppResult<Unit> {
            calls.add("sync")
            lastSnapshot = snapshot
            return AppResult.Success(Unit)
        }

        override fun configureProcStealth(config: ProcStealthConfig): AppResult<Unit> {
            calls.add("configureProcStealth")
            lastProcConfig = config
            return AppResult.Success(Unit)
        }

        override fun clearProcStealth(): AppResult<Unit> {
            calls.add("clearProcStealth")
            return AppResult.Success(Unit)
        }

        override fun setProcessShortName(name: String): AppResult<Unit> {
            calls.add("setProcessShortName")
            lastProcessShortName = name
            return AppResult.Success(Unit)
        }

        override fun enableInterception(): AppResult<Unit> {
            calls.add("enable")
            return AppResult.Success(Unit)
        }

        override fun status(): NativeIoStatus = NativeIoStatus(
            libraryLoaded = true,
            initialized = true,
            interceptionEnabled = true,
            backendName = "LSPLT",
            activeHookCount = 33,
            ruleCount = lastSnapshot?.rules?.size ?: 0,
        )
    }

    companion object {
        private const val SANDBOX_ROOT = "/sandbox"
    }
}
