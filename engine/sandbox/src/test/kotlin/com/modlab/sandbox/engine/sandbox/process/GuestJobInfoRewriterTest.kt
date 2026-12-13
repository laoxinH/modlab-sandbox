package com.modlab.sandbox.engine.sandbox.process

import com.modlab.sandbox.core.model.StealthPolicy
import com.modlab.sandbox.engine.sandbox.pkg.SandboxStealthPackageHelper
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class GuestJobInfoRewriterTest {
    @Test
    fun namespaceJobId_isDeterministicReversibleAndIsolatedAcrossAppsAndUsers() {
        val sampleIds = listOf(0, 1, 42, 1000, 65_535, 1_234_567)
        for (id in sampleIds) {
            val mappedA0 = GuestJobInfoRewriter.namespaceJobId("com.example.alpha", 0, id)
            val mappedA1 = GuestJobInfoRewriter.namespaceJobId("com.example.alpha", 1, id)
            val mappedB0 = GuestJobInfoRewriter.namespaceJobId("com.example.beta", 0, id)

            assertTrue(mappedA0 >= 0, "Mapped jobId must remain non-negative")
            assertEquals(id, GuestJobInfoRewriter.unmapJobId("com.example.alpha", 0, mappedA0))
            assertEquals(id, GuestJobInfoRewriter.unmapJobId("com.example.alpha", 1, mappedA1))
            assertEquals(id, GuestJobInfoRewriter.unmapJobId("com.example.beta", 0, mappedB0))
            assertNotEquals(mappedA0, mappedA1)
            assertNotEquals(mappedA0, mappedB0)
        }
    }

    @Test
    fun stubComponentNames_roundTripsStubJobServiceClassName() {
        for (slot in 0 until StubComponentNames.SLOT_COUNT) {
            val className = StubComponentNames.stubJobServiceClassName(slot)
            assertEquals("com.modlab.sandbox.engine.sandbox.stub.StubJobService\$P$slot", className)
            assertEquals(slot, StubComponentNames.parseSlotIndexFromClassName(className))
        }
    }

    @Test
    fun stealthPackageHelper_allowsFrameworkProviderLoaderToResolveHostPackageOnly() {
        val policy = StealthPolicy(enabled = true, hideHostAndXposedPackages = true)
        val frameworkCallerHelper = SandboxStealthPackageHelper(
            stealthPolicy = policy,
            hostPackageName = "com.modlab.sandbox",
            activeGuestPackageName = "com.example.guest",
            callerStackProvider = {
                arrayOf(
                    StackTraceElement("android.app.ContextImpl", "createPackageContext", "ContextImpl.java", 200),
                    StackTraceElement("android.app.ActivityThread", "installProvider", "ActivityThread.java", 8100),
                )
            },
        )
        val guestCallerHelper = SandboxStealthPackageHelper(
            stealthPolicy = policy,
            hostPackageName = "com.modlab.sandbox",
            activeGuestPackageName = "com.example.guest",
            callerStackProvider = {
                arrayOf(
                    StackTraceElement("com.example.guest.Probe", "checkHost", "Probe.kt", 12),
                )
            },
        )

        assertFalse(frameworkCallerHelper.isHiddenPackage("com.modlab.sandbox"))
        assertTrue(guestCallerHelper.isHiddenPackage("com.modlab.sandbox"))
    }
}
