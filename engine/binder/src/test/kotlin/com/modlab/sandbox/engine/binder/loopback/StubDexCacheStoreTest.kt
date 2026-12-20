package com.modlab.sandbox.engine.binder.loopback

import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

class StubDexCacheStoreTest {
    @Test
    fun `persistReadOnlyDex writes read-only file and reuses identical content hash`(@TempDir tempDir: File) {
        val dexBytes = byteArrayOf(0x64, 0x65, 0x78, 0x0a, 0x30, 0x33, 0x35, 0x00, 1, 2, 3, 4)

        val first = StubDexCacheStore.persistReadOnlyDex(tempDir, apiLevel = 37, dexBytes = dexBytes)
        assertTrue(first.isFile)
        assertTrue(first.name.startsWith("b_37_"))
        assertTrue(first.name.endsWith(".dex"))
        assertFalse(first.canWrite(), "Persisted DEX must be read-only for Android 14+ DCL")
        assertArrayEquals(dexBytes, first.readBytes())

        val firstMtime = first.lastModified()
        val second = StubDexCacheStore.persistReadOnlyDex(tempDir, apiLevel = 37, dexBytes = dexBytes)
        assertEquals(first.absolutePath, second.absolutePath)
        assertEquals(firstMtime, second.lastModified())
        assertEquals(1, tempDir.listFiles()?.size ?: 0)
    }

    @Test
    fun `BinderLoopbackInstaller filters native HAL names and merges fallback secondary services`() {
        val listed = listOf(
            "SurfaceFlinger",
            "android.hardware.power.IPower/default",
            "vendor.qti.hardware.perf",
            "media.audio_flinger",
            "custom_oem_manager",
            "backup",
            "clipboard",
        )

        val candidates = BinderLoopbackInstaller.collectCandidateSecondaryNames(listed)
        assertTrue("custom_oem_manager" in candidates)
        assertTrue("backup" in candidates)
        assertTrue("imms" in candidates)
        assertTrue("iphonesubinfo" in candidates)
        assertTrue("isub" in candidates)
        assertTrue("restrictions" in candidates)
        assertFalse("SurfaceFlinger" in candidates)
        assertFalse("android.hardware.power.IPower/default" in candidates)
        assertFalse("vendor.qti.hardware.perf" in candidates)
        assertFalse("media.audio_flinger" in candidates)

        assertTrue(BinderLoopbackInstaller.isDescriptorDenied("android.hardware.camera.ICameraService"))
        assertTrue(BinderLoopbackInstaller.isDescriptorDenied("android.gui.ISurfaceComposer"))
        assertTrue(BinderLoopbackInstaller.isDescriptorDenied("android.os.IThermalService"))
        assertFalse(BinderLoopbackInstaller.isDescriptorDenied("android.app.backup.IBackupManager"))
        assertFalse(BinderLoopbackInstaller.isDescriptorDenied("com.oem.ICustomService"))
    }
}
