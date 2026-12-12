package com.modlab.sandbox.engine.sandbox.backup

import com.modlab.sandbox.core.error.AppError
import com.modlab.sandbox.core.error.AppResult
import com.modlab.sandbox.core.error.runCatchingResult
import com.modlab.sandbox.core.model.SandboxBackupSummary
import com.modlab.sandbox.core.model.SandboxRestoreSummary
import com.modlab.sandbox.engine.sandbox.path.SandboxPathLayout
import com.modlab.sandbox.engine.sandbox.path.guestDirectoriesToProvision
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

@Serializable
data class SandboxBackupManifest(
    val schemaVersion: Int = CURRENT_SCHEMA_VERSION,
    val packageName: String,
    val sourceUserId: Int,
    val exportedAtMs: Long,
    val includedSections: List<String> = ALLOWED_SECTIONS,
) {
    companion object {
        const val CURRENT_SCHEMA_VERSION = 1
        const val ENTRY_NAME = "modlab_backup_manifest.json"
        val ALLOWED_SECTIONS: List<String> = listOf("data", "data_de", "external")
    }
}

/**
 * Streaming ZIP backup and atomic restore engine for isolated sandbox guest data directories
 * (`data/`, `data_de/`, `external/Android/data/<pkg>/`) with strict Zip Slip and manifest validation.
 */
