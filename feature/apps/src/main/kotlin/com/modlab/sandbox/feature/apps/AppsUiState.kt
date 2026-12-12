package com.modlab.sandbox.feature.apps

import androidx.compose.runtime.Immutable
import com.modlab.sandbox.core.error.ModLabError
import com.modlab.sandbox.core.model.VirtualApp
import kotlinx.serialization.Serializable

/**
 * Type-safe navigation destination marker for the Sandbox Apps feature.
 */
@Serializable
data object AppsDestination

enum class AppFilter {
    ALL,
    RUNNING,
    STOPPED,
}

@Immutable
sealed interface AppsSnackbar {
    data class Info(val message: String) : AppsSnackbar

    data class RecoverableError(val error: ModLabError) : AppsSnackbar
}

@Immutable
data class AppsUiState(
    val isLoading: Boolean = true,
    val isImporting: Boolean = false,
    val apps: List<VirtualApp> = emptyList(),
    val filter: AppFilter = AppFilter.ALL,
    val busyPackages: Set<String> = emptySet(),
    val pendingUninstallApp: VirtualApp? = null,
    val bannerError: ModLabError? = null,
    val snackbar: AppsSnackbar? = null,
) {
    val runningApps: List<VirtualApp>
        get() = apps.filter { it.isRunning }

    val stoppedApps: List<VirtualApp>
        get() = apps.filterNot { it.isRunning }

    val filteredApps: List<VirtualApp>
        get() = when (filter) {
            AppFilter.ALL -> apps
            AppFilter.RUNNING -> runningApps
            AppFilter.STOPPED -> stoppedApps
        }

    val runningCount: Int
        get() = runningApps.size

    val stoppedCount: Int
        get() = stoppedApps.size
}

sealed interface AppsUiEvent {
    data class ImportApkPath(val apkPath: String) : AppsUiEvent

    data class ImportFailed(val error: ModLabError) : AppsUiEvent

    data class LaunchApp(val packageName: String) : AppsUiEvent

    data class ForceStopApp(val packageName: String) : AppsUiEvent

    data class RequestUninstall(val app: VirtualApp) : AppsUiEvent

    data object CancelUninstall : AppsUiEvent

    data object ConfirmUninstall : AppsUiEvent

    data class SelectFilter(val filter: AppFilter) : AppsUiEvent

    data object DismissErrorBanner : AppsUiEvent

    data object DismissSnackbar : AppsUiEvent
}
