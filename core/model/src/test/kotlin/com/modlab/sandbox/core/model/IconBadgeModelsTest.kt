package com.modlab.sandbox.core.model

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class IconBadgeModelsTest {
    @Test
    fun `IconBadgePosition fromStoredName parses known values and falls back to BOTTOM_END`() {
        assertEquals(IconBadgePosition.BOTTOM_END, IconBadgePosition.fromStoredName("BOTTOM_END"))
        assertEquals(IconBadgePosition.BOTTOM_START, IconBadgePosition.fromStoredName("BOTTOM_START"))
        assertEquals(IconBadgePosition.BOTTOM_END, IconBadgePosition.fromStoredName("UNKNOWN"))
        assertEquals(IconBadgePosition.BOTTOM_END, IconBadgePosition.fromStoredName(""))
        assertEquals(IconBadgePosition.BOTTOM_END, IconBadgePosition.fromStoredName(null))
    }

    @Test
    fun `IconBadgePosition exposes localized Chinese display names`() {
        assertEquals("右下角", IconBadgePosition.BOTTOM_END.displayName)
        assertEquals("左下角", IconBadgePosition.BOTTOM_START.displayName)
    }

    @Test
    fun `IconBadgePolicy defaults to enabled at BOTTOM_END and supports custom overrides`() {
        val defaultPolicy = IconBadgePolicy()
        assertTrue(defaultPolicy.enabled)
        assertEquals(IconBadgePosition.BOTTOM_END, defaultPolicy.position)

        val customPolicy = defaultPolicy.copy(enabled = false, position = IconBadgePosition.BOTTOM_START)
        assertFalse(customPolicy.enabled)
        assertEquals(IconBadgePosition.BOTTOM_START, customPolicy.position)
    }

    @Test
    fun `VirtualApp iconPath defaults to null and preserves explicit path`() {
        val withoutIcon = VirtualApp("com.demo", "Demo", "1.0", 1L)
        assertNull(withoutIcon.iconPath)

        val withIcon = withoutIcon.copy(iconPath = "/data/user/0/host/files/icons/com.demo.png")
        assertEquals("/data/user/0/host/files/icons/com.demo.png", withIcon.iconPath)
    }
}
