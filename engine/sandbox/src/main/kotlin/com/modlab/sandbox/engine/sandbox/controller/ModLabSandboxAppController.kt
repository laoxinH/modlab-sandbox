package com.modlab.sandbox.engine.sandbox.controller

import com.modlab.sandbox.core.common.DefaultDispatcherProvider
import com.modlab.sandbox.core.common.DispatcherProvider
import com.modlab.sandbox.core.common.logging.ModLabLogger
import com.modlab.sandbox.core.common.logging.NoOpModLabLogger
import com.modlab.sandbox.core.error.AppResult
import com.modlab.sandbox.core.model.HostInstalledApp
import com.modlab.sandbox.core.model.VirtualApp
import com.modlab.sandbox.engine.api.SandboxAppController
import com.modlab.sandbox.engine.sandbox.ipc.SandboxLaunchSnapshotPublisher
import com.modlab.sandbox.engine.sandbox.path.SandboxPathLayout
import com.modlab.sandbox.engine.sandbox.persistence.SandboxPersistenceAdapter
import com.modlab.sandbox.engine.sandbox.pkg.EmptyHostPackageSource
import com.modlab.sandbox.engine.sandbox.pkg.HostInstalledAppScanner
import com.modlab.sandbox.engine.sandbox.pkg.VirtualPackageStore
import com.modlab.sandbox.engine.sandbox.process.SandboxCoreCoordinator
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Production implementation of [SandboxAppController] orchestrating APK installation,
 * 16-slot launching, force-stop, and uninstallation via [SandboxPersistenceAdapter].
 */
