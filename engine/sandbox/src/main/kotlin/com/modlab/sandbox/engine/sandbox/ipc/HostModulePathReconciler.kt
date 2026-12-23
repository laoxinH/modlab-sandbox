package com.modlab.sandbox.engine.sandbox.ipc

import android.content.Context
import android.content.pm.PackageManager
import com.modlab.sandbox.core.common.logging.ModLabLogger
import com.modlab.sandbox.core.common.logging.NoOpModLabLogger
import com.modlab.sandbox.core.error.AppResult
import com.modlab.sandbox.core.error.EngineError
import com.modlab.sandbox.core.model.ModuleSource
import com.modlab.sandbox.core.model.XposedModule
import com.modlab.sandbox.engine.sandbox.persistence.SandboxPersistenceAdapter
import com.modlab.sandbox.engine.xposed.AndroidHostPackageProvider
import com.modlab.sandbox.engine.xposed.XposedModuleMetadataParser
import java.io.File

/**
 * Live host-side PackageManager snapshot for a single Xposed module inspected before guest launch.
 */
sealed interface HostModulePackageState {
    data class Installed(
        val packageName: String,
        val label: String,
        val versionName: String,
        val sourceDir: String,
        val settingsActivityClassName: String? = null,
        val hasXposedServiceProvider: Boolean = false,
        val hasCustomContentProvider: Boolean = false,
    ) : HostModulePackageState

    data object NotInstalled : HostModulePackageState

    data class LookupError(val message: String, val cause: Throwable? = null) : HostModulePackageState
}

/**
 * Abstracts Android [PackageManager] lookup for a single host-installed Xposed module so
 * [HostModulePathReconciler] stays 100% pure JVM unit-testable.
 */
fun interface HostModulePackageLookup {
    fun lookup(packageName: String): HostModulePackageState
}

class AndroidHostModulePackageLookup(private val context: Context) : HostModulePackageLookup {
    @Suppress("TooGenericExceptionCaught")
    override fun lookup(packageName: String): HostModulePackageState {
        val pm = context.packageManager
        return try {
            val appInfo = pm.getApplicationInfo(packageName, PackageManager.ApplicationInfoFlags.of(0L))
            val sourceDir = appInfo.sourceDir.orEmpty()
            val pkgInfo = runCatching {
                pm.getPackageInfo(
                    packageName,
                    PackageManager.PackageInfoFlags.of(PackageManager.GET_PROVIDERS.toLong()),
                )
            }.getOrNull()
            val hasServiceProvider = pkgInfo?.providers?.any { provider ->
                AndroidHostPackageProvider.isXposedServiceProvider(provider.name, provider.authority)
            } == true
            val hasCustomProvider = pkgInfo?.providers?.any { provider ->
                AndroidHostPackageProvider.isCustomModuleProvider(provider.name, provider.authority)
            } == true
            HostModulePackageState.Installed(
                packageName = packageName,
                label = runCatching { appInfo.loadLabel(pm).toString() }.getOrDefault(packageName),
                versionName = pkgInfo?.versionName ?: DEFAULT_VERSION,
                sourceDir = sourceDir,
                settingsActivityClassName = AndroidHostPackageProvider.resolveSettingsActivity(pm, packageName),
                hasXposedServiceProvider = hasServiceProvider,
                hasCustomContentProvider = hasCustomProvider,
            )
        } catch (_: PackageManager.NameNotFoundException) {
            HostModulePackageState.NotInstalled
        } catch (ex: Exception) {
            HostModulePackageState.LookupError(
                message = ex.message ?: "PackageManager lookup failed for $packageName",
                cause = ex,
            )
        }
    }

    companion object {
        private const val DEFAULT_VERSION = "0.0.0"
    }
}

/**
 * Lightweight pre-launch reconciler that verifies each matched enabled module's live `sourceDir`
 * and `versionName` via [HostModulePackageLookup] before assembling a [GuestLaunchBundle].
 *
 * - Host module updated/reinstalled (new `sourceDir` or `versionName`): re-parses metadata,
 *   upserts back to DB while preserving `isEnabled`, `hostingMode`, and `advertiseSystemCapCompat`,
 *   and returns the updated module for the current launch.
 * - Host module uninstalled (`NameNotFoundException`): excludes it from the current launch, records
 *   a diagnostic event, and prunes the stale DB entry (and its scopes).
 * - Unreadable/corrupt APK: records a structured diagnostic error and never silently passes a dead path.
 */
