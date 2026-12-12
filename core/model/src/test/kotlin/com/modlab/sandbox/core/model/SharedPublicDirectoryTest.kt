package com.modlab.sandbox.core.model

import com.modlab.sandbox.core.model.SharedPublicDirectory.Companion.toAllExemptPrefixes
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class SharedPublicDirectoryTest {
    @Test
    fun `toExemptPrefixes covers primary storage aliases for default user`() {
        val prefixes = SharedPublicDirectory.DOWNLOAD.toExemptPrefixes(userId = 0)
        assertEquals(
            setOf(
                "/sdcard/Download",
                "/storage/emulated/0/Download",
                "/storage/self/primary/Download",
            ),
            prefixes,
        )
    }

    @Test
    fun `toExemptPrefixes adds user specific emulated path when userId is positive`() {
        val prefixes = setOf(SharedPublicDirectory.DCIM, SharedPublicDirectory.DOCUMENTS)
            .toAllExemptPrefixes(userId = 2)
        assertTrue("/sdcard/DCIM" in prefixes)
        assertTrue("/storage/emulated/0/DCIM" in prefixes)
        assertTrue("/storage/emulated/2/DCIM" in prefixes)
        assertTrue("/storage/emulated/2/Documents" in prefixes)
        assertFalse(prefixes.any { it.contains("Android/data") })
    }

    @Test
    fun `VirtualApp computes isClone and instanceKey accurately`() {
        val primary = VirtualApp("com.demo", "Demo", "1.0", 1L, userId = 0)
        val clone = VirtualApp("com.demo", "Demo", "1.0", 1L, userId = 2, displayAlias = "Work")
        assertFalse(primary.isClone)
        assertEquals("com.demo:0", primary.instanceKey)
        assertTrue(clone.isClone)
        assertEquals("com.demo:2", clone.instanceKey)
        assertEquals("Work", clone.displayAlias)
    }
}
