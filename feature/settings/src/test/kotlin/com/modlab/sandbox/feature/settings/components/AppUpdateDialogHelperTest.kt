package com.modlab.sandbox.feature.settings.components

import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class AppUpdateDialogHelperTest {
    @Test
    fun `isSafeExternalHttpUrl permits only http and https schemes`() {
        assertTrue(isSafeExternalHttpUrl("https://github.com/laoxinH/modlab-sandbox"))
        assertTrue(isSafeExternalHttpUrl("  http://example.com/release  "))
        assertTrue(isSafeExternalHttpUrl("HTTPS://EXAMPLE.COM"))
        assertFalse(isSafeExternalHttpUrl("javascript:alert(1)"))
        assertFalse(isSafeExternalHttpUrl("file:///sdcard/test.apk"))
        assertFalse(isSafeExternalHttpUrl("intent://scan/#Intent;scheme=zxing;end"))
        assertFalse(isSafeExternalHttpUrl("content://com.example/provider"))
        assertFalse(isSafeExternalHttpUrl("   "))
    }
}
