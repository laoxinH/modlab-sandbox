package com.modlab.sandbox.engine.sandbox.bootstrap

import android.content.Intent
import android.net.Uri
import android.provider.Settings

/**
 * Rewrites external Android system Settings [Intent]s emitted by a guest app when they target
 * the guest's own package name (`package:<guestPkg>` URI or `EXTRA_APP_PACKAGE` /
 * `EXTRA_PACKAGE_NAME`) so Android opens ModLab Sandbox's own permission/details page instead
 * of a host-installed copy of the guest package.
 *
 * Strictly leaves Intents targeting third-party packages untouched.
 */
internal object GuestSystemSettingsIntentRewriter {
    private const val SCHEME_PACKAGE = "package"
    private const val EXTRA_APP_PACKAGE_COMPAT = "app_package"

    internal val PACKAGE_URI_ACTIONS: Set<String> = setOf(
        Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
        Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
        Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
        Settings.ACTION_MANAGE_WRITE_SETTINGS,
        Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
        Settings.ACTION_APP_LOCALE_SETTINGS,
    )

    internal val PACKAGE_EXTRA_ACTIONS: Set<String> = setOf(
        Settings.ACTION_APP_NOTIFICATION_SETTINGS,
        Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS,
        Settings.ACTION_APP_LOCALE_SETTINGS,
    )

    internal val PACKAGE_EXTRA_KEYS: List<String> = listOf(
        Settings.EXTRA_APP_PACKAGE,
        Intent.EXTRA_PACKAGE_NAME,
        EXTRA_APP_PACKAGE_COMPAT,
    )

    interface SettingsIntentAdapter {
        fun readAction(intent: Intent): String?

        fun readDataScheme(intent: Intent): String?

        fun readDataSchemeSpecificPart(intent: Intent): String?

        fun readStringExtra(intent: Intent, key: String): String?

        fun cloneWithRewrites(intent: Intent, newPackageUri: String?, rewrittenExtras: Map<String, String>): Intent
    }

    object AndroidSettingsIntentAdapter : SettingsIntentAdapter {
        override fun readAction(intent: Intent): String? = intent.action

        override fun readDataScheme(intent: Intent): String? = intent.data?.scheme

        override fun readDataSchemeSpecificPart(intent: Intent): String? = intent.data?.schemeSpecificPart

        override fun readStringExtra(intent: Intent, key: String): String? =
            runCatching { intent.getStringExtra(key) }.getOrNull()

        override fun cloneWithRewrites(
            intent: Intent,
            newPackageUri: String?,
            rewrittenExtras: Map<String, String>,
        ): Intent = Intent(intent).apply {
            if (newPackageUri != null) {
                data = Uri.fromParts(SCHEME_PACKAGE, newPackageUri, null)
            }
            rewrittenExtras.forEach { (key, value) -> putExtra(key, value) }
        }
    }

    fun rewriteIfSelfSettingsIntent(
        intent: Intent,
        guestPackageName: String,
        hostPackageName: String,
        adapter: SettingsIntentAdapter = AndroidSettingsIntentAdapter,
    ): Intent? {
        val action = adapter.readAction(intent)?.takeIf { it.isNotBlank() }
        val invalid = guestPackageName.isBlank() ||
            hostPackageName.isBlank() ||
            guestPackageName == hostPackageName ||
            action == null
        if (invalid) return null
        val newUriPackage = if (action in PACKAGE_URI_ACTIONS) {
            val scheme = adapter.readDataScheme(intent)
            val targetPkg = adapter.readDataSchemeSpecificPart(intent)
            if (scheme == SCHEME_PACKAGE && targetPkg == guestPackageName) hostPackageName else null
        } else {
            null
        }
        val rewrittenExtras = if (action in PACKAGE_EXTRA_ACTIONS) {
            PACKAGE_EXTRA_KEYS.mapNotNull { key ->
                val value = adapter.readStringExtra(intent, key)
                if (value == guestPackageName) key to hostPackageName else null
            }.toMap()
        } else {
            emptyMap()
        }
        return if (newUriPackage == null && rewrittenExtras.isEmpty()) {
            null
        } else {
            adapter.cloneWithRewrites(intent, newUriPackage, rewrittenExtras)
        }
    }
}
