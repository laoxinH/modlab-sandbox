package com.modlab.sandbox.engine.sandbox.di

import android.content.Context
import com.modlab.sandbox.core.common.logging.ModLabLogger
import com.modlab.sandbox.core.common.reflection.HiddenApiReflector
import com.modlab.sandbox.engine.sandbox.bootstrap.ActivityThreadStateBinder
import com.modlab.sandbox.engine.sandbox.bootstrap.AndroidGuestFrameworkBridge
import com.modlab.sandbox.engine.sandbox.bootstrap.DefaultBinderProxyBootstrapStep
import com.modlab.sandbox.engine.sandbox.bootstrap.DefaultGuestApplicationLauncher
import com.modlab.sandbox.engine.sandbox.bootstrap.DefaultGuestEnvironmentBuilder
import com.modlab.sandbox.engine.sandbox.bootstrap.DefaultHiddenApiExemptionStep
import com.modlab.sandbox.engine.sandbox.bootstrap.DefaultNativeIoBootstrapStep
import com.modlab.sandbox.engine.sandbox.bootstrap.DefaultNativeIoEngineClient
import com.modlab.sandbox.engine.sandbox.bootstrap.DefaultXposedBootstrapStep
import com.modlab.sandbox.engine.sandbox.bootstrap.GuestProcessBootstrapper
import com.modlab.sandbox.engine.sandbox.bootstrap.ModuleRuntimeAssetPreparer
import com.modlab.sandbox.engine.sandbox.bootstrap.NativeIoEngineClient
import com.modlab.sandbox.engine.sandbox.bootstrap.SharedActivityThreadHandlerHolder
import com.modlab.sandbox.engine.sandbox.bootstrap.XposedServiceHandshakeInjector
import com.modlab.sandbox.engine.sandbox.controller.SandboxPackageInstaller
import com.modlab.sandbox.engine.sandbox.diagnostics.AndroidPageAlignmentProbe
import com.modlab.sandbox.engine.sandbox.diagnostics.GuestCrashAndLaunchLogRecorder
import com.modlab.sandbox.engine.sandbox.diagnostics.ModLabEngineDiagnosticsProvider
import com.modlab.sandbox.engine.sandbox.diagnostics.PageAlignmentProbe
import com.modlab.sandbox.engine.sandbox.ipc.GuestControlChannel
import com.modlab.sandbox.engine.sandbox.ipc.GuestXposedLogForwarder
import com.modlab.sandbox.engine.sandbox.ipc.HostXposedServiceHandshakeClient
import com.modlab.sandbox.engine.sandbox.path.SandboxPathLayout
import com.modlab.sandbox.engine.sandbox.pkg.AndroidApkPackageParser
import com.modlab.sandbox.engine.sandbox.pkg.AndroidHostPackageSource
import com.modlab.sandbox.engine.sandbox.pkg.ApkPackageParser
import com.modlab.sandbox.engine.sandbox.pkg.AppIconExtractor
import com.modlab.sandbox.engine.sandbox.pkg.HostInstalledAppScanner
import com.modlab.sandbox.engine.sandbox.pkg.NativeLibExtractor
import com.modlab.sandbox.engine.sandbox.pkg.VirtualComponentResolver
import com.modlab.sandbox.engine.sandbox.pkg.VirtualPackageStore
import com.modlab.sandbox.engine.sandbox.process.AndroidGuestProcessLauncher
import com.modlab.sandbox.engine.sandbox.process.GuestProcessLauncher
import com.modlab.sandbox.engine.sandbox.process.ProcessSlotPool
import com.modlab.sandbox.engine.sandbox.process.SandboxCoreCoordinator
import com.modlab.sandbox.engine.sandbox.process.StubIntentRewriter
import com.modlab.sandbox.engine.xposed.AndroidHostPackageProvider
import com.modlab.sandbox.engine.xposed.DualSourceModuleLoader
import com.modlab.sandbox.engine.xposed.XposedRuntimeEngine
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import java.io.File
import javax.inject.Singleton

/**
 * Provides internal `engine:sandbox` runtime collaborators.
 *
 * Intentionally does NOT bind `SandboxPersistenceAdapter` or `engine:api` contracts so `:app`
 * can bridge `core:data` cleanly in Wave 4 without Hilt duplicate-binding conflicts.
 */