class HostModulePathReconciler(
    private val persistence: SandboxPersistenceAdapter,
    private val packageLookup: HostModulePackageLookup,
    private val metadataParser: XposedModuleMetadataParser = XposedModuleMetadataParser(),
    private val onDiagnostic: (targetPackage: String, error: EngineError.Xposed) -> Unit = { _, _ -> },
    private val logger: ModLabLogger = NoOpModLabLogger,
) {
    suspend fun reconcileForLaunch(candidates: List<XposedModule>, targetPackageName: String): List<XposedModule> {
        if (candidates.isEmpty()) return emptyList()
        val reconciled = mutableListOf<XposedModule>()
        for (module in candidates) {
            val resolved = if (module.source == ModuleSource.HOST_INSTALLED) {
                reconcileHostModule(module, targetPackageName)
            } else {
                verifyLocalModule(module, targetPackageName)
            }
            if (resolved != null) {
                reconciled.add(resolved)
            }
        }
        return reconciled
    }

    private suspend fun reconcileHostModule(module: XposedModule, targetPackageName: String): XposedModule? =
        when (val state = packageLookup.lookup(module.packageName)) {
            HostModulePackageState.NotInstalled -> {
                val err = EngineError.Xposed(
                    modulePackage = module.packageName,
                    code = CODE_HOST_MODULE_UNINSTALLED,
                    message = "Host module ${module.packageName} is no longer installed; pruning stale record",
                    context = mapOf("targetPackage" to targetPackageName),
                )
                logger.w(TAG, err.message, err.context)
                onDiagnostic(targetPackageName, err)
                persistence.deleteModule(module.packageName)
                null
            }

            is HostModulePackageState.LookupError -> {
                val err = EngineError.Xposed(
                    modulePackage = module.packageName,
                    code = CODE_HOST_LOOKUP_FAILED,
                    message = "Failed to inspect host module ${module.packageName}: ${state.message}",
                    cause = state.cause,
                    context = mapOf("targetPackage" to targetPackageName),
                )
                logger.w(TAG, err.message, err.context, state.cause)
                onDiagnostic(targetPackageName, err)
                module.takeIf { File(it.apkPath).isFile }
            }

            is HostModulePackageState.Installed -> reconcileInstalledHostModule(module, state, targetPackageName)
        }

    private suspend fun reconcileInstalledHostModule(
        module: XposedModule,
        live: HostModulePackageState.Installed,
        targetPackageName: String,
    ): XposedModule? {
        val liveApk = File(live.sourceDir)
        if (live.sourceDir.isBlank() || !liveApk.isFile || !liveApk.canRead()) {
            val err = EngineError.Xposed(
                modulePackage = module.packageName,
                code = XposedModuleMetadataParser.CODE_APK_UNREADABLE,
                message = "Host module APK does not exist or is unreadable: ${live.sourceDir}",
                context = mapOf("targetPackage" to targetPackageName),
            )
            logger.e(TAG, err.message, err.context)
            onDiagnostic(targetPackageName, err)
            return null
        }

        val unchanged = live.sourceDir == module.apkPath && live.versionName == module.versionName
        return if (unchanged) module else parseAndPersistUpdatedHostModule(module, live, liveApk, targetPackageName)
    }

    private suspend fun parseAndPersistUpdatedHostModule(
        module: XposedModule,
        live: HostModulePackageState.Installed,
        liveApk: File,
        targetPackageName: String,
    ): XposedModule? = when (val parsed = metadataParser.parseApk(liveApk, module.packageName)) {
        is AppResult.Failure -> {
            val xposedError = parsed.error as? EngineError.Xposed ?: EngineError.Xposed(
                modulePackage = module.packageName,
                code = parsed.error.code,
                message = parsed.error.message,
                cause = parsed.error.cause,
                context = mapOf("targetPackage" to targetPackageName),
            )
            logger.e(
                TAG,
                "Failed to re-parse updated host module APK before launch",
                mapOf(
                    "module" to module.packageName,
                    "apkPath" to live.sourceDir,
                    "code" to xposedError.code,
                ),
                xposedError.cause,
            )
            onDiagnostic(targetPackageName, xposedError)
            null
        }

        is AppResult.Success -> {
            val updated = buildUpdatedHostModule(module, live, parsed.data)
            persistence.upsertModule(updated)
            logger.i(
                TAG,
                "Reconciled updated host Xposed module path before launch",
                mapOf(
                    "module" to module.packageName,
                    "oldApkPath" to module.apkPath,
                    "newApkPath" to updated.apkPath,
                    "versionName" to updated.versionName,
                ),
            )
            updated
        }
    }

    private fun buildUpdatedHostModule(
        module: XposedModule,
        live: HostModulePackageState.Installed,
        metadata: com.modlab.sandbox.engine.xposed.XposedModuleMetadata,
    ): XposedModule = module.copy(
        name = metadata.properties[XposedModuleMetadataParser.KEY_NAME]
            ?: live.label.ifBlank { module.name },
        versionName = live.versionName.ifBlank { module.versionName },
        apiVersion = metadata.targetApiVersion,
        apkPath = live.sourceDir,
        defaultScopes = metadata.defaultScopes,
        staticScope = metadata.staticScope,
        settingsActivityClassName = live.settingsActivityClassName ?: module.settingsActivityClassName,
        hasXposedServiceProvider = live.hasXposedServiceProvider,
        hasCustomContentProvider = live.hasCustomContentProvider,
        isEnabled = module.isEnabled,
        hostingMode = module.hostingMode,
        advertiseSystemCapCompat = module.advertiseSystemCapCompat,
    )

    private fun verifyLocalModule(module: XposedModule, targetPackageName: String): XposedModule? {
        val apkFile = File(module.apkPath)
        if (module.apkPath.isBlank() || !apkFile.isFile || !apkFile.canRead()) {
            val err = EngineError.Xposed(
                modulePackage = module.packageName,
                code = XposedModuleMetadataParser.CODE_APK_UNREADABLE,
                message = "Local module APK does not exist or is unreadable: ${module.apkPath}",
                context = mapOf("targetPackage" to targetPackageName),
            )
            logger.e(TAG, err.message, err.context)
            onDiagnostic(targetPackageName, err)
            return null
        }
        return module
    }

    companion object {
        private const val TAG = "HostModuleReconciler"
        const val CODE_HOST_MODULE_UNINSTALLED = "ENG_XP_HOST_UNINSTALLED"
        const val CODE_HOST_LOOKUP_FAILED = "ENG_XP_HOST_LOOKUP_FAILED"
    }
}
