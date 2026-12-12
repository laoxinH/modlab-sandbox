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
}
