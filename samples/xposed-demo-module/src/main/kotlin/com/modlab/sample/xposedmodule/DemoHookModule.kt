package com.modlab.sample.xposedmodule

import android.util.Log
import com.modlab.sandbox.sdk.hookdsl.findClassOrNull
import com.modlab.sandbox.sdk.hookdsl.findMethodOrNull
import com.modlab.sandbox.sdk.hookdsl.returnConstant
import io.github.libxposed.api.XposedModule
import io.github.libxposed.api.XposedModuleInterface

/**
 * Minimal libxposed API 102 + `sdk:hook-dsl` sample module verifying LSPlant hook execution
 * against `samples:guest-demo`.
 */
class DemoHookModule : XposedModule() {
    override fun onPackageReady(param: XposedModuleInterface.PackageReadyParam) {
        if (param.packageName != TARGET_PACKAGE) return
        val probeClass = param.classLoader.findClassOrNull(TARGET_CLASS)
        val method = probeClass?.findMethodOrNull(TARGET_METHOD)
        if (method != null) {
            returnConstant(
                target = method,
                constantValue = HOOKED_BANNER,
                id = HOOK_ID,
            )
            log(Log.INFO, TAG, HOOKED_LOG_MESSAGE)
        }
    }

    companion object {
        const val TAG = "ModLabXposedDemo"
        const val HOOK_ID = "modlab-demo-status-banner"
        const val TARGET_PACKAGE = "com.modlab.sample.guest"
        const val TARGET_CLASS = "com.modlab.sample.guest.GuestProbe"
        const val TARGET_METHOD = "getStatusBanner"
        const val HOOKED_BANNER = "HOOKED_BY_MODLAB_LSPLANT_102"
        const val HOOKED_LOG_MESSAGE = "Hooked GuestProbe.getStatusBanner -> $HOOKED_BANNER"
    }
}
