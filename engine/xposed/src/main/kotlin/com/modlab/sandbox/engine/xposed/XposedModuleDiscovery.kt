package com.modlab.sandbox.engine.xposed

import android.content.Context
import com.modlab.sandbox.core.error.AppResult
import com.modlab.sandbox.core.error.EngineError
import com.modlab.sandbox.core.model.ModuleScope
import com.modlab.sandbox.core.model.ModuleSource
import com.modlab.sandbox.core.model.VirtualApp
import com.modlab.sandbox.core.model.XposedModule
import java.io.File

data class InstalledPackageRecord(
    val packageName: String,
    val label: String,
    val versionName: String,
    val apkPath: String,
)

/**
 * Supplies host-installed packages for Xposed module scanning; decoupled for pure JVM tests.
 */
fun interface HostPackageProvider {
    fun listInstalledPackages(): AppResult<List<InstalledPackageRecord>>
}

class AndroidHostPackageProvider(private val context: Context) : HostPackageProvider {
    @Suppress("TooGenericExceptionCaught")
    override fun listInstalledPackages(): AppResult<List<InstalledPackageRecord>> = try {
        val pm = context.packageManager
        val packages = pm.getInstalledPackages(0)
        val records = packages.mapNotNull { pkgInfo ->
            val appInfo = pkgInfo.applicationInfo ?: return@mapNotNull null
            val apkPath = appInfo.sourceDir ?: return@mapNotNull null
            InstalledPackageRecord(
                packageName = pkgInfo.packageName,
                label = appInfo.loadLabel(pm).toString(),
                versionName = pkgInfo.versionName ?: DEFAULT_VERSION,
                apkPath = apkPath,
            )
        }
        AppResult.Success(records)
    } catch (ex: Exception) {
        AppResult.Failure(
            EngineError.Xposed(
                modulePackage = context.packageName,
                code = "ENG_XP_HOST_SCAN_FAILED",
                message = "Failed to enumerate host packages: ${ex.message}",
                cause = ex,
            ),
        )
    }

    companion object {
        private const val DEFAULT_VERSION = "0.0.0"
    }
}

/**
 * Discovers libxposed API 102 modules from both host-installed packages and locally imported APKs,
 * and filters active modules against per-package scopes.
 */
class DualSourceModuleLoader(
    private val hostPackageProvider: HostPackageProvider,
    private val metadataParser: XposedModuleMetadataParser = XposedModuleMetadataParser(),
) {
    fun discoverHostModules(): AppResult<List<DiscoveredXposedModule>> =
        when (val hostResult = hostPackageProvider.listInstalledPackages()) {
            is AppResult.Failure -> hostResult

            is AppResult.Success -> {
                val discovered = hostResult.data.mapNotNull { record ->
                    parseHostRecord(record)
                }
                AppResult.Success(discovered)
            }
        }

    fun inspectLocalApk(
        apkFile: File,
        packageName: String,
        displayName: String? = null,
        versionName: String? = null,
        isEnabled: Boolean = false,
    ): AppResult<DiscoveredXposedModule> = when (val parsed = metadataParser.parseApk(apkFile, packageName)) {
        is AppResult.Failure -> parsed

        is AppResult.Success -> {
            val metadata = parsed.data
            val resolvedName = displayName
                ?: metadata.properties[XposedModuleMetadataParser.KEY_NAME]
                ?: packageName
            val resolvedVersion = versionName
                ?: metadata.properties[XposedModuleMetadataParser.KEY_VERSION]
                ?: DEFAULT_VERSION
            val module = XposedModule(
                packageName = packageName,
                name = resolvedName,
                versionName = resolvedVersion,
                apiVersion = metadata.targetApiVersion,
                source = ModuleSource.LOCAL_IMPORTED,
                apkPath = apkFile.absolutePath,
                isEnabled = isEnabled,
            )
            AppResult.Success(DiscoveredXposedModule(module = module, metadata = metadata))
        }
    }

    fun filterForTargetPackage(
        modules: List<DiscoveredXposedModule>,
        explicitScopes: List<ModuleScope>,
        targetPackageName: String,
        userId: Int = VirtualApp.DEFAULT_USER_ID,
    ): List<DiscoveredXposedModule> {
        val scopesByModule = explicitScopes
            .filter { scope -> scope.userId == userId }
            .groupBy(keySelector = { it.modulePackageName }, valueTransform = { it.targetPackageName })

        return modules.filter { candidate ->
            candidate.module.isEnabled &&
                matchesScope(
                    candidate = candidate,
                    explicitTargets = scopesByModule[candidate.module.packageName],
                    targetPackageName = targetPackageName,
                )
        }
    }

    private fun matchesScope(
        candidate: DiscoveredXposedModule,
        explicitTargets: List<String>?,
        targetPackageName: String,
    ): Boolean {
        if (candidate.metadata.staticScope) {
            return targetPackageName in candidate.metadata.defaultScopes
        }
        val activeTargets = if (!explicitTargets.isNullOrEmpty()) {
            explicitTargets
        } else {
            candidate.metadata.defaultScopes
        }
        return targetPackageName in activeTargets
    }

    private fun parseHostRecord(record: InstalledPackageRecord): DiscoveredXposedModule? {
        val parsed = metadataParser.parseApk(File(record.apkPath), record.packageName)
        if (parsed !is AppResult.Success) return null
        val metadata = parsed.data
        val module = XposedModule(
            packageName = record.packageName,
            name = metadata.properties[XposedModuleMetadataParser.KEY_NAME] ?: record.label,
            versionName = record.versionName,
            apiVersion = metadata.targetApiVersion,
            source = ModuleSource.HOST_INSTALLED,
            apkPath = record.apkPath,
            isEnabled = false,
        )
        return DiscoveredXposedModule(module = module, metadata = metadata)
    }

    companion object {
        private const val DEFAULT_VERSION = "1.0.0"
    }
}
