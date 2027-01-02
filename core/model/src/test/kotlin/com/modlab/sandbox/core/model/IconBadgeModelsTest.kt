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
    fun `IconBadgeStyle fromStoredName parses known values and falls back to HEX_MONOGRAM`() {
        assertEquals(IconBadgeStyle.HEX_MONOGRAM, IconBadgeStyle.fromStoredName("HEX_MONOGRAM"))
        assertEquals(IconBadgeStyle.EXPRESSIVE_SHIELD, IconBadgeStyle.fromStoredName("EXPRESSIVE_SHIELD"))
        assertEquals(IconBadgeStyle.TONAL_LAYERS, IconBadgeStyle.fromStoredName("TONAL_LAYERS"))
        assertEquals(IconBadgeStyle.HEX_MONOGRAM, IconBadgeStyle.fromStoredName("LEGACY"))
        assertEquals(IconBadgeStyle.HEX_MONOGRAM, IconBadgeStyle.fromStoredName(null))
        assertEquals("六角 M", IconBadgeStyle.HEX_MONOGRAM.displayName)
        assertEquals("花瓣盾", IconBadgeStyle.EXPRESSIVE_SHIELD.displayName)
        assertEquals("轻色叠影", IconBadgeStyle.TONAL_LAYERS.displayName)
    }

    @Test
    fun `IconBadgePolicy defaults to enabled HEX_MONOGRAM at BOTTOM_END and supports custom overrides`() {
        val defaultPolicy = IconBadgePolicy()
        assertTrue(defaultPolicy.enabled)
        assertEquals(IconBadgePosition.BOTTOM_END, defaultPolicy.position)
        assertEquals(IconBadgeStyle.HEX_MONOGRAM, defaultPolicy.style)

        val customPolicy = defaultPolicy.copy(
            enabled = false,
            position = IconBadgePosition.BOTTOM_START,
            style = IconBadgeStyle.EXPRESSIVE_SHIELD,
        )
        assertFalse(customPolicy.enabled)
        assertEquals(IconBadgePosition.BOTTOM_START, customPolicy.position)
        assertEquals(IconBadgeStyle.EXPRESSIVE_SHIELD, customPolicy.style)
    }

    @Test
    fun `VirtualApp iconPath defaults to null and preserves explicit path`() {
        val withoutIcon = VirtualApp("com.demo", "Demo", "1.0", 1L)
        assertNull(withoutIcon.iconPath)

        val withIcon = withoutIcon.copy(iconPath = "/data/user/0/host/files/icons/com.demo.png")
        assertEquals("/data/user/0/host/files/icons/com.demo.png", withIcon.iconPath)
    }
}
