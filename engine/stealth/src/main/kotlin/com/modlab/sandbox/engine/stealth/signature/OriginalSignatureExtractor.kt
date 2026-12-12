package com.modlab.sandbox.engine.stealth.signature

import android.content.Context
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import com.modlab.sandbox.core.error.AppError
import com.modlab.sandbox.core.error.AppResult
import com.modlab.sandbox.core.error.EngineError
import com.modlab.sandbox.core.error.runCatchingResult
import com.modlab.sandbox.core.model.PackageSignatureSnapshot
import java.io.ByteArrayInputStream
import java.io.File
import java.io.InputStream
import java.security.cert.Certificate
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.util.Base64
import java.util.jar.JarEntry
import java.util.jar.JarFile

/**
 * Extracts original APK signing certificate chains into a pure-JVM [PackageSignatureSnapshot].
 *
 * Uses Android 15+ [PackageManager.getPackageArchiveInfo] with [PackageManager.PackageInfoFlags]
 * first, and falls back to pure-JVM [JarFile] + X.509 certificate parsing when archive metadata
 * is unavailable (e.g., split/custom APKs or host JVM unit tests).
 */
object OriginalSignatureExtractor {
    const val CODE_APK_UNREADABLE = "ENG_PKG_SIG_001"
    const val CODE_NO_SIGNATURES = "ENG_PKG_SIG_002"
    const val CODE_JAR_EXTRACT_FAILED = "ENG_PKG_SIG_003"

    private const val CERT_TYPE_X509 = "X.509"
    private const val META_INF_PREFIX = "META-INF/"
    private const val DRAIN_BUFFER_SIZE = 4096
    private val SIGNATURE_BLOCK_EXTENSIONS = listOf(".RSA", ".DSA", ".EC")

    @Suppress("DEPRECATION")
    private val ARCHIVE_SIGNATURE_FLAGS: Long =
        PackageManager.GET_SIGNING_CERTIFICATES.toLong() or PackageManager.GET_SIGNATURES.toLong()

    fun extractFromApk(
        context: Context,
        apkPath: String,
        packageName: String,
        versionCode: Long,
    ): AppResult<PackageSignatureSnapshot> {
        val validationError = validateInputs(apkPath, packageName)
        if (validationError != null) {
            return AppResult.Failure(validationError)
        }
        val fromPm = tryExtractViaPackageManager(context, apkPath, packageName, versionCode)
        return if (fromPm != null) {
            AppResult.Success(fromPm)
        } else {
            extractFromApkJar(File(apkPath), packageName, versionCode)
        }
    }

    fun extractFromApkJar(apkFile: File, packageName: String, versionCode: Long): AppResult<PackageSignatureSnapshot> {
        if (packageName.isBlank()) {
            return AppResult.Failure(blankFieldError("packageName"))
        }
        if (!apkFile.isFile || !apkFile.canRead()) {
            return AppResult.Failure(
                EngineError.Package(
                    packageName = packageName,
                    code = CODE_APK_UNREADABLE,
                    message = "APK file does not exist or is unreadable: ${apkFile.path}",
                    context = mapOf("apkPath" to apkFile.path),
                ),
            )
        }
        return parseCertificatesFromJar(apkFile, packageName, versionCode)
    }

    private fun validateInputs(apkPath: String, packageName: String): AppError.Validation? = when {
        packageName.isBlank() -> blankFieldError("packageName")
        apkPath.isBlank() -> blankFieldError("apkPath")
        else -> null
    }

    private fun blankFieldError(field: String): AppError.Validation = AppError.Validation(
        field = field,
        code = "APP_VALID_STEALTH_SIG",
        message = "$field must not be blank",
    )

    private fun tryExtractViaPackageManager(
        context: Context,
        apkPath: String,
        packageName: String,
        versionCode: Long,
    ): PackageSignatureSnapshot? {
        val result = runCatchingResult {
            val flags = PackageManager.PackageInfoFlags.of(ARCHIVE_SIGNATURE_FLAGS)
            context.packageManager.getPackageArchiveInfo(apkPath, flags)
        }
        val pkgInfo = (result as? AppResult.Success)?.data ?: return null
        return snapshotFromPackageInfo(pkgInfo, packageName, versionCode)
    }

    @Suppress("DEPRECATION")
    private fun snapshotFromPackageInfo(
        pkgInfo: PackageInfo,
        packageName: String,
        versionCode: Long,
    ): PackageSignatureSnapshot? {
        val signingInfo = pkgInfo.signingInfo
        val currentRaw = signingInfo?.apkContentsSigners?.map { it.toByteArray() }
            ?.filter { it.isNotEmpty() }
            .orEmpty()
            .ifEmpty {
                pkgInfo.signatures?.map { it.toByteArray() }?.filter { it.isNotEmpty() }.orEmpty()
            }
        if (currentRaw.isEmpty()) return null

        val pastRaw = if (signingInfo?.hasPastSigningCertificates() == true) {
            signingInfo.signingCertificateHistory?.map { it.toByteArray() }
                ?.filter { it.isNotEmpty() }
                .orEmpty()
        } else {
            emptyList()
        }

        val encoder = Base64.getEncoder()
        val currentBase64 = currentRaw.map(encoder::encodeToString).distinct()
        val pastBase64 = pastRaw.map(encoder::encodeToString).distinct()
        return PackageSignatureSnapshot(
            packageName = packageName,
            versionCode = versionCode,
            signerCertsBase64 = currentBase64,
            pastSignerCertsBase64 = pastBase64,
            hasMultipleSigners = signingInfo?.hasMultipleSigners() ?: (currentBase64.size > 1),
        )
    }

