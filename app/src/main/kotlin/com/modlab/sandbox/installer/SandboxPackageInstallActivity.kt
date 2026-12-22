package com.modlab.sandbox.installer

import android.content.Intent
import android.content.pm.PackageInstaller
import android.graphics.Color
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import com.modlab.sandbox.core.common.logging.ModLabLogger
import com.modlab.sandbox.core.data.preferences.ThemeMode
import com.modlab.sandbox.core.data.preferences.UserPreferences
import com.modlab.sandbox.core.data.repository.UserPreferencesRepository
import com.modlab.sandbox.core.designsystem.theme.ModLabTheme
import com.modlab.sandbox.core.error.AppResult
import com.modlab.sandbox.core.model.VirtualApp
import com.modlab.sandbox.engine.api.SandboxAppController
import com.modlab.sandbox.launch.GuestLaunchSplashActivity
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject

/**
 * Host-side M3 Expressive installer Activity invoked whenever a sandboxed guest triggers an
 * in-app APK update/install via `ACTION_VIEW` / `ACTION_INSTALL_PACKAGE` or `PackageInstaller.Session`.
 */
@AndroidEntryPoint
class SandboxPackageInstallActivity : ComponentActivity() {
    @Inject
    lateinit var sandboxAppController: SandboxAppController

    @Inject
    lateinit var userPreferencesRepository: UserPreferencesRepository

    @Inject
    lateinit var logger: ModLabLogger

