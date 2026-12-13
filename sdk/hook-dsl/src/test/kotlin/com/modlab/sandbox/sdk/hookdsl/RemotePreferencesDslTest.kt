package com.modlab.sandbox.sdk.hookdsl

import android.content.SharedPreferences
import io.github.libxposed.api.XposedInterface
import io.mockk.every
import io.mockk.mockk
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class RemotePreferencesDslTest {
    @Test
    fun `reads typed values from libxposed remote preferences`() {
        val prefs = mockk<SharedPreferences> {
            every { getBoolean("enabled", false) } returns true
            every { getString("banner", null) } returns "  CUSTOM_BANNER  "
            every { getInt("retries", 0) } returns 5
            every { getLong("updatedAt", 0L) } returns 123456789L
            every { getFloat("scale", 1f) } returns 1.5f
            every { getStringSet("tags", emptySet()) } returns setOf("alpha", "beta")
        }
        val xposed = mockk<XposedInterface> {
            every { getRemotePreferences("demo_prefs") } returns prefs
        }

        assertTrue(xposed.remoteBoolean("demo_prefs", "enabled"))
        assertEquals("  CUSTOM_BANNER  ", xposed.remoteString("demo_prefs", "banner"))
        assertEquals("CUSTOM_BANNER", xposed.remoteNonBlankString("demo_prefs", "banner", "DEFAULT"))
        assertEquals(5, xposed.remoteInt("demo_prefs", "retries"))
        assertEquals(123456789L, xposed.remoteLong("demo_prefs", "updatedAt"))
        assertEquals(1.5f, xposed.remoteFloat("demo_prefs", "scale", 1f))
        assertEquals(setOf("alpha", "beta"), xposed.remoteStringSet("demo_prefs", "tags"))
    }

    @Test
    fun `falls back cleanly to default values when group is blank or framework throws`() {
        val xposed = mockk<XposedInterface> {
            every { getRemotePreferences("broken") } throws IllegalStateException("remote storage offline")
        }

        assertNull(xposed.remotePrefsOrNull("   "))
        assertEquals(false, xposed.remoteBoolean("broken", "enabled", defaultValue = false))
        assertEquals("FALLBACK", xposed.remoteNonBlankString("broken", "banner", defaultValue = "FALLBACK"))
        assertEquals(42, xposed.remoteInt("broken", "count", defaultValue = 42))
        assertEquals(setOf("x"), xposed.remoteStringSet("broken", "set", defaultValue = setOf("x")))
    }
}
