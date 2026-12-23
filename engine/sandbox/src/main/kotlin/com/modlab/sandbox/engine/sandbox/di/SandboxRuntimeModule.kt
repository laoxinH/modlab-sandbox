package com.modlab.sandbox.engine.sandbox.di

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.widget.Toast
import com.modlab.sandbox.core.common.logging.ModLabLogger
import com.modlab.sandbox.core.common.reflection.HiddenApiReflector
import com.modlab.sandbox.core.model.VirtualApp
import com.modlab.sandbox.core.model.XposedLogEntry
import com.modlab.sandbox.core.model.XposedLogLevel
import com.modlab.sandbox.engine.sandbox.backup.SandboxDataBackupManager
import com.modlab.sandbox.engine.sandbox.bootstrap.ActivityThreadStateBinder
import com.modlab.sandbox.engine.sandbox.bootstrap.AndroidActivityThreadBindingAdapter
import com.modlab.sandbox.engine.sandbox.bootstrap.BootstrapTelemetrySink
import com.modlab.sandbox.engine.sandbox.bootstrap.DefaultHiddenApiExemptionStep
import com.modlab.sandbox.engine.sandbox.bootstrap.GuestProcessBootstrapper
import com.modlab.sandbox.engine.sandbox.bootstrap.GuestSlotRuntimeCoordinator
import com.modlab.sandbox.engine.sandbox.bootstrap.SharedActivityThreadHandlerHolder
import com.modlab.sandbox.engine.sandbox.controller.SandboxPackageInstaller
import com.modlab.sandbox.engine.sandbox.diagnostics.AndroidProcessExitReasonLookup
import com.modlab.sandbox.engine.sandbox.diagnostics.GuestAbnormalExitRecorder
import com.modlab.sandbox.engine.sandbox.diagnostics.XposedLogRingBuffer
import com.modlab.sandbox.engine.sandbox.ipc.AndroidGuestIpcClient
import com.modlab.sandbox.engine.sandbox.ipc.AndroidHostModulePackageLookup
import com.modlab.sandbox.engine.sandbox.ipc.CrashLoopCircuitBreaker
import com.modlab.sandbox.engine.sandbox.ipc.GuestControlChannel
import com.modlab.sandbox.engine.sandbox.ipc.GuestLaunchProgressBus
import com.modlab.sandbox.engine.sandbox.ipc.GuestXposedLogForwarder
import com.modlab.sandbox.engine.sandbox.ipc.HostModulePathReconciler
import com.modlab.sandbox.engine.sandbox.ipc.RealInstallPaths
import com.modlab.sandbox.engine.sandbox.ipc.SandboxHostIpcBridge
import com.modlab.sandbox.engine.sandbox.ipc.SandboxLaunchSnapshotPublisher
import com.modlab.sandbox.engine.sandbox.ipc.SandboxLaunchSnapshotStore
import com.modlab.sandbox.engine.sandbox.ipc.SlotDeathMonitor
import com.modlab.sandbox.engine.sandbox.path.SandboxPathLayout
import com.modlab.sandbox.engine.sandbox.path.logsDir
import com.modlab.sandbox.engine.sandbox.persistence.IconBadgePolicyProvider
import com.modlab.sandbox.engine.sandbox.persistence.SandboxPersistenceAdapter
import com.modlab.sandbox.engine.sandbox.persistence.SharedPublicDirectoriesProvider
import com.modlab.sandbox.engine.sandbox.persistence.StealthPolicyProvider
import com.modlab.sandbox.engine.sandbox.pkg.AppIconExtractor
import com.modlab.sandbox.engine.sandbox.pkg.SandboxAppIconExtractor
import com.modlab.sandbox.engine.sandbox.pkg.VirtualComponentResolver
import com.modlab.sandbox.engine.sandbox.pkg.VirtualPackageStore
import com.modlab.sandbox.engine.sandbox.process.ProcessSlotPool
import com.modlab.sandbox.engine.sandbox.process.SandboxCoreCoordinator
import com.modlab.sandbox.engine.sandbox.process.StubIntentRewriter
import com.modlab.sandbox.engine.sandbox.runtime.SandboxTaskWatcherController
import com.modlab.sandbox.engine.stealth.signature.OriginalSignatureExtractor
import com.modlab.sandbox.engine.stealth.signature.PackageSignatureCache
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import java.io.File
import javax.inject.Singleton

