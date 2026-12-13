package com.modlab.sample.xposedmodule

import android.util.Log
import com.modlab.sandbox.sdk.hookdsl.findClassOrNull
import com.modlab.sandbox.sdk.hookdsl.findMethodOrNull
import com.modlab.sandbox.sdk.hookdsl.remoteBoolean
import com.modlab.sandbox.sdk.hookdsl.remoteString
import com.modlab.sandbox.sdk.hookdsl.returnConstant
import io.github.libxposed.api.XposedModule
import io.github.libxposed.api.XposedModuleInterface

/**
 * Golden `libxposed API 102` + `libxposed-service` + `sdk:hook-dsl` sample module verifying
 * LSPlant hook execution and cross-process `RemotePreferences` against `samples:guest-demo`.
 */
class DemoHookModule : XposedModule() {
    override fun onPackageReady(param: XposedModuleInterface.PackageReadyParam) {
        if (param.packageName != TARGET_PACKAGE) return
        val probeClass = param.classLoader.findClassOrNull(TARGET_CLASS)
        val method = probeClass?.findMethodOrNull(TARGET_METHOD)
        if (method != null) {
            val resolvedBanner = resolveConfiguredBanner()
            returnConstant(
                target = method,
                constantValue = resolvedBanner,
                id = HOOK_ID,
            )
            log(Log.INFO, TAG, "Hooked GuestProbe.getStatusBanner -> $resolvedBanner")
        }
    }

    internal fun resolveConfiguredBanner(): String {
        val customEnabled = remoteBoolean(
            group = DemoXposedConfig.PREFS_GROUP,
            key = DemoXposedConfig.KEY_CUSTOM_BANNER_ENABLED,
            defaultValue = false,
        )
        val customText = remoteString(
            group = DemoXposedConfig.PREFS_GROUP,
            key = DemoXposedConfig.KEY_CUSTOM_BANNER_TEXT,
            defaultValue = null,
        )
        return DemoXposedConfig.resolveEffectiveBanner(customEnabled, customText)
    }

    companion object {
        const val TAG = "ModLabXposedDemo"
        const val HOOK_ID = "modlab-demo-status-banner"
        const val TARGET_PACKAGE = "com.modlab.sample.guest"
        const val TARGET_CLASS = "com.modlab.sample.guest.GuestProbe"
        const val TARGET_METHOD = "getStatusBanner"
        const val HOOKED_BANNER = DemoXposedConfig.DEFAULT_HOOKED_BANNER
        const val CUSTOM_BANNER = DemoXposedConfig.CUSTOM_HOOKED_BANNER
        const val HOOKED_LOG_MESSAGE = "Hooked GuestProbe.getStatusBanner -> $HOOKED_BANNER"
    }
}
