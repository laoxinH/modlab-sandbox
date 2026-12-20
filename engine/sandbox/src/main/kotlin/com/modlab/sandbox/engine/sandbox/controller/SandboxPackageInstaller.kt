package com.modlab.sandbox.engine.sandbox.controller

import com.modlab.sandbox.core.error.AppResult
import com.modlab.sandbox.core.error.EngineError
import com.modlab.sandbox.core.error.runCatchingResult
import com.modlab.sandbox.core.model.VirtualApp
import com.modlab.sandbox.engine.sandbox.path.SandboxPathLayout
import com.modlab.sandbox.engine.sandbox.path.appIconFile
import com.modlab.sandbox.engine.sandbox.path.externalObbDir
import com.modlab.sandbox.engine.sandbox.path.guestDirectoriesToProvision
import com.modlab.sandbox.engine.sandbox.path.stagingDir
import com.modlab.sandbox.engine.sandbox.pkg.AndroidApkPackageParser
import com.modlab.sandbox.engine.sandbox.pkg.ApkPackageParser
import com.modlab.sandbox.engine.sandbox.pkg.AppIconExtractor
import com.modlab.sandbox.engine.sandbox.pkg.NativeLibExtractor
import com.modlab.sandbox.engine.sandbox.pkg.VirtualPackageRecord
import java.io.File
import java.nio.file.Files

/**
 * Handles APK staging, split APK copying, sandbox directory provisioning, `arm64-v8a` library
 * extraction, and uninstall cleanup under [SandboxPathLayout].
 */