/**
 * Provides cross-process IPC, `ActivityThread` state binding, and guest slot cold-start collaborators.
 */
@Module
@InstallIn(SingletonComponent::class)
object SandboxRuntimeModule {
    @Provides
    @Singleton
    fun provideActivityThreadStateBinder(reflector: HiddenApiReflector): ActivityThreadStateBinder =
        ActivityThreadStateBinder(AndroidActivityThreadBindingAdapter(reflector))

    @Provides
    @Singleton
    fun provideSandboxLaunchSnapshotStore(pathLayout: SandboxPathLayout): SandboxLaunchSnapshotStore =
        SandboxLaunchSnapshotStore(pathLayout)

    @Provides
    @Singleton
    fun provideSandboxDataBackupManager(pathLayout: SandboxPathLayout): SandboxDataBackupManager =
        SandboxDataBackupManager(pathLayout)

    @Provides
    @Singleton
    fun provideCrashLoopCircuitBreaker(pathLayout: SandboxPathLayout): CrashLoopCircuitBreaker =
        CrashLoopCircuitBreaker(pathLayout)

    @Provides
    @Singleton
    fun provideGuestControlChannel(
        @ApplicationContext context: Context,
        snapshotStore: SandboxLaunchSnapshotStore,
        logger: ModLabLogger,
    ): GuestControlChannel = AndroidGuestIpcClient(
        context = context,
        snapshotStore = snapshotStore,
        logger = logger,
    )

    @Provides
    @Singleton
    fun provideGuestXposedLogForwarder(
        controlChannel: GuestControlChannel,
        logger: ModLabLogger,
    ): GuestXposedLogForwarder = GuestXposedLogForwarder(
        sendBatch = controlChannel::reportXposedLogs,
        logger = logger,
    )

    @Provides
    @Singleton
    fun provideAppIconExtractor(@ApplicationContext context: Context): AppIconExtractor =
        AppIconExtractor { baseApkPath, targetIconFile, packageName ->
            SandboxAppIconExtractor.extractAndCacheIcon(context, baseApkPath, targetIconFile, packageName)
        }

    @Provides
    @Singleton
    fun provideSlotDeathMonitor(logger: ModLabLogger): SlotDeathMonitor = SlotDeathMonitor(logger)

    private fun resolvePackageInstallPaths(packageManager: PackageManager, packageName: String): RealInstallPaths? {
        val pkgInfo = runCatching { packageManager.getPackageInfo(packageName, 0) }.getOrNull() ?: return null
        val appInfo = pkgInfo.applicationInfo ?: return null
        return resolveInstallPaths(appInfo, versionCode = pkgInfo.longVersionCode)
    }

    private fun resolveInstallPaths(info: ApplicationInfo, versionCode: Long = -1L): RealInstallPaths? {
        val source = info.sourceDir?.takeIf { it.isNotBlank() && File(it).isFile } ?: return null
        return RealInstallPaths(
            sourceDir = source,
            splitSourceDirs = info.splitSourceDirs.orEmpty().filter { File(it).isFile },
            nativeLibraryDir = info.nativeLibraryDir
                .takeIf { it.isNotBlank() && File(it).isDirectory }
                .orEmpty(),
            versionCode = versionCode,
        )
    }

