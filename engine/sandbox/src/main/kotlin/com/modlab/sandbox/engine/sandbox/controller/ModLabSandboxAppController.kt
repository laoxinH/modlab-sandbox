package com.modlab.sandbox.engine.sandbox.controller

import com.modlab.sandbox.core.common.DefaultDispatcherProvider
import com.modlab.sandbox.core.common.DispatcherProvider
import com.modlab.sandbox.core.common.logging.ModLabLogger
import com.modlab.sandbox.core.common.logging.NoOpModLabLogger
import com.modlab.sandbox.core.error.AppError
import com.modlab.sandbox.core.error.AppResult
import com.modlab.sandbox.core.error.EngineError
import com.modlab.sandbox.core.model.HostInstalledApp
import com.modlab.sandbox.core.model.SandboxApkPreview
import com.modlab.sandbox.core.model.SandboxAppStorageStats
import com.modlab.sandbox.core.model.SandboxBackupSummary
import com.modlab.sandbox.core.model.SandboxRestoreSummary
import com.modlab.sandbox.core.model.VirtualApp
import com.modlab.sandbox.engine.api.LaunchStage
import com.modlab.sandbox.engine.api.SandboxAppController
import com.modlab.sandbox.engine.sandbox.backup.SandboxDataBackupManager
import com.modlab.sandbox.engine.sandbox.ipc.GuestLaunchProgressBus
import com.modlab.sandbox.engine.sandbox.ipc.SandboxLaunchSnapshotPublisher
import com.modlab.sandbox.engine.sandbox.ipc.SandboxLaunchSnapshotStore
import com.modlab.sandbox.engine.sandbox.path.SandboxPathLayout
import com.modlab.sandbox.engine.sandbox.persistence.SandboxPersistenceAdapter
import com.modlab.sandbox.engine.sandbox.pkg.EmptyHostPackageSource
import com.modlab.sandbox.engine.sandbox.pkg.HostInstalledAppScanner
import com.modlab.sandbox.engine.sandbox.pkg.VirtualPackageStore
import com.modlab.sandbox.engine.sandbox.process.SandboxCoreCoordinator
import com.modlab.sandbox.engine.sandbox.storage.SandboxAppStorageManager
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Production implementation of [SandboxAppController] orchestrating APK installation,
 * 16-slot launching, force-stop, and uninstallation via [SandboxPersistenceAdapter].
 */
