package com.modlab.sandbox.feature.apps.components

import android.content.Context
import android.net.Uri
import com.modlab.sandbox.core.error.AppError
import com.modlab.sandbox.core.error.AppResult
import com.modlab.sandbox.core.model.VirtualApp
import kotlinx.coroutines.CancellationException
import java.io.File
import java.io.IOException
import java.time.LocalDate
import java.time.format.DateTimeFormatter

internal object SafBackupBridge {
    private const val BACKUP_STAGE_DIR = "staged_backups"
    private const val CODE_BACKUP_SAF_IO = "APP_STORE_SAF_BK_001"
    private const val CODE_BACKUP_SAF_PERM = "APP_PERM_SAF_BK_001"
    private const val CODE_BACKUP_SAF_EMPTY = "APP_VALID_SAF_BK_001"
    private const val BYTES_PER_KB = 1024L
    private const val BYTES_PER_MB = BYTES_PER_KB * BYTES_PER_KB

    fun suggestedFileName(app: VirtualApp): String {
        val dateStamp = LocalDate.now().format(DateTimeFormatter.BASIC_ISO_DATE)
        return "${app.packageName}_u${app.userId}_$dateStamp.zip"
    }

    fun createTempExportFile(context: Context, app: VirtualApp): File {
        val dir = File(context.cacheDir, BACKUP_STAGE_DIR).apply { mkdirs() }
        return File(dir, "export_${app.packageName}_u${app.userId}_${System.currentTimeMillis()}.zip")
    }

    fun copyFileToUri(context: Context, sourceFile: File, targetUri: Uri): AppResult<Unit> = try {
        val outStream = context.contentResolver.openOutputStream(targetUri)
            ?: return AppResult.Failure(
                AppError.Storage(
                    location = targetUri.toString(),
                    code = CODE_BACKUP_SAF_IO,
                    message = "无法打开目标备份文件写入流",
                ),
            )
        outStream.use { output ->
            sourceFile.inputStream().use { input -> input.copyTo(output) }
        }
        AppResult.Success(Unit)
    } catch (ce: CancellationException) {
        throw ce
    } catch (ex: SecurityException) {
        AppResult.Failure(
            AppError.Permission(
                permission = "SAF_DOCUMENT_WRITE",
                code = CODE_BACKUP_SAF_PERM,
                message = "没有写入所选备份位置的权限，请重新选择目录",
                cause = ex,
            ),
        )
    } catch (ex: IOException) {
        AppResult.Failure(
            AppError.Storage(
                location = targetUri.toString(),
                code = CODE_BACKUP_SAF_IO,
                message = "写入备份文件失败：${ex.message ?: "IO 错误"}",
                cause = ex,
            ),
        )
    } finally {
        sourceFile.delete()
    }

    fun stageZipToCache(context: Context, sourceUri: Uri): AppResult<String> = try {
        val dir = File(context.cacheDir, BACKUP_STAGE_DIR).apply { mkdirs() }
        val targetFile = File(dir, "restore_${System.currentTimeMillis()}.zip")
        val inputStream = context.contentResolver.openInputStream(sourceUri)
            ?: return AppResult.Failure(
                AppError.Storage(
                    location = sourceUri.toString(),
                    code = CODE_BACKUP_SAF_IO,
                    message = "无法打开所选备份归档",
                ),
            )
        val copied = inputStream.use { input ->
            targetFile.outputStream().use { output -> input.copyTo(output) }
        }
        if (copied <= 0L) {
            targetFile.delete()
            AppResult.Failure(
                AppError.Validation(
                    field = "backupUri",
                    code = CODE_BACKUP_SAF_EMPTY,
                    message = "所选备份文件为空，请选择有效的 .zip 备份包",
                ),
            )
        } else {
            AppResult.Success(targetFile.absolutePath)
        }
    } catch (ce: CancellationException) {
        throw ce
    } catch (ex: SecurityException) {
        AppResult.Failure(
            AppError.Permission(
                permission = "SAF_DOCUMENT_READ",
                code = CODE_BACKUP_SAF_PERM,
                message = "无法读取所选备份文件，请重新授权",
                cause = ex,
            ),
        )
    } catch (ex: IOException) {
        AppResult.Failure(
            AppError.Storage(
                location = sourceUri.toString(),
                code = CODE_BACKUP_SAF_IO,
                message = "读取备份文件失败：${ex.message ?: "IO 错误"}",
                cause = ex,
            ),
        )
    }

    fun formatByteSize(bytes: Long): String = when {
        bytes >= BYTES_PER_MB -> String.format("%.2f MB", bytes.toDouble() / BYTES_PER_MB)
        bytes >= BYTES_PER_KB -> String.format("%.1f KB", bytes.toDouble() / BYTES_PER_KB)
        else -> "$bytes B"
    }
}
