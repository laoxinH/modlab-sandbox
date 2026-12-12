package com.modlab.sample.guest

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

class GuestProbeTest {
    @Test
    fun `default banner reports unhooked guest state`() {
        assertEquals("UNHOOKED_GUEST_OK", GuestProbe.getStatusBanner())
    }

    @Test
    fun `filesDir self test writes and verifies probe payload`(@TempDir tempDir: File) {
        val result = GuestProbe.runFilesDirSelfTest(tempDir)
        assertTrue(result.startsWith("OK ("), "Expected OK prefix but got: $result")
        assertTrue(File(tempDir, "modlab_io_probe.txt").isFile)
    }
}
