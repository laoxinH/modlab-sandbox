package com.modlab.sandbox.engine.sandbox.pkg

import android.content.Context
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.Drawable
import com.modlab.sandbox.core.common.icon.SandboxIconMemoryCache
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * Abstraction for extracting and caching a guest APK's launcher icon to disk so installers and
 * lazy hydrators remain pure-JVM testable.
 */
fun interface AppIconExtractor {
    fun extractAndCacheIcon(baseApkPath: String, targetIconFile: File, packageName: String?): String?
}

/**
 * Offline app icon extractor for Android 15–17+ sandboxed APKs.
 *
 * Parses archived APK resources via [PackageManager.getPackageArchiveInfo], falls back to host
 * [PackageManager.getApplicationIcon] when the archive icon is unavailable, renders the drawable
 * onto a `192 x 192` `ARGB_8888` PNG atomically, and evicts stale entries from
 * [SandboxIconMemoryCache.shared]. Never throws.
 */
object SandboxAppIconExtractor {
    const val ICON_SIZE_PX = 192
    private const val PNG_QUALITY = 100
    private const val TEMP_SUFFIX = ".tmp"

    fun extractAndCacheIcon(
        context: Context,
        baseApkPath: String,
        targetIconFile: File,
        fallbackPackageName: String? = null,
    ): String? = runCatching {
        if (baseApkPath.isBlank() || !File(baseApkPath).isFile) {
            return@runCatching null
        }
        val pm = context.packageManager
        val drawable = loadIconDrawable(pm, baseApkPath, fallbackPackageName) ?: return@runCatching null
        val bitmap = renderDrawableToBitmap(drawable, ICON_SIZE_PX)
        try {
            if (!writeBitmapAtomically(bitmap, targetIconFile)) {
                return@runCatching null
            }
        } finally {
            bitmap.recycle()
        }
        SandboxIconMemoryCache.shared.evictPath(targetIconFile.absolutePath)
        targetIconFile.absolutePath
    }.getOrNull()

    private fun loadIconDrawable(pm: PackageManager, baseApkPath: String, fallbackPackageName: String?): Drawable? {
        val pkgInfo = runCatching {
            pm.getPackageArchiveInfo(baseApkPath, PackageManager.PackageInfoFlags.of(0L))
        }.getOrNull()
        val resolvedPkg = pkgInfo?.packageName?.takeIf { it.isNotBlank() } ?: fallbackPackageName
        val fromArchive = loadArchiveDrawable(pm, pkgInfo, baseApkPath, requireExplicitIcon = true)
        if (fromArchive != null) return fromArchive

        val fromHost = resolvedPkg?.takeIf { it.isNotBlank() }?.let { pkg ->
            runCatching { pm.getApplicationIcon(pkg) }.getOrNull()
        }
        return fromHost ?: loadArchiveDrawable(pm, pkgInfo, baseApkPath, requireExplicitIcon = false)
    }

    private fun loadArchiveDrawable(
        pm: PackageManager,
        pkgInfo: PackageInfo?,
        baseApkPath: String,
        requireExplicitIcon: Boolean,
    ): Drawable? {
        val appInfo = pkgInfo?.applicationInfo ?: return null
        if (requireExplicitIcon && appInfo.icon == 0) return null
        appInfo.sourceDir = baseApkPath
        appInfo.publicSourceDir = baseApkPath
        return runCatching { appInfo.loadIcon(pm) }.getOrNull()
    }

    private fun renderDrawableToBitmap(drawable: Drawable, sizePx: Int): Bitmap {
        val bitmap = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val prevBounds = drawable.copyBounds()
        drawable.setBounds(0, 0, sizePx, sizePx)
        drawable.draw(canvas)
        drawable.bounds = prevBounds
        return bitmap
    }

    private fun writeBitmapAtomically(bitmap: Bitmap, targetFile: File): Boolean {
        val parent = targetFile.parentFile
        if (parent == null || (!parent.exists() && !parent.mkdirs())) return false

        val tempFile = File(parent, "${targetFile.name}$TEMP_SUFFIX")
        val compressed = runCatching {
            FileOutputStream(tempFile).use { stream ->
                bitmap.compress(Bitmap.CompressFormat.PNG, PNG_QUALITY, stream)
            }
        }.getOrDefault(false)
        return if (compressed) {
            replaceTargetAtomically(tempFile, targetFile)
        } else {
            tempFile.delete()
            false
        }
    }

    private fun replaceTargetAtomically(tempFile: File, targetFile: File): Boolean {
        val moved = runCatching {
            Files.move(
                tempFile.toPath(),
                targetFile.toPath(),
                StandardCopyOption.REPLACE_EXISTING,
                StandardCopyOption.ATOMIC_MOVE,
            )
            true
        }.getOrElse {
            runCatching {
                Files.move(
                    tempFile.toPath(),
                    targetFile.toPath(),
                    StandardCopyOption.REPLACE_EXISTING,
                )
                true
            }.getOrDefault(false)
        }
        if (!moved) {
            tempFile.delete()
        }
        return moved
    }
}
