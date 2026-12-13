package com.modlab.sandbox.engine.sandbox.storage

import com.modlab.sandbox.core.error.AppResult
import com.modlab.sandbox.core.error.EngineError
import com.modlab.sandbox.core.error.runCatchingResult
import com.modlab.sandbox.core.model.SandboxAppStorageStats
import com.modlab.sandbox.engine.sandbox.path.SandboxPathLayout
import com.modlab.sandbox.engine.sandbox.path.externalCacheDir
import com.modlab.sandbox.engine.sandbox.path.externalFilesDir
import com.modlab.sandbox.engine.sandbox.path.externalObbDir
import java.io.File
import java.nio.file.Files

/**
 * Computes storage footprints and performs safe cache/data cleanup for isolated sandbox app
 * instances without disturbing staged APKs (`app/<pkg>`) or extracted native libraries (`lib/`).
 */
class SandboxAppStorageManager(private val pathLayout: SandboxPathLayout) {
    fun inspectStorage(packageName: String, userId: Int): AppResult<SandboxAppStorageStats> {
        val validationError = SandboxPathLayout.validatePackageName(packageName)
            ?: SandboxPathLayout.validateUserId(userId)
        if (validationError != null) return AppResult.Failure(validationError)
        return runCatchingResult(
            errorMapper = { cause ->
                EngineError.Package(
                    packageName = packageName,
                    code = CODE_STORAGE_INSPECT_IO,
                    message = "Failed to calculate sandbox storage for $packageName (user $userId): ${cause.message}",
                    cause = cause,
                )
            },
        ) {
            computeStats(packageName, userId)
        }
    }

    fun clearCache(packageName: String, userId: Int): AppResult<SandboxAppStorageStats> {
        val validationError = SandboxPathLayout.validatePackageName(packageName)
            ?: SandboxPathLayout.validateUserId(userId)
        if (validationError != null) return AppResult.Failure(validationError)
        return runCatchingResult(
            errorMapper = { cause ->
                EngineError.Package(
                    packageName = packageName,
                    code = CODE_STORAGE_CLEAR_CACHE_IO,
                    message = "Failed to clear sandbox cache for $packageName (user $userId): ${cause.message}",
                    cause = cause,
                )
            },
        ) {
            cacheDirectories(packageName, userId).forEach { dir ->
                clearDirectoryContents(dir)
            }
            computeStats(packageName, userId)
        }
    }

    fun clearData(packageName: String, userId: Int): AppResult<SandboxAppStorageStats> {
        val validationError = SandboxPathLayout.validatePackageName(packageName)
            ?: SandboxPathLayout.validateUserId(userId)
        if (validationError != null) return AppResult.Failure(validationError)
        return runCatchingResult(
            errorMapper = { cause ->
                EngineError.Package(
                    packageName = packageName,
                    code = CODE_STORAGE_CLEAR_DATA_IO,
                    message = "Failed to clear sandbox data for $packageName (user $userId): ${cause.message}",
                    cause = cause,
                )
            },
        ) {
            val dataRoots = listOf(
                File(pathLayout.dataDir(userId, packageName)),
                File(pathLayout.deDataDir(userId, packageName)),
                File(pathLayout.cacheDir(userId, packageName)),
                File(pathLayout.externalDataDir(userId, packageName)),
            )
            dataRoots.forEach(::clearDirectoryContents)
            provisionFreshDataDirs(packageName, userId)
            computeStats(packageName, userId)
        }
    }

