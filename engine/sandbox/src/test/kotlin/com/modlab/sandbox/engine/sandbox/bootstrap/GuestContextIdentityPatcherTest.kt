package com.modlab.sandbox.engine.sandbox.bootstrap

import android.content.AttributionSource
import io.mockk.mockk
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class GuestContextIdentityPatcherTest {
    @Test
    fun `applyDeviceIdIfSupported skips deviceId on API 34 and applies it on API 35`() {
        val builder = mockk<AttributionSource.Builder>(relaxed = true)
        val source = mockk<AttributionSource>(relaxed = true)
        var copyCount = 0

        val appliedOn34 = GuestContextIdentityPatcher.applyDeviceIdIfSupported(
            builder = builder,
            source = source,
            sdkInt = 34,
        ) { _, _ -> copyCount++ }
        val appliedOn35 = GuestContextIdentityPatcher.applyDeviceIdIfSupported(
            builder = builder,
            source = source,
            sdkInt = 35,
        ) { _, _ -> copyCount++ }

        assertFalse(appliedOn34)
        assertTrue(appliedOn35)
        assertEquals(1, copyCount)
    }

    @Test
    fun `recordActiveGuestActivity updates only when package and class are non-blank`() {
        GuestContextIdentityPatcher.activeGuestActivity = null

        GuestContextIdentityPatcher.recordActiveGuestActivity("", "com.example.MainActivity")
        assertEquals(null, GuestContextIdentityPatcher.activeGuestActivity)

        GuestContextIdentityPatcher.recordActiveGuestActivity("com.example.app", "com.example.MainActivity")
        assertEquals("com.example.app" to "com.example.MainActivity", GuestContextIdentityPatcher.activeGuestActivity)
    }
}
