package com.modlab.sandbox.engine.sandbox.pkg

import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.ActivityInfo
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.content.pm.ProviderInfo
import android.content.pm.ServiceInfo
import android.content.res.Resources
import android.os.Bundle
import com.modlab.sandbox.core.error.AppResult
import com.modlab.sandbox.core.error.EngineError
import com.modlab.sandbox.core.error.runCatchingResult
import com.modlab.sandbox.core.model.VirtualApp
import com.modlab.sandbox.engine.sandbox.path.SandboxPathLayout
import java.io.File

/**
 * Parses base and split APK metadata into [VirtualPackageRecord] using Android 15+ APIs.
 */
interface ApkPackageParser {
    fun parseArchive(
        apkPath: String,
        splitApkPaths: List<String> = emptyList(),
        userId: Int = VirtualApp.DEFAULT_USER_ID,
    ): AppResult<VirtualPackageRecord>
}

/**
 * Android 15+ (`minSdk = 35`) implementation backed by [PackageManager.PackageInfoFlags].
 */
class AndroidApkPackageParser(private val context: Context, private val pathLayout: SandboxPathLayout) :
    ApkPackageParser {
    override fun parseArchive(
        apkPath: String,
        splitApkPaths: List<String>,
        userId: Int,
    ): AppResult<VirtualPackageRecord> {
        val baseFile = File(apkPath)
        if (!baseFile.isFile || !baseFile.canRead()) {
            return AppResult.Failure(
                EngineError.Package(
                    packageName = baseFile.name,
                    code = CODE_APK_MISSING,
                    message = "APK archive does not exist or is unreadable: $apkPath",
                ),
            )
        }
        return parseWithPackageManager(baseFile, splitApkPaths, userId)
    }

    private fun parseWithPackageManager(
        baseFile: File,
        splitApkPaths: List<String>,
        userId: Int,
    ): AppResult<VirtualPackageRecord> = runCatchingResult(
        errorMapper = { cause ->
            EngineError.Package(
                packageName = baseFile.name,
                code = CODE_PARSE_FAILED,
                message = "Failed to parse APK archive ${baseFile.path}: ${cause.message}",
                cause = cause,
            )
        },
    ) {
        val pm = context.packageManager
        val flags = PackageManager.PackageInfoFlags.of(ARCHIVE_INFO_FLAGS)
        val pkgInfo = pm.getPackageArchiveInfo(baseFile.absolutePath, flags)
            ?: throw IllegalArgumentException("PackageManager returned null for ${baseFile.absolutePath}")
        buildPackageRecord(pm, pkgInfo, baseFile.absolutePath, splitApkPaths, userId)
    }

    private fun buildPackageRecord(
        pm: PackageManager,
        pkgInfo: PackageInfo,
        baseApkPath: String,
        splitApkPaths: List<String>,
        userId: Int,
    ): VirtualPackageRecord {
        val appInfo = pkgInfo.applicationInfo
            ?: throw IllegalArgumentException("Missing ApplicationInfo in ${pkgInfo.packageName}")
        appInfo.sourceDir = baseApkPath
        appInfo.publicSourceDir = baseApkPath
        if (splitApkPaths.isNotEmpty()) {
            appInfo.splitSourceDirs = splitApkPaths.toTypedArray()
            appInfo.splitPublicSourceDirs = splitApkPaths.toTypedArray()
        }
        val pkgName = pkgInfo.packageName
        val label = appInfo.loadLabel(pm).toString().ifBlank { pkgName }
        val manifestData = ManifestIntentFilterParser.parseDetailsFromArchive(pm, appInfo, pkgName)
        val appResources = runCatching { pm.getResourcesForApplication(appInfo) }.getOrNull()
        val components = collectComponents(pkgInfo, pkgName, appInfo.theme, appResources, manifestData)

        return VirtualPackageRecord(
            packageName = pkgName,
            label = label,
            versionName = pkgInfo.versionName ?: DEFAULT_VERSION_NAME,
            versionCode = pkgInfo.longVersionCode,
            userId = userId,
            baseApkPath = baseApkPath,
            splitApkPaths = splitApkPaths,
            nativeLibDir = pathLayout.nativeLibDir(userId, pkgName),
            applicationClassName = appInfo.className,
            appComponentFactory = appInfo.appComponentFactory,
            targetSdkVersion = appInfo.targetSdkVersion,
            minSdkVersion = appInfo.minSdkVersion,
            theme = appInfo.theme,
            flags = appInfo.flags,
            icon = appInfo.icon,
            labelRes = appInfo.labelRes,
            metaData = extractMetaEntries(appInfo.metaData),
            requestedPermissions = pkgInfo.requestedPermissions
                ?.asSequence()
                ?.map { it.trim() }
                ?.filter { it.isNotEmpty() }
                ?.distinct()
                ?.toList()
                .orEmpty(),
            components = components,
        )
    }

    private fun collectComponents(
        pkgInfo: PackageInfo,
        pkgName: String,
        appTheme: Int,
        appResources: Resources?,
        manifestData: ParsedManifestIntentData,
    ): List<VirtualComponentRecord> = buildList {
        val intentFiltersByClass = manifestData.intentFiltersByClass
        val rawActivities = pkgInfo.activities?.map { info ->
            info.toActivityRecord(
                pkgName = pkgName,
                kind = VirtualComponentKind.ACTIVITY,
                intentFiltersByClass = intentFiltersByClass,
                isTranslucent = resolveActivityTranslucent(info.theme, appTheme, appResources),
            )
        }.orEmpty()
        addAll(mergeManifestActivityAliases(rawActivities, manifestData.activityAliases))
        pkgInfo.services?.forEach { info ->
            add(info.toServiceRecord(pkgName, intentFiltersByClass))
        }
        pkgInfo.receivers?.forEach { info ->
            add(info.toActivityRecord(pkgName, VirtualComponentKind.RECEIVER, intentFiltersByClass, false))
        }
        pkgInfo.providers?.forEach { info ->
            add(info.toProviderRecord(pkgName))
        }
    }

    private fun resolveActivityTranslucent(activityTheme: Int, appTheme: Int, appResources: Resources?): Boolean {
        val effectiveTheme = if (activityTheme != 0) activityTheme else appTheme
        val resources = appResources ?: context.resources
        return when {
            effectiveTheme == 0 -> false
            effectiveTheme in KNOWN_TRANSLUCENT_PLATFORM_THEMES -> true
            resources == null -> false
            else -> queryTranslucentAttributes(resources, effectiveTheme)
        }
    }

    @SuppressLint("ResourceType")
    private fun queryTranslucentAttributes(resources: Resources, themeResId: Int): Boolean = runCatching {
        val theme = resources.newTheme()
        theme.applyStyle(themeResId, true)
        val attrs = theme.obtainStyledAttributes(TRANSLUCENT_WINDOW_ATTRS)
        try {
            TRANSLUCENT_WINDOW_ATTRS.indices.any { idx -> attrs.getBoolean(idx, false) }
        } finally {
            attrs.recycle()
        }
    }.getOrDefault(false)

    private fun ActivityInfo.toActivityRecord(
        pkgName: String,
        kind: VirtualComponentKind,
        intentFiltersByClass: Map<String, List<VirtualIntentFilter>>,
        isTranslucent: Boolean,
    ): VirtualComponentRecord {
        val normalized = normalizeClassName(pkgName, name)
        return VirtualComponentRecord(
            packageName = pkgName,
            className = normalized,
            kind = kind,
            processName = processName ?: pkgName,
            exported = exported,
            permission = permission,
            intentFilters = intentFiltersByClass[normalized].orEmpty(),
            theme = theme,
            flags = flags,
            launchMode = launchMode,
            configChanges = configChanges,
            softInputMode = softInputMode,
            screenOrientation = screenOrientation,
            taskAffinity = taskAffinity,
            icon = icon,
            labelRes = labelRes,
            isTranslucent = isTranslucent,
            enabled = enabled,
            targetActivity = targetActivity?.takeIf { it.isNotBlank() }?.let { normalizeClassName(pkgName, it) },
            metaData = extractMetaEntries(metaData),
        )
    }

    private fun ServiceInfo.toServiceRecord(
        pkgName: String,
        intentFiltersByClass: Map<String, List<VirtualIntentFilter>>,
    ): VirtualComponentRecord {
        val normalized = normalizeClassName(pkgName, name)
        return VirtualComponentRecord(
            packageName = pkgName,
            className = normalized,
            kind = VirtualComponentKind.SERVICE,
            processName = processName ?: pkgName,
            exported = exported,
            permission = permission,
            intentFilters = intentFiltersByClass[normalized].orEmpty(),
            flags = flags,
            icon = icon,
            labelRes = labelRes,
            enabled = enabled,
            metaData = extractMetaEntries(metaData),
        )
    }

    private fun ProviderInfo.toProviderRecord(pkgName: String): VirtualComponentRecord {
        val authorities = authority
            ?.split(';')
            ?.map { it.trim() }
            ?.filter { it.isNotEmpty() }
            .orEmpty()
        return VirtualComponentRecord(
            packageName = pkgName,
            className = normalizeClassName(pkgName, name),
            kind = VirtualComponentKind.PROVIDER,
            processName = processName ?: pkgName,
            exported = exported,
            permission = readPermission ?: writePermission,
            authorities = authorities,
            flags = flags,
            icon = icon,
            labelRes = labelRes,
            grantUriPermissions = grantUriPermissions,
            initOrder = initOrder,
            multiprocess = multiprocess,
            enabled = enabled,
            metaData = extractMetaEntries(metaData),
        )
    }

    @Suppress("DEPRECATION")
    private fun extractMetaEntries(bundle: Bundle?): List<VirtualMetaEntry> {
        if (bundle == null || bundle.isEmpty) return emptyList()
        return bundle.keySet().mapNotNull { key ->
            when (val raw = bundle.get(key)) {
                is String -> VirtualMetaEntry(key, VirtualMetaEntry.TYPE_STRING, raw)
                is Int -> VirtualMetaEntry(key, VirtualMetaEntry.TYPE_INT, raw.toString())
                is Boolean -> VirtualMetaEntry(key, VirtualMetaEntry.TYPE_BOOLEAN, raw.toString())
                is Float -> VirtualMetaEntry(key, VirtualMetaEntry.TYPE_FLOAT, raw.toString())
                is Long -> VirtualMetaEntry(key, VirtualMetaEntry.TYPE_LONG, raw.toString())
                else -> null
            }
        }
    }

    companion object {
        const val CODE_APK_MISSING = "ENG_PKG_MISSING"
        const val CODE_PARSE_FAILED = "ENG_PKG_PARSE_FAILED"
        private const val DEFAULT_VERSION_NAME = "1.0.0"

        private const val ARCHIVE_INFO_FLAGS: Long =
            PackageManager.GET_ACTIVITIES.toLong() or
                PackageManager.GET_SERVICES.toLong() or
                PackageManager.GET_RECEIVERS.toLong() or
                PackageManager.GET_PROVIDERS.toLong() or
                PackageManager.GET_PERMISSIONS.toLong() or
                PackageManager.GET_META_DATA.toLong()

        private val TRANSLUCENT_WINDOW_ATTRS = intArrayOf(
            android.R.attr.windowIsTranslucent,
            android.R.attr.windowIsFloating,
            android.R.attr.windowShowWallpaper,
        )

        private val KNOWN_TRANSLUCENT_PLATFORM_THEMES = setOf(
            android.R.style.Theme_Translucent,
            android.R.style.Theme_Translucent_NoTitleBar,
            android.R.style.Theme_Translucent_NoTitleBar_Fullscreen,
            android.R.style.Theme_Dialog,
            android.R.style.Theme_DeviceDefault_Dialog,
            android.R.style.Theme_DeviceDefault_Dialog_NoActionBar,
            android.R.style.Theme_Material_Dialog,
            android.R.style.Theme_Material_Dialog_NoActionBar,
            android.R.style.Theme_Material_Light_Dialog,
            android.R.style.Theme_Material_Light_Dialog_NoActionBar,
        )

        fun normalizeClassName(packageName: String, rawClassName: String): String = when {
            rawClassName.startsWith(".") -> "$packageName$rawClassName"
            '.' !in rawClassName -> "$packageName.$rawClassName"
            else -> rawClassName
        }

        /**
         * Reconciles parsed `<activity-alias>` declarations against `PackageInfo.activities`:
         * enriches existing alias records with missing target/filter metadata and synthesizes
         * enabled aliases omitted by `PackageManager.getPackageArchiveInfo()` by inheriting the
         * concrete target `<activity>` properties (mirroring AOSP `ParsedActivityUtils`).
         */
        internal fun mergeManifestActivityAliases(
            activities: List<VirtualComponentRecord>,
            aliases: List<ParsedActivityAlias>,
        ): List<VirtualComponentRecord> {
            if (aliases.isEmpty()) return activities
            val aliasByName = aliases.associateBy { it.aliasName }
            val byClass = activities.associateBy { it.className }
            val merged = activities.map { existing ->
                val alias = aliasByName[existing.className] ?: return@map existing
                enrichExistingAlias(existing, alias, byClass[alias.targetActivity])
            }
            val synthesized = aliases
                .filter { it.enabled && it.aliasName !in byClass }
                .mapNotNull { alias -> byClass[alias.targetActivity]?.let { synthesizeAliasRecord(alias, it) } }
            return merged + synthesized
        }

        private fun enrichExistingAlias(
            existing: VirtualComponentRecord,
            alias: ParsedActivityAlias,
            target: VirtualComponentRecord?,
        ): VirtualComponentRecord {
            val orientation = existing.screenOrientation.takeIf {
                it != VirtualComponentRecord.SCREEN_ORIENTATION_UNSPECIFIED
            } ?: target?.screenOrientation ?: VirtualComponentRecord.SCREEN_ORIENTATION_UNSPECIFIED
            return existing.copy(
                targetActivity = existing.targetActivity ?: alias.targetActivity,
                intentFilters = existing.intentFilters.ifEmpty { alias.intentFilters },
                theme = firstNonZero(existing.theme, target?.theme ?: 0),
                screenOrientation = orientation,
                isTranslucent = existing.isTranslucent || (existing.theme == 0 && target?.isTranslucent == true),
                icon = firstNonZero(existing.icon, alias.icon, target?.icon ?: 0),
                labelRes = firstNonZero(existing.labelRes, alias.labelRes, target?.labelRes ?: 0),
                metaData = existing.metaData.ifEmpty { alias.metaData },
            )
        }

        private fun firstNonZero(vararg values: Int): Int = values.firstOrNull { it != 0 } ?: 0

        private fun synthesizeAliasRecord(
            alias: ParsedActivityAlias,
            target: VirtualComponentRecord,
        ): VirtualComponentRecord = target.copy(
            className = alias.aliasName,
            targetActivity = alias.targetActivity,
            exported = alias.exported ?: alias.intentFilters.isNotEmpty(),
            permission = alias.permission,
            enabled = alias.enabled,
            icon = alias.icon.takeIf { it != 0 } ?: target.icon,
            labelRes = alias.labelRes.takeIf { it != 0 } ?: target.labelRes,
            intentFilters = alias.intentFilters,
            metaData = alias.metaData,
        )

        /** Discovers sibling split APKs (`split_*.apk`) when [baseApkPath] resides in a split bundle directory. */
        fun discoverSplitApks(baseApkPath: String): List<String> {
            val baseFile = File(baseApkPath)
            val parent = baseFile.parentFile ?: return emptyList()
            if (!parent.isDirectory) return emptyList()
            return parent.listFiles { file ->
                file.isFile &&
                    file.absolutePath != baseFile.absolutePath &&
                    file.name.startsWith("split_") &&
                    file.name.endsWith(".apk")
            }
                ?.map { it.absolutePath }
                ?.sorted()
                .orEmpty()
        }
    }
}
