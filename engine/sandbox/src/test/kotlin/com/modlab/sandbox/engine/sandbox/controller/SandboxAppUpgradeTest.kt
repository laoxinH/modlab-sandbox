package com.modlab.sandbox.engine.sandbox.controller

import com.modlab.sandbox.core.error.AppResult
import com.modlab.sandbox.core.error.EngineError
import com.modlab.sandbox.core.model.ApkSignatureStatus
import com.modlab.sandbox.core.model.PackageSignatureSnapshot
import com.modlab.sandbox.core.model.VirtualApp
import com.modlab.sandbox.engine.sandbox.path.SandboxPathLayout
import com.modlab.sandbox.engine.sandbox.persistence.InMemorySandboxPersistenceAdapter
import com.modlab.sandbox.engine.sandbox.pkg.ApkPackageParser
import com.modlab.sandbox.engine.sandbox.pkg.NativeLibExtractor
import com.modlab.sandbox.engine.sandbox.pkg.VirtualPackageRecord
import com.modlab.sandbox.engine.sandbox.pkg.VirtualPackageStore
import com.modlab.sandbox.engine.stealth.signature.PackageSignatureCache
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Path
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class SandboxAppUpgradeTest {
    @TempDir
    lateinit var tempDir: Path

    @Test
    fun `upgrade replaces apk and libs, clears stale oat and code_cache, preserves user data and alias`() = runTest {
        val layout = SandboxPathLayout(tempDir.resolve("sandbox").toString())
        val v1Apk = createFakeApk(tempDir.resolve("app_v1.apk").toFile(), mapOf("lib/arm64-v8a/libold.so" to fakeElf()))
        val v2Apk = createFakeApk(tempDir.resolve("app_v2.apk").toFile(), mapOf("lib/arm64-v8a/libnew.so" to fakeElf()))
        val parser = mapOfParser(
            v1Apk.absolutePath to recordFor("com.demo.chat", "1.0.0", 100L, v1Apk.absolutePath),
            v2Apk.absolutePath to recordFor("com.demo.chat", "2.0.0", 200L, v2Apk.absolutePath),
        )
        val installer = SandboxPackageInstaller(layout, parser, NativeLibExtractor())
        val store = VirtualPackageStore()
        val persistence = InMemorySandboxPersistenceAdapter()
        val inspector = SandboxApkPreviewInspector(installer, store, persistence)

        // Fresh install v1.0.0 and simulate user data, custom alias, stale oat, stale signature cache, code_cache.
        val installedV1 = (inspector.installOrUpdate(v1Apk.absolutePath, userId = 1) as AppResult.Success).data
        persistence.upsertApp(installedV1.copy(displayAlias = "Chat Work"))
        val authPrefs = File(layout.dataDir(1, "com.demo.chat"), "shared_prefs/auth.xml").apply {
            parentFile?.mkdirs()
            writeText("<map><string name=\"token\">secret-token</string></map>")
        }
        val staleCodeCache = File(layout.dataDir(1, "com.demo.chat"), "code_cache/stale.dex").apply {
            parentFile?.mkdirs()
            writeText("stale")
        }
        val staleOat = File(layout.appDir(1, "com.demo.chat"), "oat/arm64/base.vdex").apply {
            parentFile?.mkdirs()
            writeText("vdex")
        }
        val staleSig = File(layout.appDir(1, "com.demo.chat"), PackageSignatureCache.DEFAULT_CACHE_FILE_NAME).apply {
            writeText("{}")
        }

        // Upgrade to v2.0.0.
        val upgraded = (inspector.installOrUpdate(v2Apk.absolutePath, userId = 1) as AppResult.Success).data

        assertEquals("2.0.0", upgraded.versionName)
        assertEquals(200L, upgraded.versionCode)
        assertEquals("Chat Work", upgraded.displayAlias)
        assertTrue(authPrefs.isFile)
        assertEquals("<map><string name=\"token\">secret-token</string></map>", authPrefs.readText())
        assertFalse(staleCodeCache.exists())
        assertFalse(staleOat.exists())
        assertFalse(staleSig.exists())
        assertFalse(File(layout.nativeLibDir(1, "com.demo.chat"), "libold.so").exists())
        assertTrue(File(layout.nativeLibDir(1, "com.demo.chat"), "libnew.so").isFile)
    }

    @Test
    fun `failed upgrade preserves existing installed apk and user data untouched`() = runTest {
        val layout = SandboxPathLayout(tempDir.resolve("sandbox_fail").toString())
        val v1Apk =
            createFakeApk(tempDir.resolve("good_v1.apk").toFile(), mapOf("lib/arm64-v8a/libgood.so" to fakeElf()))
        // APK with only 32-bit armeabi-v7a native library triggers CODE_ABI_UNSUPPORTED failure.
        val badV2Apk = createFakeApk(
            tempDir.resolve("bad_v2.apk").toFile(),
            mapOf(
                "lib/armeabi-v7a/lib32only.so" to
                    byteArrayOf(0x7F, 'E'.code.toByte(), 'L'.code.toByte(), 'F'.code.toByte()),
            ),
        )
        val parser = mapOfParser(
            v1Apk.absolutePath to recordFor("com.demo.bank", "1.0.0", 10L, v1Apk.absolutePath),
            badV2Apk.absolutePath to recordFor("com.demo.bank", "2.0.0", 20L, badV2Apk.absolutePath),
        )
        val installer = SandboxPackageInstaller(layout, parser, NativeLibExtractor())
        val store = VirtualPackageStore()
        val persistence = InMemorySandboxPersistenceAdapter()
        val inspector = SandboxApkPreviewInspector(installer, store, persistence)

        assertInstanceOf(AppResult.Success::class.java, inspector.installOrUpdate(v1Apk.absolutePath, userId = 0))
        val userDb = File(layout.dataDir(0, "com.demo.bank"), "databases/wallet.db").apply {
            parentFile?.mkdirs()
            writeText("important-user-data")
        }

        val failedUpgrade = inspector.installOrUpdate(badV2Apk.absolutePath, userId = 0)
        assertInstanceOf(AppResult.Failure::class.java, failedUpgrade)
        assertEquals(NativeLibExtractor.CODE_ABI_UNSUPPORTED, (failedUpgrade as AppResult.Failure).error.code)

        // Existing user data, v1 base.apk, and v1 libgood.so MUST still be completely intact!
        assertTrue(userDb.isFile)
        assertEquals("important-user-data", userDb.readText())
        assertTrue(File(layout.baseApkPath(0, "com.demo.bank")).isFile)
        assertTrue(File(layout.nativeLibDir(0, "com.demo.bank"), "libgood.so").isFile)
    }

    @Test
    fun `inspect detects update, downgrade, and signature match or mismatch`() = runTest {
        val layout = SandboxPathLayout(tempDir.resolve("sandbox_preview").toString())
        val v2Apk = createFakeApk(tempDir.resolve("p_v2.apk").toFile(), mapOf("classes.dex" to byteArrayOf(1, 2, 3)))
        val v1Apk = createFakeApk(tempDir.resolve("p_v1.apk").toFile(), mapOf("classes.dex" to byteArrayOf(4, 5, 6)))
        val parser = mapOfParser(
            v2Apk.absolutePath to recordFor("com.demo.app", "2.0.0", 200L, v2Apk.absolutePath),
            v1Apk.absolutePath to recordFor("com.demo.app", "1.0.0", 100L, v1Apk.absolutePath),
        )
        val installer = SandboxPackageInstaller(layout, parser, NativeLibExtractor())
        val store = VirtualPackageStore()
        val persistence = InMemorySandboxPersistenceAdapter()
        val sigMap = mutableMapOf<String, PackageSignatureSnapshot>()
        val inspector = SandboxApkPreviewInspector(
            packageInstaller = installer,
            packageStore = store,
            persistence = persistence,
            signatureExtractor = { file, _, _ -> sigMap[file.absolutePath] },
        )

        // Before install: NOT_APPLICABLE, isUpdate = false.
        val freshPreview = (inspector.inspect(v2Apk.absolutePath, userId = 0) as AppResult.Success).data
        assertFalse(freshPreview.isUpdate)
        assertFalse(freshPreview.isDowngrade)
        assertEquals(ApkSignatureStatus.NOT_APPLICABLE, freshPreview.signatureStatus)

        // Install v2.0.0.
        inspector.installOrUpdate(v2Apk.absolutePath, userId = 0)
        val installedBasePath = File(layout.baseApkPath(0, "com.demo.app")).absolutePath
        sigMap[installedBasePath] = PackageSignatureSnapshot("com.demo.app", 200L, listOf("CERT_A"))
        sigMap[v1Apk.absolutePath] = PackageSignatureSnapshot("com.demo.app", 100L, listOf("CERT_B"))

        // Inspect v1.0.0 with mismatched cert -> isUpdate = true, isDowngrade = true, MISMATCHED.
        val downgradePreview = (inspector.inspect(v1Apk.absolutePath, userId = 0) as AppResult.Success).data
        assertTrue(downgradePreview.isUpdate)
        assertTrue(downgradePreview.isDowngrade)
        assertEquals("2.0.0", downgradePreview.installedVersionName)
        assertEquals(ApkSignatureStatus.MISMATCHED, downgradePreview.signatureStatus)

        // Matching cert -> MATCHED.
        sigMap[v1Apk.absolutePath] = PackageSignatureSnapshot("com.demo.app", 100L, listOf("CERT_A"))
        val matchedPreview = (inspector.inspect(v1Apk.absolutePath, userId = 0) as AppResult.Success).data
        assertEquals(ApkSignatureStatus.MATCHED, matchedPreview.signatureStatus)
    }

    private fun mapOfParser(vararg entries: Pair<String, VirtualPackageRecord>): ApkPackageParser {
        val records = entries.toMap()
        return object : ApkPackageParser {
            override fun parseArchive(
                apkPath: String,
                splitApkPaths: List<String>,
                userId: Int,
            ): AppResult<VirtualPackageRecord> = records[apkPath]
                ?.let { AppResult.Success(it.copy(userId = userId, splitApkPaths = splitApkPaths)) }
                ?: AppResult.Failure(
                    EngineError.Package(packageName = apkPath, code = "TEST_MISSING", message = "Unknown APK"),
                )
        }
    }

    private fun recordFor(pkg: String, versionName: String, versionCode: Long, path: String) = VirtualPackageRecord(
        packageName = pkg,
        label = "Demo App",
        versionName = versionName,
        versionCode = versionCode,
        userId = VirtualApp.DEFAULT_USER_ID,
        baseApkPath = path,
        nativeLibDir = "",
    )

    private fun createFakeApk(file: File, entries: Map<String, ByteArray>): File {
        ZipOutputStream(file.outputStream()).use { zos ->
            entries.forEach { (name, bytes) ->
                zos.putNextEntry(ZipEntry(name))
                zos.write(bytes)
                zos.closeEntry()
            }
        }
        return file
    }

    private fun fakeElf(): ByteArray {
        val bytes = ByteArray(128)
        bytes[0] = 0x7F
        bytes[1] = 'E'.code.toByte()
        bytes[2] = 'L'.code.toByte()
        bytes[3] = 'F'.code.toByte()
        bytes[4] = 2 // ELFCLASS64
        bytes[5] = 1 // ELFDATA2LSB
        val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        buf.putShort(18, 183.toShort()) // EM_AARCH64
        buf.putLong(32, 64L) // e_phoff
        buf.putShort(54, 56.toShort()) // e_phentsize
        buf.putShort(56, 1.toShort()) // e_phnum
        buf.putInt(64, 1) // PT_LOAD
        buf.putLong(64 + 48, 16_384L) // p_align = 16KB
        return bytes
    }
}
