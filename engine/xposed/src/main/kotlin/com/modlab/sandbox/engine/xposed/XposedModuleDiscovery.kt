package com.modlab.sandbox.engine.xposed

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import com.modlab.sandbox.core.error.AppResult
import com.modlab.sandbox.core.error.EngineError
import com.modlab.sandbox.core.model.ModuleDiscoveryFailure
import com.modlab.sandbox.core.model.ModuleScope
import com.modlab.sandbox.core.model.ModuleScopeMatcher
import com.modlab.sandbox.core.model.ModuleSource
import com.modlab.sandbox.core.model.VirtualApp
import com.modlab.sandbox.core.model.XposedModule
import java.io.File

data class HostModuleDiscoveryReport(
    val discovered: List<DiscoveredXposedModule>,
    val installedHostPackages: Set<String>,
    val parseFailures: List<ModuleDiscoveryFailure>,
)

data class InstalledPackageRecord(
    val packageName: String,
    val label: String,
    val versionName: String,
    val apkPath: String,
    val settingsActivityClassName: String? = null,
    val hasXposedServiceProvider: Boolean = false,
    val hasCustomContentProvider: Boolean = false,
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
        val packages = pm.getInstalledPackages(
            PackageManager.PackageInfoFlags.of(PackageManager.GET_PROVIDERS.toLong()),
        )
        val records = packages.mapNotNull { pkgInfo ->
            val appInfo = pkgInfo.applicationInfo ?: return@mapNotNull null
            val apkPath = appInfo.sourceDir ?: return@mapNotNull null
            val hasServiceProvider = pkgInfo.providers?.any { provider ->
                isXposedServiceProvider(provider.name, provider.authority)
            } == true
            val hasCustomProvider = pkgInfo.providers?.any { provider ->
                isCustomModuleProvider(provider.name, provider.authority)
            } == true
            InstalledPackageRecord(
                packageName = pkgInfo.packageName,
                label = appInfo.loadLabel(pm).toString(),
                versionName = pkgInfo.versionName ?: DEFAULT_VERSION,
                apkPath = apkPath,
                settingsActivityClassName = resolveSettingsActivity(pm, pkgInfo.packageName),
                hasXposedServiceProvider = hasServiceProvider,
                hasCustomContentProvider = hasCustomProvider,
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

    fun resolveSettingsActivity(pm: PackageManager, packageName: String): String? =
        Companion.resolveSettingsActivity(pm, packageName)

    companion object {
        private const val DEFAULT_VERSION = "0.0.0"
        const val XPOSED_PROVIDER_CLASS = "io.github.libxposed.service.XposedProvider"
        const val XPOSED_SERVICE_AUTHORITY_SUFFIX = ".XposedService"
        const val CATEGORY_XPOSED_SETTINGS = "de.robv.android.xposed.category.MODULE_SETTINGS"
        const val CATEGORY_LIBXPOSED_SETTINGS = "io.github.libxposed.category.MODULE_SETTINGS"
        val SETTINGS_CATEGORIES_PRIORITY: List<String> = listOf(
            CATEGORY_XPOSED_SETTINGS,
            CATEGORY_LIBXPOSED_SETTINGS,
            Intent.CATEGORY_LAUNCHER,
        )
        private val BOILERPLATE_PROVIDER_PREFIXES = listOf(
            "androidx.",
            "android.",
            "com.google.firebase.provider.",
            "com.google.android.gms.",
        )

        fun resolveSettingsActivity(pm: PackageManager, packageName: String): String? {
            val flags = PackageManager.ResolveInfoFlags.of(0L)
            for (category in SETTINGS_CATEGORIES_PRIORITY) {
                val intent = Intent(Intent.ACTION_MAIN).apply {
                    addCategory(category)
                    setPackage(packageName)
                }
                val match = runCatching { pm.queryIntentActivities(intent, flags) }
                    .getOrNull()
                    ?.firstOrNull { info ->
                        info.activityInfo?.enabled == true && !info.activityInfo?.name.isNullOrBlank()
                    }
                if (match != null) {
                    return match.activityInfo.name
                }
            }
            return null
        }

        fun isXposedServiceProvider(className: String?, authority: String?): Boolean =
            className == XPOSED_PROVIDER_CLASS ||
                authority?.split(';')?.any { it.trim().endsWith(XPOSED_SERVICE_AUTHORITY_SUFFIX) } == true

        /**
         * Generic static Manifest check for whether a module declares a custom non-XposedService
         * `ContentProvider` (excluding standard AndroidX/Play boilerplate providers).
         */
        fun isCustomModuleProvider(className: String?, authority: String?): Boolean {
            if (authority.isNullOrBlank()) return false
            if (isXposedServiceProvider(className, authority)) return false
            val cls = className.orEmpty()
            return BOILERPLATE_PROVIDER_PREFIXES.none { cls.startsWith(it) }
        }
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
    fun discoverHostModules(): AppResult<HostModuleDiscoveryReport> =
        when (val hostResult = hostPackageProvider.listInstalledPackages()) {
            is AppResult.Failure -> hostResult

            is AppResult.Success -> {
                val discovered = mutableListOf<DiscoveredXposedModule>()
                val installedPackages = linkedSetOf<String>()
                val parseFailures = mutableListOf<ModuleDiscoveryFailure>()
                for (record in hostResult.data) {
                    installedPackages.add(record.packageName)
                    when (val parsed = parseHostRecordResult(record)) {
                        is AppResult.Success -> discovered.add(parsed.data)

                        is AppResult.Failure -> {
                            if (parsed.error.code != XposedModuleMetadataParser.CODE_MISSING_MODULE_PROP) {
                                parseFailures.add(
                                    ModuleDiscoveryFailure(
                                        packageName = record.packageName,
                                        errorCode = parsed.error.code,
                                        reason = parsed.error.message,
                                        apkPath = record.apkPath,
                                    ),
                                )
                            }
                        }
                    }
                }
                AppResult.Success(
                    HostModuleDiscoveryReport(
                        discovered = discovered,
                        installedHostPackages = installedPackages,
                        parseFailures = parseFailures,
                    ),
                )
            }
        }

    fun inspectLocalApk(
        apkFile: File,
        packageName: String,
        displayName: String? = null,
        versionName: String? = null,
        isEnabled: Boolean = false,
        settingsActivityClassName: String? = null,
        hasXposedServiceProvider: Boolean = false,
        hasCustomContentProvider: Boolean = false,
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
                defaultScopes = metadata.defaultScopes,
                staticScope = metadata.staticScope,
                settingsActivityClassName = settingsActivityClassName,
                hasXposedServiceProvider = hasXposedServiceProvider,
                hasCustomContentProvider = hasCustomContentProvider,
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
        val scopesByModule = explicitScopes.groupBy { it.modulePackageName }
        return modules.filter { candidate ->
            val effectiveModule = candidate.module.copy(
                staticScope = candidate.metadata.staticScope,
                defaultScopes = candidate.metadata.defaultScopes.ifEmpty { candidate.module.defaultScopes },
            )
            effectiveModule.isEnabled &&
                ModuleScopeMatcher.matchesTarget(
                    module = effectiveModule,
                    explicitScopesForModule = scopesByModule[effectiveModule.packageName].orEmpty(),
                    targetPackageName = targetPackageName,
                    userId = userId,
                )
        }
    }

    private fun parseHostRecordResult(record: InstalledPackageRecord): AppResult<DiscoveredXposedModule> =
        when (val parsed = metadataParser.parseApk(File(record.apkPath), record.packageName)) {
            is AppResult.Failure -> parsed

            is AppResult.Success -> {
                val metadata = parsed.data
                val module = XposedModule(
                    packageName = record.packageName,
                    name = metadata.properties[XposedModuleMetadataParser.KEY_NAME] ?: record.label,
                    versionName = record.versionName,
                    apiVersion = metadata.targetApiVersion,
                    source = ModuleSource.HOST_INSTALLED,
                    apkPath = record.apkPath,
                    isEnabled = false,
                    defaultScopes = metadata.defaultScopes,
                    staticScope = metadata.staticScope,
                    settingsActivityClassName = record.settingsActivityClassName,
                    hasXposedServiceProvider = record.hasXposedServiceProvider,
                    hasCustomContentProvider = record.hasCustomContentProvider,
                )
                AppResult.Success(DiscoveredXposedModule(module = module, metadata = metadata))
            }
        }

    companion object {
        private const val DEFAULT_VERSION = "1.0.0"
    }
}
