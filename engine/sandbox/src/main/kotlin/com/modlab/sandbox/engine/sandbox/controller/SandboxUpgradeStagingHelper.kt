package com.modlab.sandbox.engine.sandbox.controller

import com.modlab.sandbox.engine.sandbox.path.SandboxPathLayout
import com.modlab.sandbox.engine.sandbox.path.stagingDir
import com.modlab.sandbox.engine.sandbox.pkg.NativeLibExtractor
import com.modlab.sandbox.engine.stealth.signature.PackageSignatureCache
import java.io.File
import java.util.UUID

/**
 * Atomic, data-preserving staging & swap helper for [SandboxPackageInstaller].
 *
 * Stages new base/split APKs and extracted `arm64-v8a` libraries into an isolated transaction
 * directory under `<sandboxRoot>/staging/` first. Only after parsing and native library
 * extraction succeed does it swap `app/` and `lib/`, clear stale `oat/` / `signatures.json` /
 * `code_cache/`, and leave all user data (`data/`, `data_de/`, `external/`) untouched.
 */
internal class SandboxUpgradeStagingHelper(private val pathLayout: SandboxPathLayout) {
    fun createTransactionDir(packageName: String, userId: Int): File {
        val safePkg = packageName.replace(Regex("[^A-Za-z0-9._-]"), "_")
        val dir = File(pathLayout.stagingDir(), "tx_${safePkg}_u${userId}_${UUID.randomUUID()}")
        dir.mkdirs()
        return dir
    }

    fun copyIntoStaging(
        stagingAppDir: File,
        sourceApkPath: String,
        splitSources: List<String>,
    ): Pair<File, List<File>> {
        stagingAppDir.mkdirs()
        val stagedBase = File(stagingAppDir, BASE_APK_NAME)
        copyAsReadOnly(File(sourceApkPath), stagedBase)
        val stagedSplits = splitSources.map { splitPath ->
            val source = File(splitPath)
            val splitName = source.name.removePrefix("split_").removeSuffix(".apk")
            val dest = File(stagingAppDir, "split_$splitName.apk")
            copyAsReadOnly(source, dest)
            dest
        }
        return stagedBase to stagedSplits
    }

    fun commitStagedBinaries(
        packageName: String,
        userId: Int,
        stagedBase: File,
        stagedSplits: List<File>,
        stagedLibDir: File,
        isUpgrade: Boolean,
    ): Pair<File, List<File>> {
        val targetAppDir = File(pathLayout.appDir(userId, packageName)).apply { mkdirs() }
        purgeStaleAppDirArtifacts(targetAppDir)
        val finalBase = File(pathLayout.baseApkPath(userId, packageName))
        moveOrCopyReadOnly(stagedBase, finalBase, isNativeLib = false)
        val finalSplits = stagedSplits.map { stagedSplit ->
            val splitName = stagedSplit.name.removePrefix("split_").removeSuffix(".apk")
            val dest = File(pathLayout.splitApkPath(userId, packageName, splitName))
            moveOrCopyReadOnly(stagedSplit, dest, isNativeLib = false)
            dest
        }

        val targetLibDir = File(pathLayout.nativeLibDir(userId, packageName)).apply { mkdirs() }
        purgeStaleNativeLibraries(targetLibDir)
        stagedLibDir.listFiles { file -> file.isFile && file.name.endsWith(".so") }?.forEach { stagedSo ->
            moveOrCopyReadOnly(stagedSo, File(targetLibDir, stagedSo.name), isNativeLib = true)
        }

        if (isUpgrade) {
            purgeCodeCacheOnly(packageName, userId)
        }
        return finalBase to finalSplits
    }

    fun cleanupTransactionDir(txDir: File) {
        if (!txDir.exists()) return
        runCatching {
            txDir.walkBottomUp().forEach { entry -> entry.setWritable(true) }
            txDir.deleteRecursively()
        }
    }

    private fun purgeStaleAppDirArtifacts(appDir: File) {
        appDir.listFiles()?.forEach { child ->
            val shouldDelete = when {
                child.isFile && child.name.endsWith(".apk") -> true
                child.isFile && child.name == PackageSignatureCache.DEFAULT_CACHE_FILE_NAME -> true
                child.isDirectory && child.name == OAT_DIR_NAME -> true
                else -> false
            }
            if (shouldDelete) {
                child.walkBottomUp().forEach { entry -> entry.setWritable(true) }
                child.deleteRecursively()
            }
        }
    }

    private fun purgeStaleNativeLibraries(libDir: File) {
        libDir.listFiles { file -> file.isFile && file.name.endsWith(".so") }?.forEach { soFile ->
            soFile.setWritable(true)
            soFile.delete()
        }
    }

    private fun purgeCodeCacheOnly(packageName: String, userId: Int) {
        val codeCache = File(pathLayout.dataDir(userId, packageName), CODE_CACHE_DIR_NAME)
        if (codeCache.exists()) {
            codeCache.walkBottomUp().forEach { entry -> entry.setWritable(true) }
            codeCache.deleteRecursively()
            codeCache.mkdirs()
        }
    }

    private fun copyAsReadOnly(source: File, dest: File) {
        if (dest.exists()) dest.setWritable(true)
        source.copyTo(dest, overwrite = true)
        // Android 14+ (API 34+) rejects PathClassLoader on writable APK/DEX files.
        dest.setReadOnly()
    }

    private fun moveOrCopyReadOnly(source: File, dest: File, isNativeLib: Boolean) {
        if (dest.exists()) {
            dest.setWritable(true)
            dest.delete()
        }
        val moved = source.renameTo(dest)
        if (!moved) {
            source.copyTo(dest, overwrite = true)
            source.setWritable(true)
            source.delete()
        }
        if (isNativeLib) {
            NativeLibExtractor.hardenReadOnlyLibraryFile(dest)
        } else {
            dest.setReadOnly()
        }
    }

    companion object {
        private const val BASE_APK_NAME = "base.apk"
        private const val OAT_DIR_NAME = "oat"
        private const val CODE_CACHE_DIR_NAME = "code_cache"
    }
}
