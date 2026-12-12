package com.modlab.sandbox.shortcut

import com.modlab.sandbox.core.model.VirtualApp
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class SandboxShortcutPinHelperTest {
    @Test
    fun `buildShortcutId encodes packageName and userId deterministically`() {
        assertEquals(
            "modlab_sandbox_com.example.app_u0",
            SandboxShortcutPinHelper.buildShortcutId("com.example.app", VirtualApp.DEFAULT_USER_ID),
        )
        assertEquals(
            "modlab_sandbox_com.example.app_u2",
            SandboxShortcutPinHelper.buildShortcutId("com.example.app", 2),
        )
    }

    @Test
    fun `formatShortcutLabel returns base label for primary instance without alias`() {
        val label = SandboxShortcutPinHelper.formatShortcutLabel(
            label = "Bilibili",
            displayAlias = null,
            userId = VirtualApp.DEFAULT_USER_ID,
            fallbackPackage = "tv.danmaku.bili",
        )
        assertEquals("Bilibili", label)
    }

    @Test
    fun `formatShortcutLabel appends trimmed displayAlias when provided`() {
        val primaryWithAlias = SandboxShortcutPinHelper.formatShortcutLabel(
            label = "Bilibili",
            displayAlias = "  小号  ",
            userId = VirtualApp.DEFAULT_USER_ID,
            fallbackPackage = "tv.danmaku.bili",
        )
        val cloneWithAlias = SandboxShortcutPinHelper.formatShortcutLabel(
            label = "Bilibili",
            displayAlias = "工作号",
            userId = 2,
            fallbackPackage = "tv.danmaku.bili",
        )
        assertEquals("Bilibili (小号)", primaryWithAlias)
        assertEquals("Bilibili (工作号)", cloneWithAlias)
    }

    @Test
    fun `formatShortcutLabel appends clone userId suffix when alias is missing or blank`() {
        val cloneNoAlias = SandboxShortcutPinHelper.formatShortcutLabel(
            label = "WeChat",
            displayAlias = "   ",
            userId = 3,
            fallbackPackage = "com.tencent.mm",
        )
        assertEquals("WeChat (分身 3)", cloneNoAlias)
    }

    @Test
    fun `formatShortcutLabel falls back to packageName when label is blank`() {
        val primaryFallback = SandboxShortcutPinHelper.formatShortcutLabel(
            label = "  ",
            displayAlias = null,
            userId = VirtualApp.DEFAULT_USER_ID,
            fallbackPackage = "com.modlab.guestdemo",
        )
        val cloneFallback = SandboxShortcutPinHelper.formatShortcutLabel(
            label = "",
            displayAlias = null,
            userId = 1,
            fallbackPackage = "com.modlab.guestdemo",
        )
        assertEquals("com.modlab.guestdemo", primaryFallback)
        assertEquals("com.modlab.guestdemo (分身 1)", cloneFallback)
    }
}
