package com.modlab.sandbox.engine.sandbox.bootstrap

import android.content.ComponentName
import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.net.Uri
import com.modlab.sandbox.core.common.logging.ModLabLogger
import com.modlab.sandbox.core.common.logging.NoOpModLabLogger
import com.modlab.sandbox.engine.sandbox.path.SandboxPathLayout
import com.modlab.sandbox.engine.sandbox.path.stagingDir
import com.modlab.sandbox.engine.sandbox.process.SandboxInstallContract
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.nio.file.Files
import java.util.UUID

/**
 * Guest-side interceptor for in-app APK installation/update intents (`ACTION_VIEW` with
 * `application/vnd.android.package-archive` or `.apk` URI, `ACTION_INSTALL_PACKAGE`, and
 * `ACTION_CHOOSER` wrapping one).
 *
 * Stages the APK bytes inside `<sandboxRoot>/staging/` while the guest process's `FileProvider`
 * and Native IO path redirection are active, then rewrites the launch intent to ModLab's host
 * `SandboxPackageInstallActivity` so updates stay inside the sandbox instead of leaking to the
 * host Android system installer.
 */
internal class GuestPackageInstallInterceptor(
    private val hostPackageName: String,
    private val guestPackageName: String,
    private val userId: Int,
    private val pathLayout: SandboxPathLayout,
    private val contextProvider: () -> Context? = { null },
    private val isInstalledGuestPackage: (String) -> Boolean = { it == guestPackageName },
    private val logger: ModLabLogger = NoOpModLabLogger,
) {
    fun interceptIfPackageInstall(intent: Intent, resolvedType: String? = null): Intent? {
        val apkUri = unwrapChooserIfInstallIntent(
            intent = intent,
            resolvedType = resolvedType,
            isExcludedComponent = ::isExcludedComponent,
            contentTypeResolver = ::resolveContentMimeType,
        )?.let(::extractApkUri)
        val stagedFile = apkUri?.let(::stageApkFromUri) ?: return null
        logger.i(
            TAG,
            "Intercepted guest APK install intent; redirecting to ModLab in-sandbox installer",
            mapOf(
                "guestPackage" to guestPackageName,
                "userId" to userId.toString(),
                "scheme" to apkUri.scheme.orEmpty(),
                "stagedBytes" to stagedFile.length().toString(),
            ),
        )
        return SandboxInstallContract.createInstallerActivityIntent(
            hostPackageName = hostPackageName,
            apkPath = stagedFile.absolutePath,
            userId = userId,
            callingPackageName = guestPackageName,
            cleanupPath = stagedFile.absolutePath,
        )
    }

    internal fun matchesPackageInstall(intent: Intent, resolvedType: String? = null): Boolean =
        unwrapChooserIfInstallIntent(
            intent = intent,
            resolvedType = resolvedType,
            isExcludedComponent = ::isExcludedComponent,
            contentTypeResolver = ::resolveContentMimeType,
        ) != null

    private fun isExcludedComponent(component: ComponentName): Boolean =
        component.className == SandboxInstallContract.INSTALLER_ACTIVITY_CLASS ||
            component.packageName == hostPackageName ||
            isInstalledGuestPackage(component.packageName)

    private fun resolveContentMimeType(uri: Uri): String? {
        if (!ContentResolver.SCHEME_CONTENT.equals(uri.scheme, ignoreCase = true)) return null
        return runCatching { contextProvider()?.contentResolver?.getType(uri) }.getOrNull()
    }

    internal fun stageApkFromUri(uri: Uri): File? {
        val stagingDir = File(pathLayout.stagingDir()).apply { mkdirs() }
        pruneExpiredStagingEntries(stagingDir)
        val destFile = File(stagingDir, "guest_install_${UUID.randomUUID()}.apk")
        val stagedOk = when (uri.scheme?.lowercase()) {
            null, "", ContentResolver.SCHEME_FILE -> stageFromFilePath(uri.path, destFile)
            ContentResolver.SCHEME_CONTENT -> stageFromContentUri(uri, destFile)
            else -> false
        }
        return if (stagedOk && isValidZipHeader(destFile)) {
            destFile
        } else {
            destFile.delete()
            logger.w(
                TAG,
                "Unable to stage valid APK from guest install URI; falling back",
                mapOf("scheme" to uri.scheme.orEmpty(), "guestPackage" to guestPackageName),
            )
            null
        }
    }

    private fun stageFromFilePath(rawPath: String?, destFile: File): Boolean {
        val path = rawPath?.takeIf { it.isNotBlank() } ?: return false
        val sourceFile = File(path)
        if (!sourceFile.isFile || !sourceFile.canRead()) return false
        return runCatching {
            val linked = runCatching {
                Files.createLink(destFile.toPath(), sourceFile.toPath())
            }.isSuccess
            if (!linked) {
                FileInputStream(sourceFile).use { input -> copyStreamToFile(input, destFile) }
            }
            true
        }.getOrDefault(false)
    }

    private fun stageFromContentUri(uri: Uri, destFile: File): Boolean {
        val context = contextProvider() ?: return false
        return runCatching {
            context.contentResolver.openInputStream(uri)?.use { input ->
                copyStreamToFile(input, destFile)
                true
            } ?: false
        }.onFailure { cause ->
            logger.w(
                TAG,
                "Failed reading guest FileProvider/ContentResolver URI for APK update",
                mapOf("authority" to uri.authority.orEmpty()),
                cause,
            )
        }.getOrDefault(false)
    }

    private fun copyStreamToFile(input: InputStream, destFile: File) {
        FileOutputStream(destFile).use { output ->
            val buffer = ByteArray(STREAM_BUFFER_BYTES)
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                if (read > 0) output.write(buffer, 0, read)
            }
            output.fd.sync()
        }
    }

    private fun isValidZipHeader(file: File): Boolean {
        if (!file.isFile || file.length() < ZIP_MAGIC_LEN) return false
        return runCatching {
            FileInputStream(file).use { input ->
                val magic = ByteArray(ZIP_MAGIC_LEN)
                input.read(magic) == ZIP_MAGIC_LEN &&
                    magic[0] == ZIP_MAGIC_0 &&
                    magic[1] == ZIP_MAGIC_1 &&
                    magic[2] == ZIP_MAGIC_2 &&
                    magic[3] == ZIP_MAGIC_3
            }
        }.getOrDefault(false)
    }

    private fun pruneExpiredStagingEntries(stagingDir: File) {
        val cutoff = System.currentTimeMillis() - STAGING_TTL_MS
        runCatching {
            stagingDir.listFiles()?.forEach { child ->
                if (child.lastModified() in 1L until cutoff) {
                    child.walkBottomUp().forEach { entry -> entry.setWritable(true) }
                    child.deleteRecursively()
                }
            }
        }
    }

    companion object {
        private const val TAG = "GuestApkInstall"
        private const val STREAM_BUFFER_BYTES = 128 * 1024
        private const val ZIP_MAGIC_LEN = 4
        private const val ZIP_MAGIC_0: Byte = 0x50
        private const val ZIP_MAGIC_1: Byte = 0x4B
        private const val ZIP_MAGIC_2: Byte = 0x03
        private const val ZIP_MAGIC_3: Byte = 0x04
        private const val STAGING_TTL_MS = 24L * 60L * 60L * 1000L

        @Suppress("DEPRECATION")
        fun isPackageInstallIntent(
            intent: Intent,
            resolvedType: String? = null,
            isExcludedComponent: (ComponentName) -> Boolean = ::isSelfInstallerComponent,
            contentTypeResolver: (Uri) -> String? = { null },
        ): Boolean = unwrapChooserIfInstallIntent(
            intent = intent,
            resolvedType = resolvedType,
            isExcludedComponent = isExcludedComponent,
            contentTypeResolver = contentTypeResolver,
        ) != null

        @Suppress("DEPRECATION")
        internal fun unwrapChooserIfInstallIntent(
            intent: Intent,
            resolvedType: String? = null,
            isExcludedComponent: (ComponentName) -> Boolean = ::isSelfInstallerComponent,
            contentTypeResolver: (Uri) -> String? = { null },
        ): Intent? {
            if (isDirectPackageInstallIntent(intent, resolvedType, isExcludedComponent, contentTypeResolver)) {
                return intent
            }
            if (intent.action == Intent.ACTION_CHOOSER) {
                val inner = runCatching {
                    intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)
                }.getOrNull()
                if (inner != null &&
                    isDirectPackageInstallIntent(inner, null, isExcludedComponent, contentTypeResolver)
                ) {
                    return inner
                }
            }
            return null
        }

        private fun isSelfInstallerComponent(component: ComponentName): Boolean =
            component.className == SandboxInstallContract.INSTALLER_ACTIVITY_CLASS

        @Suppress("DEPRECATION")
        private fun isDirectPackageInstallIntent(
            intent: Intent,
            resolvedType: String?,
            isExcludedComponent: (ComponentName) -> Boolean,
            contentTypeResolver: (Uri) -> String?,
        ): Boolean {
            val component = intent.component
            val action = intent.action
            return when {
                component != null && isExcludedComponent(component) -> false
                action == Intent.ACTION_INSTALL_PACKAGE -> extractApkUri(intent) != null
                action == Intent.ACTION_VIEW -> isApkViewIntent(intent, resolvedType, contentTypeResolver)
                else -> false
            }
        }

        private fun isApkViewIntent(
            intent: Intent,
            resolvedType: String?,
            contentTypeResolver: (Uri) -> String?,
        ): Boolean {
            val uri = extractApkUri(intent) ?: return false
            val effectiveMime = intent.type?.takeIf { it.isNotBlank() }
                ?: resolvedType?.takeIf { it.isNotBlank() }
                ?: contentTypeResolver(uri)?.takeIf { it.isNotBlank() }
            val hasApkMime = effectiveMime.equals(SandboxInstallContract.APK_MIME_TYPE, ignoreCase = true)
            val hasApkSuffix = uri.lastPathSegment?.endsWith(".apk", ignoreCase = true) == true ||
                uri.path?.endsWith(".apk", ignoreCase = true) == true
            return hasApkMime || hasApkSuffix
        }

        internal fun extractApkUri(intent: Intent): Uri? {
            intent.data?.let { return it }
            val clipData = intent.clipData ?: return null
            return if (clipData.itemCount > 0) clipData.getItemAt(0)?.uri else null
        }
    }
}