@Singleton
class ModLabSandboxAppController @Inject constructor(
    private val persistence: SandboxPersistenceAdapter,
    private val packageInstaller: SandboxPackageInstaller,
    private val packageStore: VirtualPackageStore,
    private val coreCoordinator: SandboxCoreCoordinator,
    private val dispatchers: DispatcherProvider = DefaultDispatcherProvider,
    private val logger: ModLabLogger = NoOpModLabLogger,
    private val snapshotPublisher: SandboxLaunchSnapshotPublisher = SandboxLaunchSnapshotPublisher { _, _, _ -> },
    private val hostAppScanner: HostInstalledAppScanner = HostInstalledAppScanner("", EmptyHostPackageSource),
) : SandboxAppController {
    override fun observeInstalledApps(userId: Int): Flow<List<VirtualApp>> = combine(
        persistence.observeApps(userId),
        coreCoordinator.observeSlots(),
    ) { persistedResult, slots ->
        val runningPackages = slots
            .filter { it.isActive && it.userId == userId }
            .mapNotNull { it.packageName }
            .toSet()
        when (persistedResult) {
            is AppResult.Success -> persistedResult.data.map { app ->
                app.copy(isRunning = app.packageName in runningPackages)
            }

            is AppResult.Failure -> {
                logger.e(
                    TAG,
                    "Failed to observe installed virtual apps",
                    mapOf("code" to persistedResult.error.code, "userId" to userId.toString()),
                    persistedResult.error.cause,
                )
                emptyList()
            }
        }
    }

    override suspend fun installFromApkPath(apkPath: String, userId: Int): AppResult<VirtualApp> =
        withContext(dispatchers.io) {
            installStagedPackage(apkPath = apkPath, userId = userId, explicitSplitPaths = emptyList())
        }

    override suspend fun listHostInstalledApps(
        includeSystemApps: Boolean,
        userId: Int,
    ): AppResult<List<HostInstalledApp>> = withContext(dispatchers.io) {
        val userError = SandboxPathLayout.validateUserId(userId)
        if (userError != null) return@withContext AppResult.Failure(userError)

        val installedResult = persistence.observeApps(userId).first()
        val installedPackages = (installedResult as? AppResult.Success)
            ?.data
            ?.map { it.packageName }
            ?.toSet()
            .orEmpty()
        hostAppScanner.scan(
            includeSystemApps = includeSystemApps,
            installedSandboxPackages = installedPackages,
        )
    }

    override suspend fun installFromHostPackage(packageName: String, userId: Int): AppResult<VirtualApp> =
        withContext(dispatchers.io) {
            val validationError = SandboxPathLayout.validatePackageName(packageName)
                ?: SandboxPathLayout.validateUserId(userId)
            if (validationError != null) return@withContext AppResult.Failure(validationError)

            when (val resolved = hostAppScanner.resolvePackage(packageName)) {
                is AppResult.Failure -> resolved

                is AppResult.Success -> installStagedPackage(
                    apkPath = resolved.data.sourceApkPath,
                    userId = userId,
                    explicitSplitPaths = resolved.data.splitApkPaths,
                )
            }
        }

    private suspend fun installStagedPackage(
        apkPath: String,
        userId: Int,
        explicitSplitPaths: List<String>,
    ): AppResult<VirtualApp> =
        when (val stageResult = packageInstaller.stageAndInstall(apkPath, userId, explicitSplitPaths)) {
            is AppResult.Failure -> stageResult

            is AppResult.Success -> {
                val record = stageResult.data
                val storeResult = packageStore.put(record)
                if (storeResult is AppResult.Failure) {
                    packageInstaller.cleanupPackageFiles(record.packageName, userId)
                    storeResult
                } else {
                    val virtualApp = record.toVirtualApp(
                        isRunning = coreCoordinator.isPackageRunning(record.packageName, userId),
                    )
                    when (val persistResult = persistence.upsertApp(virtualApp)) {
                        is AppResult.Failure -> {
                            packageStore.remove(record.packageName, userId)
                            packageInstaller.cleanupPackageFiles(record.packageName, userId)
                            persistResult
                        }

                        is AppResult.Success -> AppResult.Success(virtualApp)
                    }
                }
            }
        }

    override suspend fun launchApp(packageName: String, userId: Int): AppResult<Unit> = withContext(dispatchers.io) {
        val validationError = SandboxPathLayout.validatePackageName(packageName)
            ?: SandboxPathLayout.validateUserId(userId)
        if (validationError != null) return@withContext AppResult.Failure(validationError)

        val hydrated = ensurePackageLoaded(packageName, userId)
        if (hydrated is AppResult.Failure) return@withContext hydrated

        val launchResult = coreCoordinator.prepareAndLaunchActivity(
            packageName = packageName,
            userId = userId,
            beforeStartStub = { slotIndex ->
                snapshotPublisher.publishLaunchSnapshot(packageName, userId, slotIndex)
            },
        )
        when (launchResult) {
            is AppResult.Failure -> launchResult
            is AppResult.Success -> AppResult.Success(Unit)
        }
    }

    override suspend fun forceStopApp(packageName: String, userId: Int): AppResult<Unit> = withContext(dispatchers.io) {
        val validationError = SandboxPathLayout.validatePackageName(packageName)
            ?: SandboxPathLayout.validateUserId(userId)
        if (validationError != null) return@withContext AppResult.Failure(validationError)
        coreCoordinator.stopPackage(packageName, userId)
    }

    override suspend fun uninstallApp(packageName: String, userId: Int): AppResult<Unit> = withContext(dispatchers.io) {
        val validationError = SandboxPathLayout.validatePackageName(packageName)
            ?: SandboxPathLayout.validateUserId(userId)
        if (validationError != null) return@withContext AppResult.Failure(validationError)

        coreCoordinator.stopPackage(packageName, userId)
        packageStore.remove(packageName, userId)
        val cleanupResult = packageInstaller.cleanupPackageFiles(packageName, userId)
        if (cleanupResult is AppResult.Failure) return@withContext cleanupResult

        when (val deleteResult = persistence.deleteApp(packageName, userId)) {
            is AppResult.Failure -> deleteResult
            is AppResult.Success -> AppResult.Success(Unit)
        }
    }

    private suspend fun ensurePackageLoaded(packageName: String, userId: Int): AppResult<Unit> {
        if (packageStore.contains(packageName, userId)) {
            return AppResult.Success(Unit)
        }
        return when (val hydrated = packageInstaller.hydrateInstalledPackage(packageName, userId)) {
            is AppResult.Failure -> hydrated

            is AppResult.Success -> when (val putResult = packageStore.put(hydrated.data)) {
                is AppResult.Failure -> putResult
                is AppResult.Success -> AppResult.Success(Unit)
            }
        }
    }

    companion object {
        private const val TAG = "SandboxAppController"
    }
}
