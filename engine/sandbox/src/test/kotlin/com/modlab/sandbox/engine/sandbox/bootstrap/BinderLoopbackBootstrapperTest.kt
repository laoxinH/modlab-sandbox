package com.modlab.sandbox.engine.sandbox.bootstrap

import com.modlab.sandbox.core.model.StealthPolicy
import com.modlab.sandbox.engine.binder.loopback.BinderLoopbackMode
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class BinderLoopbackBootstrapperTest {
    @Test
    fun `resolveMode defaults to FULL_SYSTEM_SERVICES when override is empty`() {
        assertEquals(
            BinderLoopbackMode.FULL_SYSTEM_SERVICES,
            BinderLoopbackBootstrapper.resolveMode(StealthPolicy(enabled = false), propertyOverride = ""),
        )
        assertEquals(
            BinderLoopbackMode.FULL_SYSTEM_SERVICES,
            BinderLoopbackBootstrapper.resolveMode(StealthPolicy(enabled = true), propertyOverride = ""),
        )
    }

    @Test
    fun `resolveMode honors explicit off, phase1, and stealth overrides`() {
        assertEquals(
            BinderLoopbackMode.DISABLED,
            BinderLoopbackBootstrapper.resolveMode(StealthPolicy(enabled = true), propertyOverride = "off"),
        )
        assertEquals(
            BinderLoopbackMode.PHASE1_CORE_SUBSET,
            BinderLoopbackBootstrapper.resolveMode(StealthPolicy(enabled = false), propertyOverride = "phase1"),
        )
        assertEquals(
            BinderLoopbackMode.DISABLED,
            BinderLoopbackBootstrapper.resolveMode(StealthPolicy(enabled = false), propertyOverride = "stealth"),
        )
        assertEquals(
            BinderLoopbackMode.FULL_SYSTEM_SERVICES,
            BinderLoopbackBootstrapper.resolveMode(StealthPolicy(enabled = true), propertyOverride = "stealth"),
        )
    }
}
