package com.modlab.sandbox.engine.stealth.signature

import com.modlab.sandbox.core.error.AppError
import com.modlab.sandbox.core.error.AppResult
import com.modlab.sandbox.core.error.runCatchingResult
import com.modlab.sandbox.core.model.PackageSignatureSnapshot
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.security.MessageDigest
import java.util.Base64

/**
 * Pure-JVM JSON persistence and certificate verification helper for [PackageSignatureSnapshot].
 *
 * Persists cached original APK signatures atomically to disk and implements Android-compatible
 * certificate verification for both `CERT_INPUT_RAW_X509` (0) and `CERT_INPUT_SHA256` (1).
 */
object PackageSignatureCache {
    const val DEFAULT_CACHE_FILE_NAME = "signatures.json"
    const val CERT_INPUT_RAW_X509 = 0
    const val CERT_INPUT_SHA256 = 1

    const val CODE_CACHE_READ_FAILED = "APP_STORE_SIG_READ"
    const val CODE_CACHE_WRITE_FAILED = "APP_STORE_SIG_WRITE"

    private const val DIGEST_SHA256 = "SHA-256"
    private const val SHA256_BYTE_LENGTH = 32

    private val json: Json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    fun read(cacheFile: File): AppResult<PackageSignatureSnapshot?> = runCatchingResult(
        errorMapper = { cause ->
            AppError.Storage(
                location = cacheFile.absolutePath,
                code = CODE_CACHE_READ_FAILED,
                message = "Failed to read cached signature snapshot from ${cacheFile.name}: ${cause.message}",
                cause = cause,
            )
        },
    ) {
        if (!cacheFile.exists() || !cacheFile.isFile) {
            null
        } else {
            json.decodeFromString<SerializedSignatureSnapshot>(cacheFile.readText(Charsets.UTF_8)).toDomain()
        }
    }

    fun write(cacheFile: File, snapshot: PackageSignatureSnapshot): AppResult<File> {
        if (snapshot.packageName.isBlank()) {
            return AppResult.Failure(
                AppError.Validation(
                    field = "packageName",
                    code = "APP_VALID_STEALTH_CACHE",
                    message = "Snapshot packageName must not be blank",
                ),
            )
        }
        return runCatchingResult(
            errorMapper = { cause ->
                AppError.Storage(
                    location = cacheFile.absolutePath,
                    code = CODE_CACHE_WRITE_FAILED,
                    message = "Failed to write signature snapshot for ${snapshot.packageName}: ${cause.message}",
                    cause = cause,
                )
            },
        ) {
            val parent = cacheFile.parentFile
            if (parent != null && !parent.exists() && !parent.mkdirs()) {
                throw IllegalStateException("Failed to create signature cache directory: ${parent.absolutePath}")
            }
            val tempFile = File(parent ?: File("."), "${cacheFile.name}.tmp")
            tempFile.writeText(json.encodeToString(snapshot.toSerialized()), Charsets.UTF_8)
            if (!tempFile.renameTo(cacheFile)) {
                tempFile.copyTo(cacheFile, overwrite = true)
                tempFile.delete()
            }
            cacheFile
        }
    }

    fun verifyCertificate(snapshot: PackageSignatureSnapshot, certificate: ByteArray, type: Int): Boolean {
        if (certificate.isEmpty()) return false
        val allSigners = allDecodedSigners(snapshot)
        return when (type) {
            CERT_INPUT_RAW_X509 -> allSigners.any { it.contentEquals(certificate) }
            CERT_INPUT_SHA256 -> verifySha256(allSigners, certificate)
            else -> false
        }
    }

    private fun verifySha256(signers: List<ByteArray>, expectedDigest: ByteArray): Boolean {
        if (expectedDigest.size != SHA256_BYTE_LENGTH) return false
        return signers.any { certBytes ->
            val digest = MessageDigest.getInstance(DIGEST_SHA256).digest(certBytes)
            digest.contentEquals(expectedDigest)
        }
    }

    private fun allDecodedSigners(snapshot: PackageSignatureSnapshot): List<ByteArray> {
        val decoder = Base64.getDecoder()
        val combined = snapshot.signerCertsBase64 + snapshot.pastSignerCertsBase64
        return combined.mapNotNull { encoded ->
            decodeBase64OrNull(decoder, encoded)
        }
    }

    private fun decodeBase64OrNull(decoder: Base64.Decoder, encoded: String): ByteArray? {
        val decoded = runCatchingResult { decoder.decode(encoded).takeIf { it.isNotEmpty() } }
        return (decoded as? AppResult.Success)?.data
    }

    @Serializable
    private data class SerializedSignatureSnapshot(
        val packageName: String,
        val versionCode: Long,
        val signerCertsBase64: List<String> = emptyList(),
        val pastSignerCertsBase64: List<String> = emptyList(),
        val hasMultipleSigners: Boolean = false,
    ) {
        fun toDomain(): PackageSignatureSnapshot = PackageSignatureSnapshot(
            packageName = packageName,
            versionCode = versionCode,
            signerCertsBase64 = signerCertsBase64,
            pastSignerCertsBase64 = pastSignerCertsBase64,
            hasMultipleSigners = hasMultipleSigners,
        )
    }

    private fun PackageSignatureSnapshot.toSerialized(): SerializedSignatureSnapshot = SerializedSignatureSnapshot(
        packageName = packageName,
        versionCode = versionCode,
        signerCertsBase64 = signerCertsBase64,
        pastSignerCertsBase64 = pastSignerCertsBase64,
        hasMultipleSigners = hasMultipleSigners,
    )
}