    private fun parseCertificatesFromJar(
        apkFile: File,
        packageName: String,
        versionCode: Long,
    ): AppResult<PackageSignatureSnapshot> {
        val parsed = runCatchingResult(
            errorMapper = { cause ->
                EngineError.Package(
                    packageName = packageName,
                    code = CODE_JAR_EXTRACT_FAILED,
                    message = "Failed to extract certificates from APK JAR ${apkFile.name}: ${cause.message}",
                    cause = cause,
                    context = mapOf("apkPath" to apkFile.path),
                )
            },
        ) {
            JarFile(apkFile, true).use { jarFile ->
                val blockCerts = extractFromMetaInfBlocks(jarFile)
                blockCerts.ifEmpty { extractFromVerifiedEntries(jarFile) }
            }
        }
        return when (parsed) {
            is AppResult.Failure -> parsed
            is AppResult.Success -> buildJarSnapshotResult(parsed.data, apkFile, packageName, versionCode)
        }
    }

    private fun buildJarSnapshotResult(
        certsBase64: List<String>,
        apkFile: File,
        packageName: String,
        versionCode: Long,
    ): AppResult<PackageSignatureSnapshot> = if (certsBase64.isEmpty()) {
        AppResult.Failure(
            EngineError.Package(
                packageName = packageName,
                code = CODE_NO_SIGNATURES,
                message = "No X.509 signing certificates found in ${apkFile.name}",
                context = mapOf("apkPath" to apkFile.path),
            ),
        )
    } else {
        AppResult.Success(
            PackageSignatureSnapshot(
                packageName = packageName,
                versionCode = versionCode,
                signerCertsBase64 = certsBase64,
                pastSignerCertsBase64 = emptyList(),
                hasMultipleSigners = certsBase64.size > 1,
            ),
        )
    }

    private fun extractFromMetaInfBlocks(jarFile: JarFile): List<String> {
        val certFactory = CertificateFactory.getInstance(CERT_TYPE_X509)
        val collected = LinkedHashSet<String>()
        val encoder = Base64.getEncoder()
        val entries = jarFile.entries()
        while (entries.hasMoreElements()) {
            val entry = entries.nextElement()
            if (!entry.isDirectory && isSignatureBlockEntry(entry.name)) {
                val blockBytes = jarFile.getInputStream(entry).use(InputStream::readBytes)
                parseX509Block(certFactory, blockBytes).forEach { cert ->
                    collected.add(encoder.encodeToString(cert.encoded))
                }
            }
        }
        return collected.toList()
    }

    private fun parseX509Block(certFactory: CertificateFactory, blockBytes: ByteArray): List<X509Certificate> {
        val parsed = runCatchingResult {
            certFactory.generateCertificates(ByteArrayInputStream(blockBytes))
                .filterIsInstance<X509Certificate>()
        }
        return (parsed as? AppResult.Success)?.data.orEmpty()
    }

    private fun extractFromVerifiedEntries(jarFile: JarFile): List<String> {
        val collected = LinkedHashSet<String>()
        val encoder = Base64.getEncoder()
        val entries = jarFile.entries()
        while (entries.hasMoreElements() && collected.isEmpty()) {
            val entry = entries.nextElement()
            if (!entry.isDirectory && !entry.name.uppercase().startsWith(META_INF_PREFIX)) {
                drainEntry(jarFile, entry)
                collectEntryCertificates(entry).forEach { cert ->
                    collected.add(encoder.encodeToString(cert.encoded))
                }
            }
        }
        return collected.toList()
    }

    private fun drainEntry(jarFile: JarFile, entry: JarEntry) {
        val buffer = ByteArray(DRAIN_BUFFER_SIZE)
        jarFile.getInputStream(entry).use { input ->
            while (input.read(buffer) != -1) {
                // Reading the entry triggers JarFile signature verification.
            }
        }
    }

    private fun collectEntryCertificates(entry: JarEntry): List<Certificate> {
        val fromCodeSigners = entry.codeSigners
            ?.flatMap { signer -> signer.signerCertPath.certificates }
            .orEmpty()
        return fromCodeSigners.ifEmpty { entry.certificates?.toList().orEmpty() }
    }

    internal fun isSignatureBlockEntry(entryName: String): Boolean {
        val upper = entryName.uppercase()
        if (!upper.startsWith(META_INF_PREFIX)) return false
        val remainder = upper.removePrefix(META_INF_PREFIX)
        if (remainder.contains('/')) return false
        return SIGNATURE_BLOCK_EXTENSIONS.any { remainder.endsWith(it) }
    }
}