@Module
@InstallIn(SingletonComponent::class)
@Suppress("TooManyFunctions")
object SandboxEngineModule {
    @Provides
    @Singleton
    fun provideSandboxPathLayout(@ApplicationContext context: Context): SandboxPathLayout =
        SandboxPathLayout(File(context.filesDir, SANDBOX_ROOT_DIR_NAME).absolutePath)

    @Provides
    @Singleton
    fun provideNativeLibExtractor(): NativeLibExtractor = NativeLibExtractor()

    @Provides
    @Singleton
    fun provideApkPackageParser(
        @ApplicationContext context: Context,
        pathLayout: SandboxPathLayout,
    ): ApkPackageParser = AndroidApkPackageParser(context, pathLayout)

    @Provides
    @Singleton
    fun provideSandboxPackageInstaller(
        pathLayout: SandboxPathLayout,
        apkPackageParser: ApkPackageParser,
        nativeLibExtractor: NativeLibExtractor,
        iconExtractor: AppIconExtractor,
    ): SandboxPackageInstaller = SandboxPackageInstaller(
        pathLayout = pathLayout,
        apkPackageParser = apkPackageParser,
        nativeLibExtractor = nativeLibExtractor,
        iconExtractor = iconExtractor,
    )

    @Provides
    @Singleton
    fun provideHostInstalledAppScanner(@ApplicationContext context: Context): HostInstalledAppScanner =
        HostInstalledAppScanner(
            hostPackageName = context.packageName,
            packageSource = AndroidHostPackageSource(context),
        )

    @Provides
    @Singleton
    fun provideStubIntentRewriter(@ApplicationContext context: Context): StubIntentRewriter =
        StubIntentRewriter(hostPackageName = context.packageName)

    @Provides
    @Singleton
    fun provideGuestProcessLauncher(@ApplicationContext context: Context): GuestProcessLauncher =
        AndroidGuestProcessLauncher(context)

    @Provides
    @Singleton
    fun provideSandboxCoreCoordinator(
        packageStore: VirtualPackageStore,
        componentResolver: VirtualComponentResolver,
        slotPool: ProcessSlotPool,
        intentRewriter: StubIntentRewriter,
        processLauncher: GuestProcessLauncher,
        crashLoopBreaker: com.modlab.sandbox.engine.sandbox.ipc.CrashLoopCircuitBreaker,
        slotDeathMonitor: com.modlab.sandbox.engine.sandbox.ipc.SlotDeathMonitor,
        logger: ModLabLogger,
    ): SandboxCoreCoordinator = SandboxCoreCoordinator(
        packageStore = packageStore,
        componentResolver = componentResolver,
        slotPool = slotPool,
        intentRewriter = intentRewriter,
        processLauncher = processLauncher,
        logger = logger,
        onSlotManuallyStopped = crashLoopBreaker::reset,
        onBeforeTerminateSlot = slotDeathMonitor::unwatchSlot,
    )

    @Provides
    @Singleton
    fun provideHostXposedServiceHandshakeClient(
        @ApplicationContext context: Context,
        logger: ModLabLogger,
    ): HostXposedServiceHandshakeClient = HostXposedServiceHandshakeClient(context = context, logger = logger)

    @Provides
    @Singleton
    fun provideDualSourceModuleLoader(@ApplicationContext context: Context): DualSourceModuleLoader =
        DualSourceModuleLoader(hostPackageProvider = AndroidHostPackageProvider(context))

    @Provides
    @Singleton
    fun provideXposedRuntimeEngine(
        moduleLoader: DualSourceModuleLoader,
        xposedLogForwarder: GuestXposedLogForwarder,
    ): XposedRuntimeEngine = XposedRuntimeEngine(
        faultListener = xposedLogForwarder,
        moduleLogSink = xposedLogForwarder,
        moduleLoader = moduleLoader,
    )

    @Provides
    @Singleton
    fun provideNativeIoEngineClient(): NativeIoEngineClient = DefaultNativeIoEngineClient

    @Provides
    @Singleton
    fun providePageAlignmentProbe(
        @ApplicationContext context: Context,
        extractor: NativeLibExtractor,
    ): PageAlignmentProbe = AndroidPageAlignmentProbe(
        nativeLibDirsProvider = {
            listOfNotNull(context.applicationInfo.nativeLibraryDir?.let(::File))
        },
        apkFilesProvider = {
            val appInfo = context.applicationInfo
            buildList {
                appInfo.sourceDir?.let { add(File(it)) }
                appInfo.splitSourceDirs?.forEach { add(File(it)) }
            }
        },
        extractor = extractor,
    )

