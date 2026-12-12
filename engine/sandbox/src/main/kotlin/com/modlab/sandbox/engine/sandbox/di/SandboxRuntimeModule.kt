package com.modlab.sandbox.engine.sandbox.di

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.widget.Toast
import com.modlab.sandbox.core.common.logging.ModLabLogger
import com.modlab.sandbox.core.common.reflection.HiddenApiReflector
import com.modlab.sandbox.engine.sandbox.backup.SandboxDataBackupManager
import com.modlab.sandbox.engine.sandbox.bootstrap.ActivityThreadStateBinder
import com.modlab.sandbox.engine.sandbox.bootstrap.AndroidActivityThreadBindingAdapter
import com.modlab.sandbox.engine.sandbox.bootstrap.BootstrapTelemetrySink
import com.modlab.sandbox.engine.sandbox.bootstrap.DefaultHiddenApiExemptionStep
import com.modlab.sandbox.engine.sandbox.bootstrap.GuestProcessBootstrapper
import com.modlab.sandbox.engine.sandbox.bootstrap.GuestSlotRuntimeCoordinator
import com.modlab.sandbox.engine.sandbox.bootstrap.SharedActivityThreadHandlerHolder
import com.modlab.sandbox.engine.sandbox.controller.SandboxPackageInstaller
import com.modlab.sandbox.engine.sandbox.ipc.AndroidGuestIpcClient
import com.modlab.sandbox.engine.sandbox.ipc.CrashLoopCircuitBreaker
import com.modlab.sandbox.engine.sandbox.ipc.GuestControlChannel
import com.modlab.sandbox.engine.sandbox.ipc.SandboxHostIpcBridge
import com.modlab.sandbox.engine.sandbox.ipc.SandboxLaunchSnapshotPublisher
import com.modlab.sandbox.engine.sandbox.ipc.SandboxLaunchSnapshotStore
import com.modlab.sandbox.engine.sandbox.path.SandboxPathLayout
import com.modlab.sandbox.engine.sandbox.persistence.SandboxPersistenceAdapter
import com.modlab.sandbox.engine.sandbox.persistence.SharedPublicDirectoriesProvider
import com.modlab.sandbox.engine.sandbox.persistence.StealthPolicyProvider
import com.modlab.sandbox.engine.sandbox.pkg.VirtualComponentResolver
import com.modlab.sandbox.engine.sandbox.pkg.VirtualPackageStore
import com.modlab.sandbox.engine.sandbox.process.SandboxCoreCoordinator
import com.modlab.sandbox.engine.sandbox.process.StubIntentRewriter
import com.modlab.sandbox.engine.stealth.signature.OriginalSignatureExtractor
import com.modlab.sandbox.engine.stealth.signature.PackageSignatureCache
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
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
    fun provideSandboxHostIpcBridge(
        @ApplicationContext context: Context,
        pathLayout: SandboxPathLayout,
        packageStore: VirtualPackageStore,
        packageInstaller: SandboxPackageInstaller,
        persistence: SandboxPersistenceAdapter,
        coreCoordinator: SandboxCoreCoordinator,
        telemetrySink: BootstrapTelemetrySink,
        snapshotStore: SandboxLaunchSnapshotStore,
        crashLoopBreaker: CrashLoopCircuitBreaker,
        sharedDirsProvider: SharedPublicDirectoriesProvider,
        stealthPolicyProvider: StealthPolicyProvider,
        logger: ModLabLogger,
    ): SandboxHostIpcBridge = SandboxHostIpcBridge(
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
        signatureExtractor = { apkPath, packageName, versionCode ->
            OriginalSignatureExtractor.extractFromApk(context, apkPath, packageName, versionCode)
        },
        signatureCache = PackageSignatureCache,
        onCrashLoopDetected = { error ->
            Handler(Looper.getMainLooper()).post {
                Toast.makeText(context, error.message, Toast.LENGTH_LONG).show()
            }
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
        logger = logger,
    )
}
