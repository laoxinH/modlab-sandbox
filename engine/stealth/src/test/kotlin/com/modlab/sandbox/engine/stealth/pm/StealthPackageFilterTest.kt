package com.modlab.sandbox.engine.stealth.pm

import com.modlab.sandbox.core.model.StealthPolicy
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class StealthPackageFilterTest {
    @Test
    fun `does not hide packages or spoof installer when package hiding is inactive`() {
        val filter = StealthPackageFilter(
            policy = StealthPolicy(enabled = false, hideHostAndXposedPackages = true),
            hostPackageName = "com.modlab.sandbox",
            xposedModulePackages = listOf("com.example.hookmod"),
        )
        val input = listOf("com.modlab.sandbox", "com.example.hookmod", "com.example.guest")

        assertFalse(filter.shouldHidePackage("com.modlab.sandbox"))
        assertFalse(filter.shouldHidePackage("com.example.hookmod"))
        assertEquals("com.modlab.sandbox", filter.resolveInstallerPackage("com.modlab.sandbox"))
        assertEquals(input, filter.filterPackageNames(input))
        assertTrue(filter.hiddenPackageSet().isEmpty())
    }

    @Test
    fun `hides host and xposed modules while never hiding active guest package`() {
        val filter = StealthPackageFilter(
            policy = StealthPolicy(
                enabled = true,
                hideHostAndXposedPackages = true,
                spoofedInstallerPackage = "com.android.vending",
            ),
            hostPackageName = "com.modlab.sandbox",
            xposedModulePackages = listOf("com.example.mod1", "com.example.guest"),
            guestPackageName = "com.example.guest",
        )

        assertTrue(filter.shouldHidePackage("com.modlab.sandbox"))
        assertTrue(filter.shouldHidePackage("com.example.mod1"))
        assertFalse(filter.shouldHidePackage("com.example.guest"))
        assertFalse(filter.shouldHidePackage("com.android.settings"))
        assertEquals(
            listOf("com.example.guest", "com.android.settings"),
            filter.filterPackageNames(
                listOf("com.modlab.sandbox", "com.example.guest", "com.example.mod1", "com.android.settings"),
            ),
        )
    }

    @Test
    fun `resolveInstallerPackage uses spoofed installer and falls back to default when blank`() {
        val customFilter = StealthPackageFilter(
            policy = StealthPolicy(
                enabled = true,
                hideHostAndXposedPackages = true,
                spoofedInstallerPackage = "com.google.android.packageinstaller",
            ),
            hostPackageName = "com.modlab.sandbox",
        )
        val blankInstallerFilter = StealthPackageFilter(
            policy = StealthPolicy(
                enabled = true,
                hideHostAndXposedPackages = true,
                spoofedInstallerPackage = "   ",
            ),
            hostPackageName = "com.modlab.sandbox",
        )

        assertEquals(
            "com.google.android.packageinstaller",
            customFilter.resolveInstallerPackage("com.modlab.sandbox"),
        )
        assertEquals(
            StealthPolicy.DEFAULT_INSTALLER_PACKAGE,
            blankInstallerFilter.resolveInstallerPackage("com.modlab.sandbox"),
        )
    }
}