    @Provides
    @Singleton
    fun provideBinderProxyBootstrapStep(
        @ApplicationContext context: Context,
        packageStore: VirtualPackageStore,
        componentResolver: VirtualComponentResolver,
        intentRewriter: StubIntentRewriter,
        handlerHolder: SharedActivityThreadHandlerHolder,
        controlChannel: GuestControlChannel,
        logger: ModLabLogger,
    ): DefaultBinderProxyBootstrapStep = DefaultBinderProxyBootstrapStep(
        packageStore = packageStore,
        componentResolver = componentResolver,
        intentRewriter = intentRewriter,
        handlerHolder = handlerHolder,
        controlChannel = controlChannel,
        apkSignatureExtractor = { record ->
            (
                com.modlab.sandbox.engine.stealth.signature.OriginalSignatureExtractor.extractFromApk(
                    context = context,
                    apkPath = record.baseApkPath,
                    packageName = record.packageName,
                    versionCode = record.versionCode,
                ) as? com.modlab.sandbox.core.error.AppResult.Success
                )?.data
        },
        guestContextProvider = {
            resolveCurrentGuestApplication() ?: context
        },
        logger = logger,
    )

    private fun resolveCurrentGuestApplication(): Context? = runCatching {
        val atClass = Class.forName("android.app.ActivityThread")
        val method = atClass.getDeclaredMethod("currentApplication")
        method.isAccessible = true
        method.invoke(null) as? Context
    }.getOrNull()

    @Provides
    @Singleton
    fun provideGuestEnvironmentBuilder(
        @ApplicationContext context: Context,
        packageStore: VirtualPackageStore,
        componentResolver: VirtualComponentResolver,
        reflector: HiddenApiReflector,
        stateBinder: ActivityThreadStateBinder,
        logger: ModLabLogger,
    ): DefaultGuestEnvironmentBuilder = DefaultGuestEnvironmentBuilder(
        hostContext = context,
        packageStore = packageStore,
        componentResolver = componentResolver,
        frameworkBridge = AndroidGuestFrameworkBridge(reflector),
        stateBinder = stateBinder,
        logger = logger,
    )

    @Provides
    @Singleton
    fun provideGuestProcessBootstrapper(
        @ApplicationContext context: Context,
        nativeIoClient: NativeIoEngineClient,
        binderStep: DefaultBinderProxyBootstrapStep,
        environmentBuilder: DefaultGuestEnvironmentBuilder,
        xposedRuntimeEngine: XposedRuntimeEngine,
        xposedLogForwarder: GuestXposedLogForwarder,
        nativeLibExtractor: NativeLibExtractor,
        diagnosticsProvider: ModLabEngineDiagnosticsProvider,
        controlChannel: GuestControlChannel,
        reflector: HiddenApiReflector,
        stateBinder: ActivityThreadStateBinder,
        crashAndLaunchRecorder: GuestCrashAndLaunchLogRecorder,
        logger: ModLabLogger,
    ): GuestProcessBootstrapper {
        val xposedStep = DefaultXposedBootstrapStep(
            xposedRuntimeEngine = xposedRuntimeEngine,
            assetPreparer = ModuleRuntimeAssetPreparer(
                hostContext = context,
                nativeLibExtractor = nativeLibExtractor,
                logger = logger,
            ),
            onAfterModuleLoad = { xposedLogForwarder.flushNow() },
            logger = logger,
        )
        return GuestProcessBootstrapper(
            hiddenApiStep = DefaultHiddenApiExemptionStep(),
            nativeIoStep = DefaultNativeIoBootstrapStep(nativeIoClient),
            binderStep = binderStep,
            environmentBuilder = environmentBuilder,
            xposedStep = xposedStep,
            applicationLauncher = DefaultGuestApplicationLauncher(
                reflector = reflector,
                stateBinder = stateBinder,
                xposedServiceHandshakeInjector = XposedServiceHandshakeInjector(
                    controlChannel = controlChannel,
                    logger = logger,
                ),
                onApplicationReady = { binderStep.markGuestApplicationReady(true) },
                logger = logger,
            ),
            telemetrySink = diagnosticsProvider,
            crashAndLaunchRecorder = crashAndLaunchRecorder,
            stateBinder = stateBinder,
            logger = logger,
        )
    }

    private const val SANDBOX_ROOT_DIR_NAME = "modlab_sandbox"
}
