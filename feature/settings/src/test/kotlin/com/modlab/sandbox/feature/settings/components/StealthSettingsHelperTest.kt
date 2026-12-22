package com.modlab.sandbox.feature.settings.components

import com.modlab.sandbox.core.model.StealthPolicy
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class StealthSettingsHelperTest {
    @Test
    fun `counts enabled sub-mitigations accurately across presets`() {
        val allOff = StealthPolicy(
            enabled = false,
            hideProcMapsAndMountInfo = false,
            spoofOriginalSignature = false,
            hideHostAndXposedPackages = false,
            spoofProcessAndCodePath = false,
            interceptRawSyscall = false,
        )
        assertEquals(0, countEnabledSubMitigations(allOff))

        val defaultPolicy = StealthPolicy()
        assertEquals(4, countEnabledSubMitigations(defaultPolicy))

        val allOn = StealthPolicy(
            enabled = true,
            hideProcMapsAndMountInfo = true,
            spoofOriginalSignature = true,
            hideHostAndXposedPackages = true,
            spoofProcessAndCodePath = true,
            interceptRawSyscall = true,
        )
        assertEquals(5, countEnabledSubMitigations(allOn))
    }
}
