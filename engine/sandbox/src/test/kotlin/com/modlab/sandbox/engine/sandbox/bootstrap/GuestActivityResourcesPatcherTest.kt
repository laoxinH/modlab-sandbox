package com.modlab.sandbox.engine.sandbox.bootstrap

import android.app.Activity
import android.content.pm.ApplicationInfo
import android.content.res.Resources
import com.modlab.sandbox.core.common.reflection.HiddenApiReflector
import io.mockk.every
import io.mockk.mockk
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class GuestActivityResourcesPatcherTest {
    @Test
    fun `resolveThemePackage returns resource package for guest theme id`() {
        val resources = mockk<Resources>()
        every { resources.getResourcePackageName(0x7f120b4c) } returns "tv.danmaku.bili"
        assertEquals("tv.danmaku.bili", GuestActivityResourcesPatcher.resolveThemePackage(resources, 0x7f120b4c))
    }

    @Test
    fun `resolveThemePackage tolerates zero id and missing resource`() {
        assertNull(GuestActivityResourcesPatcher.resolveThemePackage(null, 0x7f120b4c))
        assertNull(GuestActivityResourcesPatcher.resolveThemePackage(mockk(), 0))
        val resources = mockk<Resources>()
        every { resources.getResourcePackageName(0x7f120b4c) } throws Resources.NotFoundException()
        assertNull(GuestActivityResourcesPatcher.resolveThemePackage(resources, 0x7f120b4c))
    }

    @Test
    fun `readThemeResourceId falls back to ActivityInfo theme when hidden field is unavailable`() {
        val appInfo = ApplicationInfo().apply { theme = 0x7f120b4c }
        val activity = mockk<Activity>()
        every { activity.applicationInfo } returns appInfo
        assertEquals(
            0x7f120b4c,
            GuestActivityResourcesPatcher.readThemeResourceId(activity, HiddenApiReflector()),
        )
    }
}
