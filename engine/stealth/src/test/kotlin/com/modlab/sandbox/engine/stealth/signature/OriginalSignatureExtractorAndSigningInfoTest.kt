package com.modlab.sandbox.engine.stealth.signature

import android.content.Context
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.content.pm.Signature
import android.content.pm.SigningInfo
import com.modlab.sandbox.core.error.AppError
import com.modlab.sandbox.core.error.AppResult
import com.modlab.sandbox.core.error.EngineError
import com.modlab.sandbox.core.model.PackageSignatureSnapshot
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Path
import java.util.Base64
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class OriginalSignatureExtractorAndSigningInfoTest {
    @TempDir
    lateinit var tempDir: Path

    @Test
    fun `extractFromApkJar parses X509 certificate from META-INF signature block`() {
        val certBytes = Base64.getDecoder().decode(TEST_X509_CERT_BASE64)
        val apkFile = createSyntheticApk(
            name = "signed.apk",
            entries = mapOf(
                "AndroidManifest.xml" to byteArrayOf(1, 2, 3),
                "META-INF/CERT.EC" to certBytes,
            ),
        )

        val result = OriginalSignatureExtractor.extractFromApkJar(
            apkFile = apkFile,
            packageName = "com.example.signed",
            versionCode = 7L,
        )

        assertInstanceOf(AppResult.Success::class.java, result)
        val snapshot = (result as AppResult.Success).data
        assertEquals("com.example.signed", snapshot.packageName)
        assertEquals(7L, snapshot.versionCode)
        assertEquals(listOf(TEST_X509_CERT_BASE64), snapshot.signerCertsBase64)
        assertFalse(snapshot.hasMultipleSigners)
    }

    @Test
    fun `extractFromApkJar fails with structured error on missing or unsigned apk`() {
        val missingResult = OriginalSignatureExtractor.extractFromApkJar(
            apkFile = tempDir.resolve("missing.apk").toFile(),
            packageName = "com.example.missing",
            versionCode = 1L,
        )
        assertInstanceOf(AppResult.Failure::class.java, missingResult)
        assertEquals(
            OriginalSignatureExtractor.CODE_APK_UNREADABLE,
            (missingResult as AppResult.Failure).error.code,
        )

        val unsignedApk = createSyntheticApk(
            name = "unsigned.apk",
            entries = mapOf("classes.dex" to byteArrayOf(0x64, 0x65, 0x78)),
        )
        val unsignedResult = OriginalSignatureExtractor.extractFromApkJar(
            apkFile = unsignedApk,
            packageName = "com.example.unsigned",
            versionCode = 2L,
        )
        assertInstanceOf(AppResult.Failure::class.java, unsignedResult)
        val error = (unsignedResult as AppResult.Failure).error
        assertInstanceOf(EngineError.Package::class.java, error)
        assertEquals(OriginalSignatureExtractor.CODE_NO_SIGNATURES, error.code)
    }

    @Test
    fun `extractFromApk falls back to JAR extraction when PackageManager returns null`() {
        val certBytes = Base64.getDecoder().decode(TEST_X509_CERT_BASE64)
        val apkFile = createSyntheticApk(
            name = "fallback.apk",
            entries = mapOf("META-INF/ANDROIDD.RSA" to certBytes),
        )
        val pm = mockk<PackageManager>()
        val context = mockk<Context>()
        every { context.packageManager } returns pm
        every { pm.getPackageArchiveInfo(any(), any<PackageManager.PackageInfoFlags>()) } returns null

        val result = OriginalSignatureExtractor.extractFromApk(
            context = context,
            apkPath = apkFile.absolutePath,
            packageName = "com.example.fallback",
            versionCode = 12L,
        )

        assertInstanceOf(AppResult.Success::class.java, result)
        assertEquals(listOf(TEST_X509_CERT_BASE64), (result as AppResult.Success).data.signerCertsBase64)
    }

    @Test
    fun `extractFromApk rejects blank inputs with validation error`() {
        val context = mockk<Context>(relaxed = true)

        val result = OriginalSignatureExtractor.extractFromApk(
            context = context,
            apkPath = "",
            packageName = "com.example.app",
            versionCode = 1L,
        )

        assertInstanceOf(AppResult.Failure::class.java, result)
        assertInstanceOf(AppError.Validation::class.java, (result as AppResult.Failure).error)
    }

    @Test
    fun `extractFromApk uses PackageManager SigningInfo when available`() {
        val sigCurrent = mockk<Signature>()
        val sigPast = mockk<Signature>()
        val currentBytes = byteArrayOf(10, 20, 30)
        val pastBytes = byteArrayOf(40, 50, 60)
        every { sigCurrent.toByteArray() } returns currentBytes
        every { sigPast.toByteArray() } returns pastBytes

        val signingInfo = mockk<SigningInfo>()
        every { signingInfo.apkContentsSigners } returns arrayOf(sigCurrent)
        every { signingInfo.hasPastSigningCertificates() } returns true
        every { signingInfo.signingCertificateHistory } returns arrayOf(sigPast)
        every { signingInfo.hasMultipleSigners() } returns false

        val pkgInfo = mockk<PackageInfo>()
        pkgInfo.signingInfo = signingInfo
        val flags = mockk<PackageManager.PackageInfoFlags>()
        val pm = mockk<PackageManager>()
        val context = mockk<Context>()
        every { context.packageManager } returns pm
        every { pm.getPackageArchiveInfo("/virtual/app.apk", flags) } returns pkgInfo

        mockkStatic(PackageManager.PackageInfoFlags::class)
        val result = try {
            every { PackageManager.PackageInfoFlags.of(any()) } returns flags
            OriginalSignatureExtractor.extractFromApk(
                context = context,
                apkPath = "/virtual/app.apk",
                packageName = "com.example.pm",
                versionCode = 55L,
            )
        } finally {
            unmockkStatic(PackageManager.PackageInfoFlags::class)
        }

        assertInstanceOf(AppResult.Success::class.java, result)
        val snapshot = (result as AppResult.Success).data
        assertEquals(listOf(Base64.getEncoder().encodeToString(currentBytes)), snapshot.signerCertsBase64)
        assertEquals(listOf(Base64.getEncoder().encodeToString(pastBytes)), snapshot.pastSignerCertsBase64)
        assertFalse(snapshot.hasMultipleSigners)
    }

    @Test
    fun `isSignatureBlockEntry matches only top-level META-INF RSA DSA EC entries`() {
        assertTrue(OriginalSignatureExtractor.isSignatureBlockEntry("META-INF/CERT.RSA"))
        assertTrue(OriginalSignatureExtractor.isSignatureBlockEntry("meta-inf/key.dsa"))
        assertTrue(OriginalSignatureExtractor.isSignatureBlockEntry("META-INF/SIGN.EC"))
        assertFalse(OriginalSignatureExtractor.isSignatureBlockEntry("META-INF/MANIFEST.MF"))
        assertFalse(OriginalSignatureExtractor.isSignatureBlockEntry("META-INF/nested/CERT.RSA"))
        assertFalse(OriginalSignatureExtractor.isSignatureBlockEntry("assets/CERT.RSA"))
    }

    @Test
    fun `SigningInfoBuilder returns graceful null fallback in pure JVM`() {
        val builder = SigningInfoBuilder()
        val emptySnapshot = PackageSignatureSnapshot(packageName = "com.example.empty", versionCode = 1L)
        val populatedSnapshot = PackageSignatureSnapshot(
            packageName = "com.example.populated",
            versionCode = 2L,
            signerCertsBase64 = listOf(TEST_X509_CERT_BASE64),
        )

        val emptyResult = builder.buildSigningInfo(emptySnapshot)
        val populatedResult = builder.buildSigningInfo(populatedSnapshot)

        assertInstanceOf(AppResult.Success::class.java, emptyResult)
        assertNull((emptyResult as AppResult.Success).data)
        assertInstanceOf(AppResult.Success::class.java, populatedResult)
        assertNull((populatedResult as AppResult.Success).data)
    }

    private fun createSyntheticApk(name: String, entries: Map<String, ByteArray>): File {
        val file = tempDir.resolve(name).toFile()
        ZipOutputStream(FileOutputStream(file)).use { zip ->
            entries.forEach { (entryName, content) ->
                zip.putNextEntry(ZipEntry(entryName))
                zip.write(content)
                zip.closeEntry()
            }
        }
        return file
    }

    companion object {
        private const val TEST_X509_CERT_BASE64 =
            "MIIBQTCB6KADAgECAgkApNLuSmUBh7owCgYIKoZIzj0EAwMwFTETMBEGA1UEAxMKTW9kTGFi" +
                "VGVzdDAeFw0yNjEyMTIxMzUwMDBaFw0zNjEyMDkxMzUwMDBaMBUxEzARBgNVBAMTCk1v" +
                "ZExhYlRlc3QwWTATBgcqhkjOPQIBBggqhkjOPQMBBwNCAAQ7A9vIP16pfCIrUOwbaZ2Z" +
                "tvFdV7GIetFGV5XKYLSMm3oXAtzFUbQ+HIyV1d0jMrIBSvO5PNb/cDOtF4XFnHGboyEw" +
                "HzAdBgNVHQ4EFgQU4geixgwv7thLI9P9P08r6Uz7Bw0wCgYIKoZIzj0EAwMDSAAwRQIh" +
                "AIj7E+dUWKFY6DAGuBUSOHT18f8+aZC3OtJN/NAhZtSYAiBEDIncED1706Q08isVBe9/" +
                "J01JbYQBxlLJ7hobv/St1g=="
    }
}
