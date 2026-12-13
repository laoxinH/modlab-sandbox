package com.modlab.sample.xposedmodule

import android.util.Log
import io.github.libxposed.api.XposedInterface
import io.github.libxposed.api.XposedModuleInterface
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class DemoHookModuleTest {
    @Test
    fun `module metadata constants target guest demo and libxposed 102 banner`() {
        assertEquals("com.modlab.sample.guest", DemoHookModule.TARGET_PACKAGE)
        assertEquals("com.modlab.sample.guest.GuestProbe", DemoHookModule.TARGET_CLASS)
        assertEquals("getStatusBanner", DemoHookModule.TARGET_METHOD)
        assertEquals("HOOKED_BY_MODLAB_LSPLANT_102", DemoHookModule.HOOKED_BANNER)
        assertEquals(
            "Hooked GuestProbe.getStatusBanner -> HOOKED_BY_MODLAB_LSPLANT_102",
            DemoHookModule.HOOKED_LOG_MESSAGE,
        )
        assertEquals("ModLabXposedDemo", DemoHookModule.TAG)
    }

    @Test
    fun `onPackageReady ignores unrelated packages`() {
        val xposed = mockk<XposedInterface>(relaxed = true)
        val module = DemoHookModule()
        module.attachFramework(xposed) {}
        val param = mockk<XposedModuleInterface.PackageReadyParam>()
        every { param.packageName } returns "com.example.other"

        module.onPackageReady(param)

        val hookSlot = slot<java.lang.reflect.Executable>()
        verify(exactly = 0) { xposed.hook(capture(hookSlot)) }
        verify(exactly = 0) { xposed.log(Log.INFO, any(), any()) }
    }

    @Test
    fun `resolveConfiguredBanner switches between default and custom remote preference banner`() {
        val prefs = mockk<android.content.SharedPreferences>()
        every { prefs.getBoolean(DemoXposedConfig.KEY_CUSTOM_BANNER_ENABLED, false) } returns true
        every { prefs.getString(DemoXposedConfig.KEY_CUSTOM_BANNER_TEXT, null) } returns
            DemoXposedConfig.CUSTOM_HOOKED_BANNER

        val xposed = mockk<XposedInterface>(relaxed = true)
        every { xposed.getRemotePreferences(DemoXposedConfig.PREFS_GROUP) } returns prefs

        val module = DemoHookModule()
        module.attachFramework(xposed) {}

        assertEquals(DemoXposedConfig.CUSTOM_HOOKED_BANNER, module.resolveConfiguredBanner())

        every { prefs.getBoolean(DemoXposedConfig.KEY_CUSTOM_BANNER_ENABLED, false) } returns false
        assertEquals(DemoXposedConfig.DEFAULT_HOOKED_BANNER, module.resolveConfiguredBanner())
    }
}
