package com.modlab.template.module

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class TemplateHookModuleTest {
    @Test
    fun `resolveBanner returns default when custom override disabled and custom value when enabled`() {
        assertEquals(
            TemplateHookModule.DEFAULT_BANNER,
            TemplateHookModule.resolveBanner(customEnabled = false, customValue = "IGNORED"),
        )
        assertEquals(
            "MY_CUSTOM_BANNER",
            TemplateHookModule.resolveBanner(customEnabled = true, customValue = " MY_CUSTOM_BANNER "),
        )
        assertEquals(
            TemplateHookModule.CUSTOM_BANNER,
            TemplateHookModule.resolveBanner(customEnabled = true, customValue = "  "),
        )
    }
}
