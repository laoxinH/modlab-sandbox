package com.modlab.sandbox.engine.sandbox.bootstrap

import android.content.Intent
import android.provider.Settings
import io.mockk.mockk
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class GuestSystemSettingsIntentRewriterTest {
    private class FakeSettingsAdapter(
        private val action: String?,
        private val scheme: String? = null,
        private val schemeSpecificPart: String? = null,
        private val extras: Map<String, String> = emptyMap(),
    ) : GuestSystemSettingsIntentRewriter.SettingsIntentAdapter {
        var capturedUriPackage: String? = null
        var capturedExtras: Map<String, String> = emptyMap()
        val clonedIntent: Intent = mockk(relaxed = true)

        override fun readAction(intent: Intent): String? = action

        override fun readDataScheme(intent: Intent): String? = scheme

        override fun readDataSchemeSpecificPart(intent: Intent): String? = schemeSpecificPart

        override fun readStringExtra(intent: Intent, key: String): String? = extras[key]

        override fun cloneWithRewrites(
            intent: Intent,
            newPackageUri: String?,
            rewrittenExtras: Map<String, String>,
        ): Intent {
            capturedUriPackage = newPackageUri
            capturedExtras = rewrittenExtras
            return clonedIntent
        }
    }

    @Test
    fun `rewrites package URI for all supported self Settings actions to host package`() {
        val actions = listOf(
            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
            Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
            Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
            Settings.ACTION_MANAGE_WRITE_SETTINGS,
            Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
            Settings.ACTION_APP_LOCALE_SETTINGS,
        )
        for (action in actions) {
            val adapter = FakeSettingsAdapter(
                action = action,
                scheme = "package",
                schemeSpecificPart = "com.guest.messenger",
            )
            val result = GuestSystemSettingsIntentRewriter.rewriteIfSelfSettingsIntent(
                intent = mockk(relaxed = true),
                guestPackageName = "com.guest.messenger",
                hostPackageName = "com.modlab.sandbox",
                adapter = adapter,
            )
            assertNotNull(result, "Expected rewrite for $action")
            assertEquals("com.modlab.sandbox", adapter.capturedUriPackage)
        }
    }

    @Test
    fun `rewrites EXTRA_APP_PACKAGE and EXTRA_PACKAGE_NAME for notification and locale Settings`() {
        val adapter = FakeSettingsAdapter(
            action = Settings.ACTION_APP_NOTIFICATION_SETTINGS,
            extras = mapOf(
                Settings.EXTRA_APP_PACKAGE to "com.guest.messenger",
                Intent.EXTRA_PACKAGE_NAME to "com.guest.messenger",
            ),
        )
        val result = GuestSystemSettingsIntentRewriter.rewriteIfSelfSettingsIntent(
            intent = mockk(relaxed = true),
            guestPackageName = "com.guest.messenger",
            hostPackageName = "com.modlab.sandbox",
            adapter = adapter,
        )
        assertNotNull(result)
        assertNull(adapter.capturedUriPackage)
        assertEquals(
            mapOf(
                Settings.EXTRA_APP_PACKAGE to "com.modlab.sandbox",
                Intent.EXTRA_PACKAGE_NAME to "com.modlab.sandbox",
            ),
            adapter.capturedExtras,
        )
    }

    @Test
    fun `passes through Settings intents targeting third-party packages untouched`() {
        val thirdPartyUriAdapter = FakeSettingsAdapter(
            action = Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
            scheme = "package",
            schemeSpecificPart = "com.thirdparty.wallet",
        )
        assertNull(
            GuestSystemSettingsIntentRewriter.rewriteIfSelfSettingsIntent(
                intent = mockk(relaxed = true),
                guestPackageName = "com.guest.messenger",
                hostPackageName = "com.modlab.sandbox",
                adapter = thirdPartyUriAdapter,
            ),
        )

        val thirdPartyExtraAdapter = FakeSettingsAdapter(
            action = Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS,
            extras = mapOf(Settings.EXTRA_APP_PACKAGE to "com.thirdparty.wallet"),
        )
        assertNull(
            GuestSystemSettingsIntentRewriter.rewriteIfSelfSettingsIntent(
                intent = mockk(relaxed = true),
                guestPackageName = "com.guest.messenger",
                hostPackageName = "com.modlab.sandbox",
                adapter = thirdPartyExtraAdapter,
            ),
        )
    }
}
