package com.modlab.sandbox.engine.xposed

import android.content.SharedPreferences
import android.content.pm.ApplicationInfo
import io.mockk.mockk
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.io.FileNotFoundException
import java.nio.file.Path

class ModuleRemotePreferencesTest {
    @TempDir
    lateinit var tempDir: Path

    @Test
    fun `ModuleRemotePreferences persists all value types across disk reload and notifies listeners`() {
        val prefsFile = tempDir.resolve("prefs/settings.prefs").toFile()
        val prefs = ModuleRemotePreferences(prefsFile)
        val changedKeys = mutableListOf<String?>()
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key -> changedKeys += key }
        prefs.registerOnSharedPreferenceChangeListener(listener)

        val committed = prefs.edit()
            .putBoolean("enabled", true)
            .putInt("retryCount", 3)
            .putLong("timestamp", 1234567890123L)
            .putFloat("ratio", 0.75f)
            .putString("token", "hello:world=123")
            .putStringSet("scopes", mutableSetOf("a.pkg", "b.pkg"))
            .commit()

        assertTrue(committed)
        assertTrue(changedKeys.containsAll(listOf("enabled", "retryCount", "timestamp", "ratio", "token", "scopes")))

        val reloaded = ModuleRemotePreferences(prefsFile)
        assertTrue(reloaded.getBoolean("enabled", false))
        assertEquals(3, reloaded.getInt("retryCount", 0))
        assertEquals(1234567890123L, reloaded.getLong("timestamp", 0L))
        assertEquals(0.75f, reloaded.getFloat("ratio", 0f))
        assertEquals("hello:world=123", reloaded.getString("token", null))
        assertEquals(setOf("a.pkg", "b.pkg"), reloaded.getStringSet("scopes", null))

        reloaded.edit().remove("token").commit()
        assertFalse(ModuleRemotePreferences(prefsFile).contains("token"))
    }

    @Test
    fun `ModuleRemoteStorage lists files and blocks path traversal names`() {
        val root = tempDir.resolve("mod_storage").toFile()
        val filesDir = File(root, "remote_files").apply { mkdirs() }
        File(filesDir, "b.json").writeText("{}")
        File(filesDir, "a.txt").writeText("ok")

        val storage = ModuleRemoteStorage(root)
        assertEquals(listOf("a.txt", "b.json"), storage.listFiles().toList())

        assertThrows(FileNotFoundException::class.java) {
            storage.resolveSafeRemoteFile("../escape.txt")
        }
        assertThrows(FileNotFoundException::class.java) {
            storage.resolveSafeRemoteFile("sub/file.txt")
        }
    }

    @Test
    fun `DefaultModuleClassLoaderFactory appends apk arm64 lib path and deduplicates`() {
        val libPath = DefaultModuleClassLoaderFactory.buildLibrarySearchPath(
            apkPath = "/data/app/mod/base.apk",
            extraSearchPath = "/data/app/mod/lib/arm64${File.pathSeparator}/data/app/mod/base.apk!/lib/arm64-v8a",
        )
        assertEquals(
            "/data/app/mod/lib/arm64${File.pathSeparator}/data/app/mod/base.apk!/lib/arm64-v8a",
            libPath,
        )
    }

    @Test
    fun `ModLabXposedInterface getRemotePreferences returns usable SharedPreferences without throwing`() {
        val backend = mockk<ArtHookBackend>(relaxed = true)
        val dispatcher = XposedChainDispatcher(backend)
        val xposedInterface = ModLabXposedInterface(
            modulePackage = "com.example.mod",
            moduleAppInfo = ApplicationInfo(),
            dispatcher = dispatcher,
            backend = backend,
        )

        val prefs = xposedInterface.getRemotePreferences("main_config")
        assertNotNull(prefs)
        prefs.edit().putBoolean("flag", true).apply()
        assertTrue(prefs.getBoolean("flag", false))
        assertEquals(emptyList<String>(), xposedInterface.listRemoteFiles().toList())
    }

    @Test
    fun `ModuleApiFilterClassLoader exposes libxposed api and hides host classes`() {
        val filterLoader = ModuleApiFilterClassLoader(
            apiParent = io.github.libxposed.api.XposedModuleInterface::class.java.classLoader!!,
        )
        assertEquals(
            io.github.libxposed.api.XposedModuleInterface::class.java,
            filterLoader.loadClass("io.github.libxposed.api.XposedModuleInterface"),
        )
        assertEquals(String::class.java, filterLoader.loadClass("java.lang.String"))
        assertThrows(ClassNotFoundException::class.java) {
            filterLoader.loadClass(ModuleRemotePreferences::class.java.name)
        }
    }

    @Test
    fun `ModuleRemotePreferences reloads same-length same-timestamp atomic updates across instances`(
        @TempDir tempDir: File,
    ) {
        val backingFile = File(tempDir, "shared_config.prefs")
        val writer = ModuleRemotePreferences(backingFile)
        val reader = ModuleRemotePreferences(backingFile)

        writer.edit().putString("token", "AAAA").putLong("gen", 1001L).commit()
        assertEquals("AAAA", reader.getString("token", null))
        assertEquals(1001L, reader.getLong("gen", 0L))

        // Overwrite with identical byte length ("BBBB" + 1002L) immediately within the same tick.
        writer.edit().putString("token", "BBBB").putLong("gen", 1002L).commit()
        assertEquals("BBBB", reader.getString("token", null))
        assertEquals(1002L, reader.getLong("gen", 0L))
    }
}
