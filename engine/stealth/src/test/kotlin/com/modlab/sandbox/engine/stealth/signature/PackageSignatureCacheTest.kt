package com.modlab.sandbox.engine.stealth.signature

import com.modlab.sandbox.core.error.AppError
import com.modlab.sandbox.core.error.AppResult
import com.modlab.sandbox.core.model.PackageSignatureSnapshot
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.nio.file.Path
import java.security.MessageDigest
import java.util.Base64

class PackageSignatureCacheTest {
    @TempDir
    lateinit var tempDir: Path

    @Test
    fun `read returns null success when cache file does not exist`() {
        val missing = tempDir.resolve("missing.json").toFile()

        val result = PackageSignatureCache.read(missing)

        assertInstanceOf(AppResult.Success::class.java, result)
        assertNull((result as AppResult.Success).data)
    }

    @Test
    fun `write and read round trip preserves snapshot fields and creates parent dirs`() {
        val cacheFile = tempDir.resolve("nested/dir/signatures.json").toFile()
        val currentCert = byteArrayOf(0x30, 0x82.toByte(), 0x01, 0x0A)
        val pastCert = byteArrayOf(0x30, 0x82.toByte(), 0x02, 0x0B)
        val snapshot = PackageSignatureSnapshot(
            packageName = "com.example.guest",
            versionCode = 42L,
            signerCertsBase64 = listOf(encodeBase64(currentCert)),
            pastSignerCertsBase64 = listOf(encodeBase64(pastCert)),
            hasMultipleSigners = true,
        )

        val writeResult = PackageSignatureCache.write(cacheFile, snapshot)
        val readResult = PackageSignatureCache.read(cacheFile)

        assertInstanceOf(AppResult.Success::class.java, writeResult)
        assertTrue(cacheFile.isFile)
        assertInstanceOf(AppResult.Success::class.java, readResult)
        assertEquals(snapshot, (readResult as AppResult.Success).data)
    }

    @Test
    fun `write rejects blank package name with validation error`() {
        val cacheFile = tempDir.resolve("signatures.json").toFile()
        val invalid = PackageSignatureSnapshot(packageName = "   ", versionCode = 1L)

        val result = PackageSignatureCache.write(cacheFile, invalid)

        assertInstanceOf(AppResult.Failure::class.java, result)
        assertInstanceOf(AppError.Validation::class.java, (result as AppResult.Failure).error)
        assertFalse(cacheFile.exists())
    }

    @Test
    fun `read returns storage error for corrupted json`() {
        val cacheFile = File(tempDir.toFile(), "corrupt.json").apply {
            writeText("{not-valid-json", Charsets.UTF_8)
        }

        val result = PackageSignatureCache.read(cacheFile)

        assertInstanceOf(AppResult.Failure::class.java, result)
        val error = (result as AppResult.Failure).error
        assertInstanceOf(AppError.Storage::class.java, error)
        assertEquals(PackageSignatureCache.CODE_CACHE_READ_FAILED, error.code)
    }

    @Test
    fun `verifyCertificate matches current and past signers for RAW_X509`() {
        val currentCert = "current-signer-der-bytes".toByteArray(Charsets.UTF_8)
        val pastCert = "rotated-past-signer-der-bytes".toByteArray(Charsets.UTF_8)
        val unknownCert = "unrelated-signer-der-bytes".toByteArray(Charsets.UTF_8)
        val snapshot = PackageSignatureSnapshot(
            packageName = "com.example.guest",
            versionCode = 100L,
            signerCertsBase64 = listOf("!!!invalid-base64!!!", encodeBase64(currentCert)),
            pastSignerCertsBase64 = listOf(encodeBase64(pastCert)),
        )

        assertTrue(
            PackageSignatureCache.verifyCertificate(snapshot, currentCert, PackageSignatureCache.CERT_INPUT_RAW_X509),
        )
        assertTrue(
            PackageSignatureCache.verifyCertificate(snapshot, pastCert, PackageSignatureCache.CERT_INPUT_RAW_X509),
        )
        assertFalse(
            PackageSignatureCache.verifyCertificate(snapshot, unknownCert, PackageSignatureCache.CERT_INPUT_RAW_X509),
        )
    }

    @Test
    fun `verifyCertificate matches current and past signers for SHA256`() {
        val currentCert = "current-signer-der-bytes".toByteArray(Charsets.UTF_8)
        val pastCert = "rotated-past-signer-der-bytes".toByteArray(Charsets.UTF_8)
        val unknownCert = "unrelated-signer-der-bytes".toByteArray(Charsets.UTF_8)
        val snapshot = PackageSignatureSnapshot(
            packageName = "com.example.guest",
            versionCode = 100L,
            signerCertsBase64 = listOf(encodeBase64(currentCert)),
            pastSignerCertsBase64 = listOf(encodeBase64(pastCert)),
        )

        assertTrue(
            PackageSignatureCache.verifyCertificate(
                snapshot,
                sha256(currentCert),
                PackageSignatureCache.CERT_INPUT_SHA256,
            ),
        )
        assertTrue(
            PackageSignatureCache.verifyCertificate(
                snapshot,
                sha256(pastCert),
                PackageSignatureCache.CERT_INPUT_SHA256,
            ),
        )
        assertFalse(
            PackageSignatureCache.verifyCertificate(
                snapshot,
                sha256(unknownCert),
                PackageSignatureCache.CERT_INPUT_SHA256,
            ),
        )
    }

    @Test
    fun `verifyCertificate rejects empty input invalid sha256 length and unknown type`() {
        val cert = "sample-cert".toByteArray(Charsets.UTF_8)
        val snapshot = PackageSignatureSnapshot(
            packageName = "com.example.guest",
            versionCode = 1L,
            signerCertsBase64 = listOf(encodeBase64(cert)),
        )

        assertFalse(
            PackageSignatureCache.verifyCertificate(snapshot, ByteArray(0), PackageSignatureCache.CERT_INPUT_RAW_X509),
        )
        assertFalse(
            PackageSignatureCache.verifyCertificate(
                snapshot,
                byteArrayOf(1, 2, 3),
                PackageSignatureCache.CERT_INPUT_SHA256,
            ),
        )
        assertFalse(
            PackageSignatureCache.verifyCertificate(snapshot, cert, 99),
        )
    }

    private fun encodeBase64(bytes: ByteArray): String = Base64.getEncoder().encodeToString(bytes)

    private fun sha256(bytes: ByteArray): ByteArray = MessageDigest.getInstance("SHA-256").digest(bytes)
}
