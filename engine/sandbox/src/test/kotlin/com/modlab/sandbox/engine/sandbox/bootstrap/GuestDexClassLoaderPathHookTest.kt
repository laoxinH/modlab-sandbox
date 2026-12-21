package com.modlab.sandbox.engine.sandbox.bootstrap

import com.modlab.sandbox.engine.sandbox.path.SandboxPathLayout
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.nio.ByteBuffer

class GuestDexClassLoaderPathHookTest {
    private val layout = SandboxPathLayout("/sandbox/root")
    private val translator = GuestLinkerLibraryPathTranslator("com.demo.app", 0, layout)
    private val realData = "/sandbox/root/users/0/data/com.demo.app"
    private val realDeData = "/sandbox/root/users/0/data_de/com.demo.app"
    private val realCache = "/sandbox/root/users/0/cache/com.demo.app"
    private val realExternal = "/sandbox/root/users/0/external/Android/data/com.demo.app"

    @Test
    fun `translates guest data and de-data library paths`() {
        assertEquals(
            "$realData/files/pangle/lib",
            translator.translate("/data/user/0/com.demo.app/files/pangle/lib"),
        )
        assertEquals(
            "$realData/files/pangle/lib",
            translator.translate("/data/data/com.demo.app/files/pangle/lib"),
        )
        assertEquals(
            "$realDeData/files/pangle/lib",
            translator.translate("/data/user_de/0/com.demo.app/files/pangle/lib"),
        )
    }

    @Test
    fun `translates cache before data prefix`() {
        assertEquals(
            "$realCache/pangle/lib",
            translator.translate("/data/user/0/com.demo.app/cache/pangle/lib"),
        )
        assertEquals(
            realCache,
            translator.translate("/data/data/com.demo.app/cache"),
        )
    }

    @Test
    fun `translates emulated and sdcard external library paths`() {
        assertEquals(
            "$realExternal/files/pangle/lib",
            translator.translate("/storage/emulated/0/Android/data/com.demo.app/files/pangle/lib"),
        )
        assertEquals(
            "$realExternal/files/pangle/lib",
            translator.translate("/sdcard/Android/data/com.demo.app/files/pangle/lib"),
        )
    }

    @Test
    fun `preserves unrelated paths and colon separated segments`() {
        assertEquals(
            "/system/lib64:$realData/files/pangle/lib",
            translator.translate("/system/lib64:/data/user/0/com.demo.app/files/pangle/lib"),
        )
        assertEquals("/vendor/lib64", translator.translate("/vendor/lib64"))
        assertNull(translator.translate(null))
        assertEquals("", translator.translate(""))
    }

    @Test
    fun `detects downloaded plugin libraries in guest data and cache dirs`(@TempDir tempDir: File) {
        val pluginLibDir = File(tempDir, "users/0/data/com.demo.app/files/pangle/lib").apply { mkdirs() }
        File(pluginLibDir, "libv_repair.so").writeText("elf")
        assertTrue(
            GuestDexClassLoaderPathHook.hasExternalLibraries(
                sandboxRoot = tempDir.absolutePath,
                packageName = "com.demo.app",
                userId = 0,
            ),
        )

        val cacheLibDir = File(tempDir, "users/0/cache/com.demo.app/pangle/lib").apply { mkdirs() }
        File(cacheLibDir, "libttmplayer.so").writeText("elf")
        assertTrue(
            GuestDexClassLoaderPathHook.hasExternalLibraries(
                sandboxRoot = tempDir.absolutePath,
                packageName = "com.demo.app",
                userId = 0,
            ),
        )
    }

    @Test
    fun `returns false when the guest data dirs contain no native libraries`(@TempDir tempDir: File) {
        File(tempDir, "users/0/data/com.demo.app/files").mkdirs()
        assertFalse(
            GuestDexClassLoaderPathHook.hasExternalLibraries(
                sandboxRoot = tempDir.absolutePath,
                packageName = "com.demo.app",
                userId = 0,
            ),
        )
    }

    @Test
    fun `translates the dex path only for on-disk classloaders`() {
        assertEquals(
            0,
            GuestDexClassLoaderPathHook.resolveDexPathIndex(
                arrayOf(String::class.java, String::class.java, String::class.java, ClassLoader::class.java),
            ),
        )
        assertEquals(
            0,
            GuestDexClassLoaderPathHook.resolveDexPathIndex(
                arrayOf(String::class.java, String::class.java, ClassLoader::class.java),
            ),
        )
        assertEquals(
            -1,
            GuestDexClassLoaderPathHook.resolveDexPathIndex(
                arrayOf(ByteBuffer::class.java, String::class.java, ClassLoader::class.java),
            ),
        )
    }

    @Test
    fun `only the string immediately before the classloader parameter is treated as library path`() {
        assertEquals(
            2,
            GuestDexClassLoaderPathHook.resolveLibrarySearchPathIndex(
                arrayOf(String::class.java, String::class.java, String::class.java, ClassLoader::class.java),
            ),
        )
        assertEquals(
            1,
            GuestDexClassLoaderPathHook.resolveLibrarySearchPathIndex(
                arrayOf(String::class.java, String::class.java, ClassLoader::class.java),
            ),
        )
        assertEquals(
            1,
            GuestDexClassLoaderPathHook.resolveLibrarySearchPathIndex(
                arrayOf(ByteBuffer::class.java, String::class.java, ClassLoader::class.java),
            ),
        )
        assertEquals(
            -1,
            GuestDexClassLoaderPathHook.resolveLibrarySearchPathIndex(
                arrayOf(String::class.java, ClassLoader::class.java),
            ),
        )
    }
}
