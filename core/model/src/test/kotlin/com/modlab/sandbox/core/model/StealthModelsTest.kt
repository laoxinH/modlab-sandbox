package com.modlab.sandbox.core.model

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class StealthModelsTest {
    @Test
    fun `StealthPolicy defaults enable recommended stealth and lazy Xposed while keeping raw syscall off`() {
        val policy = StealthPolicy()

        assertTrue(policy.enabled)
        assertTrue(policy.hideProcMapsAndMountInfo)
        assertTrue(policy.spoofOriginalSignature)
        assertTrue(policy.hideHostAndXposedPackages)
        assertTrue(policy.spoofProcessAndCodePath)
        assertTrue(policy.lazyLoadXposedRuntime)
        assertFalse(policy.interceptRawSyscall)
        assertEquals(StealthPolicy.DEFAULT_INSTALLER_PACKAGE, policy.spoofedInstallerPackage)
        assertEquals("com.android.vending", StealthPolicy.DEFAULT_INSTALLER_PACKAGE)

        assertTrue(policy.isProcHidingActive)
        assertTrue(policy.isSignatureSpoofingActive)
        assertTrue(policy.isPackageHidingActive)
        assertTrue(policy.isCodePathSpoofingActive)
        assertTrue(policy.isLazyXposedActive)
        assertFalse(policy.isRawSyscallInterceptionActive)

        assertFalse(StealthPolicy.DISABLED.enabled)
        assertFalse(StealthPolicy.DISABLED.isProcHidingActive)
    }

    @Test
    fun `StealthPolicy active helpers require global enabled except lazy Xposed`() {
        val disabledWithLazyOff = StealthPolicy(
            enabled = false,
            lazyLoadXposedRuntime = false,
        )
        assertFalse(disabledWithLazyOff.isProcHidingActive)
        assertFalse(disabledWithLazyOff.isSignatureSpoofingActive)
        assertFalse(disabledWithLazyOff.isPackageHidingActive)
        assertFalse(disabledWithLazyOff.isCodePathSpoofingActive)
        assertFalse(disabledWithLazyOff.isLazyXposedActive)

        val enabledAll = StealthPolicy(enabled = true)
        assertTrue(enabledAll.isProcHidingActive)
        assertTrue(enabledAll.isSignatureSpoofingActive)
        assertTrue(enabledAll.isPackageHidingActive)
        assertTrue(enabledAll.isCodePathSpoofingActive)
        assertTrue(enabledAll.isLazyXposedActive)

        val enabledSelective = StealthPolicy(
            enabled = true,
            hideProcMapsAndMountInfo = false,
            spoofOriginalSignature = true,
            hideHostAndXposedPackages = false,
            spoofProcessAndCodePath = true,
            lazyLoadXposedRuntime = false,
            spoofedInstallerPackage = "com.example.store",
        )
        assertFalse(enabledSelective.isProcHidingActive)
        assertTrue(enabledSelective.isSignatureSpoofingActive)
        assertFalse(enabledSelective.isPackageHidingActive)
        assertTrue(enabledSelective.isCodePathSpoofingActive)
        assertFalse(enabledSelective.isLazyXposedActive)
        assertEquals("com.example.store", enabledSelective.spoofedInstallerPackage)
    }

    @Test
    fun `PackageSignatureSnapshot defaults and multi-signer metadata preserve values`() {
        val minimal = PackageSignatureSnapshot(
            packageName = "com.example.guest",
            versionCode = 42L,
        )
        assertEquals("com.example.guest", minimal.packageName)
        assertEquals(42L, minimal.versionCode)
        assertTrue(minimal.signerCertsBase64.isEmpty())
        assertTrue(minimal.pastSignerCertsBase64.isEmpty())
        assertFalse(minimal.hasMultipleSigners)

        val populated = PackageSignatureSnapshot(
            packageName = "com.example.guest",
            versionCode = 43L,
            signerCertsBase64 = listOf("MIIB...", "MIIC..."),
            pastSignerCertsBase64 = listOf("MIIA..."),
            hasMultipleSigners = true,
        )
        assertEquals(listOf("MIIB...", "MIIC..."), populated.signerCertsBase64)
        assertEquals(listOf("MIIA..."), populated.pastSignerCertsBase64)
        assertTrue(populated.hasMultipleSigners)
    }
}
