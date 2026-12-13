package com.modlab.sandbox.engine.sandbox.bootstrap

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import com.modlab.sandbox.core.common.logging.ModLabLogger
import com.modlab.sandbox.core.common.logging.NoOpModLabLogger
import com.modlab.sandbox.core.error.AppResult
import com.modlab.sandbox.core.model.ModuleSource
import com.modlab.sandbox.engine.sandbox.path.SandboxPathLayout
import com.modlab.sandbox.engine.sandbox.pkg.NativeLibExtractor
import com.modlab.sandbox.engine.xposed.DiscoveredXposedModule
import com.modlab.sandbox.engine.xposed.ModuleRemoteStorage
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/**
 * Resolves full [ApplicationInfo], `librarySearchPath`, extracted local module native libraries,
 * and per-module remote preferences/file storage for `libxposed API 102` modules.
 */
class ModuleRuntimeAssetPreparer(
    private val hostAppInfoProvider: (String) -> ApplicationInfo? = { null },
    private val nativeLibExtractor: NativeLibExtractor = NativeLibExtractor(),
    private val logger: ModLabLogger = NoOpModLabLogger,
) {
    private val remoteStorages = ConcurrentHashMap<String, ModuleRemoteStorage>()

    constructor(
        hostContext: Context,
        nativeLibExtractor: NativeLibExtractor = NativeLibExtractor(),
        logger: ModLabLogger = NoOpModLabLogger,
    ) : this(
        hostAppInfoProvider = { pkg -> lookupHostAppInfo(hostContext, pkg) },
        nativeLibExtractor = nativeLibExtractor,
        logger = logger,
    )

    fun resolveApplicationInfo(candidate: DiscoveredXposedModule, sandboxRoot: String): ApplicationInfo {
        val pkg = candidate.module.packageName
        if (candidate.module.source == ModuleSource.HOST_INSTALLED) {
            hostAppInfoProvider(pkg)?.let { return ApplicationInfo(it) }
        }
        val nativeLibDir = if (candidate.module.source == ModuleSource.LOCAL_IMPORTED) {
            ensureLocalModuleNativeLibs(candidate, sandboxRoot)
        } else {
            null
        }
        return ApplicationInfo().apply {
            packageName = pkg
            sourceDir = candidate.module.apkPath
            publicSourceDir = candidate.module.apkPath
            if (!nativeLibDir.isNullOrBlank()) {
                this.nativeLibraryDir = nativeLibDir
            }
            if (sandboxRoot.isNotBlank()) {
                dataDir = moduleStorageDir(sandboxRoot, pkg).absolutePath
            }
        }
    }

    fun buildLibrarySearchPath(candidate: DiscoveredXposedModule, appInfo: ApplicationInfo): String {
        val entries = linkedSetOf<String>()
        appInfo.nativeLibraryDir?.trim()?.takeIf { it.isNotEmpty() }?.let(entries::add)
        candidate.module.apkPath.trim().takeIf { it.isNotEmpty() }?.let { apkPath ->
            entries.add("$apkPath!/lib/arm64-v8a")
        }
        return entries.joinToString(File.pathSeparator)
    }

    fun remoteStorageFor(sandboxRoot: String, modulePackage: String): ModuleRemoteStorage {
        val dir = moduleStorageDir(sandboxRoot, modulePackage)
        return remoteStorages.computeIfAbsent(dir.absolutePath) { ModuleRemoteStorage(dir) }
    }

    internal fun ensureLocalModuleNativeLibs(candidate: DiscoveredXposedModule, sandboxRoot: String): String? {
        val apkFile = File(candidate.module.apkPath)
        if (sandboxRoot.isBlank() || !apkFile.isFile) return null
        val moduleRoot = moduleStorageDir(sandboxRoot, candidate.module.packageName)
        val libDir = File(moduleRoot, "lib/arm64-v8a")
        val stampFile = File(moduleRoot, ".libs_stamp")
        val expectedStamp = "${apkFile.length()}:${apkFile.lastModified()}"
        val cacheHit = stampFile.isFile && runCatching { stampFile.readText() }.getOrNull() == expectedStamp
        return if (cacheHit) {
            if (libDir.isDirectory) {
                nativeLibExtractor.hardenExtractedLibrariesReadOnly(libDir)
                libDir.absolutePath
            } else {
                null
            }
        } else {
            extractAndStampLocalLibs(
                candidate.module.packageName,
                apkFile,
                moduleRoot,
                libDir,
                stampFile,
                expectedStamp,
            )
        }
    }

    private fun extractAndStampLocalLibs(
        modulePackage: String,
        apkFile: File,
        moduleRoot: File,
        libDir: File,
        stampFile: File,
        expectedStamp: String,
    ): String? =
        when (val extracted = nativeLibExtractor.extractArm64Libraries(listOf(apkFile), libDir, modulePackage)) {
            is AppResult.Success -> if (extracted.data.extractedFiles.isNotEmpty()) {
                runCatching {
                    moduleRoot.mkdirs()
                    stampFile.writeText(expectedStamp)
                }
                libDir.absolutePath
            } else {
                null
            }

            is AppResult.Failure -> {
                logger.w(
                    TAG,
                    "Failed to extract native libs for local Xposed module",
                    mapOf("module" to modulePackage, "code" to extracted.error.code),
                    extracted.error.cause,
                )
                null
            }
        }

    companion object {
        private const val TAG = "ModuleRuntimeAssets"

        fun moduleStorageDir(sandboxRoot: String, modulePackage: String): File {
            val layout = SandboxPathLayout(sandboxRoot)
            val safePkg = modulePackage.replace(Regex("[^A-Za-z0-9._-]"), "_")
            return File(File(layout.modulesDir(), safePkg).absolutePath)
        }

        private fun lookupHostAppInfo(context: Context, packageName: String): ApplicationInfo? = runCatching {
            context.packageManager.getApplicationInfo(packageName, PackageManager.ApplicationInfoFlags.of(0L))
        }.getOrNull()
    }
}
