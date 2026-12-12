package com.modlab.sandbox.engine.sandbox.pkg

import android.content.Context
import android.content.pm.ComponentInfo
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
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
        val components = collectComponents(pkgInfo, pkgName)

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
            components = components,
        )
    }

    private fun collectComponents(pkgInfo: PackageInfo, pkgName: String): List<VirtualComponentRecord> = buildList {
        pkgInfo.activities?.forEach { info ->
            add(info.toRecord(pkgName, VirtualComponentKind.ACTIVITY, info.permission))
        }
        pkgInfo.services?.forEach { info ->
            add(info.toRecord(pkgName, VirtualComponentKind.SERVICE, info.permission))
        }
        pkgInfo.receivers?.forEach { info ->
            add(info.toRecord(pkgName, VirtualComponentKind.RECEIVER, info.permission))
        }
        pkgInfo.providers?.forEach { info ->
            val authorities = info.authority
                ?.split(';')
                ?.map { it.trim() }
                ?.filter { it.isNotEmpty() }
                .orEmpty()
            add(
                info.toRecord(
                    pkgName = pkgName,
                    kind = VirtualComponentKind.PROVIDER,
                    permission = info.readPermission ?: info.writePermission,
                    authorities = authorities,
                ),
            )
        }
    }

    private fun ComponentInfo.toRecord(
        pkgName: String,
        kind: VirtualComponentKind,
        permission: String?,
        authorities: List<String> = emptyList(),
    ): VirtualComponentRecord = VirtualComponentRecord(
        packageName = pkgName,
        className = normalizeClassName(pkgName, name),
        kind = kind,
        processName = processName ?: pkgName,
        exported = exported,
        permission = permission,
        authorities = authorities,
    )

    companion object {
        const val CODE_APK_MISSING = "ENG_PKG_MISSING"
        const val CODE_PARSE_FAILED = "ENG_PKG_PARSE_FAILED"
        private const val DEFAULT_VERSION_NAME = "1.0.0"

        private const val ARCHIVE_INFO_FLAGS: Long =
            PackageManager.GET_ACTIVITIES.toLong() or
                PackageManager.GET_SERVICES.toLong() or
                PackageManager.GET_RECEIVERS.toLong() or
                PackageManager.GET_PROVIDERS.toLong() or
                PackageManager.GET_META_DATA.toLong()

        fun normalizeClassName(packageName: String, rawClassName: String): String = when {
            rawClassName.startsWith(".") -> "$packageName$rawClassName"
            '.' !in rawClassName -> "$packageName.$rawClassName"
            else -> rawClassName
        }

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