class SandboxDataBackupManager(
    private val pathLayout: SandboxPathLayout,
    private val clockMs: () -> Long = System::currentTimeMillis,
    private val json: Json = Json { ignoreUnknownKeys = true },
) {
    fun exportBackup(
        packageName: String,
        userId: Int,
        outputZipFile: File,
        onProgress: (Float) -> Unit = {},
    ): AppResult<SandboxBackupSummary> {
        val validationError = SandboxPathLayout.validatePackageName(packageName)
            ?: SandboxPathLayout.validateUserId(userId)
        if (validationError != null) return AppResult.Failure(validationError)

        val entries = collectBackupEntries(packageName, userId)
        val exportedAtMs = clockMs()
        val manifest = SandboxBackupManifest(
            packageName = packageName,
            sourceUserId = userId,
            exportedAtMs = exportedAtMs,
        )
        return writeBackupArchive(outputZipFile, manifest, entries, onProgress)
    }

    fun restoreBackup(
        packageName: String,
        userId: Int,
        inputZipFile: File,
        onProgress: (Float) -> Unit = {},
    ): AppResult<SandboxRestoreSummary> {
        val validationError = SandboxPathLayout.validatePackageName(packageName)
            ?: SandboxPathLayout.validateUserId(userId)
        if (validationError != null) return AppResult.Failure(validationError)
        if (!inputZipFile.isFile) {
            return AppResult.Failure(
                AppError.Storage(
                    location = inputZipFile.absolutePath,
                    code = CODE_BACKUP_FILE_MISSING,
                    message = "Backup archive does not exist: ${inputZipFile.absolutePath}",
                ),
            )
        }

        val stagingDir = File(pathLayout.userRoot(userId), ".restore_staging_${packageName}_${clockMs()}")
        stagingDir.mkdirs()
        return try {
            val staged = extractAndValidateZip(inputZipFile, stagingDir, packageName, onProgress)
            when (staged) {
                is AppResult.Failure -> staged

                is AppResult.Success -> applyStagedRestore(
                    stagingDir = stagingDir,
                    packageName = packageName,
                    targetUserId = userId,
                    payload = staged.data,
                )
            }
        } finally {
            deleteQuietly(stagingDir)
        }
    }

    private fun collectBackupEntries(packageName: String, userId: Int): List<Pair<String, File>> {
        val sections = listOf(
            "data" to File(pathLayout.dataDir(userId, packageName)),
            "data_de" to File(pathLayout.deDataDir(userId, packageName)),
            "external" to File(pathLayout.externalDataDir(userId, packageName)),
        )
        val result = mutableListOf<Pair<String, File>>()
        sections.forEach { (sectionName, root) ->
            if (!root.isDirectory) return@forEach
            val rootPath = root.toPath()
            root.walkTopDown()
                .onEnter { dir -> dir.name != "code_cache" }
                .filter { file -> file.isFile && !file.name.endsWith(".lock") }
                .forEach { file ->
                    val relative = rootPath.relativize(file.toPath()).toString().replace('\\', '/')
                    if (relative.isNotEmpty()) {
                        result += "$sectionName/$relative" to file
                    }
                }
        }
        return result
    }

    private fun writeBackupArchive(
        outputZipFile: File,
        manifest: SandboxBackupManifest,
        entries: List<Pair<String, File>>,
        onProgress: (Float) -> Unit,
    ): AppResult<SandboxBackupSummary> = runCatchingResult(
        errorMapper = { cause ->
            AppError.Storage(
                location = outputZipFile.absolutePath,
                code = CODE_EXPORT_IO_FAILED,
                message = "Failed to export sandbox backup archive: ${cause.message}",
                cause = cause,
            )
        },
    ) {
        outputZipFile.parentFile?.mkdirs()
        val tempFile = File(outputZipFile.parentFile, "${outputZipFile.name}.tmp")
        var totalBytes = 0L
        var committed = false
        try {
            ZipOutputStream(BufferedOutputStream(FileOutputStream(tempFile))).use { zipOut ->
                val manifestBytes = json.encodeToString(manifest).toByteArray(Charsets.UTF_8)
                zipOut.putNextEntry(ZipEntry(SandboxBackupManifest.ENTRY_NAME))
                zipOut.write(manifestBytes)
                zipOut.closeEntry()

                val totalCount = entries.size.coerceAtLeast(1)
                entries.forEachIndexed { index, (entryPath, sourceFile) ->
                    zipOut.putNextEntry(ZipEntry(entryPath))
                    FileInputStream(sourceFile).use { input ->
                        totalBytes += input.copyTo(zipOut)
                    }
                    zipOut.closeEntry()
                    onProgress((index + 1).toFloat() / totalCount.toFloat())
                }
            }
            if (outputZipFile.exists()) outputZipFile.delete()
            check(tempFile.renameTo(outputZipFile)) {
                "Unable to finalize backup archive at ${outputZipFile.absolutePath}"
            }
            committed = true
            onProgress(1.0f)
            SandboxBackupSummary(
                packageName = manifest.packageName,
                userId = manifest.sourceUserId,
                fileCount = entries.size,
                totalBytes = totalBytes,
                exportedAtMs = manifest.exportedAtMs,
            )
        } finally {
            if (!committed) tempFile.delete()
        }
    }

    private fun extractAndValidateZip(
        inputZipFile: File,
        stagingDir: File,
        targetPackageName: String,
        onProgress: (Float) -> Unit,
    ): AppResult<StagedRestorePayload> = when (val readRes = readZipIntoStaging(inputZipFile, stagingDir, onProgress)) {
        is AppResult.Failure -> readRes
        is AppResult.Success -> finalizeValidatedPayload(readRes.data, targetPackageName, onProgress)
    }

    private fun readZipIntoStaging(
        inputZipFile: File,
        stagingDir: File,
        onProgress: (Float) -> Unit,
    ): AppResult<ZipReadOutcome> = runCatchingResult(
        errorMapper = { cause ->
            AppError.Storage(
                location = inputZipFile.absolutePath,
                code = CODE_RESTORE_IO_FAILED,
                message = "Failed to read backup archive: ${cause.message}",
                cause = cause,
            )
        },
    ) {
        var manifest: SandboxBackupManifest? = null
        var fileCount = 0
        var totalBytes = 0L
        var unsafeEntry: String? = null
        ZipInputStream(BufferedInputStream(FileInputStream(inputZipFile))).use { zipIn ->
            var entry = zipIn.nextEntry
            while (entry != null && unsafeEntry == null) {
                val name = entry.name
                if (name == SandboxBackupManifest.ENTRY_NAME) {
                    val rawJson = zipIn.readBytes().toString(Charsets.UTF_8)
                    manifest = json.decodeFromString<SandboxBackupManifest>(rawJson)
                } else {
                    val dest = resolveSafeDestination(stagingDir, name)
                    if (dest == null) {
                        unsafeEntry = name
                    } else if (entry.isDirectory) {
                        dest.mkdirs()
                    } else {
                        dest.parentFile?.mkdirs()
                        FileOutputStream(dest).use { out -> totalBytes += zipIn.copyTo(out) }
                        fileCount++
                        onProgress(PROGRESS_EXTRACT_MIDPOINT)
                    }
                }
                zipIn.closeEntry()
                entry = zipIn.nextEntry
            }
        }
        ZipReadOutcome(manifest, fileCount, totalBytes, unsafeEntry)
    }

    private fun finalizeValidatedPayload(
        outcome: ZipReadOutcome,
        targetPackageName: String,
        onProgress: (Float) -> Unit,
    ): AppResult<StagedRestorePayload> {
        val unsafe = outcome.unsafeEntry
        val manifest = outcome.manifest
        val manifestError = manifest?.let { validateManifest(it, targetPackageName) }
        return when {
            unsafe != null -> AppResult.Failure(zipSlipError(unsafe))

            manifest == null -> AppResult.Failure(
                AppError.Validation(
                    field = "backupArchive",
                    code = CODE_MANIFEST_MISSING,
                    message = "Backup archive is missing ${SandboxBackupManifest.ENTRY_NAME}",
                ),
            )

            manifestError != null -> AppResult.Failure(manifestError)

            else -> {
                onProgress(PROGRESS_RESTORE_COMMIT)
                AppResult.Success(StagedRestorePayload(manifest, outcome.fileCount, outcome.totalBytes))
            }
        }
    }

    private fun applyStagedRestore(
        stagingDir: File,
        packageName: String,
        targetUserId: Int,
        payload: StagedRestorePayload,
    ): AppResult<SandboxRestoreSummary> = runCatchingResult(
        errorMapper = { cause ->
            AppError.Storage(
                location = pathLayout.userRoot(targetUserId),
                code = CODE_RESTORE_IO_FAILED,
                message = "Failed to commit restored data for $packageName: ${cause.message}",
                cause = cause,
            )
        },
    ) {
        val sectionTargets = listOf(
            "data" to File(pathLayout.dataDir(targetUserId, packageName)),
            "data_de" to File(pathLayout.deDataDir(targetUserId, packageName)),
            "external" to File(pathLayout.externalDataDir(targetUserId, packageName)),
        )
        sectionTargets.forEach { (sectionName, targetDir) ->
            replaceDirectory(File(stagingDir, sectionName), targetDir)
        }
        pathLayout.guestDirectoriesToProvision(targetUserId, packageName).forEach { File(it).mkdirs() }
        SandboxRestoreSummary(
            packageName = packageName,
            sourceUserId = payload.manifest.sourceUserId,
            targetUserId = targetUserId,
            restoredFileCount = payload.fileCount,
            restoredBytes = payload.totalBytes,
        )
    }

    private fun replaceDirectory(stagedSection: File, targetDir: File) {
        deleteQuietly(targetDir)
        targetDir.mkdirs()
        if (!stagedSection.isDirectory) return
        val stagedPath = stagedSection.toPath()
        stagedSection.walkTopDown().forEach { src ->
            val rel = stagedPath.relativize(src.toPath()).toString()
            if (rel.isEmpty()) return@forEach
            val dest = File(targetDir, rel)
            if (src.isDirectory) {
                dest.mkdirs()
            } else {
                dest.parentFile?.mkdirs()
                src.copyTo(dest, overwrite = true)
            }
        }
    }

    private fun validateManifest(manifest: SandboxBackupManifest, expectedPackage: String): AppError.Validation? =
        when {
            manifest.schemaVersion != SandboxBackupManifest.CURRENT_SCHEMA_VERSION -> AppError.Validation(
                field = "schemaVersion",
                code = CODE_SCHEMA_UNSUPPORTED,
                message = "Unsupported backup schema version: ${manifest.schemaVersion}",
            )

            manifest.packageName != expectedPackage -> AppError.Validation(
                field = "packageName",
                code = CODE_PACKAGE_MISMATCH,
                message = "Backup belongs to '${manifest.packageName}', expected '$expectedPackage'",
                context = mapOf("backupPackage" to manifest.packageName, "expectedPackage" to expectedPackage),
            )

            else -> null
        }

    private fun resolveSafeDestination(stagingDir: File, entryName: String): File? {
        val segments = entryName.split('/')
        val isSyntacticallySafe = entryName.isNotBlank() &&
            !entryName.startsWith("/") &&
            !entryName.contains('\\') &&
            segments.none { it == ".." || it == "." } &&
            segments.firstOrNull() in SandboxBackupManifest.ALLOWED_SECTIONS
        if (!isSyntacticallySafe) return null
        val canonicalRoot = stagingDir.canonicalPath + File.separator
        return File(stagingDir, entryName).takeIf { it.canonicalPath.startsWith(canonicalRoot) }
    }

    private fun zipSlipError(entryName: String): AppError.Validation = AppError.Validation(
        field = "zipEntry",
        code = CODE_ZIP_SLIP_BLOCKED,
        message = "Rejected unsafe backup archive entry: $entryName",
        context = mapOf("entry" to entryName),
    )

    private fun deleteQuietly(dir: File) {
        if (!dir.exists()) return
        dir.walkBottomUp().forEach { entry -> entry.setWritable(true) }
        dir.deleteRecursively()
    }

    private data class ZipReadOutcome(
        val manifest: SandboxBackupManifest?,
        val fileCount: Int,
        val totalBytes: Long,
        val unsafeEntry: String?,
    )

    private data class StagedRestorePayload(
        val manifest: SandboxBackupManifest,
        val fileCount: Int,
        val totalBytes: Long,
    )

    companion object {
        const val CODE_BACKUP_FILE_MISSING = "APP_STORE_BK_001"
        const val CODE_EXPORT_IO_FAILED = "APP_STORE_BK_002"
        const val CODE_RESTORE_IO_FAILED = "APP_STORE_BK_003"
        const val CODE_MANIFEST_MISSING = "APP_VALID_BK_001"
        const val CODE_PACKAGE_MISMATCH = "APP_VALID_BK_002"
        const val CODE_ZIP_SLIP_BLOCKED = "APP_VALID_BK_003"
        const val CODE_SCHEMA_UNSUPPORTED = "APP_VALID_BK_004"
        private const val PROGRESS_EXTRACT_MIDPOINT = 0.6f
        private const val PROGRESS_RESTORE_COMMIT = 0.9f
    }
}
