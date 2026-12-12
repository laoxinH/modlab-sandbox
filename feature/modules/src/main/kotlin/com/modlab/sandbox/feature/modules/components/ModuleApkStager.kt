package com.modlab.sandbox.feature.modules.components

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import com.modlab.sandbox.core.error.AppError
import com.modlab.sandbox.core.error.AppResult
import kotlinx.coroutines.CancellationException
import java.io.File
import java.io.IOException

internal object ModuleApkStager {
    private const val STAGED_DIR_NAME = "staged_modules"
    private const val DEFAULT_APK_NAME = "imported_module.apk"
    private const val CODE_SAF_READ_FAILED = "APP_STORE_MOD_SAF_001"
    private const val CODE_SAF_PERMISSION_DENIED = "APP_PERM_MOD_SAF_001"
    private const val CODE_SAF_EMPTY_FILE = "APP_VALID_MOD_SAF_001"

    fun stageModuleApkToCache(context: Context, uri: Uri): AppResult<String> = try {
        val displayName = resolveDisplayName(context, uri)
        val stageDir = File(context.cacheDir, STAGED_DIR_NAME).apply { mkdirs() }
        val targetFile = File(stageDir, "${System.currentTimeMillis()}_$displayName")
        copyStreamToFile(context, uri, targetFile)
    } catch (ce: CancellationException) {
        throw ce
    } catch (ex: SecurityException) {
        AppResult.Failure(
            AppError.Permission(
                permission = "SAF_DOCUMENT_READ",
                code = CODE_SAF_PERMISSION_DENIED,
                message = "无法读取所选模块 APK，请重新授权访问",
                cause = ex,
                context = mapOf("uri" to uri.toString()),
            ),
        )
    } catch (ex: IOException) {
        AppResult.Failure(
            AppError.Storage(
                location = uri.toString(),
                code = CODE_SAF_READ_FAILED,
                message = "缓存导入模块 APK 失败：${ex.message ?: "IO 读写错误"}",
                cause = ex,
                context = mapOf("uri" to uri.toString()),
            ),
        )
    }

    private fun copyStreamToFile(context: Context, uri: Uri, targetFile: File): AppResult<String> {
        val inputStream = context.contentResolver.openInputStream(uri)
            ?: return AppResult.Failure(
                AppError.Storage(
                    location = uri.toString(),
                    code = CODE_SAF_READ_FAILED,
                    message = "无法打开所选模块 APK 文件流",
                    context = mapOf("uri" to uri.toString()),
                ),
            )
        val copiedBytes = inputStream.use { input ->
            targetFile.outputStream().use { output -> input.copyTo(output) }
        }
        return if (copiedBytes <= 0L) {
            targetFile.delete()
            AppResult.Failure(
                AppError.Validation(
                    field = "moduleApkUri",
                    code = CODE_SAF_EMPTY_FILE,
                    message = "所选模块 APK 文件为空，请选择有效的 Xposed 模块安装包",
                    context = mapOf("uri" to uri.toString()),
                ),
            )
        } else {
            AppResult.Success(targetFile.absolutePath)
        }
    }

    private fun resolveDisplayName(context: Context, uri: Uri): String {
        val rawName = context.contentResolver.query(
            uri,
            arrayOf(OpenableColumns.DISPLAY_NAME),
            null,
            null,
            null,
        )?.use { cursor ->
            val nameIndex = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            if (nameIndex >= 0 && cursor.moveToFirst()) cursor.getString(nameIndex) else null
        }
        val sanitized = rawName
            ?.substringAfterLast('/')
            ?.substringAfterLast('\\')
            ?.replace(Regex("[^A-Za-z0-9._-]"), "_")
            .orEmpty()
        return when {
            sanitized.isBlank() -> DEFAULT_APK_NAME
            sanitized.endsWith(".apk", ignoreCase = true) -> sanitized
            else -> "$sanitized.apk"
        }
    }
}