    private var activeRequest by mutableStateOf<SandboxInstallRequest?>(null)
    private var uiState by mutableStateOf<SandboxInstallUiState>(SandboxInstallUiState.Loading)
    private val statusSent = AtomicBoolean(false)
    private val cleanupDone = AtomicBoolean(false)
    private var previewIconPathToCleanup: String? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val parsed = SandboxInstallRequest.fromIntent(intent)
        if (parsed == null) {
            logger.w(TAG, "Ignoring sandbox install request with missing or invalid APK path")
            finish()
            return
        }
        activeRequest = parsed
        enableEdgeToEdge()
        setContent {
            val request = activeRequest ?: return@setContent
            val prefsFlow = remember(userPreferencesRepository) {
                userPreferencesRepository.observePreferences()
                    .map { result -> (result as? AppResult.Success)?.data ?: UserPreferences() }
                    .catch { cause ->
                        if (cause is CancellationException) throw cause
                        emit(UserPreferences())
                    }
            }
            val preferences by prefsFlow.collectAsStateWithLifecycle(initialValue = UserPreferences())
            val darkTheme = resolveDarkTheme(preferences.themeMode, isSystemInDarkTheme())
            DisposableEffect(darkTheme) {
                val barStyle = SystemBarStyle.auto(Color.TRANSPARENT, Color.TRANSPARENT) { darkTheme }
                enableEdgeToEdge(statusBarStyle = barStyle, navigationBarStyle = barStyle)
                onDispose {}
            }
            LaunchedEffect(request) { loadPreview(request) }
            ModLabTheme(darkTheme = darkTheme, dynamicColor = preferences.dynamicColorEnabled) {
                SandboxPackageInstallScreen(
                    uiState = uiState,
                    badgePolicy = preferences.iconBadgePolicy,
                    onToggleSyncSiblings = ::toggleSyncSiblings,
                    onConfirmInstall = ::startInstallOrUpdate,
                    onCancel = ::cancelAndFinish,
                    onOpenInstalledApp = ::openInstalledAppAndFinish,
                )
            }
        }
    }

    override fun onDestroy() {
        val currentState = uiState
        if (currentState !is SandboxInstallUiState.Installing) {
            cleanupStagedFiles()
            if (currentState !is SandboxInstallUiState.Completed) {
                notifyStatusReceiver(
                    status = PackageInstaller.STATUS_FAILURE_ABORTED,
                    packageName = activeRequest?.callingPackageName,
                    message = "In-sandbox installation cancelled",
                )
            }
        }
        super.onDestroy()
    }

    private suspend fun loadPreview(request: SandboxInstallRequest) {
        uiState = SandboxInstallUiState.Loading
        when (
            val result = sandboxAppController.inspectApkForInstall(
                apkPath = request.apkPath,
                userId = request.userId,
                explicitSplitPaths = request.splitApkPaths,
            )
        ) {
            is AppResult.Success -> {
                previewIconPathToCleanup = result.data.previewIconPath
                val allInstances = runCatching {
                    sandboxAppController.observeAllInstalledApps()
                        .first()
                        .filter { it.packageName == result.data.packageName }
                        .sortedBy { it.userId }
                }.getOrDefault(emptyList())
                val targetApp = allInstances.firstOrNull { it.userId == request.userId }
                val siblings = allInstances.filterNot { it.userId == request.userId }
                uiState = SandboxInstallUiState.ReadyToConfirm(
                    preview = result.data,
                    targetInstanceLabel = formatInstallTargetLabel(
                        userId = request.userId,
                        displayAlias = targetApp?.displayAlias ?: result.data.installedDisplayAlias,
                    ),
                    siblingInstances = siblings,
                    syncSiblingInstances = false,
                )
            }

            is AppResult.Failure -> {
                logger.w(TAG, "Failed inspecting staged APK for sandbox install: ${result.error.message}")
                notifyStatusReceiver(
                    status = PackageInstaller.STATUS_FAILURE_INVALID,
                    packageName = request.callingPackageName,
                    message = result.error.message,
                )
                uiState = SandboxInstallUiState.Failed(result.error)
            }
        }
    }

    private fun toggleSyncSiblings(sync: Boolean) {
        val current = uiState as? SandboxInstallUiState.ReadyToConfirm ?: return
        uiState = current.copy(syncSiblingInstances = sync)
    }

    private fun startInstallOrUpdate() {
        val request = activeRequest ?: return
        val ready = uiState as? SandboxInstallUiState.ReadyToConfirm ?: return
        val preview = ready.preview
        val siblingsToSync = if (ready.syncSiblingInstances) ready.siblingInstances else emptyList()
        uiState = SandboxInstallUiState.Installing(
            preview = preview,
            targetInstanceLabel = ready.targetInstanceLabel,
            totalTargetCount = 1 + siblingsToSync.size,
        )
        lifecycleScope.launch(Dispatchers.Main) {
            val result = sandboxAppController.installOrUpdateFromApkPaths(
                apkPath = request.apkPath,
                userId = request.userId,
                explicitSplitPaths = request.splitApkPaths,
            )
            val syncedSiblings = if (result is AppResult.Success && siblingsToSync.isNotEmpty()) {
                syncSiblingClones(request, siblingsToSync)
            } else {
                0
            }
            cleanupStagedFiles()
            handleInstallOutcome(request, preview, result, syncedSiblings)
        }
    }

    private fun handleInstallOutcome(
        request: SandboxInstallRequest,
        preview: com.modlab.sandbox.core.model.SandboxApkPreview,
        result: AppResult<VirtualApp>,
        syncedSiblings: Int,
    ) {
        when (result) {
            is AppResult.Success -> {
                val app = result.data
                logger.i(
                    TAG,
                    "In-sandbox package install/update completed",
                    mapOf(
                        "packageName" to app.packageName,
                        "userId" to app.userId.toString(),
                        "versionName" to app.versionName,
                        "wasUpdate" to preview.isUpdate.toString(),
                        "syncedSiblings" to syncedSiblings.toString(),
                    ),
                )
                val isSelfUpdate = preview.isUpdate && app.packageName == request.callingPackageName
                if (!isSelfUpdate) {
                    notifyStatusReceiver(
                        status = PackageInstaller.STATUS_SUCCESS,
                        packageName = app.packageName,
                        message = null,
                    )
                } else {
                    statusSent.set(true)
                }
                uiState = SandboxInstallUiState.Completed(
                    app = app,
                    wasUpdate = preview.isUpdate,
                    updatedSiblingCount = syncedSiblings,
                )
            }

            is AppResult.Failure -> {
                logger.e(TAG, "In-sandbox install/update failed: ${result.error.message}")
                notifyStatusReceiver(
                    status = PackageInstaller.STATUS_FAILURE,
                    packageName = preview.packageName,
                    message = result.error.message,
                )
                uiState = SandboxInstallUiState.Failed(result.error)
            }
        }
    }

    private suspend fun syncSiblingClones(request: SandboxInstallRequest, siblings: List<VirtualApp>): Int {
        var syncedCount = 0
        for (sibling in siblings) {
            val siblingResult = sandboxAppController.installOrUpdateFromApkPaths(
                apkPath = request.apkPath,
                userId = sibling.userId,
                explicitSplitPaths = request.splitApkPaths,
            )
            when (siblingResult) {
                is AppResult.Success -> syncedCount += 1

                is AppResult.Failure -> logger.w(
                    TAG,
                    "Sibling clone update skipped for ${sibling.packageName}:u${sibling.userId}: " +
                        siblingResult.error.message,
                )
            }
        }
        return syncedCount
    }

    private fun openInstalledAppAndFinish(app: VirtualApp) {
        cleanupStagedFiles()
        val splashIntent = GuestLaunchSplashActivity.createIntent(
            context = this,
            packageName = app.packageName,
            userId = app.userId,
            appLabel = app.label,
            displayAlias = app.displayAlias,
            iconPath = app.iconPath,
        )
        runCatching { startActivity(splashIntent) }
            .onFailure { cause -> logger.w(TAG, "Failed launching updated app ${app.packageName}", emptyMap(), cause) }
        finish()
    }

    private fun cancelAndFinish() {
        if (uiState !is SandboxInstallUiState.Completed) {
            notifyStatusReceiver(
                status = PackageInstaller.STATUS_FAILURE_ABORTED,
                packageName = activeRequest?.callingPackageName,
                message = "User cancelled installation",
            )
        }
        cleanupStagedFiles()
        finish()
    }

    private fun notifyStatusReceiver(status: Int, packageName: String?, message: String?) {
        val receiver = activeRequest?.statusReceiver ?: return
        if (!statusSent.compareAndSet(false, true)) return
        val fillIn = Intent().apply {
            putExtra(PackageInstaller.EXTRA_STATUS, status)
            if (!packageName.isNullOrBlank()) {
                putExtra(PackageInstaller.EXTRA_PACKAGE_NAME, packageName)
            }
            if (!message.isNullOrBlank()) {
                putExtra(PackageInstaller.EXTRA_STATUS_MESSAGE, message)
            }
        }
        runCatching { receiver.sendIntent(this, 0, fillIn, null, null) }
    }

    private fun cleanupStagedFiles() {
        if (!cleanupDone.compareAndSet(false, true)) return
        val targets = listOfNotNull(activeRequest?.cleanupPath, previewIconPathToCleanup).distinct()
        targets.forEach { rawPath ->
            runCatching {
                val file = File(rawPath)
                if (file.exists()) {
                    file.walkBottomUp().forEach { entry -> entry.setWritable(true) }
                    file.deleteRecursively()
                }
            }
        }
    }

    private fun resolveDarkTheme(themeMode: ThemeMode, isSystemInDarkTheme: Boolean): Boolean = when (themeMode) {
        ThemeMode.SYSTEM -> isSystemInDarkTheme
        ThemeMode.LIGHT -> false
        ThemeMode.DARK -> true
    }

    companion object {
        private const val TAG = "SandboxPkgInstallAct"
    }
}
