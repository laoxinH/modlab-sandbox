package com.modlab.sandbox

import android.content.Intent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class HostModulePackageChangePolicyTest {
    @Test
    fun `ignores ordinary app install and replacing remove events`() = runTest {
        assertFalse(
            HostModulePackageChangePolicy.shouldTriggerSync(
                action = Intent.ACTION_PACKAGE_ADDED,
                packageName = "com.ordinary.app",
                hostPackageName = "com.modlab.sandbox",
                isReplacing = false,
                isKnownModule = { false },
                hasXposedModuleProp = { false },
            ),
        )
        assertFalse(
            HostModulePackageChangePolicy.shouldTriggerSync(
                action = Intent.ACTION_PACKAGE_REMOVED,
                packageName = "com.known.module",
                hostPackageName = "com.modlab.sandbox",
                isReplacing = true,
                isKnownModule = { true },
                hasXposedModuleProp = { false },
            ),
        )
    }

    @Test
    fun `triggers sync for known module changes and newly installed api 102 modules`() = runTest {
        assertTrue(
            HostModulePackageChangePolicy.shouldTriggerSync(
                action = Intent.ACTION_PACKAGE_REPLACED,
                packageName = "com.known.module",
                hostPackageName = "com.modlab.sandbox",
                isReplacing = true,
                isKnownModule = { true },
                hasXposedModuleProp = { false },
            ),
        )
        assertTrue(
            HostModulePackageChangePolicy.shouldTriggerSync(
                action = Intent.ACTION_PACKAGE_ADDED,
                packageName = "com.brand.new.module",
                hostPackageName = "com.modlab.sandbox",
                isReplacing = false,
                isKnownModule = { false },
                hasXposedModuleProp = { true },
            ),
        )
        assertTrue(
            HostModulePackageChangePolicy.shouldTriggerSync(
                action = Intent.ACTION_PACKAGE_REMOVED,
                packageName = "com.known.module",
                hostPackageName = "com.modlab.sandbox",
                isReplacing = false,
                isKnownModule = { true },
                hasXposedModuleProp = { false },
            ),
        )
    }
}
