package com.modlab.sandbox.engine.sandbox.pkg

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import com.modlab.sandbox.core.error.AppResult
import com.modlab.sandbox.core.error.EngineError
import com.modlab.sandbox.core.error.runCatchingResult
import com.modlab.sandbox.core.model.HostInstalledApp

/**
 * Raw host package descriptor decoupled from Android [PackageManager] for pure JVM unit testing.
 */
data class RawHostPackage(
    val packageName: String,
    val label: String,
    val versionName: String,
    val versionCode: Long,
    val sourceApkPath: String,
    val splitApkPaths: List<String> = emptyList(),
    val isSystemApp: Boolean = false,
    val hasLauncherActivity: Boolean = true,
)

interface HostPackageSource {
    fun listInstalledPackages(): AppResult<List<RawHostPackage>>

    fun findInstalledPackage(packageName: String): AppResult<RawHostPackage?>
}

object EmptyHostPackageSource : HostPackageSource {
    override fun listInstalledPackages(): AppResult<List<RawHostPackage>> = AppResult.Success(emptyList())

    override fun findInstalledPackage(packageName: String): AppResult<RawHostPackage?> = AppResult.Success(null)
}

/**
 * Android 15+ (`minSdk = 35`) [HostPackageSource] using [PackageManager.PackageInfoFlags] to enumerate
 * installed host applications and their full Play Store Split APK paths (`splitSourceDirs`).
 */
class AndroidHostPackageSource(private val context: Context) : HostPackageSource {
    override fun listInstalledPackages(): AppResult<List<RawHostPackage>> = runCatchingResult(
        errorMapper = { cause ->
            EngineError.Package(
                packageName = context.packageName,
                code = CODE_HOST_SCAN_FAILED,
                message = "Failed to enumerate host installed applications: ${cause.message}",
                cause = cause,
            )
        },
    ) {
        val pm = context.packageManager
        val flags = PackageManager.PackageInfoFlags.of(0L)
        pm.getInstalledPackages(flags).mapNotNull { pkgInfo -> toRawHostPackage(pm, pkgInfo) }
    }

    override fun findInstalledPackage(packageName: String): AppResult<RawHostPackage?> = runCatchingResult(
        errorMapper = { cause ->
            EngineError.Package(
                packageName = packageName,
                code = CODE_HOST_QUERY_FAILED,
                message = "Failed to query host package '$packageName': ${cause.message}",
                cause = cause,
            )
        },
    ) {
        val pm = context.packageManager
        try {
            val pkgInfo = pm.getPackageInfo(packageName, PackageManager.PackageInfoFlags.of(0L))
            toRawHostPackage(pm, pkgInfo)
        } catch (_: PackageManager.NameNotFoundException) {
            null
        }
    }

    private fun toRawHostPackage(pm: PackageManager, pkgInfo: PackageInfo): RawHostPackage? {
        val appInfo = pkgInfo.applicationInfo ?: return null
        val sourceDir = appInfo.sourceDir?.takeIf { it.isNotBlank() } ?: return null
        val splitDirs = appInfo.splitSourceDirs?.filter { it.isNotBlank() }.orEmpty()
        val label = runCatching { appInfo.loadLabel(pm).toString() }
            .getOrDefault(pkgInfo.packageName)
            .ifBlank { pkgInfo.packageName }
        val isSystem = (appInfo.flags and ApplicationInfo.FLAG_SYSTEM) != 0
        val hasLauncher = pm.getLaunchIntentForPackage(pkgInfo.packageName) != null
        return RawHostPackage(
            packageName = pkgInfo.packageName,
            label = label,
            versionName = pkgInfo.versionName ?: DEFAULT_VERSION_NAME,
            versionCode = pkgInfo.longVersionCode,
            sourceApkPath = sourceDir,
            splitApkPaths = splitDirs,
            isSystemApp = isSystem,
            hasLauncherActivity = hasLauncher,
        )
    }

    companion object {
        const val CODE_HOST_SCAN_FAILED = "ENG_PKG_HOST_SCAN"
        const val CODE_HOST_QUERY_FAILED = "ENG_PKG_HOST_QUERY"
        private const val DEFAULT_VERSION_NAME = "0.0.0"
    }
}

/**
 * Filters, annotates, and sorts host-installed applications eligible for cloning into the sandbox.
 */
class HostInstalledAppScanner(private val hostPackageName: String, private val packageSource: HostPackageSource) {
    fun scan(
        includeSystemApps: Boolean,
        installedSandboxPackages: Set<String>,
        installedSandboxVersionCodes: Map<String, Long> = emptyMap(),
    ): AppResult<List<HostInstalledApp>> = when (val result = packageSource.listInstalledPackages()) {
        is AppResult.Failure -> result

        is AppResult.Success -> {
            val filtered = result.data
                .asSequence()
                .filter { pkg -> isEligibleForPicker(pkg, includeSystemApps) }
                .map { pkg ->
                    pkg.toDomain(
                        isAlreadyInSandbox = pkg.packageName in installedSandboxPackages,
                        sandboxVersionCode = installedSandboxVersionCodes[pkg.packageName],
                    )
                }
                .sortedWith(
                    compareBy<HostInstalledApp> { it.isAlreadyInSandbox }
                        .thenBy { it.label.lowercase() }
                        .thenBy { it.packageName },
                )
                .toList()
            AppResult.Success(filtered)
        }
    }

    fun resolvePackage(packageName: String): AppResult<HostInstalledApp> {
        if (packageName == hostPackageName) {
            return AppResult.Failure(
                EngineError.Package(
                    packageName = packageName,
                    code = CODE_CANNOT_IMPORT_HOST,
                    message = "Cannot import host container package '$packageName' into itself",
                ),
            )
        }
        return when (val result = packageSource.findInstalledPackage(packageName)) {
            is AppResult.Failure -> result

            is AppResult.Success -> {
                val pkg = result.data
                if (pkg == null || pkg.sourceApkPath.isBlank()) {
                    AppResult.Failure(
                        EngineError.Package(
                            packageName = packageName,
                            code = CODE_HOST_PACKAGE_NOT_FOUND,
                            message = "Host package '$packageName' is not installed or has no readable base APK",
                        ),
                    )
                } else {
                    AppResult.Success(pkg.toDomain(isAlreadyInSandbox = false))
                }
            }
        }
    }

    private fun isEligibleForPicker(pkg: RawHostPackage, includeSystemApps: Boolean): Boolean =
        pkg.packageName != hostPackageName &&
            pkg.sourceApkPath.isNotBlank() &&
            pkg.hasLauncherActivity &&
            (includeSystemApps || !pkg.isSystemApp)

    private fun RawHostPackage.toDomain(
        isAlreadyInSandbox: Boolean,
        sandboxVersionCode: Long? = null,
    ): HostInstalledApp = HostInstalledApp(
        packageName = packageName,
        label = label,
        versionName = versionName,
        versionCode = versionCode,
        sourceApkPath = sourceApkPath,
        splitApkPaths = splitApkPaths,
        isSystemApp = isSystemApp,
        isAlreadyInSandbox = isAlreadyInSandbox,
        sandboxVersionCode = sandboxVersionCode,
    )

    companion object {
        const val CODE_HOST_PACKAGE_NOT_FOUND = "ENG_PKG_HOST_NOT_FOUND"
        const val CODE_CANNOT_IMPORT_HOST = "ENG_PKG_HOST_SELF"
    }
}
