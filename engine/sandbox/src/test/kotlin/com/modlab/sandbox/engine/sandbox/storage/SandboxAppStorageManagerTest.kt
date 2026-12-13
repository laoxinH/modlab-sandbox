package com.modlab.sandbox.engine.sandbox.storage

import com.modlab.sandbox.core.error.AppResult
import com.modlab.sandbox.engine.sandbox.path.SandboxPathLayout
import com.modlab.sandbox.engine.sandbox.path.externalCacheDir
import com.modlab.sandbox.engine.sandbox.path.externalFilesDir
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

class SandboxAppStorageManagerTest {
    @TempDir
    lateinit var tempDir: File

    private fun writeSizedFile(file: File, sizeBytes: Int): File = file.apply {
        parentFile?.mkdirs()
        writeBytes(ByteArray(sizeBytes))
    }

    @Test
    fun `inspects storage breakdown and clears cache without disturbing private data or APK`() {
        val layout = SandboxPathLayout(tempDir.absolutePath)
        val pkg = "com.example.storage"
        val userId = 0

        val baseApk = writeSizedFile(File(layout.baseApkPath(userId, pkg)), 1024)
        val privateDb = writeSizedFile(File(layout.dataDir(userId, pkg), "databases/main.db"), 300)
        val dePrefs = writeSizedFile(File(layout.deDataDir(userId, pkg), "prefs.xml"), 100)
        val internalCache = writeSizedFile(File(layout.dataDir(userId, pkg), "cache/img.tmp"), 500)
        val codeCache = writeSizedFile(File(layout.dataDir(userId, pkg), "code_cache/shader.bin"), 200)
        val externalFile = writeSizedFile(File(layout.externalFilesDir(userId, pkg), "doc.txt"), 400)
        val externalCache = writeSizedFile(File(layout.externalCacheDir(userId, pkg), "thumb.jpg"), 600)

        val manager = SandboxAppStorageManager(layout)
        val initial = (manager.inspectStorage(pkg, userId) as AppResult.Success).data
        assertEquals(800L, initial.dataBytes)
        assertEquals(1300L, initial.cacheBytes)
        assertEquals(1000L, initial.externalBytes)
        assertEquals(2100L, initial.totalBytes)

        val afterCacheClear = (manager.clearCache(pkg, userId) as AppResult.Success).data
        assertEquals(800L, afterCacheClear.dataBytes)
        assertEquals(0L, afterCacheClear.cacheBytes)
        assertEquals(400L, afterCacheClear.externalBytes)
        assertEquals(800L, afterCacheClear.totalBytes)
        assertTrue(baseApk.exists() && privateDb.exists() && dePrefs.exists() && externalFile.exists())
        assertFalse(internalCache.exists() || codeCache.exists() || externalCache.exists())
    }

    @Test
    fun `clears all isolated data while preserving staged APK and native libs and re-provisioning base dirs`() {
        val layout = SandboxPathLayout(tempDir.absolutePath)
        val pkg = "com.example.clear"
        val userId = 1

        val baseApk = File(layout.baseApkPath(userId, pkg)).apply {
            parentFile?.mkdirs()
            writeBytes(ByteArray(512))
        }
        val nativeLib = File(layout.nativeLibDir(userId, pkg), "libdemo.so").apply {
            parentFile?.mkdirs()
            writeBytes(ByteArray(256))
        }
        File(layout.dataDir(userId, pkg), "files/session.json").apply {
            parentFile?.mkdirs()
            writeText("""{"token":"secret"}""")
        }
        File(layout.externalFilesDir(userId, pkg), "download.bin").apply {
            parentFile?.mkdirs()
            writeBytes(ByteArray(900))
        }

        val manager = SandboxAppStorageManager(layout)
        val afterDataClear = (manager.clearData(pkg, userId) as AppResult.Success).data
        assertEquals(0L, afterDataClear.dataBytes)
        assertEquals(0L, afterDataClear.cacheBytes)
        assertEquals(0L, afterDataClear.externalBytes)
        assertEquals(0L, afterDataClear.totalBytes)
        assertTrue(baseApk.exists())
        assertTrue(nativeLib.exists())
        assertTrue(File(layout.dataDir(userId, pkg)).isDirectory)
        assertTrue(File(layout.externalFilesDir(userId, pkg)).isDirectory)
        assertTrue(File(layout.externalCacheDir(userId, pkg)).isDirectory)
    }
}