    private fun computeStats(packageName: String, userId: Int): SandboxAppStorageStats {
        val dataRoot = File(pathLayout.dataDir(userId, packageName))
        val internalCacheDir = File(dataRoot, DIR_CACHE)
        val internalCodeCacheDir = File(dataRoot, DIR_CODE_CACHE)
        val sandboxCacheDir = File(pathLayout.cacheDir(userId, packageName))
        val externalRoot = File(pathLayout.externalDataDir(userId, packageName))
        val externalCacheDir = File(pathLayout.externalCacheDir(userId, packageName))

        val internalExcluded = setOf(internalCacheDir.canonicalOrAbsolute(), internalCodeCacheDir.canonicalOrAbsolute())
        val externalExcluded = setOf(externalCacheDir.canonicalOrAbsolute())

        val internalDataBytes = calculateTreeBytes(dataRoot, excludedDirs = internalExcluded) +
            calculateTreeBytes(File(pathLayout.deDataDir(userId, packageName)))
        val externalDataBytes = calculateTreeBytes(externalRoot, excludedDirs = externalExcluded)
        val externalCacheBytes = calculateTreeBytes(externalCacheDir)
        val internalCacheBytes = calculateTreeBytes(internalCacheDir) +
            calculateTreeBytes(internalCodeCacheDir) +
            calculateTreeBytes(sandboxCacheDir)

        return SandboxAppStorageStats(
            packageName = packageName,
            userId = userId,
            dataBytes = internalDataBytes + externalDataBytes,
            cacheBytes = internalCacheBytes + externalCacheBytes,
            externalBytes = externalDataBytes + externalCacheBytes,
        )
    }

    private fun cacheDirectories(packageName: String, userId: Int): List<File> {
        val dataRoot = File(pathLayout.dataDir(userId, packageName))
        return listOf(
            File(dataRoot, DIR_CACHE),
            File(dataRoot, DIR_CODE_CACHE),
            File(pathLayout.cacheDir(userId, packageName)),
            File(pathLayout.externalCacheDir(userId, packageName)),
        )
    }

    private fun provisionFreshDataDirs(packageName: String, userId: Int) {
        val dirs = listOf(
            pathLayout.dataDir(userId, packageName),
            pathLayout.deDataDir(userId, packageName),
            pathLayout.cacheDir(userId, packageName),
            pathLayout.externalDataDir(userId, packageName),
            pathLayout.externalFilesDir(userId, packageName),
            pathLayout.externalCacheDir(userId, packageName),
            pathLayout.externalObbDir(userId, packageName),
        )
        dirs.forEach { File(it).mkdirs() }
    }

    private fun calculateTreeBytes(root: File, excludedDirs: Set<String> = emptySet()): Long {
        if (!root.exists() || Files.isSymbolicLink(root.toPath())) return 0L
        var total = 0L
        val stack = ArrayDeque<File>()
        stack.addLast(root)
        while (stack.isNotEmpty()) {
            val current = stack.removeLast()
            val skip = current != root && current.canonicalOrAbsolute() in excludedDirs
            if (!skip && !Files.isSymbolicLink(current.toPath())) {
                if (current.isFile) {
                    total += current.length().coerceAtLeast(0L)
                } else if (current.isDirectory) {
                    current.listFiles()?.forEach { child -> stack.addLast(child) }
                }
            }
        }
        return total
    }

    private fun clearDirectoryContents(dir: File) {
        if (!dir.exists() || !dir.isDirectory || Files.isSymbolicLink(dir.toPath())) return
        dir.listFiles()?.forEach { child ->
            deleteSafely(child)
        }
    }

    private fun deleteSafely(target: File) {
        if (Files.isSymbolicLink(target.toPath())) {
            Files.deleteIfExists(target.toPath())
            return
        }
        if (target.isDirectory) {
            target.listFiles()?.forEach(::deleteSafely)
        }
        if (target.exists() && !target.delete()) {
            target.setWritable(true)
            target.delete()
        }
    }

    private fun File.canonicalOrAbsolute(): String = runCatching { canonicalPath }.getOrElse { absolutePath }

    companion object {
        private const val DIR_CACHE = "cache"
        private const val DIR_CODE_CACHE = "code_cache"
        const val CODE_STORAGE_INSPECT_IO = "ENG_PKG_STORAGE_INSPECT_IO"
        const val CODE_STORAGE_CLEAR_CACHE_IO = "ENG_PKG_CLEAR_CACHE_IO"
        const val CODE_STORAGE_CLEAR_DATA_IO = "ENG_PKG_CLEAR_DATA_IO"
    }
}