class SandboxPackageInstaller(
    val pathLayout: SandboxPathLayout,
    private val apkPackageParser: ApkPackageParser,
    private val nativeLibExtractor: NativeLibExtractor = NativeLibExtractor(),
    private val linkOrCopyFile: (source: File, dest: File) -> Unit = ::defaultHardLinkOrCopy,
    private val iconExtractor: AppIconExtractor = AppIconExtractor { _, _, _ -> null },
) {
    private val stagingHelper = SandboxUpgradeStagingHelper(pathLayout)

    fun inspectArchive(
        sourceApkPath: String,
        userId: Int = VirtualApp.DEFAULT_USER_ID,
        explicitSplitPaths: List<String> = emptyList(),
    ): AppResult<VirtualPackageRecord> {
        val userValidation = SandboxPathLayout.validateUserId(userId)
        if (userValidation != null) return AppResult.Failure(userValidation)
        val splitSources = resolveSplitSources(sourceApkPath, explicitSplitPaths)
        return apkPackageParser.parseArchive(sourceApkPath, splitSources, userId)
    }

    fun extractPreviewIcon(sourceApkPath: String, packageName: String): String? {
        val stagingRoot = File(pathLayout.stagingDir()).apply { mkdirs() }
        val safePkg = packageName.replace(Regex("[^A-Za-z0-9._-]"), "_")
        val previewFile = File(stagingRoot, "preview_icon_$safePkg.png")
        return iconExtractor.extractAndCacheIcon(sourceApkPath, previewFile, packageName)
    }

    fun stageAndInstall(
        sourceApkPath: String,
        userId: Int = VirtualApp.DEFAULT_USER_ID,
        explicitSplitPaths: List<String> = emptyList(),
    ): AppResult<VirtualPackageRecord> {
        val userValidation = SandboxPathLayout.validateUserId(userId)
        if (userValidation != null) return AppResult.Failure(userValidation)

        val splitSources = resolveSplitSources(sourceApkPath, explicitSplitPaths)
        return when (val parsed = apkPackageParser.parseArchive(sourceApkPath, splitSources, userId)) {
            is AppResult.Failure -> parsed
            is AppResult.Success -> materializePackageFiles(parsed.data, sourceApkPath, splitSources, userId)
        }
    }

    private fun resolveSplitSources(sourceApkPath: String, explicitSplitPaths: List<String>): List<String> =
        if (explicitSplitPaths.isNotEmpty()) {
            explicitSplitPaths.distinct().filter { it.isNotBlank() && it != sourceApkPath }
        } else {
            AndroidApkPackageParser.discoverSplitApks(sourceApkPath)
        }

    fun hydrateInstalledPackage(
        packageName: String,
        userId: Int = VirtualApp.DEFAULT_USER_ID,
    ): AppResult<VirtualPackageRecord> {
        provisionGuestDirectories(packageName, userId)
        val libDir = File(pathLayout.nativeLibDir(userId, packageName))
        val baseApk = pathLayout.baseApkPath(userId, packageName)
        val splits = AndroidApkPackageParser.discoverSplitApks(baseApk)
        val externalRoots = externalDependencyRoots(packageName, userId)
        if (File(baseApk).isFile) {
            nativeLibExtractor.ensureRequiredConflictingLibraries(
                apkFiles = (listOf(baseApk) + splits).map(::File),
                libDir = libDir,
                externalDependencyRoots = externalRoots,
            )
        }
        nativeLibExtractor.purgeConflictingLibraries(libDir, externalRoots)
        nativeLibExtractor.hardenExtractedLibrariesReadOnly(libDir)
        val iconPath = pathLayout.appIconFile(userId, packageName).takeIf { it.isFile }?.absolutePath
        return when (val parsed = apkPackageParser.parseArchive(baseApk, splits, userId)) {
            is AppResult.Failure -> parsed
            is AppResult.Success -> AppResult.Success(parsed.data.copy(iconPath = iconPath))
        }
    }

    /**
     * Clones an already-installed package into [targetUserId] by hardlinking read-only APK/Split/SO
     * files (0 extra disk bytes on the same filesystem, with copy fallback) while provisioning fresh
     * isolated `data/`, `data_de/`, `cache/`, and `external/` directories.
     */
    fun cloneInstalledPackage(
        packageName: String,
        sourceUserId: Int,
        targetUserId: Int,
    ): AppResult<VirtualPackageRecord> {
        val validationError = SandboxPathLayout.validatePackageName(packageName)
            ?: SandboxPathLayout.validateUserId(sourceUserId)
            ?: SandboxPathLayout.validateUserId(targetUserId)
        val sourceBase = if (validationError == null) File(pathLayout.baseApkPath(sourceUserId, packageName)) else null
        return when {
            validationError != null -> AppResult.Failure(validationError)

            sourceUserId == targetUserId -> AppResult.Failure(
                EngineError.Package(
                    packageName = packageName,
                    code = CODE_CLONE_SAME_USER,
                    message = "Clone target userId ($targetUserId) must differ from source userId",
                ),
            )

            sourceBase == null || !sourceBase.isFile -> AppResult.Failure(
                EngineError.Package(
                    packageName = packageName,
                    code = CODE_CLONE_SOURCE_MISSING,
                    message = "Source APK missing for $packageName (user $sourceUserId)",
                ),
            )

            else -> linkPackageAssetsAndParse(packageName, sourceUserId, targetUserId, sourceBase)
        }
    }

    private fun linkPackageAssetsAndParse(
        packageName: String,
        sourceUserId: Int,
        targetUserId: Int,
        sourceBase: File,
    ): AppResult<VirtualPackageRecord> = when (
        val linkResult = linkCloneFiles(packageName, sourceUserId, targetUserId, sourceBase)
    ) {
        is AppResult.Failure -> {
            cleanupPackageFiles(packageName, targetUserId)
            linkResult
        }

        is AppResult.Success -> parseClonedPackage(packageName, targetUserId, linkResult.data)
    }

    private fun linkCloneFiles(
        packageName: String,
        sourceUserId: Int,
        targetUserId: Int,
        sourceBase: File,
    ): AppResult<Triple<String, List<String>, String>> = runCatchingResult(
        errorMapper = { cause ->
            EngineError.Package(
                packageName = packageName,
                code = CODE_CLONE_IO_FAILED,
                message = "Failed to clone package assets for $packageName: ${cause.message}",
                cause = cause,
            )
        },
    ) {
        provisionGuestDirectories(packageName, targetUserId)
        val targetBase = File(pathLayout.baseApkPath(targetUserId, packageName))
        linkOrCopyFile(sourceBase, targetBase)
        val targetSplits = AndroidApkPackageParser.discoverSplitApks(sourceBase.absolutePath).map { splitPath ->
            val src = File(splitPath)
            val dest = File(pathLayout.appDir(targetUserId, packageName), src.name)
            linkOrCopyFile(src, dest)
            dest.absolutePath
        }
        val srcLibDir = File(pathLayout.nativeLibDir(sourceUserId, packageName))
        val dstLibDir = File(pathLayout.nativeLibDir(targetUserId, packageName))
        srcLibDir.listFiles()?.filter { it.isFile && it.extension == "so" }?.forEach { soFile ->
            linkOrCopyFile(soFile, File(dstLibDir, soFile.name))
        }
        val sourceIcon = pathLayout.appIconFile(sourceUserId, packageName)
        val targetIcon = pathLayout.appIconFile(targetUserId, packageName)
        if (sourceIcon.isFile) {
            linkOrCopyFile(sourceIcon, targetIcon)
        }
        nativeLibExtractor.purgeConflictingLibraries(
            dstLibDir,
            externalDependencyRoots(packageName, targetUserId),
        )
        Triple(targetBase.absolutePath, targetSplits, dstLibDir.absolutePath)
    }

    private fun parseClonedPackage(
        packageName: String,
        targetUserId: Int,
        linkedPaths: Triple<String, List<String>, String>,
    ): AppResult<VirtualPackageRecord> {
        val (targetBasePath, targetSplits, dstLibPath) = linkedPaths
        return when (val parsed = apkPackageParser.parseArchive(targetBasePath, targetSplits, targetUserId)) {
            is AppResult.Failure -> {
                cleanupPackageFiles(packageName, targetUserId)
                parsed
            }

            is AppResult.Success -> {
                val targetIconFile = pathLayout.appIconFile(targetUserId, packageName)
                val iconPath = targetIconFile.takeIf { it.isFile }?.absolutePath
                    ?: iconExtractor.extractAndCacheIcon(targetBasePath, targetIconFile, packageName)
                AppResult.Success(
                    parsed.data.copy(
                        baseApkPath = targetBasePath,
                        splitApkPaths = targetSplits,
                        nativeLibDir = dstLibPath,
                        iconPath = iconPath,
                    ),
                )
            }
        }
    }

    fun cleanupPackageFiles(packageName: String, userId: Int = VirtualApp.DEFAULT_USER_ID): AppResult<Unit> =
        runCatchingResult(
            errorMapper = { cause ->
                EngineError.Package(
                    packageName = packageName,
                    code = CODE_CLEANUP_FAILED,
                    message = "Failed to delete sandbox directories for $packageName: ${cause.message}",
                    cause = cause,
                )
            },
        ) {
            listOf(
                File(pathLayout.appDir(userId, packageName)),
                File(pathLayout.dataDir(userId, packageName)),
                File(pathLayout.deDataDir(userId, packageName)),
                File(pathLayout.cacheDir(userId, packageName)),
                File(pathLayout.nativeLibDir(userId, packageName)),
                File(pathLayout.externalDataDir(userId, packageName)),
                File(pathLayout.externalObbDir(userId, packageName)),
            ).forEach { dir ->
                if (dir.exists()) {
                    dir.walkBottomUp().forEach { entry -> entry.setWritable(true) }
                    dir.deleteRecursively()
                }
            }
        }

    private fun materializePackageFiles(
        parsed: VirtualPackageRecord,
        sourceApkPath: String,
        splitSources: List<String>,
        userId: Int,
    ): AppResult<VirtualPackageRecord> {
        val pkgName = parsed.packageName
        val isUpgrade = File(pathLayout.baseApkPath(userId, pkgName)).isFile
        val txDir = stagingHelper.createTransactionDir(pkgName, userId)
        return try {
            val stagedApksResult = stageApksInTransaction(txDir, pkgName, sourceApkPath, splitSources)
            when (stagedApksResult) {
                is AppResult.Failure -> stagedApksResult

                is AppResult.Success -> extractAndCommitTransaction(
                    parsed = parsed,
                    userId = userId,
                    isUpgrade = isUpgrade,
                    txDir = txDir,
                    stagedBase = stagedApksResult.data.first,
                    stagedSplits = stagedApksResult.data.second,
                )
            }
        } finally {
            stagingHelper.cleanupTransactionDir(txDir)
        }
    }

    private fun extractAndCommitTransaction(
        parsed: VirtualPackageRecord,
        userId: Int,
        isUpgrade: Boolean,
        txDir: File,
        stagedBase: File,
        stagedSplits: List<File>,
    ): AppResult<VirtualPackageRecord> {
        val pkgName = parsed.packageName
        val stagedLibDir = File(txDir, "lib").apply { mkdirs() }
        val extractResult = nativeLibExtractor.extractArm64Libraries(
            apkFiles = listOf(stagedBase) + stagedSplits,
            outputDir = stagedLibDir,
            packageName = pkgName,
            externalDependencyRoots = externalDependencyRoots(pkgName, userId),
        )
        if (extractResult is AppResult.Failure) {
            return extractResult
        }
        val commitResult = commitStagedTransaction(pkgName, userId, stagedBase, stagedSplits, stagedLibDir, isUpgrade)
        return when (commitResult) {
            is AppResult.Failure -> {
                if (!isUpgrade) cleanupPackageFiles(pkgName, userId)
                commitResult
            }

            is AppResult.Success -> {
                val (finalBase, finalSplits) = commitResult.data
                val libDir = File(pathLayout.nativeLibDir(userId, pkgName))
                val iconPath = iconExtractor.extractAndCacheIcon(
                    baseApkPath = finalBase.absolutePath,
                    targetIconFile = pathLayout.appIconFile(userId, pkgName),
                    packageName = pkgName,
                )
                AppResult.Success(
                    parsed.copy(
                        baseApkPath = finalBase.absolutePath,
                        splitApkPaths = finalSplits.map { it.absolutePath },
                        nativeLibDir = libDir.absolutePath,
                        iconPath = iconPath,
                    ),
                )
            }
        }
    }

    private fun stageApksInTransaction(
        txDir: File,
        packageName: String,
        sourceApkPath: String,
        splitSources: List<String>,
    ): AppResult<Pair<File, List<File>>> = runCatchingResult(
        errorMapper = { cause ->
            EngineError.Package(
                packageName = packageName,
                code = CODE_STAGE_IO_FAILED,
                message = "Failed to stage APK files into sandbox directory: ${cause.message}",
                cause = cause,
            )
        },
    ) {
        stagingHelper.copyIntoStaging(File(txDir, "app"), sourceApkPath, splitSources)
    }

    private fun commitStagedTransaction(
        packageName: String,
        userId: Int,
        stagedBase: File,
        stagedSplits: List<File>,
        stagedLibDir: File,
        isUpgrade: Boolean,
    ): AppResult<Pair<File, List<File>>> = runCatchingResult(
        errorMapper = { cause ->
            EngineError.Package(
                packageName = packageName,
                code = CODE_STAGE_IO_FAILED,
                message = "Failed to commit staged APK files into sandbox directory: ${cause.message}",
                cause = cause,
            )
        },
    ) {
        provisionGuestDirectories(packageName, userId)
        stagingHelper.commitStagedBinaries(
            packageName = packageName,
            userId = userId,
            stagedBase = stagedBase,
            stagedSplits = stagedSplits,
            stagedLibDir = stagedLibDir,
            isUpgrade = isUpgrade,
        )
    }

    internal fun provisionGuestDirectories(packageName: String, userId: Int) {
        pathLayout.guestDirectoriesToProvision(userId, packageName).forEach { path ->
            File(path).mkdirs()
        }
    }

    private fun externalDependencyRoots(packageName: String, userId: Int): List<File> = listOf(
        File(pathLayout.dataDir(userId, packageName)),
        File(pathLayout.deDataDir(userId, packageName)),
        File(pathLayout.cacheDir(userId, packageName)),
    )

    companion object {
        const val CODE_STAGE_IO_FAILED = "ENG_PKG_STAGE_IO"
        const val CODE_CLEANUP_FAILED = "ENG_PKG_CLEANUP"
        const val CODE_CLONE_SAME_USER = "ENG_PKG_CLONE_SAME_USER"
        const val CODE_CLONE_SOURCE_MISSING = "ENG_PKG_CLONE_MISSING"
        const val CODE_CLONE_IO_FAILED = "ENG_PKG_CLONE_IO"

        internal fun defaultHardLinkOrCopy(source: File, dest: File) {
            dest.parentFile?.mkdirs()
            if (dest.exists()) {
                dest.setWritable(true)
                dest.delete()
            }
            val linked = runCatching {
                Files.createLink(dest.toPath(), source.toPath())
            }.isSuccess
            if (!linked) {
                source.copyTo(dest, overwrite = true)
            }
            when (dest.extension) {
                "apk" -> dest.setReadOnly()
                "so" -> NativeLibExtractor.hardenReadOnlyLibraryFile(dest)
            }
        }
    }
}
