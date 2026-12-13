package com.modlab.template.module

import android.util.Log
import com.modlab.sandbox.sdk.hookdsl.findClassOrNull
import com.modlab.sandbox.sdk.hookdsl.findMethodOrNull
import com.modlab.sandbox.sdk.hookdsl.intercept
import com.modlab.sandbox.sdk.hookdsl.remoteBoolean
import com.modlab.sandbox.sdk.hookdsl.remoteNonBlankString
import io.github.libxposed.api.XposedModule
import io.github.libxposed.api.XposedModuleInterface

/**
 * Minimal external `libxposed API 102` module template demonstrating `HookChainDsl`
 * and `RemotePreferencesDsl` from `com.modlab.sandbox:hook-dsl`.
 */
class TemplateHookModule : XposedModule() {
    override fun onPackageReady(param: XposedModuleInterface.PackageReadyParam) {
        if (param.packageName != TARGET_PACKAGE) return
        val probeClass = param.classLoader.findClassOrNull(TARGET_CLASS) ?: return
        val bannerMethod = probeClass.findMethodOrNull(TARGET_METHOD) ?: return

        val customEnabled = remoteBoolean(
            group = PREFS_GROUP,
            key = KEY_ENABLED,
            defaultValue = false,
        )
        val banner = resolveBanner(
            customEnabled = customEnabled,
            customValue = remoteNonBlankString(PREFS_GROUP, KEY_BANNER, CUSTOM_BANNER),
        )
        intercept(target = bannerMethod, id = "template-banner") { chain ->
            val original = chain.proceed()
            log(Log.INFO, TAG, "Intercepted $TARGET_METHOD (original=$original -> $banner)")
            banner
        }
    }

    companion object {
        const val TAG = "ModLabTemplateModule"
        const val TARGET_PACKAGE = "com.modlab.sample.guest"
        const val TARGET_CLASS = "com.modlab.sample.guest.GuestProbe"
        const val TARGET_METHOD = "getStatusBanner"
        const val PREFS_GROUP = "template_prefs"
        const val KEY_ENABLED = "template_override_enabled"
        const val KEY_BANNER = "template_override_banner"
        const val DEFAULT_BANNER = "HOOKED_BY_TEMPLATE_SDK_102"
        const val CUSTOM_BANNER = "HOOKED_BY_TEMPLATE_REMOTE_PREFS_102"

        fun resolveBanner(customEnabled: Boolean, customValue: String?): String = if (customEnabled) {
            customValue?.trim()?.takeIf { it.isNotEmpty() } ?: CUSTOM_BANNER
        } else {
            DEFAULT_BANNER
        }
    }
}