    @Provides
    @Singleton
    fun provideSandboxHostIpcBridge(
        @ApplicationContext context: Context,
        pathLayout: SandboxPathLayout,
        packageStore: VirtualPackageStore,
        packageInstaller: SandboxPackageInstaller,
        persistence: SandboxPersistenceAdapter,
        slotPool: ProcessSlotPool,
        coreCoordinator: SandboxCoreCoordinator,
        telemetrySink: BootstrapTelemetrySink,
        snapshotStore: SandboxLaunchSnapshotStore,
        crashLoopBreaker: CrashLoopCircuitBreaker,
        sharedDirsProvider: SharedPublicDirectoriesProvider,
        stealthPolicyProvider: StealthPolicyProvider,
        iconBadgePolicyProvider: IconBadgePolicyProvider,
        slotDeathMonitor: SlotDeathMonitor,
        xposedLogRingBuffer: XposedLogRingBuffer,
        launchProgressBus: GuestLaunchProgressBus,
        logger: ModLabLogger,
    ): SandboxHostIpcBridge {
        val syncWatcher: (Int) -> Unit = { activeCount ->
            SandboxTaskWatcherController.syncWithActiveSlots(context, activeCount, logger)
        }
        slotPool.addSlotChangeListener { slots -> syncWatcher(slots.count { it.isActive }) }
        return SandboxHostIpcBridge(
            hostPackageName = context.packageName,
            hostUid = Process.myUid(),
            pathLayout = pathLayout,
            packageStore = packageStore,
            packageInstaller = packageInstaller,
            persistence = persistence,
            coreCoordinator = coreCoordinator,
            telemetrySink = telemetrySink,
            snapshotStore = snapshotStore,
            crashLoopBreaker = crashLoopBreaker,
            sharedPublicDirsProvider = sharedDirsProvider::getSharedDirectories,
            stealthPolicyProvider = stealthPolicyProvider,
            iconBadgePolicyProvider = iconBadgePolicyProvider,
            signatureExtractor = { apkPath, packageName, versionCode ->
                OriginalSignatureExtractor.extractFromApk(context, apkPath, packageName, versionCode)
            },
            signatureCache = PackageSignatureCache,
            realInstallPathResolver = { packageName, _ ->
                resolvePackageInstallPaths(context.packageManager, packageName)
            },
            hostInstallPathResolver = { resolveInstallPaths(context.applicationInfo) },
            onCrashLoopDetected = { error ->
                Handler(Looper.getMainLooper()).post {
                    Toast.makeText(context, error.message, Toast.LENGTH_LONG).show()
                }
            },
            xposedLogRingBuffer = xposedLogRingBuffer,
            launchProgressBus = launchProgressBus,
            slotDeathMonitor = slotDeathMonitor,
            abnormalExitRecorder = GuestAbnormalExitRecorder(
                logsDir = File(pathLayout.logsDir()),
                exitReasonLookup = AndroidProcessExitReasonLookup(context),
                logger = logger,
            ),
            hostModuleReconciler = createHostModuleReconciler(context, persistence, xposedLogRingBuffer, logger),
            onSyncTaskWatcher = syncWatcher,
            logger = logger,
        )
    }

    private fun createHostModuleReconciler(
        context: Context,
        persistence: SandboxPersistenceAdapter,
        xposedLogRingBuffer: XposedLogRingBuffer,
        logger: ModLabLogger,
    ): HostModulePathReconciler = HostModulePathReconciler(
        persistence = persistence,
        packageLookup = AndroidHostModulePackageLookup(context),
        onDiagnostic = { targetPkg, error ->
            xposedLogRingBuffer.appendBatch(
                listOf(
                    XposedLogEntry(
                        id = 0L,
                        timestampMs = System.currentTimeMillis(),
                        level = XposedLogLevel.ERROR,
                        modulePackage = error.modulePackage,
                        targetPackage = targetPkg,
                        userId = VirtualApp.DEFAULT_USER_ID,
                        slotIndex = -1,
                        tag = "HostModuleReconciler",
                        message = "[${error.code}] ${error.message}",
                    ),
                ),
            )
        },
        logger = logger,
    )

    @Provides
    @Singleton
    fun provideSandboxLaunchSnapshotPublisher(bridge: SandboxHostIpcBridge): SandboxLaunchSnapshotPublisher = bridge

    @Provides
    @Singleton
    fun provideGuestSlotRuntimeCoordinator(
        @ApplicationContext context: Context,
        intentRewriter: StubIntentRewriter,
        packageStore: VirtualPackageStore,
        componentResolver: VirtualComponentResolver,
        bootstrapper: GuestProcessBootstrapper,
        controlChannel: GuestControlChannel,
        handlerHolder: SharedActivityThreadHandlerHolder,
        crashLoopBreaker: CrashLoopCircuitBreaker,
        xposedLogForwarder: GuestXposedLogForwarder,
        logger: ModLabLogger,
    ): GuestSlotRuntimeCoordinator = GuestSlotRuntimeCoordinator(
        hostPackageName = context.packageName,
        hiddenApiStep = DefaultHiddenApiExemptionStep(),
        intentRewriter = intentRewriter,
        packageStore = packageStore,
        componentResolver = componentResolver,
        bootstrapper = bootstrapper,
        controlChannel = controlChannel,
        handlerHolder = handlerHolder,
        crashLoopBreaker = crashLoopBreaker,
        xposedLogForwarder = xposedLogForwarder,
        logger = logger,
    )
}