@Suppress("TooManyFunctions")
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
    private val backupManager: SandboxDataBackupManager = SandboxDataBackupManager(packageInstaller.pathLayout),
    private val iconHydrator: VirtualAppIconHydrator = VirtualAppIconHydrator.noOp(
        pathLayout = packageInstaller.pathLayout,
        dispatchers = dispatchers,
        logger = logger,
    ),
    private val launchProgressBus: GuestLaunchProgressBus = GuestLaunchProgressBus(),
    private val snapshotStore: SandboxLaunchSnapshotStore = SandboxLaunchSnapshotStore(packageInstaller.pathLayout),
) : SandboxAppController {
    private val storageManager = SandboxAppStorageManager(packageInstaller.pathLayout)
    private val previewInspector = SandboxApkPreviewInspector(
        packageInstaller = packageInstaller,
        packageStore = packageStore,
        persistence = persistence,
        coreCoordinator = coreCoordinator,
        iconHydrator = iconHydrator,
        snapshotStore = snapshotStore,
    )
    override fun observeInstalledApps(userId: Int): Flow<List<VirtualApp>> = combine(
        persistence.observeApps(userId),
        coreCoordinator.observeSlots(),
        iconHydrator.revisionFlow,
    ) { persistedResult, slots, _ ->
        val candidatePackages = slots
            .filter { it.isActive && it.userId == userId }
            .mapNotNull { it.packageName }
            .toSet()
        when (persistedResult) {
            is AppResult.Success -> persistedResult.data.map { app ->
                val isPrimaryRunning = app.packageName in candidatePackages &&
                    coreCoordinator.isPackageRunning(app.packageName, userId)
                iconHydrator.hydrateIcon(app.copy(isRunning = isPrimaryRunning))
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
    }.distinctUntilChanged()

    override fun observeAllInstalledApps(): Flow<List<VirtualApp>> = combine(
        persistence.observeAllApps(),
        coreCoordinator.observeSlots(),
        iconHydrator.revisionFlow,
    ) { persistedResult, slots, _ ->
        val candidateInstances = slots
            .filter { it.isActive && it.packageName != null }
            .map { "${it.packageName}:${it.userId}" }
            .toSet()
        when (persistedResult) {
            is AppResult.Success -> persistedResult.data.map { app ->
                val isPrimaryRunning = app.instanceKey in candidateInstances &&
                    coreCoordinator.isPackageRunning(app.packageName, app.userId)
                iconHydrator.hydrateIcon(app.copy(isRunning = isPrimaryRunning))
            }

            is AppResult.Failure -> {
                logger.e(
                    TAG,
                    "Failed to observe all installed virtual app instances",
                    mapOf("code" to persistedResult.error.code),
                    persistedResult.error.cause,
                )
                emptyList()
            }
        }
    }.distinctUntilChanged()

    override suspend fun installFromApkPath(apkPath: String, userId: Int): AppResult<VirtualApp> =
        installOrUpdateFromApkPaths(apkPath = apkPath, userId = userId, explicitSplitPaths = emptyList())

    override suspend fun inspectApkForInstall(
        apkPath: String,
        userId: Int,
        explicitSplitPaths: List<String>,
    ): AppResult<SandboxApkPreview> = withContext(dispatchers.io) {
        previewInspector.inspect(apkPath = apkPath, userId = userId, explicitSplitPaths = explicitSplitPaths)
    }

    override suspend fun installOrUpdateFromApkPaths(
        apkPath: String,
        userId: Int,
        explicitSplitPaths: List<String>,
    ): AppResult<VirtualApp> = withContext(dispatchers.io) {
        installStagedPackage(apkPath = apkPath, userId = userId, explicitSplitPaths = explicitSplitPaths)
    }

    override suspend fun listHostInstalledApps(
        includeSystemApps: Boolean,
        userId: Int,
    ): AppResult<List<HostInstalledApp>> = withContext(dispatchers.io) {
        val userError = SandboxPathLayout.validateUserId(userId)
        if (userError != null) return@withContext AppResult.Failure(userError)

        val installedResult = persistence.observeApps(userId).first()
        val installedApps = (installedResult as? AppResult.Success)?.data.orEmpty()
        val installedPackages = installedApps.map { it.packageName }.toSet()
        val installedVersions = installedApps
            .groupBy { it.packageName }
            .mapValues { (_, apps) -> apps.maxOf { it.versionCode } }
        val knownModulePackages = (persistence.observeModules().first() as? AppResult.Success)
            ?.data
            .orEmpty()
            .mapTo(linkedSetOf()) { it.packageName }
        hostAppScanner.scan(
            includeSystemApps = includeSystemApps,
            installedSandboxPackages = installedPackages,
            installedSandboxVersionCodes = installedVersions,
            excludedPackages = knownModulePackages,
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

    override suspend fun createAppClone(
        packageName: String,
        sourceUserId: Int,
        displayAlias: String?,
    ): AppResult<VirtualApp> = withContext(dispatchers.io) {
        val validationError = SandboxPathLayout.validatePackageName(packageName)
            ?: SandboxPathLayout.validateUserId(sourceUserId)
        if (validationError != null) return@withContext AppResult.Failure(validationError)

        val sourceApp = when (val lookup = persistence.getApp(packageName, sourceUserId)) {
            is AppResult.Failure -> return@withContext lookup

            is AppResult.Success -> lookup.data ?: return@withContext AppResult.Failure(
                EngineError.Package(
                    packageName = packageName,
                    code = CODE_CLONE_SOURCE_NOT_INSTALLED,
                    message = "App $packageName is not installed for user $sourceUserId",
                ),
            )
        }
        val targetUserId = when (val nextId = persistence.allocateNextUserId(packageName)) {
            is AppResult.Failure -> return@withContext nextId
            is AppResult.Success -> nextId.data
        }
        val clonedRecord = when (
            val cloned = packageInstaller.cloneInstalledPackage(packageName, sourceUserId, targetUserId)
        ) {
            is AppResult.Failure -> return@withContext cloned
            is AppResult.Success -> cloned.data
        }
        persistClonedRecord(clonedRecord, sourceApp, displayAlias)
    }

    override suspend fun renameApp(packageName: String, userId: Int, displayAlias: String?): AppResult<VirtualApp> =
        withContext(dispatchers.io) {
            val validationError = SandboxPathLayout.validatePackageName(packageName)
                ?: SandboxPathLayout.validateUserId(userId)
            if (validationError != null) return@withContext AppResult.Failure(validationError)
            when (val updated = persistence.updateAppDisplayAlias(packageName, userId, displayAlias)) {
                is AppResult.Failure -> updated

                is AppResult.Success -> updated.data?.let { app ->
                    AppResult.Success(
                        iconHydrator.hydrateIcon(
                            app.copy(isRunning = coreCoordinator.isPackageRunning(packageName, userId)),
                        ),
                    )
                } ?: AppResult.Failure(
                    EngineError.Package(
                        packageName = packageName,
                        code = CODE_CLONE_SOURCE_NOT_INSTALLED,
                        message = "App $packageName is not installed for user $userId",
                    ),
                )
            }
        }

    override suspend fun exportAppDataBackup(
        packageName: String,
        userId: Int,
        outputZipPath: String,
        onProgress: (Float) -> Unit,
    ): AppResult<SandboxBackupSummary> = withContext(dispatchers.io) {
        validateBackupTarget(packageName, userId, outputZipPath, "outputZipPath")?.let { return@withContext it }
        coreCoordinator.stopPackage(packageName, userId)
        backupManager.exportBackup(packageName, userId, File(outputZipPath), onProgress)
    }

    override suspend fun restoreAppDataBackup(
        packageName: String,
        userId: Int,
        inputZipPath: String,
        onProgress: (Float) -> Unit,
    ): AppResult<SandboxRestoreSummary> = withContext(dispatchers.io) {
        validateBackupTarget(packageName, userId, inputZipPath, "inputZipPath")?.let { return@withContext it }
        coreCoordinator.stopPackage(packageName, userId)
        backupManager.restoreBackup(packageName, userId, File(inputZipPath), onProgress)
    }

    private suspend fun persistClonedRecord(
        record: com.modlab.sandbox.engine.sandbox.pkg.VirtualPackageRecord,
        sourceApp: VirtualApp,
        displayAlias: String?,
    ): AppResult<VirtualApp> {
        val storeResult = packageStore.put(record)
        if (storeResult is AppResult.Failure) {
            packageInstaller.cleanupPackageFiles(record.packageName, record.userId)
            return storeResult
        }
        val virtualApp = sourceApp.copy(
            userId = record.userId,
            isRunning = false,
            displayAlias = displayAlias?.trim()?.ifBlank { null },
            iconPath = record.iconPath ?: sourceApp.iconPath,
        )
        return when (val persistResult = persistence.upsertApp(virtualApp)) {
            is AppResult.Failure -> {
                packageStore.remove(record.packageName, record.userId)
                packageInstaller.cleanupPackageFiles(record.packageName, record.userId)
                persistResult
            }

            is AppResult.Success -> AppResult.Success(virtualApp)
        }
    }

    private suspend fun validateBackupTarget(
        packageName: String,
        userId: Int,
        zipPath: String,
        pathField: String,
    ): AppResult.Failure? {
        if (zipPath.isBlank()) {
            return AppResult.Failure(
                AppError.Validation(
                    field = pathField,
                    code = CODE_BACKUP_PATH_BLANK,
                    message = "$pathField must not be blank",
                ),
            )
        }
        return ensureInstalled(packageName, userId)
    }

    private suspend fun installStagedPackage(
        apkPath: String,
        userId: Int,
        explicitSplitPaths: List<String>,
    ): AppResult<VirtualApp> = previewInspector.installOrUpdate(
        apkPath = apkPath,
        userId = userId,
        explicitSplitPaths = explicitSplitPaths,
    )

    override suspend fun launchApp(packageName: String, userId: Int): AppResult<Unit> =
        launchAppWithProgress(packageName = packageName, userId = userId)

    override fun tryBringRunningTaskToFront(packageName: String, userId: Int): Boolean {
        val validationError = SandboxPathLayout.validatePackageName(packageName)
            ?: SandboxPathLayout.validateUserId(userId)
        if (validationError != null) return false
        return coreCoordinator.tryBringRunningTaskToFront(packageName, userId)
    }

    override suspend fun launchAppWithProgress(
        packageName: String,
        userId: Int,
        onStageChanged: (LaunchStage) -> Unit,
    ): AppResult<Unit> = withContext(dispatchers.io) {
        val validationError = SandboxPathLayout.validatePackageName(packageName)
            ?: SandboxPathLayout.validateUserId(userId)
        if (validationError != null) return@withContext AppResult.Failure(validationError)

        onStageChanged(LaunchStage.PREPARING_ENVIRONMENT)
        val hydrated = ensurePackageLoaded(packageName, userId)
        if (hydrated is AppResult.Failure) return@withContext hydrated

        val launchResult = coreCoordinator.prepareAndLaunchActivity(
            packageName = packageName,
            userId = userId,
            beforeStartStub = { slotIndex ->
                snapshotPublisher.publishLaunchSnapshot(packageName, userId, slotIndex)
            },
            onStageChanged = onStageChanged,
            enablePrewarm = true,
        )
        when (launchResult) {
            is AppResult.Failure -> launchResult
            is AppResult.Success -> AppResult.Success(Unit)
        }
    }

    override fun observeLaunchProgress(packageName: String, userId: Int): Flow<LaunchStage> =
        launchProgressBus.observe(packageName, userId)

    override suspend fun forceStopApp(packageName: String, userId: Int): AppResult<Unit> = withContext(dispatchers.io) {
        val validationError = SandboxPathLayout.validatePackageName(packageName)
            ?: SandboxPathLayout.validateUserId(userId)
        if (validationError != null) return@withContext AppResult.Failure(validationError)
        coreCoordinator.stopPackage(packageName, userId)
    }

    override suspend fun getAppStorageStats(packageName: String, userId: Int): AppResult<SandboxAppStorageStats> =
        withContext(dispatchers.io) {
            ensureInstalled(packageName, userId) ?: storageManager.inspectStorage(packageName, userId)
        }

    override suspend fun clearAppCache(packageName: String, userId: Int): AppResult<SandboxAppStorageStats> =
        withContext(dispatchers.io) {
            ensureInstalled(packageName, userId) ?: storageManager.clearCache(packageName, userId)
        }

    override suspend fun clearAppData(packageName: String, userId: Int): AppResult<SandboxAppStorageStats> =
        withContext(dispatchers.io) {
            ensureInstalled(packageName, userId)?.let { return@withContext it }
            coreCoordinator.stopPackage(packageName, userId)
            storageManager.clearData(packageName, userId)
        }

    private suspend fun ensureInstalled(packageName: String, userId: Int): AppResult.Failure? {
        val validationError = SandboxPathLayout.validatePackageName(packageName)
            ?: SandboxPathLayout.validateUserId(userId)
        if (validationError != null) return AppResult.Failure(validationError)
        return when (val existing = persistence.getApp(packageName, userId)) {
            is AppResult.Failure -> existing

            is AppResult.Success -> if (existing.data == null) {
                AppResult.Failure(
                    EngineError.Package(
                        packageName = packageName,
                        code = CODE_CLONE_SOURCE_NOT_INSTALLED,
                        message = "App $packageName is not installed for user $userId",
                    ),
                )
            } else {
                null
            }
        }
    }

    override suspend fun uninstallApp(packageName: String, userId: Int): AppResult<Unit> = withContext(dispatchers.io) {
        val validationError = SandboxPathLayout.validatePackageName(packageName)
            ?: SandboxPathLayout.validateUserId(userId)
        if (validationError != null) return@withContext AppResult.Failure(validationError)

        coreCoordinator.stopPackage(packageName, userId)
        snapshotStore.clearByPackage(packageName, userId)
        packageStore.remove(packageName, userId)
        iconHydrator.resetAttempt(packageName, userId)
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
        const val CODE_CLONE_SOURCE_NOT_INSTALLED = "ENG_PKG_NOT_INSTALLED"
        const val CODE_BACKUP_PATH_BLANK = "APP_VALID_BACKUP_PATH"
    }
}
